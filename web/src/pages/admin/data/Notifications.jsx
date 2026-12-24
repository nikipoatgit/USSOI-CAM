import { useEffect, useState } from 'react'
import { mergeListedNotifications, mergeNewestFirst } from '../../../core/browseUtils.js'
import { dateTime } from '../../../core/format.js'
import { Button, ErrorText } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import css from './data.module.css'
import LongList from './LongList.jsx'
import { loadSavedData, olderThan } from './savedData.js'

/**
 * The notifications of the phone, newest first: the saved ones, then those that are new, and each further one as it
 * arrives. The tab exists only with PERSONAL_DATA.
 *
 * @param {object} props
 * @param {{browseSessionId: string, live: ?object}} props.data the visit, and the connection to the phone if there is
 *   one
 */
export default function Notifications({ data: { browseSessionId, live } }) {
  const [notes, setNotes] = useState(null)
  const [hasMore, setHasMore] = useState(false)
  const [error, setError] = useState(null)
  useEffect(() => {
    let current = true
    let stop
    const load = async () => {
      const saved = await loadSavedData(browseSessionId, 'notifications')
      if (!current) return
      // One that is known already may be newer than the saved one.
      if (saved.entries.length || !live) setNotes((known) => mergeNewestFirst(saved.entries, known ?? []))
      setHasMore(saved.hasMore)
      if (!live) return
      stop = live.onNotification((note) => setNotes((known) => mergeNewestFirst(known ?? [], [note])))
      const listed = await live.request('listNotifications', { afterId: saved.lastId })
      if (current) setNotes((known) => mergeListedNotifications(known ?? [], listed))
    }
    load().then(
      () => current && setError(null),
      (failure) => current && setError(failure.message),
    )
    return () => {
      current = false
      stop?.()
    }
  }, [browseSessionId, live])
  const showOlder = async () => {
    try {
      const older = await loadSavedData(browseSessionId, 'notifications', olderThan(notes.at(-1)))
      setNotes((known) => mergeNewestFirst(older.entries, known))
      setHasMore(older.hasMore)
      setError(null)
    } catch (failure) {
      setError(failure.message)
    }
  }
  return (
    <>
      <LongList entries={notes} error={error} empty={live ? 'No notifications yet.' : 'Nothing saved yet.'}>
        {({ id, appName, title, text, timestampMs, isActive }) => (
          <li key={id} className={ui.row}>
            <span className={ui.rowMain}>
              <small>
                {appName}, {dateTime(timestampMs)}
              </small>
              {title && <strong>{title}</strong>}
              {text && <span className={css.text}>{text}</span>}
            </span>
            {!isActive && <span className={ui.muted}>Dismissed</span>}
          </li>
        )}
      </LongList>
      {hasMore && <ShowOlderButton onClick={showOlder} />}
    </>
  )
}

/** The button that loads the next page of saved entries. Messages use it too. */
export function ShowOlderButton({ onClick }) {
  return (
    <div>
      <Button onClick={onClick}>Show older</Button>
    </div>
  )
}
