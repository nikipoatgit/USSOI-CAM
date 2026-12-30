/**
 * @file Sends encoded frames over the data channel of the H264_UDP mode, like `FrameSender` and `H264Packetizer` of
 * the phone app. The layout of a packet is in proto/README.md.
 */

const MAX_PACKET = 1200
const HEADER = 16
const MAX_PAYLOAD = MAX_PACKET - HEADER
const VERSION = 1
const FLAG_KEYFRAME = 1
/** Shortest time between two keyframe requests to the encoder. */
const KEYFRAME_INTERVAL_MS = 250
/** How much video, as time at the current bitrate, may wait in the channel before frames are skipped. */
const MAX_BUFFERED_MS = 150

/**
 * Splits one Annex-B access unit into packets.
 * @param {Uint8Array} frame
 * @param {{keyframe: boolean, frameNumber: number, captureMs: number}} info `captureMs` is epoch time
 * @returns {ArrayBuffer[]}
 */
export function packetsOf(frame, { keyframe, frameNumber, captureMs }) {
  const count = Math.ceil(frame.length / MAX_PAYLOAD)
  return Array.from({ length: count }, (_, index) => {
    const payload = frame.subarray(index * MAX_PAYLOAD, (index + 1) * MAX_PAYLOAD)
    const packet = new Uint8Array(HEADER + payload.length)
    const view = new DataView(packet.buffer)
    view.setUint8(0, VERSION)
    view.setUint8(1, keyframe ? FLAG_KEYFRAME : 0)
    view.setUint16(2, index)
    view.setUint16(4, count)
    view.setUint32(6, frameNumber)
    view.setUint16(10, Math.floor(captureMs / 2 ** 32))
    view.setUint32(12, captureMs % 2 ** 32)
    packet.set(payload, HEADER)
    return packet.buffer
  })
}

/**
 * Decides which frames go onto the channel. It starts at a keyframe, and after a skipped frame it sends nothing until
 * the next one.
 */
export class FrameSender {
  #channel
  #requestKeyframe
  #now
  #bitrateBps
  #paused = false
  #needKeyframe = true
  #frameNumber = 0
  #keyframeBacklog = 0 // bytes of the last keyframe while it may still wait in the channel
  #lastRequestMs = -Infinity

  /**
   * @param {object} options
   * @param {RTCDataChannel} options.channel
   * @param {() => void} options.requestKeyframe asks the encoder for one
   * @param {number} options.bitrateBps
   * @param {boolean} options.paused
   * @param {() => number} [options.now] a clock in milliseconds that never goes back
   */
  constructor({ channel, requestKeyframe, bitrateBps, paused, now = () => performance.now() }) {
    this.#channel = channel
    this.#requestKeyframe = requestKeyframe
    this.#bitrateBps = bitrateBps
    this.#paused = paused
    this.#now = now
  }

  setBitrate(bitrateBps) {
    this.#bitrateBps = bitrateBps
  }

  /** After a pause it goes on with a keyframe. */
  setPaused(paused) {
    if (paused === this.#paused) return
    this.#paused = paused
    this.#needKeyframe = true
  }

  /** For the browser and for the sender itself. More than one in 250 ms are ignored. */
  requestKeyframe() {
    const now = this.#now()
    if (now - this.#lastRequestMs < KEYFRAME_INTERVAL_MS) return
    this.#lastRequestMs = now
    this.#requestKeyframe()
  }

  /**
   * Sends a frame, or skips it when the channel is closed, paused or too full, or when a keyframe must come first.
   * @param {Uint8Array} frame one Annex-B access unit
   * @param {boolean} keyframe
   * @param {number} captureMs epoch time
   */
  offer(frame, keyframe, captureMs) {
    if (this.#paused || this.#channel.readyState !== 'open') {
      this.#needKeyframe = true
      return
    }
    const buffered = this.#channel.bufferedAmount
    const limit = (this.#bitrateBps * MAX_BUFFERED_MS) / 8000
    if (buffered <= limit) this.#keyframeBacklog = 0
    if (buffered > limit + (keyframe ? 0 : this.#keyframeBacklog)) {
      this.#needKeyframe = true
      return
    }
    if (this.#needKeyframe && !keyframe) {
      this.requestKeyframe()
      return
    }
    this.#needKeyframe = false
    const packets = packetsOf(frame, { keyframe, frameNumber: this.#frameNumber, captureMs })
    this.#frameNumber = (this.#frameNumber + 1) >>> 0
    if (keyframe) this.#keyframeBacklog = packets.reduce((sum, packet) => sum + packet.byteLength, 0)
    try {
      packets.forEach((packet) => this.#channel.send(packet))
    } catch {
      this.#needKeyframe = true // the channel is full or was closed meanwhile
    }
  }
}
