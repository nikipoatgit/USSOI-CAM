import { fromBinary } from '@bufbuild/protobuf'
import { BrowseAccess_State as Access, BrowseReplySchema } from '../gen/ussoi/v1/ussoi_pb.js'

export const isReady = (state) => state === Access.READY

/** The field of a reply that holds its entries. */
const ENTRIES = { folder: 'entries', conversations: 'conversations', messages: 'messages', notifications: 'notifications', contacts: 'contacts' }

export const entriesOf = ({ case: kind, value }) => value?.[ENTRIES[kind]] ?? []

/** A plain loop, because a saved list has up to 8 MB and Uint8Array.from with a callback is 30 times slower. */
function fromBase64(text) {
  const binary = atob(text)
  const bytes = new Uint8Array(binary.length)
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i)
  return bytes
}

/** An answer of the ground station with saved entries. */
export function readSaved({ reply, savedAt, more, lastId = 0, lastAt = 0 }) {
  const { what, fingerprint } = fromBinary(BrowseReplySchema, fromBase64(reply))
  return { entries: entriesOf(what), fingerprint, savedAt, more, lastId: BigInt(lastId), lastAt: BigInt(lastAt) }
}

/** Messages or notifications as one list. With the same id and time the one in `winning` counts. */
export function newestFirst(entries, winning) {
  const all = new Map([...entries, ...winning].map((entry) => [`${entry.id} ${entry.atMs}`, entry]))
  return [...all.values()].sort((a, b) => Number(b.atMs - a.atMs) || Number(b.id - a.id))
}

/** Adds the new notifications of the phone, which also says which ones it still shows. */
export function withListed(known, { entries, showingIds }) {
  const showing = new Set(showingIds)
  // One that came by itself is newer than the list.
  return newestFirst(entries, known).map((note) => (note.showing && !showing.has(note.id) ? { ...note, showing: false } : note))
}

/**
 * Asks for all messages after the last saved one, part by part. The server saves them on the way.
 * `onPart(count)` returns false to stop.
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

/** Why one of Files, Messages, Notifications and Contacts cannot be shown, or null. */
export function accessProblem(name, state) {
  if (state === Access.READY) return null
  if (state === Access.NO_PERMISSION) return `Android does not allow access to ${name.toLowerCase()} yet. On the phone, open the settings of the app and allow it.`
  return `${name} are off on this phone. Turn on ${name} in the settings of the app.`
}

const names = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' })

/** Folders first, then by name. */
export const sortEntries = (entries) => entries.toSorted((a, b) => b.isFolder - a.isFolder || names.compare(a.name, b.name))

/** The way to a folder that was opened: `trail` up to it if it is already on the way, else one step more. */
export function enter(trail, { name, path }) {
  const at = trail.findIndex((step) => step.path === path)
  return at < 0 ? [...trail, { name, path }] : trail.slice(0, at + 1)
}

/** Where the arrow keys, Home and End go in a menu, or null for another key. */
export function menuStep(key, current, count) {
  if (key === 'ArrowDown') return (current + 1) % count
  if (key === 'ArrowUp') return (current - 1 + count) % count
  if (key === 'Home') return 0
  return key === 'End' ? count - 1 : null
}

export const personName = ({ name, number }) => name || number || 'Unknown'

const digits = (text) => text.replace(/[^\d+]/g, '')

/** Finds by name, e-mail address or number, whatever spaces and dashes the number has. */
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
