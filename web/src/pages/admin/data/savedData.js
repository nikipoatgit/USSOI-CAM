import { api } from '../../../api.js'
import { parseSavedData } from '../../../core/browseUtils.js'

/** Answers that are on their way, by request. An entry lasts only until the code that is running has finished. */
const asking = new Map()

/**
 * Reads what the ground station saved from a phone. Parts of the page that ask for the same at the same moment share
 * one answer; a later call always asks again.
 *
 * @param {{{browseSessionId: string, key: Uint8Array}}} visit its id, and the key that opens the answers
 * @param {('folder'|'contacts'|'conversations'|'messages'|'calls'|'notifications')} type
 * @param {object} [args] `path` of a folder, `conversationId` of messages, and `olderThan(...)` for the next page
 * @returns {Promise<object>} `{ entries, fingerprint, savedAt, hasMore, lastId, lastTimestamp }`. `savedAt` is 0 if
 *   nothing was saved. `hasMore` means there are older entries. `lastId` and `lastTimestamp` (bigint) belong to the
 *   newest saved entry.
 * @throws {ApiError} with text for the admin
 */
export function loadSavedData({ browseSessionId, key: visitKey }, type, args) {
  const body = { browseSessionId, type, ...args }
  const key = JSON.stringify(body)
  if (!asking.has(key)) {
    asking.set(key, api('/api/admin/browse/saved-data', body).then((answer) => parseSavedData(answer, visitKey)))
    queueMicrotask(() => asking.delete(key))
  }
  return asking.get(key)
}

/** The arguments of `loadSavedData` for the page after `last`, the oldest entry that is known. */
export const olderThan = (last) => ({ beforeTimestamp: Number(last.timestampMs), beforeId: Number(last.id) })
