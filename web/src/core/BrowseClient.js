import { BrowseMessageSchema } from '../gen/ussoi/v1/ussoi_pb.js'
import { entriesOf } from './browseUtils.js'
import { fromProtoError } from './errors.js'
import { FrameCipher } from './FrameCipher.js'
import { MessageSocket } from './MessageSocket.js'

/** The phone answers one request after the other, so this counts from its last sign of life. */
const SILENCE_LIMIT_MS = 30_000

/**
 * The browser end of a look at files, messages, calls, notifications and contacts, used once. The
 * snapshot for useSyncExternalStore is what the phone allows, or null until it has said so.
 */
export class BrowseClient {
  #socket
  #onEnd
  #ended = null
  #nextId = 1
  #pending = new Map()
  #timer = 0
  #listeners = new Set()
  #notificationListeners = new Set()
  #access = null

  /**
   * Opens the socket at once.
   * @param {object} options
   * @param {string} options.url address of the browse socket, with its `browseSessionId`
   * @param {Uint8Array} options.key the key of the visit. It may be used for one client only
   * @param {(text: string) => void} options.onEnd called once with why the connection ended, unless close() was called
   * @param {(url: string) => WebSocket} [options.createSocket] replaces the real socket in tests
   */
  constructor({ url, key, onEnd, createSocket }) {
    this.#onEnd = onEnd
    this.#socket = new MessageSocket({
      url,
      schema: BrowseMessageSchema,
      cipher: new FrameCipher(key),
      createSocket,
      onMessage: (payload) => this.#receive(payload),
      onEnd: (text) => {
        this.#finish(text)
        this.#onEnd(text)
      },
    })
  }

  /**
   * For useSyncExternalStore: calls back when the access changes.
   * @param {() => void} listener
   * @returns {() => void} removes the listener
   */
  subscribe = (listener) => {
    this.#listeners.add(listener)
    return () => this.#listeners.delete(listener)
  }

  /** @returns {object | null} the last `BrowseAccess` message of the phone, or null before the first one */
  getSnapshot = () => this.#access

  /**
   * Calls back for each new or changed notification, once `listNotifications` was requested.
   * @param {(notification: object) => void} listener
   * @returns {() => void} removes the listener
   */
  onNotification(listener) {
    this.#notificationListeners.add(listener)
    return () => this.#notificationListeners.delete(listener)
  }

  /**
   * Sends one request, for example `request('listFolder', { path })`, and collects all parts of its response.
   * @param {string} query the case name of the request in the proto
   * @param {object} [value] the fields of that case
   * @param {Uint8Array} [knownFingerprint] the fingerprint of the saved list. If it still fits, the answer is
   *   `unchanged` and has no entries
   * @returns {Promise<{entries: object[], hasMore: boolean, unchanged: boolean, activeIds: Array}>} settles with
   *   the last part of the response. Rejects with an Error whose text is for the operator
   */
  request(query, value = {}, knownFingerprint = undefined) {
    if (this.#ended) return Promise.reject(new Error(this.#ended))
    const id = this.#nextId++
    return new Promise((resolve, reject) => {
      this.#pending.set(id, { entries: [], resolve, reject })
      this.#socket.send('request', { id, knownFingerprint, query: { case: query, value } })
      this.#watchSilence()
    })
  }

  /** Closes the socket and rejects every open request. `onEnd` is not called. */
  close() {
    this.#finish('Closed.')
    this.#socket.close()
  }

  #receive(payload) {
    this.#watchSilence()
    if (payload.case === 'response') this.#onResponse(payload.value)
    else if (payload.case === 'notification') this.#notificationListeners.forEach((listener) => listener(payload.value))
    else if (payload.case === 'access') {
      this.#access = payload.value
      this.#listeners.forEach((listener) => listener())
    }
  }

  #onResponse({ id, isLast, result, unchanged }) {
    const waiting = this.#pending.get(id)
    if (!waiting) return
    if (result.case === 'error') {
      this.#pending.delete(id)
      waiting.reject(fromProtoError(result.value))
      return
    }
    for (const entry of entriesOf(result)) waiting.entries.push(entry)
    if (!isLast) return
    this.#pending.delete(id)
    const { hasMore = false, activeIds = [] } = result.value ?? {}
    waiting.resolve({ entries: waiting.entries, hasMore, unchanged, activeIds })
  }

  /** Starts the time limit again. Every request sent and every message received counts as a sign of life. */
  #watchSilence() {
    clearTimeout(this.#timer)
    this.#timer = setTimeout(() => this.#failPending('The phone did not answer. Try again.'), SILENCE_LIMIT_MS)
  }

  #failPending(text) {
    const waiting = [...this.#pending.values()]
    this.#pending.clear()
    for (const { reject } of waiting) reject(new Error(text))
  }

  /** Rejects all open requests, and every later one, with this text. */
  #finish(text) {
    this.#ended = text
    clearTimeout(this.#timer)
    this.#failPending(text)
  }
}
