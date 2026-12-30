import { setTimeout as sleep } from 'node:timers/promises'
import { ErrorCode, StreamMode, StreamState_Phase as Phase, ViewLayout } from '../src/gen/ussoi/v1/ussoi_pb.js'
import { requireBitrate, withStreamDefault } from './bitrates.js'
import { ratesFor, tilesFor } from './layout.js'
import { log } from './log.js'
import { Refusal } from './refusal.js'

/** In one picture, for `MultiCamera.max_view_cameras`. */
export const MAX_VIEW_CAMERAS = 4

const CONNECT_TIMEOUT_MS = 15_000
const RECOVER_TIMEOUT_MS = 10_000
/** How long a real phone needs, roughly. */
const OPEN_MS = 400
const CLOSE_MS = 150
const VIEW_CHANGE_MS = 200

const WEBRTC_MAX_FPS = 60
const MAX_WIDTH = 1920
const MAX_HEIGHT = 1080
/** On a weak link the bitrate does not go below this. */
const MIN_LIMIT_BPS = 150_000

const notOwner = () => new Refusal(ErrorCode.BUSY, 'Another operator is using the stream.')
const inTransition = () => new Refusal(ErrorCode.BUSY, 'The stream is starting or stopping. Try again in a moment.')
const stoppedEarly = () => new Refusal(ErrorCode.INVALID_STATE, 'The stream was stopped before it was ready.')

/**
 * The stream of the phone: who owns it, its states, and the picture with several cameras. It follows `StreamFsm` and
 * `StreamService` of the phone app. Every end passes through STOPPING, so OFF and FAILED always mean that nothing is
 * open. The video itself is made by the page in `video/`.
 */
export class Stream {
  #cameras
  #recordingVideo
  #page
  #onChange
  #onSignal
  #onFailed

  #phase = Phase.OFF
  #start = null // the open stream: peerId, requestId, mode, video, audio, iceServers, and how to answer
  #next = null // a take-over that waits until the old stream is closed
  #error = null
  #stopReplies = []
  #timer = null
  #isRecovering = false
  #pageId = 0
  #updates = Promise.resolve()

  // What the current or last stream uses.
  #settings = {}
  #videoShare = 100
  #isHot = false

  /**
   * @param {object} options
   * @param {import('./cameras.js').Cameras} options.cameras
   * @param {(cameraId: string) => object | null} options.recordingVideo what this camera records now
   * @param {() => import('./ChromePage.js').ChromePage} options.page throws a Refusal while there is none
   * @param {() => void} options.onChange the snapshot is new
   * @param {(peerId: string, payload: object) => void} options.onSignal gets the payload of a proto `Signal`
   * @param {(error: object, requestId: string) => void} options.onFailed
   */
  constructor({ cameras, recordingVideo, page, onChange, onSignal, onFailed }) {
    this.#cameras = cameras
    this.#recordingVideo = recordingVideo
    this.#page = page
    this.#onChange = onChange
    this.#onSignal = onSignal
    this.#onFailed = onFailed
  }

