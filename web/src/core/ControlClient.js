import { create, fromBinary, toBinary } from '@bufbuild/protobuf'
import { EnvelopeSchema, ErrorCode } from '../gen/ussoi/v1/ussoi_pb.js'
import { OperatorError, fromProtoError } from './errors.js'
import { log } from './log.js'
import { StateMachine } from './StateMachine.js'

/** Version of the messages, as in proto/version.properties. The server takes only its own from a page. */
export const PROTOCOL_VERSION = 3

/** States of the control connection. */
export const Link = Object.freeze({
  STOPPED: 'STOPPED',
  CONNECTING: 'CONNECTING', // until ServerHello
  READY: 'READY',
  WAITING_RETRY: 'WAITING_RETRY',
  ENDED: 'ENDED', // the server said not to come back; endReason tells why
})

const TRANSITIONS = {
  STOPPED: { START: Link.CONNECTING },
  CONNECTING: { HELLO: Link.READY, LOST: Link.WAITING_RETRY, REFUSED: Link.ENDED, STOP: Link.STOPPED },
  READY: { LOST: Link.WAITING_RETRY, REFUSED: Link.ENDED, STOP: Link.STOPPED },
  WAITING_RETRY: { RETRY: Link.CONNECTING, STOP: Link.STOPPED },
  ENDED: { START: Link.CONNECTING, STOP: Link.STOPPED },
}

/** Close codes after which the page must not reconnect by itself, see proto/README.md. */
export const CloseCode = Object.freeze({
  SIGNED_OUT: 4401,
  UNKNOWN_DEVICE: 4404,
  REPLACED: 4409,
  WRONG_VERSION: 4426,
})

/** What the operator reads after each final close code. */
const FINAL_CLOSE = {
  [CloseCode.SIGNED_OUT]: 'Your session has ended. Sign in again.',
  [CloseCode.UNKNOWN_DEVICE]: 'The ground station does not know this device.',
  [CloseCode.REPLACED]: 'This page was replaced by a newer connection.',
  [CloseCode.WRONG_VERSION]: 'This page and the ground station have different versions. Reload the page.',
}

const COMPONENT = 'control'
/** Longer than the 10 s in which the server answers every request. */
const REQUEST_TIMEOUT_MS = 12_000
const HELLO_TIMEOUT_MS = 10_000
/** After this long without a message the link is tested, see #expectTraffic(). */
const SILENCE_LIMIT_MS = 15_000
/** The longest wait before the first retry. It doubles with each failure up to RETRY_MAX_MS. */
const RETRY_MIN_MS = 500
const RETRY_MAX_MS = 10_000

// crypto.randomUUID is missing on plain-HTTP pages, which are allowed on a LAN.
function newRequestId() {
  return Array.from(crypto.getRandomValues(new Uint8Array(8)), (b) => b.toString(16).padStart(2, '0')).join('')
}

/**
 * The browser end of the control socket: connects, reconnects with backoff, and matches
 * responses to requests. Pushed envelopes go to `onMessage(body)`.
 *
 * A DeviceModel owns it. One client serves one phone and can be started again after stop() or `ENDED`.
 */
export class ControlClient {
  /**
   * @param {object} options
   * @param {string} options.url address of `/ws/browser/control` with the `deviceId`
   * @param {(body: {case: string, value: *}) => void} options.onMessage gets every message that is not a response
   * @param {(state: string) => void} options.onState gets the new Link state after each change
   * @param {(url: string) => WebSocket} [options.createSocket] replaces the real socket in tests
   */
  constructor({ url, onMessage, onState, createSocket = (u) => new WebSocket(u) }) {
    this.url = url
    this.onMessage = onMessage
    this.onState = onState
    this.createSocket = createSocket
    this.machine = new StateMachine(COMPONENT, Link.STOPPED, TRANSITIONS)
    this.endReason = null // text for the operator, only while ENDED
    this.endCode = 0 // the close code that belongs to it
    this.pending = new Map() // request id to { command, resolve, reject, timer }
    this.socket = null
    this.timer = null // one at a time: greeting, silence or retry
    this.attempts = 0 // tries since the last greeting
  }

  /** @returns {string} one of Link */
  get state() {
    return this.machine.state
  }

