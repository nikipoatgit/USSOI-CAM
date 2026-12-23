import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../api.js'
import { ago } from '../core/format.js'
import { useApi, useUser } from '../hooks.js'
import { Badge, Button, Card, ErrorText, Field, TopBar } from '../ui/ui.jsx'
import ui from '../ui/ui.module.css'
import css from './HomePage.module.css'

export default function HomePage() {
  const { user } = useUser()
  const { data: rooms, error, reload } = useApi('/api/user/devices', { everyMs: 5000 })
  const mayEdit = user.role !== 'viewer'
  return (
    <>
      <TopBar />
      <main className={ui.page}>
        <ErrorText>{error}</ErrorText>
        {!rooms && !error && <p className={ui.muted}>Loading…</p>}
        {rooms?.length === 0 && (
          <p className={ui.muted}>No rooms yet. {mayEdit && 'Add one below, then enter its ID and password in the phone app.'}</p>
        )}
        {rooms?.map((room) => (
          <Room key={room.roomId} room={room} mayEdit={mayEdit} onChange={reload} />
        ))}
        {mayEdit && <AddRoom onChange={reload} />}
      </main>
    </>
  )
}

function Room({ room, mayEdit, onChange }) {
  const [error, setError] = useState(null)
  const online = room.devices.filter((device) => device.online).length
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
    <Card
      title={
        <>
          {room.roomName} <span className={ui.id}>{room.roomId}</span>
        </>
      }
      extra={
        <span className={css.roomTools}>
          <span className={ui.muted}>
            {online} of {room.devices.length} online
          </span>
          {mayEdit && <Button onClick={remove}>Remove</Button>}
        </span>
      }
    >
      <ErrorText>{error}</ErrorText>
      {room.devices.length === 0 && <p className={ui.muted}>No phone has signed in to this room.</p>}
      <div className={css.devices}>
        {room.devices.map((device) => (
          <Link key={device.deviceId} className={css.device} to={`/device/${encodeURIComponent(device.deviceId)}`}>
            <strong>{device.name || 'Unnamed phone'}</strong>
            {device.online ? <Badge tone="good">Online</Badge> : <Badge>Offline</Badge>}
            <span className={ui.muted}>{device.online ? 'Connected' : `Last seen ${ago(device.lastSeenMs)}`}</span>
          </Link>
        ))}
      </div>
    </Card>
  )
}

function AddRoom({ onChange }) {
  const [error, setError] = useState(null)
  const add = async (event) => {
    event.preventDefault()
    const form = event.target
    try {
      await api('/api/user/rooms/add', Object.fromEntries(new FormData(form)))
      form.reset()
      setError(null)
      await onChange()
    } catch (failure) {
      setError(failure.message)
    }
  }
  return (
    <Card title="Add a room">
      <form className={ui.formRow} onSubmit={add} autoComplete="off">
        <Field label="Room ID">
          <input name="roomId" required />
        </Field>
        <Field label="Name">
          <input name="roomName" required />
        </Field>
        <Field label="Password for phones">
          <input name="password" type="password" autoComplete="new-password" required />
        </Field>
        <button type="submit" className={`${ui.button} ${ui.primary}`}>
          Add room
        </button>
      </form>
      <ErrorText>{error}</ErrorText>
    </Card>
  )
}