  /** The fields of a proto `StreamState`. */
  snapshot() {
    if (this.#phase === Phase.OFF) return { phase: Phase.OFF }
    const { mode, video, view, audioMuted, paused, rotationDegrees } = this.#settings
    const state = { phase: this.#phase, mode, video }
    if (this.#phase === Phase.FAILED) return { ...state, error: this.#error.toProto() }
    return {
      ...state,
      ownerPeerId: this.#start.peerId,
      audioMuted,
      paused,
      rotationDegrees,
      linkBitrateLimitBps: this.#videoShare === 100 ? 0 : this.#allowedBitrate(),
      pausedByLink: this.#videoShare === 0,
      view,
      tiles: this.#tiles(),
      reducedByPhone: this.#isHot && view.cameraIds.length > 1,
    }
  }

  get isLive() {
    return this.#phase === Phase.LIVE
  }

  /** What this camera streams, or null. */
  videoOf(cameraId) {
    return this.#start && this.#settings.view.cameraIds.includes(cameraId) ? this.#settings.video : null
  }

  /**
   * Starts a stream, or takes over the open one.
   * @param {string} peerId the browser that will own it
   * @param {string} requestId
   * @param {object} command a proto `StartStream`
   * @param {RTCIceServer[]} iceServers never log them
   * @returns {Promise<void>} resolves in WAITING_FOR_PEER, rejects with a Refusal
   */
  async start(peerId, requestId, command, iceServers) {
    const { view, video } = this.#checkStart(command)
    const { promise, resolve, reject } = Promise.withResolvers()
    const { mode, audio } = command
    const start = { peerId, requestId, iceServers, mode, audio, view, video, resolve, reject }
    if (this.#phase === Phase.OFF || this.#phase === Phase.FAILED) {
      this.#begin(start)
    } else if (this.#phase === Phase.STOPPING) {
      throw inTransition()
    } else if (command.takeOver) {
      this.#next = start
      this.#tearDown(null, 'taken over', new Refusal(ErrorCode.BUSY, 'An admin took over the stream.'))
    } else if (this.#start.peerId !== peerId) {
      throw notOwner()
    } else if (this.#phase === Phase.STARTING) {
      throw inTransition()
    } else {
      throw new Refusal(ErrorCode.INVALID_STATE, 'The stream is already running. Stop it before starting it again.')
    }
    return promise
  }

  /** Stops the stream of this owner. Resolves when everything is closed. */
  async stop(peerId) {
    if (this.#phase === Phase.OFF) return
    if (this.#phase === Phase.FAILED) {
      this.#moveTo(Phase.OFF, 'stop requested')
      return
    }
    if (this.#phase === Phase.STOPPING) {
      if (this.#next?.peerId === peerId) this.#cancelNext()
    } else if (this.#start.peerId !== peerId) {
      throw notOwner()
    }
    const stopped = new Promise((resolve) => this.#stopReplies.push(resolve))
    if (this.#phase !== Phase.STOPPING) this.#tearDown(null, 'stop requested', stoppedEarly())
    await stopped
  }

  /**
   * Changes the running stream. Updates are done one after the other, so that quick clicks all count.
   * @param {string} peerId
   * @param {object} update a proto `UpdateStream`
   */
  update(peerId, update) {
    const result = this.#updates.then(() => this.#update(peerId, update))
    this.#updates = result.catch(() => {})
    return result
  }

  /** Passes the payload of a `Signal` to the page. Only the owner's counts. */
  signal(peerId, { case: kind, value }) {
    if (!this.#isRunning() || this.#start.peerId !== peerId) return
    if (kind === 'offerSdp') this.#tell('offer', value)
    else if (kind === 'iceCandidate') {
      const { candidate, sdpMid, sdpMlineIndex } = value
      this.#tell('candidate', { candidate, sdpMid, sdpMlineIndex })
    }
  }

  /** Stops the stream if this browser owns it, and forgets its waiting take-over. */
  peerDisconnected(peerId) {
    if (this.#next?.peerId === peerId) this.#cancelNext()
    if (this.#isActive() && this.#start.peerId === peerId) this.#tearDown(null, 'owner disconnected', stoppedEarly())
  }

  /** Takes an event of the video page. Those of an older stream are ignored. */
  pageEvent({ id, type, ...event }) {
    if (id !== this.#pageId || !this.#isRunning()) return
    if (type === 'answer') this.#onSignal(this.#start.peerId, { case: 'answerSdp', value: event.sdp })
    else if (type === 'candidate') this.#onSignal(this.#start.peerId, { case: 'iceCandidate', value: event })
    else if (type === 'state') this.#connectionState(event.state)
    else if (type === 'negotiationFailed') this.#fail(new Refusal(ErrorCode.INTERNAL, event.message))
    else if (type === 'encoderFailed') this.#fail(new Refusal(ErrorCode.ENCODER_ERROR, 'The video encoder has failed.'))
  }

  /** The program that makes the video has ended. */
  pageLost() {
    this.#fail(new Refusal(ErrorCode.ENCODER_ERROR, 'The video encoder has failed.'))
  }

  /** Limits the video on a weak link to this percentage of its bitrate. 0 pauses it. */
  setVideoShare(percent) {
    if (!this.#isRunning() || percent === this.#videoShare) return
    log('stream', `weak link: video share ${this.#videoShare} % -> ${percent} %`, this.#start.requestId)
    this.#videoShare = percent
    this.#tell('setBitrate', this.#allowedBitrate())
    this.#tellPaused()
    this.#onChange()
  }

  /** A hot phone draws small tiles less often. */
  setHot(isHot) {
    if (isHot === this.#isHot) return
    this.#isHot = isHot
    this.#camerasOrRatesChanged()
  }

  /** A camera was plugged in or out. */
  cameraChanged() {
    this.#camerasOrRatesChanged()
  }

  #camerasOrRatesChanged() {
    if (!this.#isRunning()) return
    this.#tell('setTiles', this.#pageTiles())
    this.#onChange()
  }

  /** @returns {{view: object, video: object}} the request with everything filled in */
  #checkStart({ mode, video: wanted, audio, view: wantedView }) {
    const isWebRtc = mode === StreamMode.WEBRTC
    if (!isWebRtc && mode !== StreamMode.H264_UDP) throw new Refusal(ErrorCode.INVALID_ARGUMENT, 'Choose a stream mode.')
    if (!wanted) throw new Refusal(ErrorCode.INVALID_ARGUMENT, 'Choose a camera and a size.')
    if (audio && !isWebRtc) throw new Refusal(ErrorCode.UNSUPPORTED, 'Sound works only in WebRTC mode.')
    if (isWebRtc && wanted.fps > WEBRTC_MAX_FPS) {
      throw new Refusal(
        ErrorCode.UNSUPPORTED,
        `WebRTC mode sends at most ${WEBRTC_MAX_FPS} fps. Use H.264 over UDP for higher rates.`,
      )
    }
    requireBitrate(wanted.bitrateBps)
    const view = wantedView
      ? this.#checkView(wantedView)
      : { cameraIds: [wanted.cameraId], layout: ViewLayout.EQUAL }
    const { width, height, fps, bitrateBps } = wanted
    const video = { cameraId: view.cameraIds[0], width, height, fps, bitrateBps }
    // The size of a view is that of the picture. It need not be one of a camera.
    if (!wantedView) this.#cameras.requireSupport(video)
    this.#checkPicture(video, view)
    return { view, video: withStreamDefault(video) }
  }

  /** Refuses a view as proto/README.md says. A disconnected camera is allowed. */
  #checkView({ cameraIds, layout }) {
    const refuse = (message) => {
      throw new Refusal(ErrorCode.INVALID_ARGUMENT, message)
    }
    if (!cameraIds.length) refuse('Choose at least one camera.')
    if (cameraIds.length > MAX_VIEW_CAMERAS) refuse(`This phone shows at most ${MAX_VIEW_CAMERAS} cameras at once.`)
    if (new Set(cameraIds).size < cameraIds.length) refuse('A camera can be shown only once.')
    if (!cameraIds.every((id) => this.#cameras.find(id))) refuse('This phone does not have that camera.')
    const isKnown = layout === ViewLayout.ONE_LARGE || layout === ViewLayout.SIDE_BY_SIDE
    return { cameraIds: [...cameraIds], layout: isKnown ? layout : ViewLayout.EQUAL }
  }

  /** Whether the phone can make this picture from these cameras. */
  #checkPicture(video, { cameraIds }) {
    const { width, height, fps } = video
    const wrongSize = !width || !height || width % 2 || height % 2 || width > MAX_WIDTH || height > MAX_HEIGHT
    if (wrongSize || !fps) throw new Refusal(ErrorCode.UNSUPPORTED, `This phone cannot send ${width}x${height} at ${fps} fps.`)
    if (fps <= WEBRTC_MAX_FPS) return
    if (cameraIds.length > 1 || !this.#cameras.isHighSpeed({ ...video, cameraId: cameraIds[0] })) {
      throw new Refusal(ErrorCode.UNSUPPORTED, `${fps} fps works only with one camera that offers it.`)
    }
    if (this.#recordingVideo(cameraIds[0])) {
      throw new Refusal(ErrorCode.UNSUPPORTED, `While this camera records, it can stream at most ${WEBRTC_MAX_FPS} fps.`)
    }
  }

  async #update(peerId, update) {
    this.#requireOwner(peerId)
    const { mode, audio } = this.#start
    if (update.bitrateBps !== undefined) requireBitrate(update.bitrateBps)
    if (update.audioMuted !== undefined && !audio) throw new Refusal(ErrorCode.INVALID_STATE, 'This stream has no sound.')
    // `view` goes before `camera_id`, which then means nothing.
    const cameraId = update.view ? undefined : update.cameraId
    if (mode !== StreamMode.WEBRTC && (cameraId !== undefined || update.rotationDegrees !== undefined)) {
      throw new Refusal(
        ErrorCode.UNSUPPORTED,
        'In H.264 mode, stop the stream to change the camera. Rotation is not available.',
      )
    }
    if (![undefined, 0, 90, 180, 270].includes(update.rotationDegrees)) {
      throw new Refusal(ErrorCode.INVALID_ARGUMENT, 'Rotation must be 0, 90, 180 or 270.')
    }
    let view = update.view && this.#checkView(update.view)
    if (cameraId !== undefined) {
      this.#cameras.requireSupport({ ...this.#settings.video, cameraId })
      view = { cameraIds: [cameraId], layout: this.#settings.view.layout }
    }
    if (view) {
      this.#checkPicture(this.#settings.video, view)
      const start = this.#start
      await sleep(VIEW_CHANGE_MS)
      if (this.#start !== start || !this.#isRunning()) throw new Refusal(ErrorCode.INVALID_STATE, 'The stream was stopped.')
    }
    this.#apply(update, view)
  }

  #apply({ bitrateBps, audioMuted, paused, rotationDegrees }, view) {
    const settings = this.#settings
    if (view) {
      settings.view = view
      settings.video = { ...settings.video, cameraId: view.cameraIds[0] }
      this.#tell('setTiles', this.#pageTiles())
    }
    if (bitrateBps !== undefined) {
      settings.video = withStreamDefault({ ...settings.video, bitrateBps })
      this.#tell('setBitrate', this.#allowedBitrate())
    }
    if (audioMuted !== undefined) {
      settings.audioMuted = audioMuted
      this.#tell('setMuted', audioMuted)
    }
    if (paused !== undefined) {
      settings.paused = paused
      this.#tellPaused()
    }
    if (rotationDegrees !== undefined) {
      settings.rotationDegrees = rotationDegrees
      this.#tell('setRotation', rotationDegrees)
    }
    this.#onChange()
  }

  #requireOwner(peerId) {
    if (!this.#start) throw new Refusal(ErrorCode.INVALID_STATE, 'The stream is not running.')
    if (this.#start.peerId !== peerId) throw notOwner()
    if (!this.#isRunning()) throw inTransition()
  }

  /** The places of the cameras, as reported and as drawn. */
  #tiles() {
    const { view, video } = this.#settings
    return tilesFor(view, video.width, video.height)
  }

  /** The same with what only the page needs. */
  #pageTiles() {
    const tiles = this.#tiles()
    const rates = ratesFor(tiles, this.#settings.video.fps, this.#isHot)
    return tiles.map((tile, i) => ({ ...tile, fps: rates[i], connected: this.#cameras.isConnected(tile.cameraId) }))
  }

  #allowedBitrate() {
    const wanted = this.#settings.video.bitrateBps
    return Math.min(wanted, Math.max(MIN_LIMIT_BPS, Math.round((wanted * this.#videoShare) / 100)))
  }

  #tellPaused() {
    this.#tell('setPaused', this.#settings.paused || this.#videoShare === 0)
  }

  /** Calls the page. An error there ends the stream. */
  #tell(name, ...args) {
    const start = this.#start
    this.#call(name, ...args).catch((error) => {
      if (this.#start !== start) return
      log('stream', error.message, start?.requestId)
      this.#fail(new Refusal(ErrorCode.INTERNAL, 'The phone hit an unexpected problem. Its log has the details.'))
    })
  }

  async #call(name, ...args) {
    return this.#page().call(name, ...args)
  }

  async #begin(start) {
    const { mode, video, view, audio, iceServers } = start
    this.#start = start
    this.#error = null
    this.#isRecovering = false
    this.#videoShare = 100
    this.#settings = { mode, video, view, audioMuted: false, paused: false, rotationDegrees: 0 }
    this.#moveTo(Phase.STARTING, 'start requested')
    try {
      const { width, height, fps, bitrateBps } = video
      const opened = this.#call('open', {
        id: ++this.#pageId,
        isWebRtc: mode === StreamMode.WEBRTC,
        iceServers,
        settings: { width, height, fps, bitrateBps, audio },
        tiles: this.#pageTiles(),
      })
      await Promise.all([opened, sleep(OPEN_MS)])
    } catch (error) {
      if (this.#start !== start) return
      if (!(error instanceof Refusal)) log('stream', error.message, start.requestId)
      this.#fail(error instanceof Refusal ? error : new Refusal(ErrorCode.INTERNAL, 'The phone could not set up the stream.'))
      return
    }
    if (this.#start !== start || this.#phase !== Phase.STARTING) return
    // Something may have been plugged in or out meanwhile.
    this.#tell('setTiles', this.#pageTiles())
    this.#after(CONNECT_TIMEOUT_MS, () => this.#failNoPath('no connection within 15 s'))
    this.#moveTo(Phase.WAITING_FOR_PEER, 'camera and encoder ready')
    start.resolve()
  }

  #connectionState(state) {
    if (state === 'connected') {
      if (this.#phase === Phase.WAITING_FOR_PEER) {
        clearTimeout(this.#timer)
        this.#moveTo(Phase.LIVE, 'peer connected')
      } else if (this.#isRecovering) {
        clearTimeout(this.#timer)
        this.#isRecovering = false
      }
    } else if (state === 'disconnected' && this.isLive && !this.#isRecovering) {
      this.#isRecovering = true
      this.#after(RECOVER_TIMEOUT_MS, () => this.#failNoPath('disconnected for 10 s'))
    } else if (state === 'failed') {
      this.#failNoPath('ICE failed')
    }
  }

  #failNoPath(reason) {
    const message = this.isLive
      ? 'The video connection was lost and did not come back.'
      : 'No direct UDP path to the phone. A firewall, or a network without a TURN relay, may block video.'
    this.#fail(new Refusal(ErrorCode.NO_UDP_PATH, message), reason)
  }

  #fail(error, reason = error.message) {
    if (this.#isActive()) this.#tearDown(error, reason, error)
  }

  /**
   * @param {Refusal | null} error null for a wanted end
   * @param {string} reason for the log
   * @param {Refusal} answer for the start request, if it still waits
   */
  async #tearDown(error, reason, answer) {
    clearTimeout(this.#timer)
    this.#error = error
    this.#moveTo(Phase.STOPPING, reason)
    this.#start.reject(answer)
    await Promise.all([this.#call('close').catch(() => {}), sleep(CLOSE_MS)])
    this.#closed()
  }

  #closed() {
    const { requestId } = this.#start
    this.#start = null
    // Somebody who asked for a stop wants OFF, even if the stream also broke on the way.
    if (this.#error && !this.#stopReplies.length && !this.#next) {
      this.#moveTo(Phase.FAILED, 'released')
      this.#onFailed(this.#error, requestId)
    } else {
      this.#moveTo(Phase.OFF, 'released')
    }
    this.#stopReplies.splice(0).forEach((resolve) => resolve())
    if (!this.#next) return
    const next = this.#next
    this.#next = null
    this.#begin(next)
  }

  #cancelNext() {
    this.#next.reject(stoppedEarly())
    this.#next = null
  }

  #isRunning() {
    return this.#phase === Phase.WAITING_FOR_PEER || this.#phase === Phase.LIVE
  }

  #isActive() {
    return this.#phase === Phase.STARTING || this.#isRunning()
  }

  #after(delayMs, task) {
    clearTimeout(this.#timer)
    this.#timer = setTimeout(task, delayMs)
  }

  #moveTo(phase, reason) {
    log('stream', `${Phase[this.#phase]} -> ${Phase[phase]} (${reason})`, this.#start?.requestId)
    this.#phase = phase
    this.#onChange()
  }
}
