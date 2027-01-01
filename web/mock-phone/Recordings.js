import { setTimeout as sleep } from 'node:timers/promises'
import { ErrorCode, RecordingState_Phase as Phase } from '../src/gen/ussoi/v1/ussoi_pb.js'
import { requireBitrate, withRecordingDefault } from './bitrates.js'
import { log } from './log.js'
import { Refusal } from './refusal.js'

/** At the same time, for `MultiCamera.max_recordings`. */
export const MAX_RECORDINGS = 4

/** How long a real phone needs to open and to close a file, roughly. */
const OPEN_MS = 600
const CLOSE_MS = 400

/** The time of day here, such as `2026-12-24T15-30-00`, for names of files. */
const localTime = (ms) => new Date(ms - new Date(ms).getTimezoneOffset() * 60_000).toISOString().slice(0, 19).replaceAll(':', '-')

const refuse = (code, message) => {
  throw new Refusal(code, message)
}

/**
 * The recordings of all cameras, each with its own states. Nothing is written: only what the operator sees is there,
 * with names and sizes of files. The stream has no influence on them.
 */
export class Recordings {
  #cameras
  #streamVideo
  #maxRecordings
  #onChange
  #onEvent
  #entries = new Map() // camera id to { phase, video, audio, folder, requestId, startedAtMs, fileSinceMs, error, isWaiting }
  #savedBytes = 0

  /**
   * @param {object} options
   * @param {import('./cameras.js').Cameras} options.cameras
   * @param {(cameraId: string) => object | null} options.streamVideo what this camera streams now
   * @param {() => void} options.onChange the snapshots are new
   * @param {(event: {isError?: boolean, message: string, requestId: string}) => void}
   *   options.onEvent for the operator's log
   * @param {number} [options.maxRecordings]
   */
  constructor({ cameras, streamVideo, onChange, onEvent, maxRecordings = MAX_RECORDINGS }) {
    this.#cameras = cameras
    this.#streamVideo = streamVideo
    this.#onChange = onChange
    this.#onEvent = onEvent
    this.#maxRecordings = maxRecordings
  }

