import { api } from '../../../api.js'
import { readSaved } from '../../../core/browse.js'

/** Answers that are on their way, by request. An entry lasts only until the code that is running has finished. */
const asking = new Map()

/**
 * Reads what the ground station saved from a phone. Parts of the page that ask for the same at the same moment share
 * one answer; a later call always asks again.
 *
 * @param {string} browseId id of the visit
 * @param {('folder'|'contacts'|'conversations'|'messages'|'notifications')} what
 * @param {object} [args] `path` of a folder, `conversationId` of messages, and `olderThan(...)` for the next page
 * @returns {Promise<object>} `{ entries, fingerprint, savedAt, more, lastId, lastAt }`. `savedAt` is 0 if nothing was
 *   saved. `more` means there are older entries. `lastId` and `lastAt` (bigint) belong to the newest saved entry.
 * @throws {ApiError} with text for the admin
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

/** The arguments of `loadSaved` for the page after `last`, the oldest entry that is known. */
export const olderThan = (last) => ({ beforeAt: Number(last.atMs), beforeId: Number(last.id) })
