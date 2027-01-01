/**
 * @file How the picture gets to the browser: one class for each stream mode, with the same methods. `onOffer`,
 * `onAnswer` and `onChannel` belong to PeerSession, `onFrame` to Picture.
 */

import { FrameSender } from './packets.js'

const KEYFRAME_REQUEST = 1
const KEYFRAME_INTERVAL_MS = 2000
/** Frames that may wait in the encoder before one is left out. */
const MAX_QUEUED = 4

/** WEBRTC: media tracks with the encoder and the congestion control of Chrome. */
export class WebRtcPath {
  #settings
  #canvas
  #videoTrack
  #videoSender = null
  #sound = null
  #isPaused = false
  #isMuted = false
  /** The last change of the sender. Chrome refuses one while another is not finished. */
  #applied = Promise.resolve()

  constructor(canvas, settings) {
    this.#canvas = canvas
    this.#settings = { ...settings }
  }

  onOffer(peer) {
    if (this.#videoSender) return
    // Rate 0: a picture is taken only by onFrame. A rate of its own could miss every second one.
    const stream = this.#canvas.captureStream(0)
    this.#videoTrack = stream.getVideoTracks()[0]
    this.#videoSender = peer.addTrack(this.#videoTrack, stream)
    if (this.#settings.audio) {
      this.#sound = new Tone()
      peer.addTrack(this.#sound.track, stream)
    }
  }

  onAnswer() {
    this.#apply()
  }

  onChannel(channel) {
    channel.close()
  }

  onFrame() {
    this.#videoTrack?.requestFrame()
  }

  setBitrate(bitrateBps) {
    this.#settings.bitrateBps = bitrateBps
    this.#apply()
  }

  /** A pause also silences the sound. */
  setPaused(paused) {
    this.#isPaused = paused
    this.#apply()
  }

  setMuted(muted) {
    this.#isMuted = muted
    this.#apply()
  }

  close() {
    this.#videoTrack?.stop()
    this.#sound?.close()
  }

  #apply() {
    if (this.#sound) this.#sound.track.enabled = !this.#isMuted && !this.#isPaused
    this.#applied = this.#applied.then(() => this.#applyToSender()).catch(() => {}) // the connection was closed meanwhile
  }

  async #applyToSender() {
    const parameters = this.#videoSender?.getParameters()
    if (!parameters?.codecs.length) return // before the answer
    parameters.degradationPreference = 'maintain-resolution' // a sharp picture is easier to judge
    // Like the phone. The order in the answer is not enough: Chrome would take VP8. Every browser knows profile 42e0.
    const codec = parameters.codecs.find(({ mimeType, sdpFmtpLine = '' }) => {
      return mimeType === 'video/H264' && /profile-level-id=42e0/i.test(sdpFmtpLine) && /packetization-mode=1/.test(sdpFmtpLine)
    })
    for (const encoding of parameters.encodings) {
      if (codec) encoding.codec = codec
      encoding.maxBitrate = this.#settings.bitrateBps
      encoding.active = !this.#isPaused
    }
    await this.#videoSender.setParameters(parameters)
  }
}

/** A quiet tone that changes twice a second, in place of the microphone. It is not played on this computer. */
class Tone {
  #context = new AudioContext()

