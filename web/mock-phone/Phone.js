import { create, equals, fromBinary, toBinary } from '@bufbuild/protobuf'
import {
  DeviceEvent_Level as Level,
  DeviceStateSchema,
  EnvelopeSchema,
  ErrorCode,
  IceServersSchema,
  RecordingState_Phase as RecordingPhase,
} from '../src/gen/ussoi/v1/ussoi_pb.js'
import { newKeyPair, openBox } from '../src/core/sealedBox.js'
import { Cameras } from './cameras.js'
import { ChromePage } from './ChromePage.js'
import { PROTOCOL, RELEASE } from './config.js'
import { Connection } from './Connection.js'
import { Events } from './Events.js'
import { log } from './log.js'
import { MAX_RECORDINGS, Recordings } from './Recordings.js'
import { Refusal } from './refusal.js'
import { MAX_VIEW_CAMERAS, Stream } from './Stream.js'
import { telemetryNow } from './telemetry.js'

const TELEMETRY_MS = 2_000
const PROBE_MS = 500
const OFFLINE_MS = 10_000
const MAX_KEPT_EVENTS = 20
const MAX_KEPT_SIGNALS = 64

/** The share of the bitrate that a weak link leaves, in percent, as in `LinkCongestionController` of the phone app. */
const SHARES = [100, 60, 35, 20, 10, 0]
const SHARE_STEP_MS = 1_500
/** How good the link pretends to be, and the share it ends at. */
const LINKS = { good: 100, weak: 20, 'very weak': 0 }

const GB = 1e9
const STORAGE_TOTAL = 128 * GB
const STORAGE_FREE = 41 * GB

const IDENTITY = {
  manufacturer: 'USSOI',
  model: 'Mock phone',
  androidVersion: '16',
  sdkVersion: 36,
  processor: 'None, this phone is a program',
  abis: ['arm64-v8a'],
  cpuCoreCount: 8,
  simOperator: 'Mock mobile',
  simState: 'Ready',
}

/** The whole mock phone: it joins connection, cameras, stream and recordings, like `Session` of the phone app. */
export class Phone {
  #cameras = new Cameras()
  #events
  #connection
  #recordings
  #stream
  #chrome = null
  #openChromePage
  #isStopped = false

  #state = create(DeviceStateSchema)
  #iceKeyPair = null // new for each connection
  #keptEvents = []
  #keptSignals = [] // what the browser has to get when the connection is back
  #timers = []

  #probe = { id: 0, sentMs: 0, isWaiting: false, delayMs: 0 }
  #link = 'good'
  #isHot = false
  #share = 100
  #sent = { bytes: 0, total: 0, perSecond: 0, atMs: Date.now() }

