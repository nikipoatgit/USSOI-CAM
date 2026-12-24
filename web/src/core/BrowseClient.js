import { BrowseMessageSchema } from '../gen/ussoi/v1/ussoi_pb.js'
import { entriesOf } from './browse.js'
import { fromProtoError } from './errors.js'
import { SideSocket } from './SideSocket.js'

/** The phone answers one request after the other, so this counts from its last sign of life. */
const SILENCE_LIMIT_MS = 30_000

/**
 * The browser end of a look at files, messages, notifications and contacts, used once. The snapshot
 * for useSyncExternalStore is what the phone allows, or null until it has said so.
 */
export class BrowseClient {
  #socket
  #onEnd
  #ended = null
  #nextId = 1
  #pending = new Map()
  #timer = 0
  #listeners = new Set()
  #noteListeners = new Set()
  #access = null

  constructor({ url, onEnd, createSocket }) {
    this.#onEnd = onEnd
    this.#socket = new SideSocket({
      url,
      schema: BrowseMessageSchema,
      createSocket,
      onMessage: (kind) => this.#receive(kind),
      onEnd: (text) => {
        this.#finish(text)
        this.#onEnd(text)
      },
    })
  }

  subscribe = (listener) => {
    this.#listeners.add(listener)
    return () => this.#listeners.delete(listener)
  }

  getSnapshot = () => this.#access

  /** Calls back for each new or changed one, once listNotifications was asked for. Returns how to stop that. */
  onNotification(listener) {
    this.#noteListeners.add(listener)
    return () => this.#noteListeners.delete(listener)
  }

  /**
   * Sends one request, for example `request('listFolder', { path })`. Gives `{entries, more, unchanged,
   * showingIds}` once the last reply is there, or fails with text for the operator. `known` is the fingerprint of the
   * saved list: if it still fits, the answer is `unchanged` and has no entries.
   */
  request(what, value = {}, known = undefined) {
    if (this.#ended) return Promise.reject(new Error(this.#ended))
    const id = this.#nextId++
    return new Promise((resolve, reject) => {
      this.#pending.set(id, { entries: [], resolve, reject })
      this.#socket.send('request', { id, known, what: { case: what, value } })
      this.#watchSilence()
    })
  }

  close() {
    this.#finish('Closed.')
    this.#socket.close()
  }

  #receive(kind) {
    this.#watchSilence()
    if (kind.case === 'reply') this.#onReply(kind.value)
    else if (kind.case === 'notification') this.#noteListeners.forEach((listener) => listener(kind.value))
    else if (kind.case === 'access') {
      this.#access = kind.value
      this.#listeners.forEach((listener) => listener())
    }
  }

  #onReply({ id, last, what, unchanged }) {
    const waiting = this.#pending.get(id)
    if (!waiting) return
    if (what.case === 'error') {
      this.#pending.delete(id)
      waiting.reject(fromProtoError(what.value))
      return
    }
    for (const entry of entriesOf(what)) waiting.entries.push(entry)
    if (!last) return
    this.#pending.delete(id)
    waiting.resolve({ entries: waiting.entries, more: what.value?.more ?? false, unchanged, showingIds: what.value?.showingIds ?? [] })
  }

  #watchSilence() {
    clearTimeout(this.#timer)
    this.#timer = setTimeout(() => this.#failPending('The phone did not answer. Try again.'), SILENCE_LIMIT_MS)
  }

  #failPending(text) {
    const waiting = [...this.#pending.values()]
    this.#pending.clear()
    for (const { reject } of waiting) reject(new Error(text))
  }

  #finish(text) {
    this.#ended = text
    clearTimeout(this.#timer)
    this.#failPending(text)
  }
}