  constructor() {
    const output = this.#context.createMediaStreamDestination()
    const volume = new GainNode(this.#context, { gain: 0.04 })
    const oscillator = new OscillatorNode(this.#context, { frequency: 440 })
    const melody = new OscillatorNode(this.#context, { type: 'square', frequency: 1 })
    melody.connect(new GainNode(this.#context, { gain: 60 })).connect(oscillator.frequency)
    oscillator.connect(volume).connect(output)
    oscillator.start()
    melody.start()
    this.track = output.stream.getAudioTracks()[0]
  }

  close() {
    this.track.stop()
    this.#context.close()
  }
}

/** The lowest H.264 level for a video, as in the phone app: level in hex, blocks a second, blocks, kbit/s. */
const LEVELS = [
  ['1f', 108_000, 3_600, 14_000],
  ['20', 216_000, 5_120, 20_000],
  ['28', 245_760, 8_192, 20_000],
  ['29', 245_760, 8_192, 50_000],
  ['2a', 522_240, 8_704, 50_000],
  ['32', 589_824, 22_080, 135_000],
  ['33', 983_040, 36_864, 240_000],
  ['34', 2_073_600, 36_864, 240_000],
]

/** H264_UDP: an encoder of our own, whose frames go over the browser's data channel. */
export class H264UdpPath {
  #canvas
  #settings
  #emit
  #encoder
  #sender = null
  #isPaused = false
  #wantsKeyframe = true
  #lastKeyframeMs = 0

  constructor(canvas, settings, emit) {
    this.#canvas = canvas
    this.#settings = { ...settings }
    this.#emit = emit
    this.#encoder = new VideoEncoder({
      output: (chunk) => {
        const frame = new Uint8Array(chunk.byteLength)
        chunk.copyTo(frame)
        this.#sender?.offer(frame, chunk.type === 'key', Math.round(chunk.timestamp / 1000))
      },
      error: () => emit({ type: 'encoderFailed' }),
    })
    this.#configure()
  }

  onOffer() {}

  onAnswer() {}

  onChannel(channel) {
    if (this.#sender || channel.label !== 'video') {
      channel.close()
      return
    }
    channel.binaryType = 'arraybuffer'
    this.#sender = new FrameSender({
      channel,
      requestKeyframe: () => (this.#wantsKeyframe = true),
      bitrateBps: this.#settings.bitrateBps,
      paused: this.#isPaused,
    })
    channel.onmessage = ({ data }) => {
      if (data.byteLength === 1 && new Uint8Array(data)[0] === KEYFRAME_REQUEST) this.#sender.requestKeyframe()
    }
  }

  /** Encodes the picture. Nothing is encoded while nobody would get it. */
  onFrame() {
    if (!this.#sender || this.#isPaused || this.#encoder.state !== 'configured') return
    if (this.#encoder.encodeQueueSize > MAX_QUEUED) return
    const now = Date.now()
    const keyFrame = this.#wantsKeyframe || now - this.#lastKeyframeMs >= KEYFRAME_INTERVAL_MS
    if (keyFrame) {
      this.#wantsKeyframe = false
      this.#lastKeyframeMs = now
    }
    const frame = new VideoFrame(this.#canvas, { timestamp: now * 1000 })
    this.#encoder.encode(frame, { keyFrame })
    frame.close()
  }

  /** Goes on with the same encoder. */
  setBitrate(bitrateBps) {
    this.#settings.bitrateBps = bitrateBps
    this.#configure()
    this.#sender?.setBitrate(bitrateBps)
  }

  setPaused(paused) {
    this.#isPaused = paused
    this.#wantsKeyframe = true
    this.#sender?.setPaused(paused)
  }

  setMuted() {}

  close() {
    this.#sender = null
    if (this.#encoder.state !== 'closed') this.#encoder.close()
  }

  #configure() {
    const { width, height, fps, bitrateBps } = this.#settings
    const blocks = Math.ceil(width / 16) * Math.ceil(height / 16)
    const level = LEVELS.find(([, rate, size, kbps]) => blocks * fps <= rate && blocks <= size && bitrateBps <= kbps * 1000)
    if (!level) {
      this.#emit({ type: 'encoderFailed' })
      return
    }
    this.#encoder.configure({
      codec: `avc1.42E0${level[0]}`, // Baseline, so there are no B-frames
      width,
      height,
      bitrate: bitrateBps,
      framerate: fps,
      latencyMode: 'realtime',
      bitrateMode: 'constant',
      avc: { format: 'annexb' },
    })
  }
}
