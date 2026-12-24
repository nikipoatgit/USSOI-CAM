import { useEffect, useState } from 'react'
import { newestFirst, withListed } from '../../../core/browse.js'
import { dateTime } from '../../../core/format.js'
import { Button, ErrorText } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import css from './data.module.css'
import LongList from './LongList.jsx'
import { loadSaved, olderThan } from './saved.js'

/**
 * The notifications of the phone, newest first: the saved ones, then those that are new, and each further one as it
 * arrives. The tab exists only with PERSONAL_DATA.
 *
 * @param {object} props
 * @param {{browseId: string, live: ?object}} props.data the visit, and the connection to the phone if there is one
 */
export default function Notifications({ data: { browseId, live } }) {
  const [notes, setNotes] = useState(null)
  const [more, setMore] = useState(false)
  const [error, setError] = useState(null)
  useEffect(() => {
    let current = true
    let stop
    const load = async () => {
      const saved = await loadSaved(browseId, 'notifications')
      if (!current) return
      // One that is known already may be newer than the saved one.
      if (saved.entries.length || !live) setNotes((known) => newestFirst(saved.entries, known ?? []))
      setMore(saved.more)
      if (!live) return
      stop = live.onNotification((note) => setNotes((known) => newestFirst(known ?? [], [note])))
      const listed = await live.request('listNotifications', { afterId: saved.lastId })
      if (current) setNotes((known) => withListed(known ?? [], listed))
    }
    load().then(
      () => current && setError(null),
      (failure) => current && setError(failure.message),
    )
    return () => {
      current = false
      stop?.()
    }
  }, [browseId, live])
  const showOlder = async () => {
    try {
      const older = await loadSaved(browseId, 'notifications', olderThan(notes.at(-1)))
      setNotes((known) => newestFirst(older.entries, known))
      setMore(older.more)
      setError(null)
    } catch (failure) {
      setError(failure.message)
    }
  }
  return (
    <>
      <LongList entries={notes} error={error} empty={live ? 'No notifications yet.' : 'Nothing saved yet.'}>
        {({ id, app, title, text, atMs, showing }) => (
          <li key={id} className={ui.row}>
            <span className={ui.rowMain}>
              <small>
                {app}, {dateTime(atMs)}
              </small>
              {title && <strong>{title}</strong>}
              {text && <span className={css.text}>{text}</span>}
            </span>
            {!showing && <span className={ui.muted}>Dismissed</span>}
          </li>
        )}
      </LongList>
      {more && <Older onClick={showOlder} />}
    </>
  )
}

/** The button that loads the next page of saved entries. Messages use it too. */
export function Older({ onClick }) {
  return (
    <div>
      <Button onClick={onClick}>Show older</Button>
    </div>
  )
}
