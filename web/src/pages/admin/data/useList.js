import { useCallback, useEffect, useState } from 'react'
import { loadSaved } from './saved.js'

/**
 * One list: first as it was saved, then from the phone if `live`, its connection, is there. Asked for again on reload()
 * and when `path`, the folder, changes. `entries` is null until something is known, `savedAt` is 0 if nothing was saved.
 */
export function useList({ browseId, live }, what, request, path) {
  const [result, setResult] = useState({ path: null })
  const [round, setRound] = useState(0)
  useEffect(() => {
    let current = true
    const show = (change) => current && setResult((old) => ({ ...(old.path === path ? old : { path, entries: null, savedAt: 0 }), error: null, ...change }))
    const load = async () => {
      const saved = await loadSaved(browseId, what, { path })
      if (saved.savedAt || !live) show({ entries: saved.entries, savedAt: saved.savedAt })
      if (!live || !current) return
      const fresh = await live.request(request, path === undefined ? {} : { path }, saved.fingerprint)
      if (fresh.unchanged) return
      // The server adds the conversations that were deleted on the phone.
      const { entries } = what === 'conversations' ? await loadSaved(browseId, what) : fresh
      show({ entries })
    }
    load().catch((error) => show({ error: error.message }))
    return () => {
      current = false
    }
  }, [browseId, live, what, request, path, round])
  const reload = useCallback(() => setRound((n) => n + 1), [])
  const fits = result.path === (path ?? result.path)
  return { entries: (fits && result.entries) || null, error: fits ? result.error : null, savedAt: fits ? result.savedAt : 0, reload, round }
}
