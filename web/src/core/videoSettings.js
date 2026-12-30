/** @file The operator's video choices: what a phone offers, what fits, and what is saved. */

import { StreamMode } from '../gen/ussoi/v1/ussoi_pb.js'

/** Which of a camera's frame rates to offer. High speed ones work with the MediaCodec path and recordings only. */
export const Rates = { NORMAL: 'normal', HIGH: 'high', ALL: 'all' }

/** The operator's modes. The last two are the same stream mode for the phone, at different frame rates. */
export const VideoMode = {
  webrtc: { label: 'WebRTC, with sound', stream: StreamMode.WEBRTC, rates: Rates.NORMAL },
  h264: { label: 'H.264, no sound', stream: StreamMode.H264_UDP, rates: Rates.NORMAL },
  h264High: { label: 'H.264, high frame rate', stream: StreamMode.H264_UDP, rates: Rates.HIGH },
}

/**
 * Whether the phone either streams or records in this mode. A high speed camera has only one full speed output.
 * @param {string} mode a key of VideoMode
 * @returns {boolean}
 */
export const isOneAtATime = (mode) => mode === 'h264High'

/** Used for what the operator has not chosen yet. */
const DEFAULTS = { width: 1280, height: 720, fps: 30 }

/** A size as text, for example `1280x720`. */
export const sizeKey = ({ width, height }) => `${width}x${height}`

/** The label of a camera, or its id when it has none. */
export const cameraName = ({ cameraId, label }) => label || `Camera ${cameraId}`

/**
 * Sizes of a camera with their frame rates, largest first.
 * @param {object} camera from the phone's `DeviceHello`
 * @param {string} rates one of Rates
 * @returns {{width: number, height: number, fps: number[]}[]} `fps` from low to high
 */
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

/** The cameras that offer any such rates. */
export const camerasWith = (cameras, rates) => cameras.filter((camera) => sizesOf(camera, rates).length > 0)

/**
 * The key of the mode to use: high frame rate falls back to normal H.264 on a phone without it.
 * @param {object[]} cameras
 * @param {string} key the saved key, which may be unknown
 * @returns {string} a key of VideoMode
 */
export function fitMode(cameras, key) {
  if (!VideoMode[key]) return 'webrtc'
  return key === 'h264High' && !camerasWith(cameras, Rates.HIGH).length ? 'h264' : key
}

/**
 * The nearest choice this phone really offers to what was asked.
 * @param {object[]} cameras
 * @param {object} wanted any of cameraId, width, height, fps and bitrateBps
 * @param {string} rates one of Rates
 * @returns {{cameraId: string, width: number, height: number, fps: number, bitrateBps: number} | null} null when no
 *   camera has such rates. A bitrate of 0 lets the phone choose
 */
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
 * The camera is always the stream's, because the phone opens only one. Not for a phone with several cameras, see
 * recordingVideoOf().
 * @param {object[]} cameras
 * @param {object} choices from loadChoices()
 * @param {object | null} stream the result of fitVideo() for the stream
 * @returns {object | null} like fitVideo()
 */
export function recordingVideo(cameras, choices, stream) {
  if (!stream || !choices.recordOwn) return stream
  return fitVideo(cameras, { ...choices.record, cameraId: stream.cameraId }, Rates.ALL)
}

/**
 * The ticked servers of a TURN choice like "config,3". Empty when none is ticked, which the server refuses.
 * @param {string} choice
 * @returns {string[]}
 */
export const turnIds = (choice) => choice.split(',').filter(Boolean)

/**
 * The TURN choice after one server was ticked or cleared.
 * @param {string} choice like "config,3"
 * @param {string} id
 * @param {boolean} on whether the server is ticked
 * @returns {string}
 */
export function withTurn(choice, id, on) {
  const others = turnIds(choice).filter((other) => other !== id)
  return (on ? [...others, id] : others).join()
}

const storageKey = (deviceId) => `ussoi.v3.video.${deviceId}`

/**
 * The operator's choices for one phone, from localStorage. Defaults fill in what is missing or unreadable.
 * @param {string} deviceId
 * @returns {{mode: string, audio: boolean, turnSelection: string, stream: object, recordOwn: boolean, record: object,
 *   recordAudio: boolean, view?: object, recordings?: Object<string, object>, soundCamera?: string}} not yet fitted to
 *   the phone, see fitMode() and fitVideo(). The last three are only there once they were chosen on a phone with several
 *   cameras: for fitChoice(), recordingRows() and soundCameraOf()
 */
export function loadChoices(deviceId) {
  const fallback = { mode: 'webrtc', audio: false, turnSelection: 'auto', stream: {}, recordOwn: false, record: {}, recordAudio: false }
  try {
    // It is stored under its older name, `turnServer`.
    const stored = JSON.parse(localStorage.getItem(storageKey(deviceId)))
    const { turnServer: turnSelection = fallback.turnSelection, ...saved } = stored
    return { ...fallback, ...saved, turnSelection }
  } catch {
    return fallback
  }
}

/**
 * Keeps the operator's choices for one phone in this browser.
 * @param {string} deviceId
 * @param {object} choices
 */
export function saveChoices(deviceId, choices) {
  const { turnSelection: turnServer, ...rest } = choices
  try {
    localStorage.setItem(storageKey(deviceId), JSON.stringify({ ...rest, turnServer }))
  } catch {
    // Storage may be full or blocked; the choice then lasts until the page is closed.
  }
}