  /**
   * @param {object} config from readConfig()
   * @param {string} videoUrl address of `video/index.html`
   * @param {(reason: string) => void} onRefused the server does not want this phone
   */
  constructor(config, videoUrl, onRefused) {
    this.#events = new Events(config.rulesFile)
    this.#openChromePage = () =>
      ChromePage.open({
        program: config.chrome,
        url: videoUrl,
        onReport: (event) => this.#stream.pageEvent(event),
        onExit: () => this.#chromeEnded(),
      })
    this.#connection = new Connection({
      config,
      onOpen: () => this.#greet(),
      onMessage: (bytes) => this.#receive(bytes),
      onClose: () => (this.#iceKeyPair = null),
      onRefused,
    })
    this.#recordings = new Recordings({
      cameras: this.#cameras,
      streamVideo: (cameraId) => this.#stream.videoOf(cameraId),
      onChange: () => this.#publish(),
      onEvent: ({ isError, message, requestId }) => this.#report(isError ? Level.ERROR : Level.INFO, 'recording', message, requestId),
    })
    this.#stream = new Stream({
      cameras: this.#cameras,
      recordingVideo: (cameraId) => this.#recordings.videoOf(cameraId),
      page: () => {
        if (this.#chrome) return this.#chrome
        throw new Refusal(ErrorCode.CAMERA_ERROR, 'The camera is not ready yet. Try again in a moment.')
      },
      onChange: () => this.#publish(),
      onSignal: (peerId, payload) => this.#sendSignal(peerId, payload),
      onFailed: (error, requestId) => this.#report(Level.ERROR, 'stream', error.message, requestId),
    })
    this.#publish()
  }

  /** Starts Chrome and then connects. Rejects when Chrome cannot be started. */
  async start() {
    this.#chrome = await this.#openChromePage()
    this.#timers = [
      setInterval(() => this.#sendTelemetry(), TELEMETRY_MS),
      setInterval(() => this.#sendProbe(), PROBE_MS),
      setInterval(() => this.#followLink(), SHARE_STEP_MS),
    ]
    this.#connection.start()
  }

  /** Ends everything, also Chrome. It can be called while start() still runs. */
  async stop() {
    this.#isStopped = true
    this.#timers.forEach(clearInterval)
    this.#connection.stop()
    await this.#chrome?.close()
  }

  /** What the control page shows. */
  status() {
    const { stream, recording, cameraRecordings } = this.#state
    return {
      connection: this.#connection.status,
      linkDelayMs: this.#connection.isOpen ? this.#probe.delayMs : null,
      cameras: this.#cameras.list().map(({ cameraId, label, disconnected }) => ({
        cameraId,
        label,
        canUnplug: cameraId !== '0',
        isConnected: !disconnected,
        isShown: stream.tiles.some((tile) => tile.cameraId === cameraId),
        isRecording: cameraRecordings.some((r) => r.cameraId === cameraId && r.state.phase === RecordingPhase.ON),
      })),
      isLive: this.#stream.isLive,
      isRecording: recording.phase === RecordingPhase.ON,
      isHot: this.#isHot,
      link: this.#link,
    }
  }

  /** Plugs a USB camera in or out. */
  setPlugged(cameraId, plugged) {
    if (!this.#cameras.setPlugged(cameraId, plugged)) return
    log('cameras', `${cameraId} ${plugged ? 'plugged in' : 'unplugged'}`)
    this.#stream.cameraChanged()
    this.#recordings.cameraChanged(cameraId)
    this.#publish()
  }

  /** Pretends that the phone is too hot. */
  setHot(isHot) {
    this.#isHot = isHot
    this.#stream.setHot(isHot)
  }

  /**
   * Pretends that the link is worse. The video follows in steps, only while a stream is live.
   * @param {string} link `good`, `weak` or `very weak`
   */
  setLink(link) {
    if (Object.hasOwn(LINKS, link)) this.#link = link
  }

  /** Something happens that an event may watch for. @param {number} trigger a proto `EventTrigger` */
  happen(trigger) {
    this.#tell(this.#events.fire(trigger))
  }

  /** Reports what the rules noticed. */
  #tell(fired) {
    if (!fired.length) return
    this.#publish()
    for (const { message, ...alert } of fired) this.#report(Level.WARN, 'events', message, '', alert)
  }

  /** Loses the control connection for 10 s. A video that runs goes on, as it does on a real phone. */
  goOffline() {
    this.#connection.goOffline(OFFLINE_MS)
  }

  async #chromeEnded() {
    log('video', 'Chrome has ended, starting it again')
    const old = this.#chrome
    this.#chrome = null
    this.#stream.pageLost()
    await old?.close()
    if (this.#isStopped) return
    try {
      const chrome = await this.#openChromePage()
      if (this.#isStopped) await chrome.close()
      else this.#chrome = chrome
    } catch (error) {
      log('video', error.message)
    }
  }

  /** The greeting goes first, then the state and what was kept. */
  #greet() {
    this.#iceKeyPair = newKeyPair()
    this.#send('deviceHello', {
      appVersion: RELEASE,
      identity: IDENTITY,
      cameras: this.#cameras.connected(),
      icePublicKey: this.#iceKeyPair.publicKey,
      multiCamera: { maxViewCameras: MAX_VIEW_CAMERAS, maxRecordings: MAX_RECORDINGS },
      eventSupport: this.#events.support,
    })
    this.#send('deviceState', this.#state)
    this.#keptSignals.forEach(({ peerId, payload }) => this.#send('signal', { payload }, { peerId }))
    this.#keptSignals = this.#keptSignals.filter(({ payload }) => payload.case === 'iceCandidate')
    this.#keptEvents.splice(0).forEach((event) => this.#send('deviceEvent', event))
    this.#probe.isWaiting = false
    this.#sendTelemetry()
  }

  #receive(bytes) {
    let envelope
    try {
      envelope = fromBinary(EnvelopeSchema, bytes)
    } catch {
      log('control', `unreadable message of ${bytes.length} bytes dropped`)
      return
    }
    const { requestId, peerId, body } = envelope
    if (body.case === 'request') this.#handle(requestId, peerId, body.value.command)
    else if (body.case === 'signal') this.#stream.signal(peerId, body.value.payload)
    else if (body.case === 'peerDisconnected') this.#stream.peerDisconnected(peerId)
    else if (body.case === 'linkProbe') this.#probeAnswered(body.value.id)
  }

  /** Gives every request exactly one answer. */
  async #handle(requestId, peerId, command) {
    log('request', command.case ?? 'unknown', requestId)
    let result
    try {
      result = (await this.#carryOut(requestId, peerId, command)) ?? { case: 'ok', value: {} }
    } catch (error) {
      const refusal = error instanceof Refusal
      if (!refusal) log('request', `failed: ${error.stack}`, requestId)
      const answer = refusal ? error : new Refusal(ErrorCode.INTERNAL, 'The phone hit an unexpected problem. Its log has the details.')
      log('request', `refused, ${ErrorCode[answer.code]}: ${answer.message}`, requestId)
      result = { case: 'error', value: answer.toProto() }
    }
    this.#send('response', { result }, { requestId, peerId })
  }

  /** @returns {Promise<object | undefined>} the result for the response, or nothing for `Ok` */
  async #carryOut(requestId, peerId, { case: name, value }) {
    switch (name) {
      case 'startStream':
        return this.#stream.start(peerId, requestId, value, this.#openIceServers(requestId, value.sealedIceServers))
      case 'stopStream':
        return this.#stream.stop(peerId)
      case 'updateStream':
        return this.#stream.update(peerId, value)
      case 'startRecording':
        return this.#recordings.start(requestId, value)
      case 'stopRecording':
        return this.#recordings.stop(value.cameraIds)
      case 'getDeviceInfo':
        return { case: 'deviceInfo', value: this.#deviceInfo() }
      case 'startTunnel':
      case 'stopTunnel':
        throw new Refusal(ErrorCode.NOT_FOUND, 'The USB device is not plugged in, or another tunnel uses it.')
      case 'saveEventRule':
        this.#events.save(value.rule)
        this.#publish()
        return undefined
      case 'removeEventRule':
        this.#events.remove(value.ruleId)
        this.#publish()
        return undefined
      case 'setAlarm':
        this.#events.alarm = { sound: value.sound, light: value.light }
        this.#publish()
        return undefined
      case 'openShell':
        throw new Refusal(ErrorCode.ANDROID_PERMISSION, 'The mock phone has no remote shell.')
      case 'openBrowseSession':
      case 'openDownload':
        throw new Refusal(ErrorCode.ANDROID_PERMISSION, 'The mock phone has no files.')
      default:
        throw new Refusal(ErrorCode.UNSUPPORTED, 'This version of the phone app does not know that command.')
    }
  }

  /** Opens the box of one start_stream. If that fails, nothing starts. */
  #openIceServers(requestId, sealed) {
    try {
      const { servers } = fromBinary(IceServersSchema, openBox(this.#iceKeyPair.secretKey, `ice for phone ${requestId}`, sealed))
      return servers
        .filter(({ urls }) => urls.length)
        .map(({ urls, username, credential }) => ({ urls, ...(username && { username, credential }) }))
    } catch {
      throw new Refusal(ErrorCode.INTERNAL, 'The phone could not read the video servers. Try again.')
    }
  }

  #deviceInfo() {
    const wave = Math.sin(Date.now() / 20_000)
    return {
      ramTotalBytes: BigInt(8 * GB),
      ramFreeBytes: BigInt(Math.round((3.1 + wave * 0.2) * GB)),
      storage: [
        {
          label: 'Internal storage',
          totalBytes: BigInt(STORAGE_TOTAL),
          freeBytes: BigInt(Math.max(0, Math.round(STORAGE_FREE - this.#recordings.bytesWritten()))),
        },
      ],
      cells: [{ serving: true, technology: 'LTE', metrics: { rsrp: -97n, rsrq: -11n, snr: 13n, pci: 214n } }],
    }
  }

  /** Sends the whole state, if anything in it is new. */
  #publish() {
    const state = create(DeviceStateSchema, {
      stream: this.#stream.snapshot(),
      recording: this.#recordings.summary(),
      cameraRecordings: this.#recordings.snapshots(),
      cameraList: { cameras: this.#cameras.list() },
      eventRules: this.#events.rules(),
      alarm: this.#events.alarm,
    })
    if (equals(DeviceStateSchema, state, this.#state)) return
    if (!state.stream.ownerPeerId) this.#keptSignals = []
    this.#state = state
    this.#send('deviceState', state)
  }

  /** Candidates are kept in any case, because a send into a dead socket reports no error. */
  #sendSignal(peerId, payload) {
    if (!this.#connection.isOpen || payload.case === 'iceCandidate') {
      this.#keptSignals.push({ peerId, payload })
      if (this.#keptSignals.length > MAX_KEPT_SIGNALS) this.#keptSignals.shift()
    }
    this.#send('signal', { payload }, { peerId })
  }

  /** Tells the operator something, now or after the next connect. */
  #report(level, component, message, requestId, alert = {}) {
    log(component, message, requestId)
    const event = { timestampMs: BigInt(Date.now()), level, component, message, requestId, ...alert }
    if (this.#connection.isOpen) this.#send('deviceEvent', event)
    else if (this.#keptEvents.push(event) > MAX_KEPT_EVENTS) this.#keptEvents.shift()
  }

  #send(name, value, address = {}) {
    if (!this.#connection.isOpen) return
    const envelope = create(EnvelopeSchema, { protocolVersion: PROTOCOL, ...address, body: { case: name, value } })
    this.#connection.send(toBinary(EnvelopeSchema, envelope))
  }

  async #sendTelemetry() {
    await this.#countBytes()
    const reading = telemetryNow({
      isHot: this.#isHot,
      isWeak: this.#link !== 'good',
      uploadBytesPerS: this.#sent.perSecond,
      sessionBytes: this.#sent.total,
    })
    this.#tell(this.#events.watch(reading)) // also while offline
    if (!this.#connection.isOpen || this.#connection.queuedBytes > 0) return
    this.#send('telemetry', reading)
  }

  /** Reads what the video has really sent since the last time. */
  async #countBytes() {
    const bytes = this.#stream.isLive ? await this.#chrome?.call('bytesSent').catch(() => 0) : 0
    const now = Date.now()
    const sent = this.#sent
    const fresh = bytes < sent.bytes ? bytes : bytes - sent.bytes // a new stream counts from 0
    const seconds = Math.max(0.5, (now - sent.atMs) / 1000)
    this.#sent = { bytes, total: sent.total + fresh, perSecond: fresh / seconds + 400, atMs: now }
  }

  #sendProbe() {
    if (this.#probe.isWaiting || !this.#connection.isOpen) return
    this.#probe = { ...this.#probe, id: this.#probe.id + 1, sentMs: performance.now(), isWaiting: true }
    this.#send('linkProbe', { id: this.#probe.id })
  }

  #probeAnswered(id) {
    if (id !== this.#probe.id) return
    this.#probe.isWaiting = false
    this.#probe.delayMs = Math.round(performance.now() - this.#probe.sentMs)
  }

  /** Goes one step towards what the link pretends to allow. */
  #followLink() {
    if (!this.#stream.isLive) {
      this.#share = 100
      return
    }
    const [now, wanted] = [SHARES.indexOf(this.#share), SHARES.indexOf(LINKS[this.#link])]
    this.#share = SHARES[now + Math.sign(wanted - now)]
    this.#stream.setVideoShare(this.#share)
  }
}
