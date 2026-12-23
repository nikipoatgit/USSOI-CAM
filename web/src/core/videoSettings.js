import { StreamMode } from '../gen/ussoi/v1/ussoi_pb.js'

const DEFAULTS = { width: 1280, height: 720, fps: 30 }

export const sizeKey = ({ width, height }) => `${width}x${height}`

export const cameraName = ({ cameraId, label }) => label || `Camera ${cameraId}`

/** Sizes of a camera with their frame rates, largest first. High speed rates are added on request. */
export function sizesOf(camera, highSpeed) {
  const merged = new Map()
  for (const size of [...(camera?.sizes ?? []), ...(highSpeed ? camera?.highSpeedSizes ?? [] : [])]) {
    const known = merged.get(sizeKey(size))
    const fps = new Set([...(known?.fps ?? []), ...size.fps])
    merged.set(sizeKey(size), { width: size.width, height: size.height, fps: [...fps].sort((a, b) => a - b) })
  }
  return [...merged.values()].sort((a, b) => b.width * b.height - a.width * a.height)
}

/** The nearest choice this phone really offers to what was asked. Null when it reported no camera. */
export function fitVideo(cameras, wanted, highSpeed) {
  const camera = cameras.find((c) => c.cameraId === wanted.cameraId) ?? cameras[0]
  const sizes = sizesOf(camera, highSpeed)
  if (!sizes.length) return null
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
  return fitVideo(cameras, { ...choices.record, cameraId: stream.cameraId }, true)
}

/** High speed sizes exist for the MediaCodec path only. */
export const allowsHighSpeed = (mode) => mode === StreamMode.H264_UDP

const storageKey = (deviceId) => `ussoi.v3.video.${deviceId}`

export function loadChoices(deviceId) {
  const fallback = { mode: StreamMode.WEBRTC, audio: false, stream: {}, recordOwn: false, record: {}, recordAudio: false }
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
