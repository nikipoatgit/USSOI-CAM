import { useEffect, useState } from 'react'
import { dateTime } from '../../../core/format.js'
import ui from '../../../ui/ui.module.css'
import css from './data.module.css'
import LongList from './LongList.jsx'

export default function Notifications({ client, notifications }) {
  const [result, setResult] = useState({ loaded: false, error: null })
  useEffect(() => {
    let current = true
    client.watchNotifications().then(
      () => current && setResult({ loaded: true, error: null }),
      (failure) => current && setResult({ loaded: false, error: failure.message }),
    )
    return () => {
      current = false
    }
  }, [client])
  return (
    <LongList entries={result.loaded ? notifications : null} error={result.error} empty="No notifications yet.">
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
  )
}
