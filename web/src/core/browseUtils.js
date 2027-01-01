/**
 * @file Pure parts of the page with the data of a phone: reading saved lists, joining them with what is new, sorting
 *   and search.
 */

import { fromBinary } from '@bufbuild/protobuf'
import { BrowseAccess_State as Access, BrowseResponseSchema, Call_Type as CallType } from '../gen/ussoi/v1/ussoi_pb.js'
import { openSaved } from './FrameCipher.js'

/**
 * Whether the phone lets admins read this kind of data.
 * @param {number} state a `BrowseAccess_State`
 * @returns {boolean}
 */
export const isReady = (state) => state === Access.READY

/** The field of a response that holds its entries. */
const ENTRIES = { folder: 'entries', conversations: 'conversations', messages: 'messages', calls: 'calls', notifications: 'notifications', contacts: 'contacts' }

/**
 * The entries of a response, whatever kind of list it is.
 * @param {{case: string, value: object}} result the `result` field of a `BrowseResponse`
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
 * @param {object} answer the JSON of the server. `response` is an encrypted `BrowseResponse` in base64
 * @param {Uint8Array} key the key of the visit
 * @returns {{entries: object[], fingerprint: Uint8Array, savedAt: *, hasMore: *, lastId: bigint, lastTimestamp: bigint}}
 *   `lastId` and `lastTimestamp` are where syncNew() goes on
 */
export function parseSavedData({ response, savedAt, hasMore, lastId = 0, lastTimestamp = 0 }, key) {
  const { result, fingerprint } = fromBinary(BrowseResponseSchema, openSaved(key, fromBase64(response)))
  const last = { lastId: BigInt(lastId), lastTimestamp: BigInt(lastTimestamp) }
  return { entries: entriesOf(result), fingerprint, savedAt, hasMore, ...last }
}

/**
 * Messages, calls or notifications as one list, the newest first. With the same id and time the one in `winning` counts.
 * @param {object[]} entries
 * @param {object[]} winning
 * @returns {object[]} a new list
 */
export function mergeNewestFirst(entries, winning) {
  const all = new Map([...entries, ...winning].map((entry) => [`${entry.id} ${entry.timestampMs}`, entry]))
  return [...all.values()].sort((a, b) => Number(b.timestampMs - a.timestampMs) || Number(b.id - a.id))
}

/**
 * Adds the new notifications of the phone, which also says which ones it still shows.
 * @param {object[]} known the notifications the page already has
 * @param {{entries: object[], activeIds: Array}} listed the answer to `listNotifications`
 * @returns {object[]} a new list, the newest first
 */
export function mergeListedNotifications(known, { entries, activeIds }) {
  const active = new Set(activeIds)
  // One that came by itself is newer than the list.
  return mergeNewestFirst(entries, known).map((note) => (note.isActive && !active.has(note.id) ? { ...note, isActive: false } : note))
}

/**
 * Asks for all messages or calls after the last saved one, part by part. The server saves them on the way.
 * @param {BrowseClient} client
 * @param {('syncMessages'|'syncCalls')} request
 * @param {{lastId: bigint, lastTimestamp: bigint}} last the last saved one
 * @param {(count: number) => boolean} onPart gets their number so far, and returns false to stop
 * @returns {Promise<void>} rejects when a request fails
 */
export async function syncNew(client, request, { lastId, lastTimestamp }, onPart) {
  let count = 0
  for (;;) {
    const { entries, hasMore } = await client.request(request, { afterId: lastId, afterTimestampMs: lastTimestamp })
    count += entries.length
    if (!onPart(count) || !hasMore || !entries.length) return
    lastId = entries.at(-1).id
    lastTimestamp = entries.at(-1).timestampMs
  }
}

/**
 * Why one of Files, Messages, Calls, Notifications and Contacts cannot be shown.
 * @param {string} name the name of the tab, for example `Files`
 * @param {number} state a `BrowseAccess_State`
 * @returns {string | null} text for the admin, or null when it can be shown
 */
export function accessProblem(name, state) {
  if (state === Access.READY) return null
  if (!state) return `This version of the phone app cannot show ${name.toLowerCase()}. Update the app.`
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
export function enterFolder(trail, { name, path }) {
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
export function nextMenuIndex(key, current, count) {
  if (key === 'ArrowDown') return (current + 1) % count
  if (key === 'ArrowUp') return (current - 1 + count) % count
  if (key === 'Home') return 0
  return key === 'End' ? count - 1 : null
}

const CALL_WORDS = {
  [CallType.INCOMING]: 'Received',
  [CallType.MISSED]: 'Missed',
  [CallType.REJECTED]: 'Declined',
  [CallType.BLOCKED]: 'Blocked',
  [CallType.VOICEMAIL]: 'Voicemail',
  [CallType.ANSWERED_ELSEWHERE]: 'Answered on another device',
}

/**
 * What happened with a call, as a word.
 * @param {{type: number, durationS: number}} call
 * @returns {string}
 */
export function callWord({ type, durationS }) {
  if (type === CallType.OUTGOING) return durationS ? 'Made' : 'Made, not answered'
  return CALL_WORDS[type] ?? 'Call'
}

/** What to call the other person of a conversation or call: the name, else the number. */
export const participantName = ({ name, phoneNumber }) => name || phoneNumber || 'Unknown'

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
      (number && contact.phoneNumbers.some((other) => digits(other).includes(number))),
  )
}
