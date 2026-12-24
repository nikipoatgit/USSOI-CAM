import { fromBinary } from '@bufbuild/protobuf'
import { ErrorCode, IceServersSchema, StreamMode, StreamState_Phase as Phase } from '../gen/ussoi/v1/ussoi_pb.js'
import { OperatorError, fromProtoError, h264Unavailable } from './errors.js'
import { H264Player } from './H264Player.js'
import { log } from './log.js'
import { Media, MediaConnection } from './MediaConnection.js'
import { newKeyPair, open } from './sealedBox.js'
import { StateMachine } from './StateMachine.js'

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
  REQUESTING: { ACCEPTED: Session.NEGOTIATING, INTERRUPTED: Session.RECOVERING, FAIL: Session.FAILED, STOP: Session.STOPPING },
  NEGOTIATING: { CONNECTED: Session.LIVE, INTERRUPTED: Session.RECOVERING, FAIL: Session.FAILED, STOP: Session.STOPPING, PHONE_STOPPED: Session.IDLE },
  LIVE: { INTERRUPTED: Session.RECOVERING, RESTART: Session.REQUESTING, FAIL: Session.FAILED, STOP: Session.STOPPING, PHONE_STOPPED: Session.IDLE },
  RECOVERING: { CONNECTED: Session.LIVE, RESTART: Session.REQUESTING, FAIL: Session.FAILED, STOP: Session.STOPPING, PHONE_STOPPED: Session.IDLE },
  STOPPING: { STOPPED: Session.IDLE, FAIL: Session.FAILED },
  FAILED: { START: Session.REQUESTING },
}

const COMPONENT = 'stream'
const CONNECT_TIMEOUT_MS = 15_000
const RECOVER_TIMEOUT_MS = 10_000
/** How long a lost stream is started again by itself. Later nobody may be watching, and the camera should stay off. */
const RETRY_LIMIT_MS = 5 * 60_000
const RETRY_GAP_MS = 3_000
/** What another try can cure: the network, not a missing permission or another owner. */
const RETRYABLE = new Set([ErrorCode.NO_UDP_PATH, ErrorCode.TIMEOUT, ErrorCode.DEVICE_OFFLINE, ErrorCode.UNSPECIFIED])
const STALL_CHECK_MS = 1_000
const STALLED_MS = 5_000
const STALL_RESTART_GAP_MS = 15_000

const lostError = () => new OperatorError(ErrorCode.UNSPECIFIED, 'The video connection to the phone was lost.')

/** The STUN and TURN servers of one stream, which the server encrypted for this browser. Throws if it cannot be read. */
function openIceServers(secretKey, box) {
  const { servers } = fromBinary(IceServersSchema, open(secretKey, 'ice for browser', box))
  return servers.map(({ urls, username, credential }) => (username ? { urls, username, credential } : { urls }))
}

