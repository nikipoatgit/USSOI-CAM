/** @file Recordings of a phone that records several cameras at once, as rows for the page and as requests. */

import { RecordingState_Phase as Phase } from '../gen/ussoi/v1/ussoi_pb.js'
import { firstThatFit } from './cameraView.js'
import { fromProtoError } from './errors.js'
import { Rates, cameraName, fitVideo, sizesOf } from './videoSettings.js'

/** The best size a camera records in unless the operator chooses another one. */
const BEST = { long: 1920, short: 1080, fps: 30 }

/** Tone and word for each phase. A camera that failed can record again. */
const WORDS = {
  [Phase.STARTING]: ['warn', 'Starting…'],
  [Phase.ON]: ['bad', 'Recording'],
  [Phase.STOPPING]: ['warn', 'Saving…'],
  [Phase.FAILED]: ['bad', 'Failed'],
}
const ACTIVE = [Phase.STARTING, Phase.ON, Phase.STOPPING]

/**
 * What a camera records: the operator's choice for it, or else its largest size up to 1920x1080 at 30 fps. A camera
 * without that rate gets its best rate instead. The phone picks the bitrate unless the operator chose one.
 * @param {object} camera
 * @param {{width: number, height: number, fps: number, bitrateBps?: number}} [saved]
 * @returns {object | null} as fitVideo(); null when the camera has no sizes
 */
export function recordingVideoOf(camera, saved) {
  if (saved) return fitVideo([camera], saved, Rates.NORMAL)
  const sizes = sizesOf(camera, Rates.NORMAL)
  const fits = ({ width, height }) => Math.max(width, height) <= BEST.long && Math.min(width, height) <= BEST.short
  const small = sizes.filter(fits)
  const candidates = (small.length ? small : sizes.slice(-1)).map((size) => ({
    ...size,
    rate: size.fps.findLast((fps) => fps <= BEST.fps) ?? size.fps[0] ?? BEST.fps,
  }))
  if (!candidates.length) return null
  // The sizes come largest first, so of equal rates the first is the largest.
  const { width, height, rate } = candidates.reduce((best, size) => (Math.min(size.rate, BEST.fps) > Math.min(best.rate, BEST.fps) ? size : best))
  return { cameraId: camera.cameraId, width, height, fps: rate, bitrateBps: 0 }
}

/**
 * One row for each camera.
 * @param {object[]} cameras
 * @param {object | null} state the last `DeviceState`
 * @param {Object<string, object>} [saved] the operator's size, rate and bitrate by camera id
 * @returns {{cameraId: string, name: string, tone: string, word: string, active: boolean, recording: boolean,
 *   waiting: boolean, phase: number, disconnected: boolean, video: ?object, startedAtMs: number, error: ?string}[]}
 *   `active` is true from Record until the file is saved, also while it waits for the camera. `video` is what is
 *   recorded, or what would be. `startedAtMs` is on the phone's clock, 0 while it does not record
 */
export function recordingRows(cameras, state, saved) {
  const states = new Map((state?.cameraRecordings ?? []).map((entry) => [entry.cameraId, entry]))
  return cameras.map((camera) => {
    const entry = states.get(camera.cameraId)
    const waiting = Boolean(entry?.waitingForCamera)
    const phase = entry?.state?.phase || Phase.OFF
    const active = waiting || ACTIVE.includes(phase)
    const recording = phase === Phase.ON && !waiting
    const disconnected = Boolean(camera.disconnected)
    const [tone, word] = (waiting && ['warn', 'Waiting for camera']) || WORDS[phase] || ['muted', disconnected ? 'Unplugged' : 'Off']
    return {
      cameraId: camera.cameraId,
      name: cameraName(camera),
      tone,
      word,
      active,
      recording,
      waiting,
      phase,
      disconnected,
      video: (active && entry.state?.video) || recordingVideoOf(camera, saved?.[camera.cameraId]),
      startedAtMs: recording ? Number(entry.state.startedAtMs) : 0,
      error: phase === Phase.FAILED && entry.state.error ? fromProtoError(entry.state.error).message : null,
    }
  })
}

