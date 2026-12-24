import { BrowseAccess_State as Access } from '../gen/ussoi/v1/ussoi_pb.js'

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
