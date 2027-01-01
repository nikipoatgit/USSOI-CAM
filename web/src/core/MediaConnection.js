import { StreamMode } from '../gen/ussoi/v1/ussoi_pb.js'
import { explainNoUdpPath } from './errors.js'
import { log } from './log.js'
import { readTotals } from './streamStats.js'

/** What a MediaConnection reports about its path. */
export const Media = Object.freeze({
  UP: 'UP',
  INTERRUPTED: 'INTERRUPTED', // may come back by itself
  LOST: 'LOST',
})

const COMPONENT = 'media'
/** The single byte that asks the phone for a keyframe, see proto/README.md. */
const KEYFRAME_REQUEST = new Uint8Array([1])

/**
 * The media path of one stream attempt, for both modes: peer connection, ICE candidates and playback.
 * After close() it holds nothing and calls nobody.
 *
 * StreamSession makes one for each attempt. Order of calls: createOffer(), acceptAnswer(), and close() at any time.
 */
export class MediaConnection {
  /**
   * @param {object} options
   * @param {number} options.mode a proto `StreamMode`
   * @param {boolean} options.audio whether to receive sound, in WEBRTC mode only
   * @param {RTCIceServer[]} options.iceServers
   * @param {string} options.turnSelection the operator's choice, used only to explain a failure
   * @param {(config: RTCConfiguration) => RTCPeerConnection} options.createPeer
   * @param {(options: object) => H264Player} options.createPlayer
   * @param {(state: string) => void} options.onState gets one of Media. The same one can come again
   * @param {(candidate: object) => void} options.onCandidate gets each local candidate for the phone
   * @param {(error: OperatorError) => void} options.onFatal called when this browser cannot decode the video
   */
  constructor({ mode, audio, iceServers, turnSelection, createPeer, createPlayer, onState, onCandidate, onFatal }) {
    this.mode = mode
    this.audio = audio
    this.hasIceServers = iceServers.length > 0
    this.hasTurn = iceServers.some(({ urls }) => [urls].flat().some((url) => /^turns?:/.test(url)))
    this.turnSelection = turnSelection // the operator's choice
    this.createPlayer = createPlayer
    this.onState = onState
    this.onCandidate = onCandidate
    this.onFatal = onFatal
    this.channel = null // H264_UDP only, like the player
    this.player = null
    this.mediaStream = null // WEBRTC only
    this.answered = false
    this.earlyCandidates = [] // from the phone, before its answer
    this.localTypes = new Set() // candidate types, to explain why there is no path
    this.remoteTypes = new Set()
    this.peer = createPeer({ iceServers })
    this.peer.onicecandidate = ({ candidate }) => this.#localCandidate(candidate)
    this.peer.onconnectionstatechange = () => this.#report()
  }

  /**
   * Prepares the tracks or the data channel for the mode, and starts ICE.
   * @returns {Promise<string>} the SDP to send to the phone
   */
  async createOffer() {
    if (this.mode === StreamMode.H264_UDP) this.#openChannel()
    else this.#openTracks()
    const offer = await this.peer.createOffer()
    await this.peer.setLocalDescription(offer)
    return offer.sdp
  }

