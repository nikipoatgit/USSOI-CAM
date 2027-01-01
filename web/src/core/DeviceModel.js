import { DeviceEvent_Level as Level, Role, StreamState_Phase as Phase } from '../gen/ussoi/v1/ussoi_pb.js'
import { ControlClient, Link } from './ControlClient.js'
import { log } from './log.js'
import { noteServerVersion } from './release.js'
import { StreamSession } from './StreamSession.js'
import { ViewChanger } from './ViewChanger.js'

/** Older events are dropped from the log. */
const MAX_EVENTS = 300

/**
 * Everything the device page shows, as one immutable snapshot for useSyncExternalStore.
 *
 * DevicePage creates one for each phone. It owns the ControlClient and the StreamSession, and passes messages between
 * them.
 */
export class DeviceModel {
  /**
   * Does not connect yet, see start().
   * @param {object} options
   * @param {string} options.url address of `/ws/browser/control` with the `deviceId`
   * @param {(url: string) => WebSocket} [options.createSocket] replaces the real socket in tests
   * @param {() => void} [options.onAlertSound] an event came that asks for a sound
   */
  constructor({ url, createSocket, onAlertSound = () => {} }) {
    this.onAlertSound = onAlertSound
    this.listeners = new Set()
    this.nextEventId = 1
    this.view = {
      link: Link.STOPPED,
      linkEndCode: 0, // close code while the link is ENDED, else 0
      linkEndReason: null,
      serverVersion: '',
      peerId: '', // this browser, as the owner of a stream
      turnServers: [], // [{ id, name }] to choose from
      supportsUdpTunnels: false, // whether the server can take tunnels over UDP
      role: Role.UNSPECIFIED,
      online: false, // the phone, not this browser
      deviceHello: null, // the last DeviceHello
      state: null, // the last DeviceState
      telemetry: null,
      telemetryAtMs: 0, // when it arrived, by this computer's clock
      events: [], // the oldest first
      session: null, // StreamSession.snapshot()
      wantedView: null, // the CameraView that was asked for and that the phone does not show yet
    }
    this.client = new ControlClient({
      url,
      createSocket,
      onMessage: (body) => this.#receive(body),
      onState: (link) => this.#linkChanged(link),
    })
    this.session = new StreamSession({ control: this.client, onChange: () => this.#sessionChanged() })
    this.view.session = this.session.snapshot()
    this.viewChanger = new ViewChanger({
      send: async (view) => (await this.command('Changing the cameras', 'updateStream', { view })) !== undefined,
      onChange: () => this.#set({ wantedView: this.viewChanger.wanted }),
    })
  }

  /**
   * For useSyncExternalStore: calls back after every change.
   * @param {() => void} listener
   * @returns {() => void} removes the listener
   */
  subscribe = (listener) => {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  /** @returns {object} the current snapshot. Every change makes a new object */
  getView = () => this.view

  /**
   * Sets who starts and stops the video when an AI agent asks for it.
   * @param {(wish: object) => void} listener gets a proto `ShowVideo`
   * @returns {() => void} removes it
   */
  handleShowVideo(listener) {
    this.onShowVideo = listener
    return () => {
      if (this.onShowVideo === listener) this.onShowVideo = null
    }
  }

  /** Connects to the ground station. */
  start() {
    this.client.start()
  }

  /** Stops this browser's own stream and closes the connection. */
  stop() {
    this.session.stop()
    this.client.stop()
  }

  /**
   * Sends a command and logs a failure for the operator. Earlier failures with the same label count as tried again.
   * @param {string} label what the operator did, for example `Starting the recording`. Used in the failure text
   * @param {string} name the case name of the command in the proto
   * @param {object} [value] the fields of the command
   * @returns {Promise<object | undefined>} its `deviceInfo` or `ok` message, or undefined if it failed. Never rejects
   */
  async command(label, name, value) {
    this.#set({ events: this.view.events.map((event) => (event.command === label ? { ...event, retried: true } : event)) })
    try {
      return await this.client.request(name, value)
    } catch (error) {
      this.#note(Level.ERROR, 'command', `${label} failed: ${error.message}`, error.requestId, label)
      return undefined
    }
  }

  /**
   * Shows other cameras or another layout in the running stream. Fast calls send only the newest one. Until the phone
   * shows it, it is `wantedView` in the snapshot. A failure is logged like that of a command.
   * @param {{cameraIds: string[], layout: number}} view the fields of a `CameraView`
   */
  changeView(view) {
    this.viewChanger.want(view)
  }

  /**
   * Asks for memory, storage and cells without a word in the log, for a page that asks again and again.
   * @returns {Promise<object | undefined>} the `DeviceInfo`, or undefined if it failed. Never rejects
   */
  async readDeviceInfo() {
    try {
      return await this.client.request('getDeviceInfo')
    } catch {
      return undefined
    }
  }

  #receive({ case: kind, value }) {
    switch (kind) {
      case 'serverHello':
        noteServerVersion(value.serverVersion)
        this.#set({
          serverVersion: value.serverVersion,
          peerId: value.peerId,
          role: value.role,
          turnServers: value.turnServers.map(({ id, name }) => ({ id, name })), // sent again when they change
          supportsUdpTunnels: value.supportsUdpTunnels,
          online: value.deviceOnline,
          deviceHello: value.deviceHello ?? this.view.deviceHello,
          state: value.deviceState ?? null,
        })
        this.session.phoneOnline(value.deviceOnline)
        // Without the phone this is only what the server remembers.
        if (value.deviceOnline) this.#streamChanged(value.deviceState?.stream)
        break
      case 'deviceHello':
        this.#set({ deviceHello: value })
        break
      case 'deviceState':
        this.#set({ state: value })
        this.#streamChanged(value.stream)
        break
      case 'telemetry':
        this.#set({ telemetry: value, telemetryAtMs: Date.now() })
        break
      case 'signal':
        this.session.signal(value)
        break
      case 'deviceEvent':
        this.#addEvent(value)
        break
      case 'showVideo':
        this.#note(Level.INFO, 'agent', `An AI agent asked this page to ${value.on ? 'start' : 'stop'} the video.`)
        this.onShowVideo?.(value)
        break
      case 'devicePresence':
        this.#set({ online: value.online })
        this.session.phoneOnline(value.online)
        if (!value.online) this.viewChanger.clear()
        this.#note(value.online ? Level.INFO : Level.WARN, 'phone', value.online ? 'The phone is online.' : 'The phone went offline.')
        break
      default:
        log('warn', 'device', `unexpected message ${kind}`)
    }
  }

