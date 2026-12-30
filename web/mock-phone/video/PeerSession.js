/** The first bitrate in kbit/s, so that the picture is not small and blurred for the first seconds. */
const START_KBPS = 1500

/** Chrome reads its first bitrate for H.264 from the other side's description. */
const withStartBitrate = (sdp) => sdp.replace(/^(a=fmtp:.*profile-level-id=[^\r\n]*)/gm, `$1;x-google-start-bitrate=${START_KBPS}`)

/**
 * One peer connection with one browser, for both stream modes: offer in, answer out, ICE both ways. It behaves like
 * the class of the same name in the phone app.
 */
export class PeerSession {
  #peer
  #emit
  #onOffer
  #onAnswer
  #remote = [] // candidates of the browser before its offer
  #local = [] // our candidates before the answer
  #answered = false

  /**
   * @param {object} options
   * @param {RTCIceServer[]} options.iceServers
   * @param {(event: object) => void} options.emit gets `answer`, `candidate`, `state` and `negotiationFailed`
   * @param {(peer: RTCPeerConnection) => void} options.onOffer adds what this side sends, before the answer is made
   * @param {() => void} options.onAnswer this side of the connection is set up
   * @param {(channel: RTCDataChannel) => void} options.onChannel
   */
  constructor({ iceServers, emit, onOffer, onAnswer, onChannel }) {
    this.#emit = emit
    this.#onOffer = onOffer
    this.#onAnswer = onAnswer
    this.#peer = new RTCPeerConnection({ iceServers, bundlePolicy: 'max-bundle', rtcpMuxPolicy: 'require' })
    this.#peer.ondatachannel = ({ channel }) => onChannel(channel)
    this.#peer.onconnectionstatechange = () => emit({ type: 'state', state: this.#peer.connectionState })
    this.#peer.onicecandidate = ({ candidate }) => {
      // Video goes over UDP only, so TCP candidates are left out.
      if (!candidate?.candidate || candidate.protocol === 'tcp') return
      const event = {
        type: 'candidate',
        candidate: candidate.candidate,
        sdpMid: candidate.sdpMid ?? '',
        sdpMlineIndex: candidate.sdpMLineIndex ?? 0,
      }
      if (this.#answered) emit(event)
      else this.#local.push(event)
    }
  }

  /** Takes the browser's offer. The answer comes as an event. A later offer keeps what is sent. */
  async offer(sdp) {
    let step = "The browser's video offer was not accepted."
    try {
      await this.#peer.setRemoteDescription({ type: 'offer', sdp: withStartBitrate(sdp) })
      this.#remote.splice(0).forEach((candidate) => this.#addCandidate(candidate))
      step = "The phone could not answer the browser's video offer."
      this.#onOffer(this.#peer)
      const answer = await this.#peer.createAnswer()
      await this.#peer.setLocalDescription(answer)
      this.#onAnswer()
      this.#emit({ type: 'answer', sdp: answer.sdp })
      this.#answered = true
      this.#local.splice(0).forEach(this.#emit)
    } catch {
      // The browser's own text can quote SDP, so it is not passed on.
      if (this.#peer.signalingState !== 'closed') this.#emit({ type: 'negotiationFailed', message: step })
    }
  }

  /** Takes a candidate of the browser. One that comes before the offer is kept until then. */
  candidate(candidate) {
    if (!candidate.candidate) return // the browser's mark for the end
    if (this.#peer.remoteDescription) this.#addCandidate(candidate)
    else this.#remote.push(candidate)
  }

  /** @returns {Promise<number>} all bytes sent so far */
  async bytesSent() {
    const transports = [...(await this.#peer.getStats()).values()].filter(({ type }) => type === 'transport')
    return transports.reduce((sum, { bytesSent }) => sum + bytesSent, 0)
  }

  close() {
    this.#peer.ondatachannel = this.#peer.onconnectionstatechange = this.#peer.onicecandidate = null
    this.#peer.close()
  }

  #addCandidate({ candidate, sdpMid, sdpMlineIndex }) {
    // One that cannot be used is no reason to stop: others may work.
    this.#peer.addIceCandidate({ candidate, sdpMid: sdpMid || null, sdpMLineIndex: sdpMlineIndex }).catch(() => {})
  }
}
