import { StreamMode } from '../gen/ussoi/v1/ussoi_pb.js'

/** Which of a camera's frame rates to offer. High speed ones work with the MediaCodec path and recordings only. */
export const Rates = { NORMAL: 'normal', HIGH: 'high', ALL: 'all' }

/** The operator's modes. The last two are the same stream mode for the phone, at different frame rates. */
export const VideoMode = {
  webrtc: { label: 'WebRTC, with sound', stream: StreamMode.WEBRTC, rates: Rates.NORMAL },
  h264: { label: 'H.264, no sound', stream: StreamMode.H264_UDP, rates: Rates.NORMAL },
  h264High: { label: 'H.264, high frame rate', stream: StreamMode.H264_UDP, rates: Rates.HIGH },
}

/** A high speed camera has one full speed output, so then the phone either streams or records. */
export const isOneAtATime = (mode) => mode === 'h264High'

const DEFAULTS = { width: 1280, height: 720, fps: 30 }

export const sizeKey = ({ width, height }) => `${width}x${height}`

export const cameraName = ({ cameraId, label }) => label || `Camera ${cameraId}`

/** Sizes of a camera with their frame rates, largest first. */
export function sizesOf(camera, rates) {
  const normal = rates === Rates.HIGH ? [] : camera.sizes
  const high = rates === Rates.NORMAL ? [] : camera.highSpeedSizes
  const merged = new Map()
  for (const size of [...normal, ...high]) {
    const known = merged.get(sizeKey(size))
    const fps = new Set([...(known?.fps ?? []), ...size.fps])
    merged.set(sizeKey(size), { width: size.width, height: size.height, fps: [...fps].sort((a, b) => a - b) })
  }
  return [...merged.values()].sort((a, b) => b.width * b.height - a.width * a.height)
}

export const camerasWith = (cameras, rates) => cameras.filter((camera) => sizesOf(camera, rates).length > 0)

/** The key of the mode to use: high frame rate falls back to normal H.264 on a phone without it. */
export function fitMode(cameras, key) {
  if (!VideoMode[key]) return 'webrtc'
  return key === 'h264High' && !camerasWith(cameras, Rates.HIGH).length ? 'h264' : key
}

/** The nearest choice this phone really offers to what was asked. Null when no camera has such rates. */
export function fitVideo(cameras, wanted, rates) {
  const usable = camerasWith(cameras, rates)
  if (!usable.length) return null
  const camera = usable.find((c) => c.cameraId === wanted.cameraId) ?? usable[0]
  const sizes = sizesOf(camera, rates)
  const { width, height, fps } = { ...DEFAULTS, ...wanted }
  const distance = (size) => Math.abs(size.width * size.height - width * height)
  const size =
    sizes.find((s) => s.width === width && s.height === height) ??
    sizes.reduce((best, s) => (distance(s) < distance(best) ? s : best))
  const rate = size.fps.reduce((best, f) => (Math.abs(f - fps) < Math.abs(best - fps) ? f : best), size.fps[0] ?? fps)
  return { cameraId: camera.cameraId, width: size.width, height: size.height, fps: rate, bitrateBps: wanted.bitrateBps ?? 0 }
}

/**
 * What a recording uses: the size of the stream, unless the operator chose its own.
 * The camera is always the stream's, because the phone opens only one.
 */
export function recordingVideo(cameras, choices, stream) {
  if (!stream || !choices.recordOwn) return stream
  return fitVideo(cameras, { ...choices.record, cameraId: stream.cameraId }, Rates.ALL)
}

/** The ticked servers of a TURN choice like "config,3". Empty when none is ticked, which the server refuses. */
export const turnIds = (choice) => choice.split(',').filter(Boolean)

export function withTurn(choice, id, on) {
  const others = turnIds(choice).filter((other) => other !== id)
  return (on ? [...others, id] : others).join()
}

const storageKey = (deviceId) => `ussoi.v3.video.${deviceId}`

export function loadChoices(deviceId) {
  const fallback = { mode: 'webrtc', audio: false, turnServer: 'auto', stream: {}, recordOwn: false, record: {}, recordAudio: false }
  try {
    return { ...fallback, ...JSON.parse(localStorage.getItem(storageKey(deviceId))) }
  } catch {
    return fallback
  }
}

export function saveChoices(deviceId, choices) {
  try {
    localStorage.setItem(storageKey(deviceId), JSON.stringify(choices))
  } catch {
    // Storage may be full or blocked; the choice then lasts until the page is closed.
  }
}