/**
 * This browser's own stream, for both modes, from start_stream to teardown. The media itself is a MediaConnection.
 *
 * Everything belonging to one try lives in an `attempt`. Callbacks of an old attempt do nothing,
 * and #release() closes all it holds, so no exit path can leak a connection.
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
    this.peerId = ''
    this.linkUp = false
    this.online = false
    this.stopping = Promise.resolve()
    this.phonePhase = Phase.UNSPECIFIED
    this.held = false // the phone sends no video on purpose
    this.stallRestartAt = -Infinity
  }

  snapshot() {
    return {
      state: this.machine.state,
      error: this.error,
      mode: this.attempt?.config.mode ?? StreamMode.UNSPECIFIED,
      mediaStream: this.attempt?.media?.mediaStream ?? null,
      player: this.attempt?.media?.player ?? null,
    }
  }

  // ---- Operator ----

  /** `config` is { mode, video, audio, takeOver, turnServer }. */
  start(config) {
    if (this.#fire('START', `mode ${StreamMode[config.mode]}`)) this.#begin(config)
  }

  /** Resolves when the stream has stopped, also if it was already stopping. */
  stop() {
    if (!this.#in(Session.STOPPING)) this.stopping = this.#stop()
    return this.stopping
  }

  async #stop() {
    const attempt = this.attempt
    if (!this.#fire('STOP', 'operator')) return
    this.#release(attempt)
    this.cleanup = this.#stopPhone(attempt)
    const error = await this.cleanup
    if (error) this.#enterFailed(new OperatorError(error.code, `The phone did not confirm the stop. ${error.message}`, error.requestId))
    else this.#fire('STOPPED', 'phone confirmed')
  }

  async readTotals(nowMs) {
    return (await this.attempt?.media?.readTotals(nowMs)) ?? null
  }

  // ---- Control link ----

  linkReady({ peerId }) {
    this.peerId = peerId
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
      this.attempt.restart = true
    }
  }

  // ---- Phone ----

  /** Whether the phone is connected to the ground station. Its state is known only then. */
  phoneOnline(online) {
    // It may have found a new path already, so give that a moment.
    if (online && !this.online && this.#in(Session.RECOVERING)) this.#waitForPhone(this.attempt, RECOVER_TIMEOUT_MS)
    this.online = online
    if (!online) this.phonePhase = Phase.UNSPECIFIED
  }

  deviceState(stream) {
    this.phonePhase = stream?.phase ?? Phase.UNSPECIFIED
    this.held = Boolean(stream?.paused || stream?.linkPaused)
    if (!stream || !this.#in(Session.NEGOTIATING, Session.LIVE, Session.RECOVERING)) return
    const { attempt } = this
    if (attempt.orphaned || (attempt.restart && this.#phoneFree())) {
      this.#restartIfPhoneFree()
    } else if (stream.phase === Phase.FAILED) {
      attempt.phoneActive = false
      const error = stream.error ? fromProtoError(stream.error) : lostError()
      if (this.#in(Session.NEGOTIATING) || !RETRYABLE.has(error.code)) {
        this.#fail(error)
      } else {
        attempt.restart = true
        this.#restartIfPhoneFree()
      }
    } else if (stream.phase === Phase.OFF) {
      attempt.phoneActive = false
      this.#release(attempt)
      this.#fire('PHONE_STOPPED', 'phone reports OFF')
    } else if (stream.ownerPeerId && stream.ownerPeerId !== this.peerId) {
      attempt.phoneActive = false
      this.#fail(new OperatorError(ErrorCode.BUSY, 'Another operator took over the stream.'))
    } else if (stream.phase === Phase.LIVE) {
      attempt.live = stream
      if (attempt.wanted) this.#restoreLive(attempt)
    }
  }

  /** The phone starts every stream with sound, unpaused and not turned. */
  async #restoreLive(attempt) {
    if (attempt.restoring) return
    attempt.restoring = true
    const { mode, audio } = attempt.config
    const { audioMuted, paused, rotationDegrees } = attempt.wanted
    const update = {}
    if (paused) update.paused = true
    if (mode === StreamMode.WEBRTC && audio && audioMuted) update.audioMuted = true
    if (mode === StreamMode.WEBRTC && rotationDegrees) update.rotationDegrees = rotationDegrees
    try {
      if (Object.keys(update).length) await this.control.request('updateStream', update)
      attempt.wanted = null
    } catch (error) {
      // The link broke, which starts another attempt, or the next state of the phone tries again.
      log('warn', COMPONENT, `the stream settings were not restored: ${error.message}`, error.requestId)
    }
    attempt.restoring = false
  }

  async signal({ kind }) {
    const { attempt } = this
    if (!attempt?.media) return
    if (kind.case === 'ice') {
      attempt.media.phoneCandidate(kind.value)
    } else if (kind.case === 'answerSdp') {
      try {
        await attempt.media.acceptAnswer(kind.value)
      } catch {
        if (this.#current(attempt)) this.#fail(new OperatorError(ErrorCode.INTERNAL, "The phone's video answer could not be used by this browser."))
      }
    }
  }

  // ---- One attempt ----

  #begin(config, wanted = null, retryUntil = 0) {
    this.error = null
    const attempt = {
      config,
      starting: null, // settles when start_stream is answered
      phoneActive: false, // the phone may be streaming for us and has to be told to stop
      wanted, // what the operator had set live in the attempt before, until the phone has it again
      orphaned: false, // the server makes the phone stop it, so this browser does not
      live: null, // the last state the phone reported while live, with what was changed since the start
      restoring: false,
      restart: false, // begin again once the phone reports that it is free
      retryUntil, // until then a failure leads to another try. 0 for what the operator started
      media: null, // from the phone's Ok on
      timer: null,
      stallTimer: null,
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
    const { mode, video, audio, takeOver, turnServer } = attempt.config
    const { publicKey, secretKey } = newKeyPair()
    let ok
    try {
      ok = await this.control.request('startStream', {
        mode,
        video,
        audio: audio && mode === StreamMode.WEBRTC,
        takeOver,
        turnServer,
        iceKey: publicKey,
      })
    } catch (error) {
      attempt.phoneActive = error.code === ErrorCode.TIMEOUT
      if (this.#current(attempt)) this.#fail(error)
      return
    }
    attempt.phoneActive = true
    if (!this.#current(attempt)) return
    let iceServers
    try {
      iceServers = openIceServers(secretKey, ok.sealedIce)
    } catch {
      this.#fail(new OperatorError(ErrorCode.INTERNAL, 'This browser could not read the answer of the ground station. Try again.'))
      return
    }
    this.#fire('ACCEPTED', 'phone is ready')
    try {
      await this.#negotiate(attempt, iceServers)
    } catch (error) {
      // Only the name, because the message may contain the address of a TURN server.
      log('error', COMPONENT, `negotiation failed: ${error.name}`)
      if (this.#current(attempt)) this.#fail(new OperatorError(ErrorCode.INTERNAL, 'This browser could not set up the video connection.'))
    }
  }

  async #negotiate(attempt, iceServers) {
    const { mode, audio, turnServer } = attempt.config
    attempt.media = new MediaConnection({
      mode,
      audio,
      iceServers,
      turnServer,
      createPeer: this.createPeer,
      createPlayer: this.createPlayer,
      onState: (state) => this.#mediaChanged(attempt, state),
      onCandidate: (candidate) => this.control.signal('ice', candidate),
      onFatal: (error) => this.#fail(error),
    })
    attempt.timer = setTimeout(() => this.#fail(attempt.media.noPathError()), CONNECT_TIMEOUT_MS)
    const sdp = await attempt.media.createOffer()
    if (this.#current(attempt)) this.control.signal('offerSdp', sdp)
  }

  #mediaChanged(attempt, state) {
    if (state === Media.UP) {
      if (this.#in(Session.LIVE)) return
      clearTimeout(attempt.timer)
      attempt.retryUntil = 0
      this.#fire('CONNECTED', 'media path is up')
      if (attempt.media.player) this.#watchPicture(attempt)
    } else if (this.#in(Session.LIVE)) {
      // The phone also closes the media when the control link breaks, and that news can arrive later.
      // So wait for it, or for the phone's own reason, before giving up.
      this.#recover(attempt, state === Media.LOST ? 'media path closed' : 'media path interrupted')
    } else if (state === Media.LOST && this.#in(Session.NEGOTIATING)) {
      this.#fail(attempt.media.noPathError())
    }
  }

  /**
   * After heavy packet loss a data channel can stay at a few bytes per second although the network is good again.
   * Only a new connection cures that.
   */
  #watchPicture(attempt) {
    clearInterval(attempt.stallTimer)
    let decoded = -1
    let since = 0
    attempt.stallTimer = setInterval(() => {
      const now = Date.now()
      const { framesDecoded } = attempt.media.player.counters()
      if (framesDecoded !== decoded || this.held || !this.linkUp || !this.online || !this.#in(Session.LIVE)) {
        decoded = framesDecoded
        since = now
      } else if (now - since >= STALLED_MS && now - this.stallRestartAt >= STALL_RESTART_GAP_MS) {
        this.stallRestartAt = now
        this.#reconnect(attempt)
      }
    }, STALL_CHECK_MS)
  }

  async #reconnect(attempt) {
    log('warn', COMPONENT, 'no picture, connecting again')
    attempt.restart = true
    try {
      await this.control.request('stopStream')
    } catch (error) {
      if (!this.linkUp || !this.#current(attempt)) return
      // A weak link also loses this request or its answer. The phone may still have stopped, or it is tried again.
      if (error.code === ErrorCode.DEVICE_OFFLINE || error.code === ErrorCode.TIMEOUT) {
        log('warn', COMPONENT, `the phone did not confirm the stop: ${error.message}`, error.requestId)
      } else {
        this.#fail(error)
      }
    }
  }

  #recover(attempt, reason) {
    this.#fire('INTERRUPTED', reason)
    attempt.retryUntil = Date.now() + RETRY_LIMIT_MS
    this.#waitForPhone(attempt, RECOVER_TIMEOUT_MS)
  }

  /** While RECOVERING: looks again and again whether the phone can start a new stream, until the limit. */
  #waitForPhone(attempt, delayMs) {
    clearTimeout(attempt.timer)
    attempt.timer = setTimeout(() => {
      if (Date.now() >= attempt.retryUntil) {
        this.#fail(lostError())
        return
      }
      this.#waitForPhone(attempt, RECOVER_TIMEOUT_MS)
      if (!this.linkUp || !this.online || attempt.orphaned) return
      if (!this.#phoneFree()) {
        this.#reconnect(attempt)
        return
      }
      attempt.restart = true
      this.#restartIfPhoneFree()
    }, delayMs)
  }

  /** Whether a failed automatic start is tried again. */
  #tryAgain(attempt, error) {
    if (Date.now() >= attempt.retryUntil || !RETRYABLE.has(error.code)) return false
    // A new object, so that callbacks of the failed one do nothing.
    const next = { ...attempt, media: null, phoneActive: false, orphaned: !this.linkUp, restart: true, restoring: false }
    this.attempt = next
    this.#fire('INTERRUPTED', `trying again: ${error.message}`, error.requestId)
    this.#waitForPhone(next, RETRY_GAP_MS)
    return true
  }

  #restartIfPhoneFree() {
    const { attempt } = this
    if (!this.linkUp || !this.online || !attempt?.restart || !this.#in(Session.LIVE, Session.RECOVERING)) return
    if (!this.#phoneFree()) return
    this.#release(attempt)
    if (this.#fire('RESTART', 'the phone is free again')) this.#begin({ ...attempt.config, video: attempt.live?.video ?? attempt.config.video, takeOver: false }, attempt.wanted ?? attempt.live, attempt.retryUntil || Date.now() + RETRY_LIMIT_MS)
  }

  // ---- Leaving ----

  #fail(error) {
    const { attempt } = this
    this.#release(attempt)
    this.cleanup = this.#stopPhone(attempt)
    if (!this.#tryAgain(attempt, error)) this.#enterFailed(error)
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
    clearInterval(attempt.stallTimer)
    attempt.media?.close()
    if (this.attempt === attempt) this.attempt = null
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
