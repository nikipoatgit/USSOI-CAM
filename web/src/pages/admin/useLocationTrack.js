import { useEffect, useState } from 'react'
import { api } from '../../api.js'
import { EMPTY_TRACK, addLocations } from '../../core/locationTrack.js'
import { useUser } from '../../hooks.js'

const EVERY_MS = 2_000 // as often as phones send
const SENDING_MS = 10_000
const FIX_MS = 35_000 // phones repeat a location for up to 30 s

/**
 * The way of a phone between two times, loaded in parts. Until the end has come it goes on with what is new, every
 * 2 seconds while the tab is in view. All times are the server's, never this computer's clock.
 *
 * @param {string} deviceId
 * @param {number} from start in milliseconds since 1970
 * @param {number} to end in milliseconds since 1970
 * @returns {{track: {points: object[], seen: ?object}, ready: boolean, live: boolean, error: ?string}} `ready` means
 *   the first load is complete; `live` means the phone sends and its location is fresh; `error` is text for the admin
 */
export function useLocationTrack(deviceId, from, to) {
  const [result, setResult] = useState({ track: EMPTY_TRACK, ready: false, live: false, error: null })
  const { recheck } = useUser()

  useEffect(() => {
    let track = EMPTY_TRACK
    let nextFrom = from
    let timer
    let stopped = false
    const load = async () => {
      let again = true
      try {
        for (let hasMore = !document.hidden; hasMore; ) {
          const answer = await api('/api/admin/telemetry/locations', { deviceId, from: nextFrom, to }, 15_000)
          if (stopped) return
          ;({ nextFrom, hasMore } = answer)
          const { serverTime } = answer
          track = addLocations(track, answer.locations)
          again = serverTime < to && nextFrom < to
          if (hasMore && nextFrom < to) continue
          hasMore = false
          const live = again && serverTime - nextFrom < SENDING_MS && serverTime - (track.seen?.at ?? 0) < FIX_MS
          setResult({ track, ready: true, live, error: null })
        }
      } catch (failure) {
        if (stopped) return
        setResult((last) => ({ ...last, live: false, error: failure.message }))
        if (failure.status === 401) return recheck()
      }
      if (again) timer = setTimeout(load, EVERY_MS)
    }
    timer = setTimeout(load)
    return () => {
      stopped = true
      clearTimeout(timer)
    }
  }, [deviceId, from, to, recheck])

  return result
}
