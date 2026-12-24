import { BrowseAccess_State as Access, BrowseMessageSchema } from '../gen/ussoi/v1/ussoi_pb.js'
import { fromProtoError } from './errors.js'
import { SideSocket } from './SideSocket.js'

/** The phone answers one request after the other, so this counts from its last sign of life. */
const SILENCE_LIMIT_MS = 30_000
/** As many as the phone keeps. */
export const MAX_NOTIFICATIONS = 300

/** The field of a reply that holds its entries. */
const ENTRIES = { folder: 'entries', conversations: 'conversations', messages: 'messages', notifications: 'notifications', contacts: 'contacts' }

/**
 * The browser end of a look at files, messages, notifications and contacts, used once. The snapshot
 * `{access, notifications}` is for useSyncExternalStore; `access` is null until the phone has sent it.
 */
export class BrowseClient {
  #socket
  #onEnd
  #ended = null
  #nextId = 1
  #pending = new Map()
  #timer = 0
  #watching = null
  #notifications = new Map()
  #listeners = new Set()
  #snapshot = { access: null, notifications: [] }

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

  getSnapshot = () => this.#snapshot

  /**
   * Sends one request, for example `request('listFolder', { path })`. Gives `{entries, more}` once the last reply is
   * there, or fails with text for the operator.
   */
  request(what, value = {}) {
    if (this.#ended) return Promise.reject(new Error(this.#ended))
    const id = this.#nextId++
    return new Promise((resolve, reject) => {
      this.#pending.set(id, { entries: [], resolve, reject })
      this.#socket.send('request', { id, what: { case: what, value } })
      this.#watchSilence()
    })
  }

  /** Fills `notifications` in the snapshot and keeps them up to date. Asks the phone only once. */
  watchNotifications() {
    this.#watching ??= this.#loadNotifications()
    return this.#watching
  }

  close() {
    this.#finish('Closed.')
    this.#socket.close()
  }

  async #loadNotifications() {
    try {
      const { entries } = await this.request('listNotifications')
      // One that changed meanwhile has already arrived by itself and is newer than the one in the list.
      for (const entry of entries) if (!this.#notifications.has(entry.id)) this.#notifications.set(entry.id, entry)
      this.#publishNotifications()
    } catch (error) {
      this.#watching = null
      throw error
    }
  }

  #receive(kind) {
    this.#watchSilence()
    if (kind.case === 'reply') this.#onReply(kind.value)
    else if (kind.case === 'access') this.#onAccess(kind.value)
    else if (kind.case === 'notification') {
      this.#notifications.set(kind.value.id, kind.value)
      this.#publishNotifications()
    }
  }

  #onReply({ id, last, what }) {
    const waiting = this.#pending.get(id)
    if (!waiting) return
    if (what.case === 'error') {
      this.#pending.delete(id)
      waiting.reject(fromProtoError(what.value))
      return
    }
    for (const entry of what.value?.[ENTRIES[what.case]] ?? []) waiting.entries.push(entry)
    if (!last) return
    this.#pending.delete(id)
    waiting.resolve({ entries: waiting.entries, more: what.value?.more ?? false })
  }

  #onAccess(access) {
    // The phone deletes them when they are turned off.
    if (access.notifications !== Access.READY) {
      this.#watching = null
      this.#notifications.clear()
      this.#publish({ access, notifications: [] })
    } else this.#publish({ access })
  }

  #publishNotifications() {
    const newestFirst = [...this.#notifications.values()].sort((a, b) => Number(b.atMs - a.atMs) || Number(b.id - a.id))
    for (const { id } of newestFirst.splice(MAX_NOTIFICATIONS)) this.#notifications.delete(id)
    this.#publish({ notifications: newestFirst })
  }

  #publish(change) {
    this.#snapshot = { ...this.#snapshot, ...change }
    for (const listener of this.#listeners) listener()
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
