import { useCallback, useEffect, useState } from 'react'
import { loadSavedData } from './savedData.js'

/**
 * One list: first as it was saved, then from the phone if its connection is there. It is asked for again on `reload()`
 * and when the folder changes.
 *
 * @param {{browseSessionId: string, live: ?object}} data `live` is the connection to the phone, or null
 * @param {string} type name of the saved list, as in `loadSavedData`
 * @param {string} request name of the request to the phone, for example `listFolder`
 * @param {string} [path] the folder, for lists of files only
 * @returns {{entries: ?object[], error: ?string, savedAt: number, reload: function(): void, round: number}} `entries`
 *   is null until something is known; `savedAt` is 0 if nothing was saved; `round` counts the reloads
 */
export function useBrowseList({ browseSessionId, live }, type, request, path) {
  const [result, setResult] = useState({ path: null })
  const [round, setRound] = useState(0)
  useEffect(() => {
    let current = true
    const show = (change) => current && setResult((old) => ({ ...(old.path === path ? old : { path, entries: null, savedAt: 0 }), error: null, ...change }))
    const load = async () => {
      const saved = await loadSavedData(browseSessionId, type, { path })
      if (saved.savedAt || !live) show({ entries: saved.entries, savedAt: saved.savedAt })
      if (!live || !current) return
      const fresh = await live.request(request, path === undefined ? {} : { path }, saved.fingerprint)
      if (fresh.unchanged) return
      // The server adds the conversations that were deleted on the phone.
      const { entries } = type === 'conversations' ? await loadSavedData(browseSessionId, type) : fresh
      show({ entries })
    }
    load().catch((error) => show({ error: error.message }))
    return () => {
      current = false
    }
  }, [browseSessionId, live, type, request, path, round])
  const reload = useCallback(() => setRound((n) => n + 1), [])
  const fits = result.path === (path ?? result.path)
  return { entries: (fits && result.entries) || null, error: fits ? result.error : null, savedAt: fits ? result.savedAt : 0, reload, round }
}
