import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ago, phoneName } from '../core/format.js'
import { noRoomsText } from '../core/roomAccess.js'
import { useApi, useRemove, useUser } from '../hooks.js'
import ApiForm from '../ui/ApiForm.jsx'
import { Button, ErrorText, Field, State, TopBar } from '../ui/ui.jsx'
import ui from '../ui/ui.module.css'
import css from './HomePage.module.css'

/** Sort order of phones: online before offline, then by name. */
const onlineFirst = (a, b) => b.online - a.online || (a.name ?? '').localeCompare(b.name ?? '')

/**
 * The rooms this user may enter and their phones. Each phone links to its device page. Admins can add and remove rooms.
 */
export default function HomePage() {
  const { user } = useUser()
  const { data: rooms, error, reload } = useApi('/api/user/devices', { everyMs: 5000 })
  const [adding, setAdding] = useState(false)
  const mayEdit = user.role === 'admin'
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
        {empty && !adding && <p>{noRoomsText(user.role)}</p>}
        {rooms?.map((room) => (
          <Room key={room.roomKey} room={room} mayEdit={mayEdit} onChange={reload} />
        ))}
      </main>
    </>
  )
}

/**
 * One room with its phones.
 *
 * @param {object} props
 * @param {object} props.room as listed by `/api/user/devices`. `roomKey` identifies it; `roomId` is only what people
 *   type on the phone
 * @param {boolean} props.mayEdit whether the user is an admin and may remove the room
 * @param {function(): Promise<void>} props.onChange reloads the list after a removal
 */
function Room({ room, mayEdit, onChange }) {
  const { remove, removeError } = useRemove('/api/user/rooms/remove', onChange)
  const question = `Remove room "${room.roomName}"? Its ${room.devices.length} phone(s) are removed too and can no longer sign in to it.`
  return (
    <section className={css.room}>
      <header className={css.head}>
        <h2>
          {room.roomName} <span className={ui.muted}>ID {room.roomId}</span>
        </h2>
        {mayEdit && (
          <Button kind="plain" aria-label={`Remove room ${room.roomName}`} onClick={() => remove(question, { roomKey: room.roomKey })}>
            Remove
          </Button>
        )}
      </header>
      <ErrorText>{removeError}</ErrorText>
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
              <span className={css.name}>{phoneName(device)}</span>
              {device.online ? <State tone="good">Online</State> : <span className={ui.muted}>Offline, seen {ago(device.lastSeenMs)}</span>}
            </Link>
          </li>
        ))}
      </ul>
    </section>
  )
}

/** The form for a new room, for admins only. Phones sign in with the room ID and password that are entered here. */
function AddRoom({ onAdded, onClose }) {
  return (
    <ApiForm label="Add room" path="/api/user/rooms/add" onDone={onAdded} onClose={onClose}>
      <Field label="Name">
        <input name="roomName" required autoFocus />
      </Field>
      <Field label="Room ID, entered on the phone">
        <input name="roomId" autoCapitalize="none" required />
      </Field>
      <Field label="Room password, entered on the phone">
        <input name="password" type="password" autoComplete="new-password" required />
      </Field>
    </ApiForm>
  )
}
