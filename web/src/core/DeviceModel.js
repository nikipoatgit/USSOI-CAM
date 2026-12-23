import { DeviceEvent_Level as Level, Role } from '../gen/ussoi/v1/ussoi_pb.js'
import { ControlClient, Link } from './ControlClient.js'
import { log } from './log.js'
import { StreamSession } from './StreamSession.js'

const MAX_EVENTS = 300

/** Everything the device page shows, as one immutable snapshot for useSyncExternalStore. */
export class DeviceModel {
  constructor({ url, createSocket }) {
    this.listeners = new Set()
    this.nextEventId = 1
    this.greeting = null
    this.view = {
      link: Link.STOPPED,
      linkEndCode: 0,
      linkEndReason: null,
      serverVersion: '',
      peerId: '',
      role: Role.UNSPECIFIED,
      online: false,
      device: null,
      state: null,
      telemetry: null,
      telemetryAtMs: 0,
      events: [],
      session: null,
    }
    this.client = new ControlClient({
      url,
      createSocket,
      onMessage: (body) => this.#receive(body),
      onState: (link) => this.#linkChanged(link),
    })
    this.session = new StreamSession({ control: this.client, onChange: () => this.#sessionChanged() })
    this.view.session = this.session.snapshot()
  }

  subscribe = (listener) => {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  getView = () => this.view

  start() {
    this.client.start()
  }

  stop() {
    this.session.stop()
    this.client.stop()
  }

  /** Sends a command and logs a failure for the operator. Resolves to its info, or undefined if it failed. */
  async command(label, name, value) {
    this.#set({ events: this.view.events.map((event) => (event.command === label ? { ...event, retried: true } : event)) })
    try {
      return await this.client.request(name, value)
    } catch (error) {
      this.#note(Level.ERROR, 'command', `${label} failed: ${error.message}`, error.requestId, label)
      return undefined
    }
  }

  #receive({ case: kind, value }) {
    switch (kind) {
      case 'serverHello':
        this.#set({
          serverVersion: value.serverVersion,
          peerId: value.peerId,
          role: value.role,
          online: value.deviceOnline,
          device: value.device ?? this.view.device,
          state: value.deviceState ?? null,
        })
        this.session.phoneOnline(value.deviceOnline)
        // Without the phone this is only what the server remembers.
        if (value.deviceOnline) this.session.deviceState(value.deviceState?.stream)
        this.greeting = value
        // Repeated on a long connection, to replace TURN credentials before they expire.
        if (this.view.link === Link.READY) this.session.linkReady(value)
        break
      case 'deviceHello':
        this.#set({ device: value })
        break
      case 'deviceState':
        this.#set({ state: value })
        this.session.deviceState(value.stream)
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
      case 'deviceOnline':
        this.#set({ online: value.online })
        this.session.phoneOnline(value.online)
        this.#note(value.online ? Level.INFO : Level.WARN, 'phone', value.online ? 'The phone is online.' : 'The phone went offline.')
        break
      default:
        log('warn', 'device', `unexpected message ${kind}`)
    }
  }

  #linkChanged(link) {
    this.#set({ link, linkEndCode: this.client.endCode, linkEndReason: this.client.endReason })
    if (link === Link.READY) {
      this.#note(Level.INFO, 'control', 'Connected to the ground station.')
      this.session.linkReady(this.greeting)
    }
    if (link === Link.ENDED) this.#note(Level.ERROR, 'control', this.client.endReason)
    if (link === Link.WAITING_RETRY || link === Link.ENDED || link === Link.STOPPED) this.session.linkLost()
  }

  #sessionChanged() {
    const before = this.view.session
    const session = this.session.snapshot()
    this.#set({ session })
    if (session.error && session.error !== before?.error) {
      this.#note(Level.ERROR, 'stream', session.error.message, session.error.requestId)
    }
  }

  #note(level, component, message, requestId = '', command = undefined) {
    this.#addEvent({ atMs: BigInt(Date.now()), level, component, message, requestId, command })
  }

  #addEvent({ atMs, level, component, message, requestId, command }) {
    const event = { id: this.nextEventId++, atMs: Number(atMs), level, component, message, requestId, command }
    this.#set({ events: [...this.view.events.slice(1 - MAX_EVENTS), event] })
  }

  #set(changes) {
    this.view = { ...this.view, ...changes }
    this.listeners.forEach((listener) => listener())
  }
}
