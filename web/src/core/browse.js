/**
 * @file Pure parts of the page with the data of a phone: reading saved lists, joining them with what is new, sorting
 *   and search.
 */

import { fromBinary } from '@bufbuild/protobuf'
import { BrowseAccess_State as Access, BrowseReplySchema } from '../gen/ussoi/v1/ussoi_pb.js'

/**
 * Whether the phone lets admins read this kind of data.
 * @param {number} state a `BrowseAccess_State`
 * @returns {boolean}
 */
export const isReady = (state) => state === Access.READY

/** The field of a reply that holds its entries. */
const ENTRIES = { folder: 'entries', conversations: 'conversations', messages: 'messages', notifications: 'notifications', contacts: 'contacts' }

/**
 * The entries of a reply, whatever kind of list it is.
 * @param {{case: string, value: object}} what the `what` field of a `BrowseReply`
 * @returns {object[]} empty for a kind without entries
 */
export const entriesOf = ({ case: kind, value }) => value?.[ENTRIES[kind]] ?? []

/** A plain loop, because a saved list has up to 8 MB and Uint8Array.from with a callback is 30 times slower. */
function fromBase64(text) {
  const binary = atob(text)
  const bytes = new Uint8Array(binary.length)
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i)
  return bytes
}

/**
 * Reads an answer of the ground station with saved entries.
 * @param {object} answer the JSON of the server. `reply` is a `BrowseReply` in base64
 * @returns {{entries: object[], fingerprint: Uint8Array, savedAt: *, more: *, lastId: bigint, lastAt: bigint}} `lastId`
 *   and `lastAt` are where syncMessages() goes on
 */
export function readSaved({ reply, savedAt, more, lastId = 0, lastAt = 0 }) {
  const { what, fingerprint } = fromBinary(BrowseReplySchema, fromBase64(reply))
  return { entries: entriesOf(what), fingerprint, savedAt, more, lastId: BigInt(lastId), lastAt: BigInt(lastAt) }
}

/**
 * Messages or notifications as one list, the newest first. With the same id and time the one in `winning` counts.
 * @param {object[]} entries
 * @param {object[]} winning
 * @returns {object[]} a new list
 */
export function newestFirst(entries, winning) {
  const all = new Map([...entries, ...winning].map((entry) => [`${entry.id} ${entry.atMs}`, entry]))
  return [...all.values()].sort((a, b) => Number(b.atMs - a.atMs) || Number(b.id - a.id))
}

/**
 * Adds the new notifications of the phone, which also says which ones it still shows.
 * @param {object[]} known the notifications the page already has
 * @param {{entries: object[], showingIds: Array}} listed the answer to `listNotifications`
 * @returns {object[]} a new list, the newest first
 */
export function withListed(known, { entries, showingIds }) {
  const showing = new Set(showingIds)
  // One that came by itself is newer than the list.
  return newestFirst(entries, known).map((note) => (note.showing && !showing.has(note.id) ? { ...note, showing: false } : note))
}

/**
 * Asks for all messages after the last saved one, part by part. The server saves them on the way.
 * @param {BrowseClient} client
 * @param {{lastId: bigint, lastAt: bigint}} last the last saved message
 * @param {(count: number) => boolean} onPart gets the number of messages so far, and returns false to stop
 * @returns {Promise<void>} rejects when a request fails
 */
export async function syncMessages(client, { lastId, lastAt }, onPart) {
  let count = 0
  for (;;) {
    const { entries, more } = await client.request('syncMessages', { afterId: lastId, afterAtMs: lastAt })
    count += entries.length
    if (!onPart(count) || !more || !entries.length) return
    lastId = entries.at(-1).id
    lastAt = entries.at(-1).atMs
  }
}

/**
 * Why one of Files, Messages, Notifications and Contacts cannot be shown.
 * @param {string} name the name of the tab, for example `Files`
 * @param {number} state a `BrowseAccess_State`
 * @returns {string | null} text for the admin, or null when it can be shown
 */
export function accessProblem(name, state) {
  if (state === Access.READY) return null
  if (state === Access.NO_PERMISSION) return `Android does not allow access to ${name.toLowerCase()} yet. On the phone, open the settings of the app and allow it.`
  return `${name} are off on this phone. Turn on ${name} in the settings of the app.`
}

/** Compares names as people do: "2" before "10", and capitals do not matter. */
const names = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' })

/**
 * Folders first, then by name.
 * @param {object[]} entries entries of a folder
 * @returns {object[]} a new list
 */
export const sortEntries = (entries) => entries.toSorted((a, b) => b.isFolder - a.isFolder || names.compare(a.name, b.name))

/**
 * The way to a folder that was opened: `trail` up to it if it is already on the way, else one step more.
 * @param {{name: string, path: string}[]} trail from the first folder to the current one
 * @param {{name: string, path: string}} folder
 * @returns {{name: string, path: string}[]} a new list
 */
export function enter(trail, { name, path }) {
  const at = trail.findIndex((step) => step.path === path)
  return at < 0 ? [...trail, { name, path }] : trail.slice(0, at + 1)
}

/**
 * Where the arrow keys, Home and End go in a menu. The arrows go around at both ends.
 * @param {string} key the `key` of a keyboard event
 * @param {number} current index of the item with the focus
 * @param {number} count number of items
 * @returns {number | null} index of the next item, or null for another key
 */
export function menuStep(key, current, count) {
  if (key === 'ArrowDown') return (current + 1) % count
  if (key === 'ArrowUp') return (current - 1 + count) % count
  if (key === 'Home') return 0
  return key === 'End' ? count - 1 : null
}

/** What to call the other person of a conversation: the name, else the number. */
export const personName = ({ name, number }) => name || number || 'Unknown'

/** Only the digits and plus signs of a number, so that numbers compare without spaces and dashes. */
const digits = (text) => text.replace(/[^\d+]/g, '')

/**
 * Finds contacts by name, e-mail address or number, whatever spaces and dashes the number has.
 * @param {object[]} contacts
 * @param {string} typed what the admin typed. Empty finds all
 * @returns {object[]}
 */
export function findContacts(contacts, typed) {
  const text = typed.trim().toLowerCase()
  if (!text) return contacts
  const number = /[a-z@]/i.test(text) ? '' : digits(text)
  return contacts.filter(
    (contact) =>
      contact.name.toLowerCase().includes(text) ||
      contact.emails.some((email) => email.toLowerCase().includes(text)) ||
      (number && contact.numbers.some((other) => digits(other).includes(number))),
  )
}