  /** Connects. Does nothing unless the state is `STOPPED` or `ENDED`. */
  start() {
    if (this.#fire('START')) this.#connect()
  }

  /** Closes the socket, rejects all open requests and ends the retries. */
  stop() {
    if (this.#fire('STOP')) this.#dropSocket('This page closed the connection.')
  }

  /**
   * Sends one command and waits for its response.
   * @param {string} command the case name in the proto, for example `startStream`
   * @param {object} [value] the fields of the command
   * @returns {Promise<object>} the response's `deviceInfo` or `ok` message. Rejects with an OperatorError, also when the
   *   link is not ready or breaks
   */
  request(command, value = {}) {
    if (this.state !== Link.READY) {
      return Promise.reject(new OperatorError(ErrorCode.UNSPECIFIED, 'Not connected to the ground station.'))
    }
    const requestId = newRequestId()
    log('info', COMPONENT, `request ${command}`, requestId)
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.#settle(requestId, (p) => p.reject(new OperatorError(ErrorCode.TIMEOUT, 'The ground station did not answer in time.', requestId)))
        // The server answers every request within 10 s, so silence means the link is dead.
        this.#lost('request timed out')
      }, REQUEST_TIMEOUT_MS)
      this.pending.set(requestId, { command, resolve, reject, timer })
      this.#send({ requestId, body: { case: 'request', value: { command: { case: command, value } } } })
    })
  }

  /**
   * Sends an SDP or an ICE candidate to the phone. There is no answer to wait for.
   * @param {'offerSdp' | 'answerSdp' | 'iceCandidate'} payloadCase the case name in the proto
   * @param {string | object} value the SDP, or the fields of the candidate
   * @returns {boolean} false when the link is down, and then nothing is sent
   */
  signal(payloadCase, value) {
    if (this.state !== Link.READY) return false
    this.#send({ body: { case: 'signal', value: { payload: { case: payloadCase, value } } } })
    return true
  }

  #send(envelope) {
    this.socket.send(toBinary(EnvelopeSchema, create(EnvelopeSchema, { protocolVersion: PROTOCOL_VERSION, ...envelope })))
  }

  #fire(event, reason) {
    if (!this.machine.fire(event, reason)) return false
    this.onState(this.state)
    return true
  }

  #connect() {
    this.endReason = null
    this.endCode = 0
    const socket = this.createSocket(this.url)
    socket.binaryType = 'arraybuffer'
    this.socket = socket
    this.timer = setTimeout(() => this.#lost('no greeting from the server'), HELLO_TIMEOUT_MS)
    socket.onmessage = (event) => this.#receive(event.data)
    socket.onclose = (event) => {
      if (FINAL_CLOSE[event.code]) this.#refuse(event.code)
      else this.#lost(`socket closed, code ${event.code}`)
    }
  }

  /**
   * A dead path gives no close event as long as nothing is sent, and pages cannot see WebSocket pings.
   * So a silent link is tested with a request that everyone may send and that is always answered.
   */
  #expectTraffic() {
    clearTimeout(this.timer)
    this.timer = setTimeout(() => this.request('getDeviceInfo').catch(() => {}), SILENCE_LIMIT_MS)
  }

  #receive(data) {
    if (this.state === Link.READY) this.#expectTraffic()
    let envelope
    try {
      envelope = fromBinary(EnvelopeSchema, new Uint8Array(data))
    } catch {
      log('error', COMPONENT, 'dropped a message that is not a valid envelope')
      return
    }
    const { body, requestId } = envelope
    // Only the greeting counts: messages of a phone carry the version of its app, which may be older.
    if (body.case === 'serverHello' && envelope.protocolVersion !== PROTOCOL_VERSION) {
      this.#refuse(CloseCode.WRONG_VERSION)
      return
    }
    if (body.case === 'response') {
      this.#settle(requestId, (p) => this.#answer(p, body.value.result, requestId))
      return
    }
    if (body.case === 'serverHello' && this.state === Link.CONNECTING) {
      this.attempts = 0
      // Deliver the greeting first, so READY listeners already see its contents.
      this.onMessage(body)
      this.#fire('HELLO')
      this.#expectTraffic()
      return
    }
    if (body.case) this.onMessage(body)
  }

  #answer(pending, result, requestId) {
    if (result.case === 'ok' || result.case === 'deviceInfo') pending.resolve(result.value)
    else {
      const error = result.case === 'error'
        ? fromProtoError(result.value, requestId)
        : new OperatorError(ErrorCode.INTERNAL, 'The answer could not be understood.', requestId)
      log('warn', COMPONENT, `${pending.command} failed: ${error.message}`, requestId)
      pending.reject(error)
    }
  }

  /** Ends one open request through `finish(pending)`. Does nothing if it has already ended. */
  #settle(requestId, finish) {
    const pending = this.pending.get(requestId)
    if (!pending) return
    this.pending.delete(requestId)
    clearTimeout(pending.timer)
    finish(pending)
  }

  /** The server said not to come back: closes without a retry and keeps the reason. */
  #refuse(code) {
    this.endReason = FINAL_CLOSE[code]
    this.endCode = code
    this.#dropSocket(this.endReason)
    this.#fire('REFUSED', `code ${code}`)
  }

  /**
   * Closes a connection that broke and plans the next try. The wait is partly random, so that not all pages come back
   * at the same moment.
   */
  #lost(reason) {
    if (this.state !== Link.CONNECTING && this.state !== Link.READY) return
    this.#dropSocket('The connection to the ground station was lost.')
    this.#fire('LOST', reason)
    const ceiling = Math.min(RETRY_MAX_MS, RETRY_MIN_MS * 2 ** this.attempts++)
    this.timer = setTimeout(() => {
      this.#fire('RETRY')
      this.#connect()
    }, ceiling * (0.5 + Math.random() / 2))
  }

  /** Lets go of the socket and the timer, and rejects all open requests with this reason. */
  #dropSocket(reason) {
    clearTimeout(this.timer)
    const socket = this.socket
    this.socket = null
    if (socket) {
      socket.onmessage = null
      socket.onclose = null
      socket.close()
    }
    for (const requestId of [...this.pending.keys()]) {
      this.#settle(requestId, (p) => p.reject(new OperatorError(ErrorCode.UNSPECIFIED, reason, requestId)))
    }
  }
}
