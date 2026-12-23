import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../api.js'
import { ago } from '../core/format.js'
import { useApi, useUser } from '../hooks.js'
import { Button, ErrorText, Field, State, TopBar } from '../ui/ui.jsx'
import ui from '../ui/ui.module.css'
import css from './HomePage.module.css'

const onlineFirst = (a, b) => b.online - a.online || (a.name ?? '').localeCompare(b.name ?? '')

export default function HomePage() {
  const { user } = useUser()
  const { data: rooms, error, reload } = useApi('/api/user/devices', { everyMs: 5000 })
  const [adding, setAdding] = useState(false)
  const mayEdit = user.role !== 'viewer'
  const empty = rooms?.length === 0
  return (
    <>
      <TopBar />
      <main className={ui.page}>
        <div className={ui.pageHead}>
          <h1>Phones</h1>
          {mayEdit && rooms && !adding && (
            <Button kind={empty ? 'primary' : undefined} onClick={() => setAdding(true)}>
              Add room
            </Button>
          )}
        </div>
        <ErrorText>{error}</ErrorText>
        {adding && <AddRoom onAdded={reload} onClose={() => setAdding(false)} />}
        {!rooms && !error && <p className={ui.muted}>Loading…</p>}
        {empty && !adding && (
          <p>{mayEdit ? 'No rooms yet. Phones sign in to a room, so add one first.' : 'No rooms yet. An operator has to add one.'}</p>
        )}
        {rooms?.map((room) => (
          <Room key={room.roomId} room={room} mayEdit={mayEdit} onChange={reload} />
        ))}
      </main>
    </>
  )
}

function Room({ room, mayEdit, onChange }) {
  const [error, setError] = useState(null)
  const remove = async () => {
    if (!window.confirm(`Remove room "${room.roomName}"? Its ${room.devices.length} phone(s) are removed too and can no longer sign in to it.`)) return
    try {
      await api('/api/user/rooms/remove', { roomId: room.roomId })
      setError(null)
      await onChange()
    } catch (failure) {
      setError(failure.message)
    }
  }
  return (
    <section className={css.room}>
      <header className={css.head}>
        <h2>
          {room.roomName} <span className={ui.muted}>ID {room.roomId}</span>
        </h2>
        {mayEdit && (
          <Button kind="plain" aria-label={`Remove room ${room.roomName}`} onClick={remove}>
            Remove
          </Button>
        )}
      </header>
      <ErrorText>{error}</ErrorText>
      {room.devices.length === 0 && (
        <div className={css.hint}>
          <p>No phone has signed in yet.</p>
          {mayEdit && (
            <p className={ui.muted}>
              Open the USSOI app on the phone and enter room ID {room.roomId} and the room password. On the same Wi-Fi the phone finds this server by
              itself.
            </p>
          )}
        </div>
      )}
      <ul className={ui.list}>
        {room.devices.toSorted(onlineFirst).map((device) => (
          <li key={device.deviceId}>
            <Link className={css.phone} to={`/device/${encodeURIComponent(device.deviceId)}`}>
              <span className={css.name}>{device.name || 'Unnamed phone'}</span>
              {device.online ? <State tone="good">Online</State> : <span className={ui.muted}>Offline, seen {ago(device.lastSeenMs)}</span>}
            </Link>
          </li>
        ))}
      </ul>
    </section>
  )
}

function AddRoom({ onAdded, onClose }) {
  const [error, setError] = useState(null)
  const add = async (event) => {
    event.preventDefault()
    try {
      await api('/api/user/rooms/add', Object.fromEntries(new FormData(event.target)))
      await onAdded()
      onClose()
    } catch (failure) {
      setError(failure.message)
    }
  }
  return (
    <form className={ui.form} onSubmit={add} autoComplete="off" aria-label="Add room">
      <Field label="Name">
        <input name="roomName" required autoFocus />
      </Field>
      <Field label="Room ID, entered on the phone">
        <input name="roomId" autoCapitalize="none" required />
      </Field>
      <Field label="Room password, entered on the phone">
        <input name="password" type="password" autoComplete="new-password" required />
      </Field>
      <ErrorText>{error}</ErrorText>
      <div className={ui.actions}>
        <Button type="submit" kind="primary">
          Add room
        </Button>
        <Button kind="plain" onClick={onClose}>
          Cancel
        </Button>
      </div>
    </form>
  )
}