  /**
   * Takes the phone's answer, and then the candidates that came before it.
   * @param {string} sdp
   * @returns {Promise<void>} rejects when the browser cannot use the answer
   */
  async acceptAnswer(sdp) {
    await this.peer.setRemoteDescription({ type: 'answer', sdp })
    this.answered = true
    this.earlyCandidates.splice(0).forEach((candidate) => this.#addCandidate(candidate))
  }

  /**
   * Takes an ICE candidate of the phone. One that comes before the answer is kept until then.
   * @param {{candidate: string, sdpMid: string, sdpMlineIndex: number}} candidate
   */
  phoneCandidate(candidate) {
    if (this.answered) this.#addCandidate(candidate)
    else this.earlyCandidates.push(candidate)
  }

  /**
   * @param {number} nowMs the time of this reading
   * @returns {Promise<object>} the totals for summarise(), see streamStats.js
   */
  async readTotals(nowMs) {
    return readTotals(await this.peer.getStats(), this.player?.counters(), nowMs)
  }

  /** @returns {OperatorError} why there is no path, as far as this browser can tell */
  noPathError() {
    return explainNoUdpPath(this)
  }

  /** Closes the channel, the peer connection and the player, and stops all tracks. */
  close() {
    const { peer, channel, player, mediaStream } = this
    if (channel) {
      channel.onopen = channel.onmessage = channel.onclose = null
      channel.close()
    }
    peer.onicecandidate = peer.onconnectionstatechange = peer.ontrack = null
    peer.close()
    player?.close()
    mediaStream?.getTracks().forEach((track) => track.stop())
  }

  /** WEBRTC: receives video and maybe audio, with as little delay as the browser allows. */
  #openTracks() {
    this.mediaStream = new MediaStream()
    this.peer.ontrack = ({ track, receiver }) => {
      if ('jitterBufferTarget' in receiver) receiver.jitterBufferTarget = 0
      this.mediaStream.addTrack(track)
    }
    preferH264(this.peer.addTransceiver('video', { direction: 'recvonly' }))
    if (this.audio) this.peer.addTransceiver('audio', { direction: 'recvonly' })
  }

  /** H264_UDP: opens an unordered channel without repeats, because an old packet is of no use. */
  #openChannel() {
    const channel = this.peer.createDataChannel('video', { ordered: false, maxRetransmits: 0 })
    channel.binaryType = 'arraybuffer'
    this.channel = channel
    this.player = this.createPlayer({
      requestKeyframe: () => {
        if (channel.readyState === 'open') channel.send(KEYFRAME_REQUEST)
      },
      onFatal: this.onFatal,
    })
    channel.onmessage = ({ data }) => this.player.push(data)
    channel.onopen = () => {
      this.player.start()
      this.#report()
    }
    channel.onclose = () => this.onState(Media.LOST)
  }

  /** Turns the state of the peer connection into Media. With a data channel, UP also needs that to be open. */
  #report() {
    const { connectionState } = this.peer
    if (connectionState === 'connected') {
      if (!this.channel || this.channel.readyState === 'open') this.onState(Media.UP)
    } else if (connectionState === 'disconnected') {
      this.onState(Media.INTERRUPTED)
    } else if (connectionState === 'failed') {
      this.onState(Media.LOST)
    }
  }

  /** Passes a candidate on to the phone. TCP ones are left out, because video goes over UDP only. */
  #localCandidate(candidate) {
    if (!candidate?.candidate || candidate.protocol === 'tcp') return
    this.localTypes.add(candidate.type)
    this.onCandidate({
      candidate: candidate.candidate,
      sdpMid: candidate.sdpMid ?? '',
      sdpMlineIndex: candidate.sdpMLineIndex ?? 0,
    })
  }

  async #addCandidate({ candidate, sdpMid, sdpMlineIndex }) {
    const type = / typ (\w+)/.exec(candidate)?.[1]
    if (type) this.remoteTypes.add(type)
    try {
      await this.peer.addIceCandidate({ candidate, sdpMid: sdpMid || null, sdpMLineIndex: sdpMlineIndex })
    } catch (error) {
      log('warn', COMPONENT, `phone candidate not usable: ${error.message}`)
    }
  }
}

/**
 * Asks for H.264 first. The phone sends in the first format of this list that it knows, whatever it prefers itself, and
 * most phones encode only H.264 in hardware.
 */
function preferH264(transceiver) {
  const codecs = globalThis.RTCRtpReceiver?.getCapabilities?.('video')?.codecs
  if (!codecs || !transceiver?.setCodecPreferences) return
  const rank = ({ mimeType }) => (mimeType.toLowerCase() === 'video/h264' ? 0 : 1)
  transceiver.setCodecPreferences(codecs.toSorted((a, b) => rank(a) - rank(b)))
}
