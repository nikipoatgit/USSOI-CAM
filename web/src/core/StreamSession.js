import { ErrorCode, StreamMode, StreamState_Phase as Phase } from '../gen/ussoi/v1/ussoi_pb.js'
import { OperatorError, explainNoUdpPath, fromProtoError, h264Unavailable } from './errors.js'
import { H264Player } from './H264Player.js'
import { log } from './log.js'
import { StateMachine } from './StateMachine.js'
import { readTotals } from './streamStats.js'

export const Session = Object.freeze({
  IDLE: 'IDLE',
  REQUESTING: 'REQUESTING', // waiting for the phone to open its camera
  NEGOTIATING: 'NEGOTIATING', // offer, answer and ICE
  LIVE: 'LIVE',
  RECOVERING: 'RECOVERING', // video or control link broke, may come back
  STOPPING: 'STOPPING',
  FAILED: 'FAILED',
})

/** Whether this browser has no stream of its own in this state. */
export const isIdle = (state) => state === Session.IDLE || state === Session.FAILED

const TRANSITIONS = {
  IDLE: { START: Session.REQUESTING },
  REQUESTING: { ACCEPTED: Session.NEGOTIATING, FAIL: Session.FAILED, STOP: Session.STOPPING },
  NEGOTIATING: { CONNECTED: Session.LIVE, FAIL: Session.FAILED, STOP: Session.STOPPING, PHONE_STOPPED: Session.IDLE },
  LIVE: { INTERRUPTED: Session.RECOVERING, RESTART: Session.REQUESTING, FAIL: Session.FAILED, STOP: Session.STOPPING, PHONE_STOPPED: Session.IDLE },
  RECOVERING: { CONNECTED: Session.LIVE, RESTART: Session.REQUESTING, FAIL: Session.FAILED, STOP: Session.STOPPING, PHONE_STOPPED: Session.IDLE },
  STOPPING: { STOPPED: Session.IDLE, FAIL: Session.FAILED },
  FAILED: { START: Session.REQUESTING },
}

const COMPONENT = 'stream'
const CONNECT_TIMEOUT_MS = 15_000
const RECOVER_TIMEOUT_MS = 10_000
const KEYFRAME_REQUEST = new Uint8Array([1])

const lostError = () => new OperatorError(ErrorCode.UNSPECIFIED, 'The video connection to the phone was lost.')

/**
 * This browser's own stream, for both modes: start_stream, offer, answer, ICE, playback, teardown.
 *
 * Everything belonging to one try lives in an `attempt`. Callbacks of an old attempt do nothing,
 * and #release() closes all it holds, so no exit path can leak a peer connection.
 */
export class StreamSession {
  constructor({
    control,
    onChange,
    createPeer = (config) => new RTCPeerConnection(config),
    createPlayer = (options) => new H264Player(options),
    checkH264 = h264Unavailable,
  }) {
    this.control = control
    this.onChange = onChange
    this.createPeer = createPeer
    this.createPlayer = createPlayer
    this.checkH264 = checkH264
    this.machine = new StateMachine(COMPONENT, Session.IDLE, TRANSITIONS)
    this.error = null
    this.attempt = null
    this.cleanup = Promise.resolve()
    this.iceServers = []
    this.peerId = ''
    this.linkUp = false
    this.phonePhase = Phase.UNSPECIFIED
  }

  snapshot() {
    return {
      state: this.machine.state,
      error: this.error,
      mode: this.attempt?.config.mode ?? StreamMode.UNSPECIFIED,
      mediaStream: this.attempt?.mediaStream ?? null,
      player: this.attempt?.player ?? null,
    }
  }

  // ---- Operator ----

