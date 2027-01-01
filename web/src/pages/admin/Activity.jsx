import { useState } from 'react'
import { api } from '../../api.js'
import { activityText, isFailure } from '../../core/adminLogs.js'
import { dateTime } from '../../core/format.js'
import { useApi } from '../../hooks.js'
import { Button, ErrorText, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

/** Entries in one answer of the server. */
const PAGE = 100

/** The Activity tab: who did what, on the server and on every phone, newest first. */
export default function Activity() {
  const [userId, setUserId] = useState('')
  const { data: users } = useApi('/api/admin/users/list')
  return (
    <>
      <Field label="User">
        <select value={userId} onChange={(event) => setUserId(event.target.value)}>
          <option value="">Everybody</option>
          {users?.map((user) => (
            <option key={user.userId}>{user.userId}</option>
          ))}
        </select>
      </Field>
      <Entries key={userId} userId={userId} />
    </>
  )
}

function Entries({ userId }) {
  const { data, error } = useApi('/api/admin/activity/list', { body: { userId } })
  const [older, setOlder] = useState([])
  const [ended, setEnded] = useState(false)
  const [moreError, setMoreError] = useState(null)
  const all = [...(data ?? []), ...older]
  const more = async () => {
    try {
      const next = await api('/api/admin/activity/list', { userId, beforeId: all.at(-1).id })
      setOlder([...older, ...next])
      setEnded(next.length < PAGE)
      setMoreError(null)
    } catch (failure) {
      setMoreError(failure.message)
    }
  }
  return (
    <>
      <ErrorText>{error ?? moreError}</ErrorText>
      {data?.length === 0 && <p className={ui.muted}>Nothing yet.</p>}
      <ul className={ui.list}>
        {all.map((entry) => (
          <li key={entry.id} className={ui.row}>
            <span className={ui.rowMain}>
              <strong>{activityText(entry)}</strong>
              <small>{[entry.userId, entry.deviceName, dateTime(entry.timestamp)].filter(Boolean).join(' · ')}</small>
              {entry.result && isFailure(entry.result) && <small className={ui.bad}>Failed: {entry.result}</small>}
            </span>
          </li>
        ))}
      </ul>
      {data?.length === PAGE && !ended && (
        <div>
          <Button onClick={more}>Show more</Button>
        </div>
      )}
    </>
  )
}
