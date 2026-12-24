import { useCallback, useEffect, useState } from 'react'

/**
 * One list of the phone, asked for again on reload() and when `key`, the one value of the request, changes.
 * `entries` is null until the first answer for this key.
 */
export function useList(client, what, field, key) {
  const [result, setResult] = useState({ key: null, entries: null, error: null })
  const [round, setRound] = useState(0)
  useEffect(() => {
    let current = true
    const show = (change) => current && setResult({ key, entries: null, error: null, ...change })
    client.request(what, field ? { [field]: key } : {}).then(
      ({ entries }) => show({ entries }),
      (error) => show({ error: error.message }),
    )
    return () => {
      current = false
    }
  }, [client, what, field, key, round])
  const reload = useCallback(() => setRound((n) => n + 1), [])
  const fits = result.key === key
  return { entries: fits ? result.entries : null, error: fits ? result.error : null, reload }
}
