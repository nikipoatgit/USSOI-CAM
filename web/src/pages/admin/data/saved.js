import { api } from '../../../api.js'
import { readSaved } from '../../../core/browse.js'

const asking = new Map()

/**
 * What the ground station saved: `what` is folder, contacts, conversations, messages or notifications.
 * Parts of the page that ask for the same at the same moment share one answer; a later call always asks again.
 */
export function loadSaved(browseId, what, args) {
  const body = { browseId, what, ...args }
  const key = JSON.stringify(body)
  if (!asking.has(key)) {
    asking.set(key, api('/api/admin/browse/saved', body).then(readSaved))
    queueMicrotask(() => asking.delete(key))
  }
  return asking.get(key)
}

/** The page after `last`, the oldest entry that is known. */
export const olderThan = (last) => ({ beforeAt: Number(last.atMs), beforeId: Number(last.id) })
