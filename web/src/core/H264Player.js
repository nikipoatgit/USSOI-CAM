import { ErrorCode } from '../gen/ussoi/v1/ussoi_pb.js'
import { OperatorError } from './errors.js'
import { FrameAssembler } from './FrameAssembler.js'
import { codecFromAnnexB } from './h264.js'
import { log } from './log.js'

const COMPONENT = 'h264'
const KEYFRAME_REQUEST_MS = 300
const MAX_DECODER_BACKLOG = 8
const MAX_FAILURES_WITHOUT_PICTURE = 5

/**
 * Turns H264_UDP packets into pictures on a canvas. Always shows the newest decoded frame and never
 * queues: when the decoder falls behind or fails, it starts again at the next keyframe.
 */
export class H264Player {
  constructor({ requestKeyframe, onFatal }) {
    this.requestKeyframe = requestKeyframe
    this.onFatal = onFatal
    this.assembler = new FrameAssembler({
      onFrame: (frame) => this.#decode(frame),
      onWaiting: (waiting) => this.#setWaiting(waiting),
    })
    this.decoder = null
    this.codec = null
    this.failures = 0
    this.canvas = null
    this.latest = null
    this.drawRequest = 0
    this.keyframeTimer = null
    this.framesDecoded = 0
    this.bytesReceived = 0
    this.closed = false
  }

  /** The channel is open: packets can flow and keyframes can be requested. */
  start() {
    this.#setWaiting(this.assembler.waiting)
  }

  push(buffer) {
    if (this.closed) return
    this.bytesReceived += buffer.byteLength
    this.assembler.push(buffer)
  }

  attach(canvas) {
    this.canvas = canvas
    if (canvas && this.latest) this.#scheduleDraw()
  }

  counters() {
    return {
      framesDecoded: this.framesDecoded,
      bytesReceived: this.bytesReceived,
      framesLost: this.assembler.framesLost,
      waiting: this.assembler.waiting,
    }
  }

  close() {
    this.closed = true
    clearInterval(this.keyframeTimer)
    cancelAnimationFrame(this.drawRequest)
    this.#closeDecoder()
    this.latest?.close()
    this.latest = null
    this.canvas = null
  }

  #setWaiting(waiting) {
    clearInterval(this.keyframeTimer)
    if (!waiting || this.closed) return
    this.requestKeyframe()
    this.keyframeTimer = setInterval(this.requestKeyframe, KEYFRAME_REQUEST_MS)
  }

  #decode({ keyframe, captureMs, data }) {
    if (keyframe && !this.#prepareDecoder(data)) return
    if (this.decoder.decodeQueueSize > MAX_DECODER_BACKLOG) {
      log('warn', COMPONENT, 'decoder is behind, skipping to the next keyframe')
      this.#closeDecoder()
      this.assembler.requireKeyframe()
      return
    }
    try {
      this.decoder.decode(new EncodedVideoChunk({ type: keyframe ? 'key' : 'delta', timestamp: captureMs * 1000, data }))
    } catch (error) {
      this.#decoderFailed(error)
    }
  }

  /** Creates the decoder on the first keyframe, after a failure, and when the stream's profile changes. */
  #prepareDecoder(keyframe) {
    const codec = codecFromAnnexB(keyframe)
    if (!codec) {
      this.#decoderFailed(new Error('keyframe without SPS'))
      return false
    }
    if (this.decoder && codec === this.codec) return true
    this.#closeDecoder()
    this.codec = codec
    const decoder = new VideoDecoder({
      output: (picture) => this.#show(picture),
      error: (error) => {
        if (decoder === this.decoder) this.#decoderFailed(error)
      },
    })
    this.decoder = decoder
    try {
      // No description: that is how WebCodecs is told the data is Annex-B.
      decoder.configure({ codec, optimizeForLatency: true })
    } catch (error) {
      this.#decoderFailed(error)
      return false
    }
    log('info', COMPONENT, `decoder ready, ${codec}`)
    return true
  }

  #decoderFailed(error) {
    log('error', COMPONENT, `decoder failed: ${error.message}`)
    this.#closeDecoder()
    this.assembler.requireKeyframe()
    if (++this.failures >= MAX_FAILURES_WITHOUT_PICTURE) {
      this.onFatal(new OperatorError(ErrorCode.UNSUPPORTED, `This browser cannot decode the phone's video (${this.codec ?? 'unknown profile'}). Try a lower resolution or frame rate, or WebRTC mode.`))
    }
  }

  #closeDecoder() {
    const decoder = this.decoder
    this.decoder = null
    if (decoder && decoder.state !== 'closed') decoder.close()
  }

  #show(picture) {
    if (this.closed) {
      picture.close()
      return
    }
    this.failures = 0
    this.framesDecoded++
    this.latest?.close()
    this.latest = picture
    this.#scheduleDraw()
  }

  #scheduleDraw() {
    if (this.drawRequest) return
    this.drawRequest = requestAnimationFrame(() => {
      this.drawRequest = 0
      this.#draw()
    })
  }

  #draw() {
    const { canvas, latest } = this
    if (!canvas || !latest) return
    if (canvas.width !== latest.displayWidth || canvas.height !== latest.displayHeight) {
      canvas.width = latest.displayWidth
      canvas.height = latest.displayHeight
    }
    canvas.getContext('2d', { alpha: false, desynchronized: true }).drawImage(latest, 0, 0)
    latest.close()
    this.latest = null
  }
}