/**
 * All recordings in one line.
 * @param {object[]} rows from recordingRows()
 * @returns {{tone: string, text: string, startedAtMs: number} | null} null when nothing records. `startedAtMs` is the
 *   earliest start on the phone's clock, 0 when there is no time to show
 */
export function recordingSummary(rows) {
  const on = rows.filter((row) => row.recording)
  if (on.length) {
    // An unplugged camera counts only when its recording waits for it.
    const total = rows.filter((row) => row.active || !row.disconnected).length
    const text = total > 1 ? `Recording ${on.length} of ${total}` : 'Recording'
    return { tone: 'bad', text, startedAtMs: Math.min(...on.map((row) => row.startedAtMs)) }
  }
  const some = (phase) => rows.some((row) => row.phase === phase && !row.waiting)
  const text =
    (some(Phase.STARTING) && 'Recording starts…') ||
    (some(Phase.STOPPING) && 'Saving the recording…') ||
    (rows.some((row) => row.waiting) && 'Recording waits for a camera')
  return text ? { tone: 'warn', text, startedAtMs: 0 } : null
}

/** The ids of the cameras that record, or are about to. */
export const activeIds = (rows) => rows.filter((row) => row.active).map((row) => row.cameraId)

/**
 * What "Record all" does now.
 * @param {object[]} rows from recordingRows()
 * @param {number} max how many cameras the phone records at the same time
 * @param {object} [options]
 * @param {string[]} [options.shown] the cameras in the picture. They go first when not all can record
 * @param {(cameraIds: string[]) => boolean} [options.fits] from togetherRule()
 * @returns {{cameraIds: string[], idle: number, free: number}} the cameras that would start, how many could be
 *   recorded if the phone had no limit, and how many more the phone can record
 */
export function planRecording(rows, max, { shown = [], fits = () => true } = {}) {
  const idle = rows.filter((row) => !row.active && !row.disconnected && row.video)
  const active = activeIds(rows)
  const free = Math.max(0, Math.max(1, max) - active.length)
  const ids = idle.map((row) => row.cameraId)
  const chosen = firstThatFit([...shown.filter((id) => ids.includes(id)), ...ids.filter((id) => !shown.includes(id))], free, fits, active)
  return { cameraIds: ids.filter((id) => chosen.includes(id)), idle: idle.length, free }
}

/**
 * The camera whose file gets the sound of the phone's microphone.
 * @param {object[]} cameras
 * @param {{soundCamera?: string, recordAudio: boolean}} choices `soundCamera` is a camera id, `` for no sound, or
 *   missing when only the older choice `recordAudio` was made. That one means the phone's first camera
 * @returns {string} its id, or `` for no sound
 */
export function soundCameraOf(cameras, { soundCamera, recordAudio }) {
  const wanted = soundCamera ?? (recordAudio ? cameras[0]?.cameraId : '')
  return cameras.some((camera) => camera.cameraId === wanted) ? wanted : ''
}

/**
 * The fields of `start_recording` for these cameras.
 * @param {object[]} rows from recordingRows()
 * @param {string[]} cameraIds
 * @param {string} soundCamera from soundCameraOf()
 * @param {number} mode a proto `StreamMode`, for the names of the files
 */
export function recordingRequest(rows, cameraIds, soundCamera, mode) {
  const chosen = rows.filter((row) => cameraIds.includes(row.cameraId))
  return { mode, cameras: chosen.map(({ cameraId, video }) => ({ video, audio: cameraId === soundCamera })) }
}

/**
 * Each recording that failed, as text for the operator.
 * @param {object[]} cameras
 * @param {object | null} state the last `DeviceState`
 * @returns {{text: string, error: string}[]} the whole sentence, and in it the reason of the phone. For an older app at
 *   most one
 */
export function recordingErrors(cameras, state) {
  const failed = recordingRows(cameras, state).filter((row) => row.error)
  if (failed.length) return failed.map(({ name, error }) => ({ text: `Recording ${name} failed. ${error}`, error }))
  const { recording } = state ?? {}
  if (recording?.phase !== Phase.FAILED || !recording.error) return []
  const error = fromProtoError(recording.error).message
  return [{ text: `Recording failed. ${error}`, error }]
}
