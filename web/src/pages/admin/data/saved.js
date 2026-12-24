import { api } from '../../../api.js'
import { readSaved } from '../../../core/browse.js'

/** What the ground station saved: `what` is folder, contacts, conversations, messages or notifications. */
export const loadSaved = async (browseId, what, args) => readSaved(await api('/api/admin/browse/saved', { browseId, what, ...args }))

/** The page after `last`, the oldest entry that is known. */
export const olderThan = (last) => ({ beforeAt: Number(last.atMs), beforeId: Number(last.id) })
