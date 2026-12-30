import { PROTOCOL, RELEASE } from './config.js'
import { seal } from '../src/core/sealedBox.js'
import { log } from './log.js'

const LOGIN_PATH = '/api/auth/device'
const CONNECT_LIMIT_MS = 10_000
/** The server answers link probes twice a second, so a longer silence means that the path is dead. */
const SILENCE_LIMIT_MS = 20_000
const MIN_RETRY_MS = 1_000
const MAX_RETRY_MS = 30_000
/** A wrong version lasts until somebody updates one side. */
const VERSION_RETRY_MS = 60_000

const Close = { TOKEN_INVALID: 4401, UNKNOWN: 4404, REPLACED: 4409, WRONG_VERSION: 4426 }

/** Trying again with the same settings cannot work. */
class LoginRefused extends Error {}
/** App and server do not work together until one of them is updated. */
class WrongVersion extends Error {}

/**
 * The connection to the server, like `ConnectionFsm` of the phone app: login, control socket, and new attempts with
 * growing delays. Each attempt has a number, and what belongs to an older one is ignored.
 */
export class Connection {
  #config
  #onOpen
  #onMessage
  #onClose
  #onRefused
  #attempt = 0
  #token = null
  #socket = null
  #failures = 0
  #timer = null
  #watchdog = null
  #lastMessageMs = 0
  #status = 'Not connected'

  /**
   * @param {object} options
   * @param {object} options.config from readConfig()
   * @param {() => void} options.onOpen the control socket is open. Send the greeting first
   * @param {(bytes: Uint8Array) => void} options.onMessage
   * @param {() => void} options.onClose the control socket has ended
   * @param {(reason: string) => void} options.onRefused the server does not want this phone. It is not tried again
   */
  constructor({ config, onOpen, onMessage, onClose, onRefused }) {
    this.#config = config
    this.#onOpen = onOpen
    this.#onMessage = onMessage
    this.#onClose = onClose
    this.#onRefused = onRefused
  }

  /** In words, for people. */
  get status() {
    return this.#status
  }

  get isOpen() {
    return this.#socket?.readyState === WebSocket.OPEN
  }

  /** Bytes that the network has not taken yet. */
  get queuedBytes() {
    return this.#socket?.bufferedAmount ?? 0
  }

  start() {
    this.#connect()
  }

  /** Sends one message. Without a connection it is lost. */
  send(bytes) {
    if (this.isOpen) this.#socket.send(bytes)
  }

  /** Drops the connection as if the network was gone, and connects again after this time. */
  goOffline(ms) {
    this.#retry(ms, `offline for ${ms / 1000} s`)
  }

  stop() {
    this.#drop()
    this.#setStatus('Stopped')
  }

  async #connect() {
    this.#drop()
    const attempt = this.#attempt
    this.#setStatus('Connecting')
    try {
      this.#token ??= await this.#login()
    } catch (error) {
      if (attempt !== this.#attempt) return
      if (error instanceof LoginRefused) this.#refuse(error.message)
      else if (error instanceof WrongVersion) this.#retry(VERSION_RETRY_MS, error.message)
      else this.#backOff(error.message)
      return
    }
    if (attempt === this.#attempt) this.#openSocket(attempt)
  }

  /** @returns {Promise<string>} the device token */
  async #login() {
    const { room, password, deviceId, name } = this.#config
    const { publicKey, challenge } = await this.#post('/api/auth/public-key', { protocolVersion: PROTOCOL })
    const sealed = seal(publicKey, LOGIN_PATH, {
      roomId: room,
      roomPassword: password,
      deviceId,
      deviceName: name,
      appVersion: RELEASE,
      challenge,
    })
    return (await this.#post(LOGIN_PATH, { protocolVersion: PROTOCOL, sealed })).deviceToken
  }

  async #post(path, body) {
    let response
    let answer
    try {
      response = await fetch(this.#url(path), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
        redirect: 'manual',
        signal: AbortSignal.timeout(CONNECT_LIMIT_MS),
      })
      answer = await response.json().catch(() => ({}))
    } catch {
      throw new Error('The server cannot be reached.')
    }
    if (response.ok) return answer
    if (response.status === 401) throw new LoginRefused(answer.error ?? 'The room or password is wrong.')
    if (response.status === 426) throw new WrongVersion(answer.error ?? 'The app and the server have different versions.')
    throw new Error(`The login failed (HTTP ${response.status}).`)
  }

  #openSocket(attempt) {
    const url = this.#url('/ws/device/control')
    url.protocol = url.protocol.replace('http', 'ws')
    url.searchParams.set('protocol', PROTOCOL)
    const socket = new WebSocket(url, { headers: { Authorization: `Bearer ${this.#token}` } })
    socket.binaryType = 'arraybuffer'
    this.#socket = socket
    this.#timer = setTimeout(() => this.#backOff('The server does not answer.'), CONNECT_LIMIT_MS)
    socket.onopen = () => {
      clearTimeout(this.#timer)
      this.#lastMessageMs = Date.now()
      this.#watchdog = setInterval(() => {
        if (Date.now() - this.#lastMessageMs > SILENCE_LIMIT_MS) this.#backOff('The connection to the server was lost.')
      }, 1_000)
      this.#setStatus('Online')
      this.#onOpen()
    }
    socket.onmessage = ({ data }) => {
      this.#lastMessageMs = Date.now()
      this.#failures = 0 // the first message proves token and connection
      this.#onMessage(new Uint8Array(data))
    }
    socket.onclose = ({ code, reason }) => {
      if (attempt === this.#attempt) this.#closed(code, reason)
    }
  }

  #closed(code, reason) {
    if (code === Close.REPLACED) this.#refuse("Another connection with this phone's identity replaced this one.")
    else if (code === Close.WRONG_VERSION) this.#retry(VERSION_RETRY_MS, reason || 'The versions do not fit together.')
    else {
      if (code === Close.TOKEN_INVALID || code === Close.UNKNOWN) this.#token = null
      this.#backOff(reason || 'The connection to the server was lost.')
    }
  }

  /** Waits between half and all of a time that doubles with each failure. */
  #backOff(reason) {
    const ceiling = Math.min(MAX_RETRY_MS, MIN_RETRY_MS * 2 ** (this.#failures++ + 1))
    this.#retry(ceiling / 2 + (Math.random() * ceiling) / 2, reason)
  }

  #retry(delayMs, reason) {
    this.#drop()
    this.#setStatus(`Not connected: ${reason}`)
    this.#timer = setTimeout(() => this.#connect(), delayMs)
  }

  #refuse(reason) {
    this.#drop()
    this.#setStatus(`Refused: ${reason}`)
    this.#onRefused(reason)
  }

  /** Ends the current attempt. The new number makes its late events count for nothing. */
  #drop() {
    this.#attempt++
    clearTimeout(this.#timer)
    clearInterval(this.#watchdog)
    const socket = this.#socket
    this.#socket = null
    if (!socket) return
    const wasOpen = socket.readyState === WebSocket.OPEN || socket.readyState === WebSocket.CLOSING
    socket.onopen = socket.onmessage = socket.onclose = null
    socket.close()
    if (wasOpen) this.#onClose()
  }

  /** The address may have a path in front, when a proxy puts the server there. */
  #url(path) {
    const { server } = this.#config
    return new URL(server.pathname.replace(/\/$/, '') + path, server)
  }

  #setStatus(status) {
    if (status !== this.#status) log('connection', status)
    this.#status = status
  }
}
