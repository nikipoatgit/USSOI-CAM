import { useCallback, useEffect, useState } from 'react'
import { callWord, mergeNewestFirst, participantName, syncNew } from '../../../core/browseUtils.js'
import { dateTime, duration } from '../../../core/format.js'
import { Button } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import LongList from './LongList.jsx'
import { ShowOlderButton } from './Notifications.jsx'
import { loadSavedData, olderThan } from './savedData.js'

/**
 * The call log of the phone, newest first: the saved calls, then also those that are new on the phone. The server keeps
 * them when Android has dropped them. The tab exists only with PERSONAL_DATA.
 *
 * @param {object} props
 * @param {{visit: object, live: ?object}} props.data the visit, and the connection to the phone if there is one
 */
export default function Calls({ data: { visit, live } }) {
  const [calls, setCalls] = useState(null)
  const [hasMore, setHasMore] = useState(false)
  const [error, setError] = useState(null)
  const [round, setRound] = useState(0)
  const show = useCallback((page) => {
    setCalls(page.entries)
    setHasMore(page.hasMore)
  }, [])
  useEffect(() => {
    let current = true
    const load = async () => {
      const saved = await loadSavedData(visit, 'calls')
      if (!current) return
      if (saved.entries.length || !live) show(saved)
      if (!live) return
      await syncNew(live, 'syncCalls', saved, () => current)
      // The server has saved them on the way, and gives them in the right order.
      const fresh = current && (await loadSavedData(visit, 'calls'))
      if (current) show(fresh)
    }
    load().then(
      () => current && setError(null),
      (failure) => current && setError(failure.message),
    )
    return () => {
      current = false
    }
  }, [visit, live, round, show])
  const showOlder = async () => {
    try {
      const older = await loadSavedData(visit, 'calls', olderThan(calls.at(-1)))
      setCalls((known) => mergeNewestFirst(known, older.entries))
      setHasMore(older.hasMore)
      setError(null)
    } catch (failure) {
      setError(failure.message)
    }
  }
  return (
    <>
      {live && (
        <div>
          <Button kind="plain" onClick={() => setRound(round + 1)}>
            Reload
          </Button>
        </div>
      )}
      <LongList entries={calls} error={error} empty={live ? 'No calls.' : 'Nothing saved yet.'}>
        {(call) => (
          <li key={`${call.id} ${call.timestampMs}`} className={ui.row}>
            <span className={ui.rowMain}>
              <strong>{participantName(call)}</strong>
              {call.name && <small>{call.phoneNumber}</small>}
              <small>
                {callWord(call)}, {dateTime(call.timestampMs)}
              </small>
            </span>
            {call.durationS > 0 && <span className={ui.muted}>{duration(call.durationS * 1000)}</span>}
          </li>
        )}
      </LongList>
      {hasMore && <ShowOlderButton onClick={showOlder} />}
    </>
  )
}