  /** Passes on the stream part of a phone that is online. */
  #streamChanged(stream) {
    this.session.deviceState(stream)
    if (stream?.phase === Phase.LIVE) this.viewChanger.reported(stream.view)
    else this.viewChanger.clear()
  }

  #linkChanged(link) {
    this.#set({ link, linkEndCode: this.client.endCode, linkEndReason: this.client.endReason })
    if (link === Link.READY) {
      this.#note(Level.INFO, 'control', 'Connected to the ground station.')
      this.session.linkReady(this.view)
    }
    if (link === Link.ENDED) this.#note(Level.ERROR, 'control', this.client.endReason)
    if (link === Link.WAITING_RETRY || link === Link.ENDED || link === Link.STOPPED) {
      this.session.linkLost()
      this.viewChanger.clear()
    }
  }

  #sessionChanged() {
    const before = this.view.session
    const session = this.session.snapshot()
    this.#set({ session })
    if (session.error && session.error !== before?.error) {
      this.#note(Level.ERROR, 'stream', session.error.message, session.error.requestId)
    }
  }

  /** Adds an event of this browser to the log, beside those that the phone sends. */
  #note(level, component, message, requestId = '', command = undefined) {
    this.#addEvent({ timestampMs: BigInt(Date.now()), level, component, message, requestId, command })
  }

  #addEvent({ timestampMs, level, component, message, requestId, command, trigger = 0, alertSound = false }) {
    const id = this.nextEventId++
    const event = { id, timestampMs: Number(timestampMs), level, component, message, requestId, command, trigger }
    if (alertSound) this.onAlertSound()
    this.#set({ events: [...this.view.events.slice(1 - MAX_EVENTS), event] })
  }

  #set(changes) {
    this.view = { ...this.view, ...changes }
    this.listeners.forEach((listener) => listener())
  }
}