  /** The fields of `DeviceState.camera_recordings`, in the order of the cameras. */
  snapshots() {
    return this.#sorted().map(([cameraId, entry]) => ({
      cameraId,
      state: stateOf(entry),
      waitingForCamera: entry.isWaiting,
    }))
  }

  /** The fields of `DeviceState.recording`: all recordings summed up for pages that know only one. */
  summary() {
    const entries = this.#sorted().map(([, entry]) => entry)
    const phase = [Phase.ON, Phase.STARTING, Phase.STOPPING, Phase.FAILED].find((p) => entries.some((e) => e.phase === p))
    if (!phase) return { phase: Phase.OFF }
    if (phase === Phase.FAILED) return stateOf(entries[0])
    const active = entries.filter((entry) => entry.phase !== Phase.FAILED)
    const starts = active.map((entry) => entry.startedAtMs).filter(Boolean)
    return { phase, video: active[0].video, startedAtMs: BigInt(starts.length ? Math.min(...starts) : 0) }
  }

  /** What this camera records, also while it starts or stops, or null. */
  videoOf(cameraId) {
    const entry = this.#entries.get(cameraId)
    return entry && entry.phase !== Phase.FAILED ? entry.video : null
  }

  /** How many bytes real files would have by now. */
  bytesWritten() {
    return [...this.#entries.values()].reduce((sum, entry) => sum + fileBytes(entry), this.#savedBytes)
  }

  /**
   * Starts all cameras of the request, or none.
   * @param {string} requestId
   * @param {object} command a proto `StartRecording`
   * @returns {Promise<void>} resolves when all of them record, rejects with a Refusal
   */
  async start(requestId, command) {
    const wanted = command.cameras.length ? command.cameras : [command]
    const videos = this.#check(wanted)
    const running = [...this.#entries.values()].find(({ phase }) => phase === Phase.ON || phase === Phase.STARTING)
    const folder = running?.folder ?? localTime(Date.now()).replace('T', '_')
    const batch = videos.map((video, i) => {
      const entry = { phase: Phase.STARTING, video, audio: wanted[i].audio, folder, requestId, startedAtMs: 0, fileSinceMs: 0, error: null, isWaiting: false }
      this.#entries.set(video.cameraId, entry)
      return entry
    })
    const { promise, resolve, reject } = Promise.withResolvers()
    // A camera that is lost or stopped meanwhile ends them all.
    const abort = (error, lost) => {
      reject(error)
      for (const entry of batch) {
        entry.abort = null
        this.#close(entry, entry === lost ? error : null)
      }
    }
    batch.forEach((entry) => (entry.abort = abort))
    log('recording', `starting ${videos.map((video) => video.cameraId).join(', ')}`, requestId)
    this.#onChange()
    sleep(OPEN_MS).then(() => {
      if (!batch[0].abort) return
      const now = Date.now()
      for (const entry of batch) Object.assign(entry, { abort: null, phase: Phase.ON, startedAtMs: now, fileSinceMs: now })
      this.#onChange()
      resolve()
    })
    return promise
  }

  /**
   * Stops recordings, and forgets failed ones. A camera that does not record is no error.
   * @param {string[]} cameraIds empty for all
   * @returns {Promise<void>} resolves when their files are closed
   */
  async stop(cameraIds) {
    if (!cameraIds.every((id) => this.#cameras.find(id))) {
      refuse(ErrorCode.INVALID_ARGUMENT, 'This phone does not have that camera.')
    }
    const ids = cameraIds.length ? cameraIds : [...this.#entries.keys()]
    const entries = ids.map((id) => this.#entries.get(id)).filter(Boolean)
    for (const entry of entries) {
      if (entry.phase === Phase.STARTING && entry.abort) {
        entry.abort(new Refusal(ErrorCode.INVALID_STATE, 'The recording was stopped before it was ready.'))
      } else if (entry.phase === Phase.FAILED) {
        this.#entries.delete(entry.video.cameraId)
        this.#onChange()
      } else {
        this.#close(entry, null)
      }
    }
    await Promise.all(entries.map((entry) => entry.closed))
  }

  /** A camera was plugged in or out. Its recording waits for it, and goes on in a new file. */
  cameraChanged(cameraId) {
    const entry = this.#entries.get(cameraId)
    if (!entry) return
    const { label } = this.#cameras.find(cameraId)
    if (!this.#cameras.isConnected(cameraId)) {
      if (entry.phase === Phase.STARTING && entry.abort) {
        entry.abort(new Refusal(ErrorCode.CAMERA_ERROR, `${label} was unplugged.`), entry)
      } else if ((entry.phase === Phase.ON && !entry.isWaiting) || entry.phase === Phase.STARTING) {
        this.#saveFile(entry)
        Object.assign(entry, { phase: Phase.ON, isWaiting: true })
        this.#onChange()
        // No warning: `waiting_for_camera` says it, and only as long as it is true.
        this.#onEvent({ message: `${label} was unplugged. Its recording goes on when it is back.`, requestId: entry.requestId })
      }
    } else if (entry.phase === Phase.ON && entry.isWaiting) {
      this.#reopen(entry)
    }
  }

  /** @returns {object[]} the videos to record, with a bitrate */
  #check(wanted) {
    const ids = wanted.map(({ video }) => video?.cameraId)
    if (ids.some((id) => !this.#cameras.find(id))) refuse(ErrorCode.INVALID_ARGUMENT, 'This phone does not have that camera.')
    if (new Set(ids).size < ids.length) refuse(ErrorCode.INVALID_ARGUMENT, 'A camera can be recorded only once at a time.')
    if (wanted.filter(({ audio }) => audio).length > 1) {
      refuse(ErrorCode.INVALID_ARGUMENT, 'Only one recording at a time can have sound.')
    }
    const label = (id) => this.#cameras.find(id).label
    const running = [...this.#entries].filter(([, entry]) => entry.phase !== Phase.FAILED)
    const busy = running.find(([id]) => ids.includes(id))
    if (busy) {
      const [id, { phase }] = busy
      if (phase === Phase.STOPPING) refuse(ErrorCode.BUSY, 'The recording is starting or stopping. Try again in a moment.')
      refuse(ErrorCode.INVALID_STATE, `${label(id)} is already recording.`)
    }
    if (running.length + ids.length > this.#maxRecordings) {
      refuse(ErrorCode.UNSUPPORTED, `This phone records at most ${this.#maxRecordings} cameras at the same time.`)
    }
    if (wanted.some(({ audio }) => audio) && running.some(([, entry]) => entry.audio)) {
      refuse(ErrorCode.INVALID_STATE, 'Another recording already has the sound.')
    }
    return wanted.map(({ video: { cameraId, width, height, fps, bitrateBps } }) => {
      const video = { cameraId, width, height, fps, bitrateBps }
      requireBitrate(bitrateBps)
      this.#cameras.requireSupport(video)
      if (!this.#cameras.isConnected(cameraId)) refuse(ErrorCode.CAMERA_ERROR, `${label(cameraId)} is not connected.`)
      if (this.#streamVideo(cameraId)?.fps > 60) {
        refuse(ErrorCode.UNSUPPORTED, `While ${label(cameraId)} streams at a high frame rate, it cannot record.`)
      }
      return withRecordingDefault(video)
    })
  }

  async #reopen(entry) {
    Object.assign(entry, { phase: Phase.STARTING, isWaiting: false })
    this.#onChange()
    await sleep(OPEN_MS)
    if (entry.phase !== Phase.STARTING) return // unplugged again, or stopped
    const now = Date.now()
    Object.assign(entry, { phase: Phase.ON, startedAtMs: now, fileSinceMs: now })
    this.#onChange()
  }

  /** Closes the file. `error` makes it FAILED, else the entry goes away. */
  #close(entry, error) {
    if (entry.phase === Phase.STOPPING) return
    this.#saveFile(entry)
    Object.assign(entry, { phase: Phase.STOPPING, isWaiting: false })
    entry.closed = sleep(CLOSE_MS).then(() => {
      if (error) {
        Object.assign(entry, { phase: Phase.FAILED, error })
        this.#onEvent({ isError: true, message: error.message, requestId: entry.requestId })
      } else {
        this.#entries.delete(entry.video.cameraId)
      }
      this.#onChange()
    })
    this.#onChange()
  }

  /** Ends the file that is open, if there is one. */
  #saveFile(entry) {
    if (!entry.fileSinceMs) return
    this.#savedBytes += fileBytes(entry)
    this.#onEvent({ message: `Saved ${this.#fileName(entry)}`, requestId: entry.requestId })
    entry.fileSinceMs = 0
  }

  #fileName({ folder, video, fileSinceMs }) {
    const camera = this.#cameras.find(video.cameraId).label.replace(/\W/g, '')
    return `${folder}/${localTime(fileSinceMs).slice(11)}_${camera}.mp4`
  }

  #sorted() {
    const order = this.#cameras.list().map((camera) => camera.cameraId)
    return [...this.#entries].sort(([a], [b]) => order.indexOf(a) - order.indexOf(b))
  }
}

const fileBytes = ({ fileSinceMs, video }) => (fileSinceMs ? ((Date.now() - fileSinceMs) / 8000) * video.bitrateBps : 0)

/** The fields of a proto `RecordingState`. */
const stateOf = ({ phase, video, startedAtMs, error }) => ({
  phase,
  video,
  startedAtMs: BigInt(startedAtMs),
  ...(error && { error: error.toProto() }),
})
