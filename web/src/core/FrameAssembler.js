const PACKET_VERSION = 1
const HEADER_BYTES = 16
const FLAG_KEYFRAME = 1

/**
 * Reads one packet of the H264_UDP layout in proto/README.md.
 * @param {ArrayBuffer} buffer
 * @returns {{keyframe: boolean, index: number, count: number, frameNumber: number, captureMs: number,
 *   payload: Uint8Array} | null} null when it is malformed. `payload` is a view into `buffer`, not a copy
 */
export function parsePacket(buffer) {
  if (buffer.byteLength <= HEADER_BYTES) return null
  const view = new DataView(buffer)
  const index = view.getUint16(2)
  const count = view.getUint16(4)
  if (view.getUint8(0) !== PACKET_VERSION || index >= count) return null
  return {
    keyframe: (view.getUint8(1) & FLAG_KEYFRAME) !== 0,
    index,
    count,
    frameNumber: view.getUint32(6),
    captureMs: view.getUint16(10) * 2 ** 32 + view.getUint32(12),
    payload: new Uint8Array(buffer, HEADER_BYTES),
  }
}

/** Signed distance a - b between frame numbers that wrap at 2^32. */
const distance = (a, b) => (a - b) | 0

/**
 * Rebuilds access units from packets and hands them out strictly in order.
 *
 * A frame counts as lost once a packet arrives that is more than `window` frames newer. From then on
 * (and at the start) only a complete keyframe is delivered, because deltas without their reference
 * would show garbage. `waiting` is true during that time.
 */
export class FrameAssembler {
  /**
   * @param {object} options
   * @param {(frame: {keyframe: boolean, captureMs: number, data: Uint8Array}) => void} options.onFrame gets each
   *   complete frame. It may call requireKeyframe()
   * @param {(waiting: boolean) => void} [options.onWaiting] called when `waiting` changes, not for its first value
   * @param {number} [options.window] how many frames newer a packet may be before a missing frame is given up
   */
  constructor({ onFrame, onWaiting = () => {}, window = 2 }) {
    this.onFrame = onFrame
    this.onWaiting = onWaiting
    this.window = window
    this.frames = new Map() // frame number to its packets so far
    this.waiting = true
    this.next = null // number of the next frame to deliver; null before the first one
    this.newest = null // highest frame number seen
    this.framesLost = 0
  }

  /**
   * Takes one packet, in any order. Malformed, repeated and late packets are ignored.
   * @param {ArrayBuffer} buffer
   */
  push(buffer) {
    const packet = parsePacket(buffer)
    if (!packet) return
    const { frameNumber } = packet
    if (this.next !== null && distance(frameNumber, this.next) < 0) return
    if (this.newest === null || distance(frameNumber, this.newest) > 0) this.newest = frameNumber
    if (!this.#store(packet)) return
    this.#deliver()
    this.#detectLoss()
  }

  /** Call when the decoder lost its state: nothing is delivered until the next keyframe. */
  requireKeyframe() {
    if (this.waiting) return
    this.waiting = true
    this.onWaiting(true)
  }

  /** Returns false for a packet that is already there or does not fit its frame. */
  #store({ frameNumber, keyframe, index, count, captureMs, payload }) {
    let frame = this.frames.get(frameNumber)
    if (!frame) {
      frame = { frameNumber, keyframe, captureMs, parts: new Array(count), missing: count, bytes: 0 }
      this.frames.set(frameNumber, frame)
    }
    if (frame.parts.length !== count || frame.parts[index]) return false
    frame.parts[index] = payload
    frame.missing--
    frame.bytes += payload.length
    return true
  }

  /** Hands out every complete frame that is next in order. While waiting, starts at the newest complete keyframe. */
  #deliver() {
    if (this.waiting) {
      const keyframe = this.#newestCompleteKeyframe()
      if (!keyframe) return
      if (this.next !== null) this.framesLost += distance(keyframe.frameNumber, this.next)
      this.next = keyframe.frameNumber
      this.waiting = false
      this.onWaiting(false)
      this.#dropBefore(this.next)
    }
    // onFrame may call requireKeyframe, which must stop the loop.
    while (!this.waiting) {
      const frame = this.frames.get(this.next)
      if (!frame || frame.missing > 0) return
      this.frames.delete(this.next)
      this.next = (this.next + 1) >>> 0
      this.onFrame({ keyframe: frame.keyframe, captureMs: frame.captureMs, data: join(frame) })
    }
  }

  /** Gives up a missing frame once the newest packet is too far ahead, and drops frames nobody needs. */
  #detectLoss() {
    if (!this.waiting && distance(this.newest, this.next) > this.window) {
      this.requireKeyframe()
      this.#deliver() // a complete keyframe may already be here
    }
    if (this.waiting) this.#dropBefore((this.newest - this.window) >>> 0)
  }

  #newestCompleteKeyframe() {
    let best = null
    for (const frame of this.frames.values()) {
      if (frame.keyframe && frame.missing === 0 && (!best || distance(frame.frameNumber, best.frameNumber) > 0)) best = frame
    }
    return best
  }

  /** Forgets all frames with a number before `limit`. */
  #dropBefore(limit) {
    for (const number of this.frames.keys()) {
      if (distance(number, limit) < 0) this.frames.delete(number)
    }
  }
}

/** The packets of one frame as one array. A single packet is not copied. */
function join({ parts, bytes }) {
  if (parts.length === 1) return parts[0]
  const data = new Uint8Array(bytes)
  let offset = 0
  for (const part of parts) {
    data.set(part, offset)
    offset += part.length
  }
  return data
}
