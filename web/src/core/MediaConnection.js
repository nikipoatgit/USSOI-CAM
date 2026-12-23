import { StreamMode } from '../gen/ussoi/v1/ussoi_pb.js'
import { explainNoUdpPath } from './errors.js'
import { log } from './log.js'
import { readTotals } from './streamStats.js'

export const Media = Object.freeze({
  UP: 'UP',
  INTERRUPTED: 'INTERRUPTED', // may come back by itself
  LOST: 'LOST',
})

const COMPONENT = 'media'
const KEYFRAME_REQUEST = new Uint8Array([1])

/**
 * The media path of one stream attempt, for both modes: peer connection, ICE candidates and playback.
 * After close() it holds nothing and calls nobody.
 */
export class MediaConnection {
  constructor({ mode, audio, iceServers, turnServer, createPeer, createPlayer, onState, onCandidate, onFatal }) {
    this.mode = mode
    this.audio = audio
    this.hasIceServers = iceServers.length > 0
    this.hasTurn = iceServers.some(({ urls }) => [urls].flat().some((url) => /^turns?:/.test(url)))
    this.turnServer = turnServer // the operator's choice
    this.createPlayer = createPlayer
    this.onState = onState
    this.onCandidate = onCandidate
    this.onFatal = onFatal
    this.channel = null // H264_UDP only, like the player
    this.player = null
    this.mediaStream = null // WEBRTC only
    this.answered = false
    this.earlyCandidates = [] // from the phone, before its answer
    this.localTypes = new Set()
    this.remoteTypes = new Set()
    this.peer = createPeer({ iceServers })
    this.peer.onicecandidate = ({ candidate }) => this.#localCandidate(candidate)
    this.peer.onconnectionstatechange = () => this.#report()
  }

  /** Resolves with the SDP to send to the phone. */
  async createOffer() {
    if (this.mode === StreamMode.H264_UDP) this.#openChannel()
    else this.#openTracks()
    const offer = await this.peer.createOffer()
    await this.peer.setLocalDescription(offer)
    return offer.sdp
  }

  /** Rejects when the browser cannot use the answer. */
  async acceptAnswer(sdp) {
    await this.peer.setRemoteDescription({ type: 'answer', sdp })
    this.answered = true
    this.earlyCandidates.splice(0).forEach((candidate) => this.#addCandidate(candidate))
  }

  phoneCandidate(candidate) {
    if (this.answered) this.#addCandidate(candidate)
    else this.earlyCandidates.push(candidate)
  }

  async readTotals(nowMs) {
    return readTotals(await this.peer.getStats(), this.player?.counters(), nowMs)
  }

  noPathError() {
    return explainNoUdpPath(this)
  }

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

  #openTracks() {
    this.mediaStream = new MediaStream()
    this.peer.ontrack = ({ track, receiver }) => {
      if ('jitterBufferTarget' in receiver) receiver.jitterBufferTarget = 0
      this.mediaStream.addTrack(track)
    }
    this.peer.addTransceiver('video', { direction: 'recvonly' })
    if (this.audio) this.peer.addTransceiver('audio', { direction: 'recvonly' })
  }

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