  /** `config` is { mode, video, audio, takeOver }. */
  start(config) {
    if (this.#fire('START', `mode ${StreamMode[config.mode]}`)) this.#begin(config)
  }

  async stop() {
    const attempt = this.attempt
    if (!this.#fire('STOP', 'operator')) return
    this.#release(attempt)
    this.cleanup = this.#stopPhone(attempt)
    const error = await this.cleanup
    if (error) this.#enterFailed(new OperatorError(error.code, `The phone did not confirm the stop. ${error.message}`, error.requestId))
    else this.#fire('STOPPED', 'phone confirmed')
  }

  async readTotals(nowMs) {
    const { peer, player } = this.attempt ?? {}
    return peer ? readTotals(await peer.getStats(), player?.counters(), nowMs) : null
  }

  // ---- Control link ----

  linkReady({ peerId, iceServers }) {
    this.peerId = peerId
    this.iceServers = iceServers.map(({ urls, username, credential }) => (username ? { urls, username, credential } : { urls }))
    this.linkUp = true
    this.#restartIfPhoneFree()
  }

  linkLost() {
    if (!this.linkUp) return
    this.linkUp = false
    if (this.#in(Session.NEGOTIATING)) {
      this.#fail(new OperatorError(ErrorCode.UNSPECIFIED, 'The connection to the ground station was lost while video was starting.'))
    } else if (this.#in(Session.LIVE, Session.RECOVERING)) {
      // The picture may outlive the control link. The server tells the phone to stop this stream,
      // so it is started again as soon as the link is back and the phone is free.
      this.attempt.orphaned = true
    }
  }

  // ---- Phone ----

  deviceState(stream) {
    this.phonePhase = stream?.phase ?? Phase.UNSPECIFIED
    if (!stream || !this.#in(Session.NEGOTIATING, Session.LIVE, Session.RECOVERING)) return
    const { attempt } = this
    if (attempt.orphaned) {
      this.#restartIfPhoneFree()
    } else if (stream.phase === Phase.FAILED) {
      attempt.phoneActive = false
      this.#fail(stream.error ? fromProtoError(stream.error) : lostError())
    } else if (stream.phase === Phase.OFF) {
      attempt.phoneActive = false
      this.#release(attempt)
      this.#fire('PHONE_STOPPED', 'phone reports OFF')
    } else if (stream.ownerPeerId && stream.ownerPeerId !== this.peerId) {
      attempt.phoneActive = false
      this.#fail(new OperatorError(ErrorCode.BUSY, 'Another operator took over the stream.'))
    }
  }

  async signal({ kind }) {
    const { attempt } = this
    if (!attempt?.peer) return
    if (kind.case === 'answerSdp') {
      try {
        await attempt.peer.setRemoteDescription({ type: 'answer', sdp: kind.value })
      } catch {
        if (this.#current(attempt)) this.#fail(new OperatorError(ErrorCode.INTERNAL, "The phone's video answer could not be used by this browser."))
        return
      }
      attempt.answered = true
      attempt.earlyCandidates.splice(0).forEach((candidate) => this.#addCandidate(attempt, candidate))
    } else if (kind.case === 'ice') {
      if (attempt.answered) this.#addCandidate(attempt, kind.value)
      else attempt.earlyCandidates.push(kind.value)
    }
  }

  // ---- One attempt ----

  #begin(config) {
    this.error = null
    const attempt = {
      config,
      starting: null, // settles when start_stream is answered
      phoneActive: false, // the phone may be streaming for us and has to be told to stop
      orphaned: false,
      peer: null,
      channel: null,
      player: null,
      mediaStream: null,
      answered: false,
      earlyCandidates: [],
      localTypes: new Set(),
      remoteTypes: new Set(),
      timer: null,
    }
    this.attempt = attempt
    const problem = config.mode === StreamMode.H264_UDP ? this.checkH264() : null
    if (problem) {
      this.#fail(new OperatorError(ErrorCode.UNSUPPORTED, problem))
      return
    }
    attempt.starting = this.#requestStart(attempt)
    this.onChange()
  }

  async #requestStart(attempt) {
    await this.cleanup
    if (!this.#current(attempt)) return
    const { mode, video, audio, takeOver } = attempt.config
    try {
      await this.control.request('startStream', { mode, video, audio: audio && mode === StreamMode.WEBRTC, takeOver })
    } catch (error) {
      attempt.phoneActive = error.code === ErrorCode.TIMEOUT
      if (this.#current(attempt)) this.#fail(error)
      return
    }
    attempt.phoneActive = true
    if (!this.#current(attempt)) return
    this.#fire('ACCEPTED', 'phone is ready')
    try {
      await this.#negotiate(attempt)
    } catch (error) {
      log('error', COMPONENT, `negotiation failed: ${error.message}`)
      if (this.#current(attempt)) this.#fail(new OperatorError(ErrorCode.INTERNAL, 'This browser could not set up the video connection.'))
    }
  }

  async #negotiate(attempt) {
    const peer = this.createPeer({ iceServers: this.iceServers })
    attempt.peer = peer
    peer.onicecandidate = ({ candidate }) => this.#localCandidate(attempt, candidate)
    peer.onconnectionstatechange = () => this.#mediaChanged(attempt)
    attempt.timer = setTimeout(() => this.#fail(this.#noPath(attempt)), CONNECT_TIMEOUT_MS)
    if (attempt.config.mode === StreamMode.H264_UDP) this.#openChannel(attempt)
    else this.#openTracks(attempt)
    const offer = await peer.createOffer()
    await peer.setLocalDescription(offer)
    if (this.#current(attempt)) this.control.signal('offerSdp', offer.sdp)
  }

  #openTracks(attempt) {
    attempt.mediaStream = new MediaStream()
    attempt.peer.ontrack = ({ track, receiver }) => {
      if ('jitterBufferTarget' in receiver) receiver.jitterBufferTarget = 0
      attempt.mediaStream.addTrack(track)
    }
    attempt.peer.addTransceiver('video', { direction: 'recvonly' })
    if (attempt.config.audio) attempt.peer.addTransceiver('audio', { direction: 'recvonly' })
  }

  #openChannel(attempt) {
    const channel = attempt.peer.createDataChannel('video', { ordered: false, maxRetransmits: 0 })
    channel.binaryType = 'arraybuffer'
    attempt.channel = channel
    attempt.player = this.createPlayer({
      requestKeyframe: () => {
        if (channel.readyState === 'open') channel.send(KEYFRAME_REQUEST)
      },
      onFatal: (error) => this.#fail(error),
    })
    channel.onmessage = ({ data }) => attempt.player.push(data)
    channel.onopen = () => {
      attempt.player.start()
      this.#mediaChanged(attempt)
    }
    channel.onclose = () => this.#mediaLost(attempt)
  }

  #localCandidate(attempt, candidate) {
    if (!candidate?.candidate || candidate.protocol === 'tcp') return
    attempt.localTypes.add(candidate.type)
    this.control.signal('ice', {
      candidate: candidate.candidate,
      sdpMid: candidate.sdpMid ?? '',
      sdpMlineIndex: candidate.sdpMLineIndex ?? 0,
    })
  }

  async #addCandidate(attempt, { candidate, sdpMid, sdpMlineIndex }) {
    const type = / typ (\w+)/.exec(candidate)?.[1]
    if (type) attempt.remoteTypes.add(type)
    try {
      await attempt.peer.addIceCandidate({ candidate, sdpMid: sdpMid || null, sdpMLineIndex: sdpMlineIndex })
    } catch (error) {
      log('warn', COMPONENT, `phone candidate not usable: ${error.message}`)
    }
  }

  #mediaChanged(attempt) {
    if (!this.#current(attempt)) return
    const { peer, channel } = attempt
    if (peer.connectionState === 'connected') {
      if ((!channel || channel.readyState === 'open') && !this.#in(Session.LIVE)) {
        clearTimeout(attempt.timer)
        this.#fire('CONNECTED', 'media path is up')
      }
    } else if (peer.connectionState === 'disconnected') {
      if (this.#in(Session.LIVE)) this.#recover(attempt, 'media path interrupted')
    } else if (peer.connectionState === 'failed') {
      this.#mediaLost(attempt)
    }
  }

  #mediaLost(attempt) {
    if (!this.#current(attempt)) return
    if (this.#in(Session.NEGOTIATING)) this.#fail(this.#noPath(attempt))
    // The phone also closes the media when the control link breaks, and that news can arrive later.
    // So wait for it, or for the phone's own reason, before giving up.
    else if (this.#in(Session.LIVE)) this.#recover(attempt, 'media path closed')
  }

  #recover(attempt, reason) {
    this.#fire('INTERRUPTED', reason)
    attempt.timer = setTimeout(() => this.#fail(lostError()), RECOVER_TIMEOUT_MS)
  }

  #restartIfPhoneFree() {
    const { attempt } = this
    if (!this.linkUp || !attempt?.orphaned || !this.#in(Session.LIVE, Session.RECOVERING)) return
    if (!this.#phoneFree()) return
    this.#release(attempt)
    if (this.#fire('RESTART', 'control link is back')) this.#begin({ ...attempt.config, takeOver: false })
  }

  // ---- Leaving ----

  #fail(error) {
    const { attempt } = this
    this.#release(attempt)
    this.cleanup = this.#stopPhone(attempt)
    this.#enterFailed(error)
  }

  #enterFailed(error) {
    this.error = error
    this.#fire('FAIL', error.message, error.requestId)
  }

  /** Returns the error if the phone did not stop, otherwise undefined. */
  async #stopPhone(attempt) {
    if (this.#in(Session.STOPPING)) await attempt.starting
    if (!attempt.phoneActive || attempt.orphaned || !this.linkUp) return undefined
    attempt.phoneActive = false
    try {
      await this.control.request('stopStream')
    } catch (error) {
      // Without the link the server makes the phone stop, through PeerGone.
      if (this.linkUp && !this.#phoneFree()) return error
    }
    return undefined
  }

  #release(attempt) {
    clearTimeout(attempt.timer)
    const { peer, channel, player, mediaStream } = attempt
    if (channel) {
      channel.onopen = channel.onmessage = channel.onclose = null
      channel.close()
    }
    if (peer) {
      peer.onicecandidate = peer.onconnectionstatechange = peer.ontrack = null
      peer.close()
    }
    player?.close()
    mediaStream?.getTracks().forEach((track) => track.stop())
    if (this.attempt === attempt) this.attempt = null
  }

  #noPath({ localTypes, remoteTypes }) {
    return explainNoUdpPath({ hasIceServers: this.iceServers.length > 0, localTypes, remoteTypes })
  }

  #phoneFree() {
    return this.phonePhase === Phase.OFF || this.phonePhase === Phase.FAILED
  }

  #current(attempt) {
    return this.attempt === attempt
  }

  #in(...states) {
    return states.includes(this.machine.state)
  }

  #fire(event, reason, requestId) {
    if (!this.machine.fire(event, reason, requestId)) return false
    this.onChange()
    return true
  }
}
