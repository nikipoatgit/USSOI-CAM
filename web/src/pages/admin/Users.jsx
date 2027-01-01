import { Suspense, useState } from 'react'
import { api } from '../../api.js'
import { ALL_ROOMS, choiceOf, describeRooms, roomFields, roomProblem, withRoom } from '../../core/roomAccess.js'
import { useApi, useRemove, useUser } from '../../hooks.js'
import ApiForm from '../../ui/ApiForm.jsx'
import { lazyPart } from '../../ui/lazyPart.js'
import { Button, Check, ErrorText, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

const TwoStep = lazyPart(() => import('./TwoStep.jsx'))

const ROLES = { viewer: 'Viewer', operator: 'Operator', admin: 'Admin' }

/**
 * The Users tab: who may sign in, with which role and to which rooms. One form is open at a time. Admins have all
 * rooms, and nobody can remove their own account here.
 */
export default function Users() {
  const me = useUser().user
  const { data: users, error, reload } = useApi('/api/admin/users/list')
  const { data: rooms, error: roomsError } = useApi('/api/rooms/list', { everyMs: 5000 })
  const { remove, removeError } = useRemove('/api/admin/users/delete', reload)
  const [open, setOpen] = useState({}) // the one open form: 'add', or 'password', 'rooms' or 'twoStep' of a user
  const close = () => setOpen({})

  return (
    <>
      <ErrorText>{removeError ?? error ?? roomsError}</ErrorText>
      <ul className={ui.list}>
        {users?.map((user) => (
          <li key={user.userId}>
            <div className={ui.row}>
              <span className={ui.rowMain}>
                <strong>{user.name}</strong>
                <small>
                  {ROLES[user.role.toLowerCase()]}, ID {user.userId}
                  {user.twoStep && ', two-step login'}
                  {user.createdAt && `, added ${new Date(user.createdAt).toLocaleDateString()}`}
                </small>
                <small>{describeRooms(user, rooms)}</small>
              </span>
              <span className={ui.rowActions}>
                {user.role.toLowerCase() !== 'admin' && (
                  <Button kind="plain" aria-label={`Rooms of ${user.userId}`} onClick={() => setOpen({ form: 'rooms', userId: user.userId })}>
                    Rooms
                  </Button>
                )}
                <Button
                  kind="plain"
                  aria-label={`Change password of ${user.userId}`}
                  onClick={() => setOpen({ form: 'password', userId: user.userId })}
                >
                  Password
                </Button>
                {(user.twoStep || user.userId === me.userId) && (
                  <Button kind="plain" aria-label={`Two-step login of ${user.userId}`} onClick={() => setOpen({ form: 'twoStep', userId: user.userId })}>
                    Two-step
                  </Button>
                )}
                {user.userId !== me.userId && (
                  <Button
                    kind="plain"
                    aria-label={`Remove ${user.userId}`}
                    onClick={() => remove(`Remove user "${user.userId}"?`, { userId: user.userId })}
                  >
                    Remove
                  </Button>
                )}
              </span>
            </div>
            {open.form === 'rooms' && open.userId === user.userId && <UserRooms user={user} rooms={rooms} onDone={reload} onClose={close} />}
            {open.form === 'twoStep' && open.userId === user.userId && !user.twoStep && (
              <Suspense fallback={<p className={ui.muted}>Loading…</p>}>
                <TwoStep userId={user.userId} onDone={reload} onClose={close} />
              </Suspense>
            )}
            {open.form === 'twoStep' && open.userId === user.userId && user.twoStep && (
              <ApiForm label="Turn off two-step login" path="/api/admin/two-step/disable" fixed={{ userId: user.userId }} onDone={reload} onClose={close}>
                <Field label="Your password">
                  <input name="password" type="password" autoComplete="current-password" required autoFocus />
                </Field>
              </ApiForm>
            )}
            {open.form === 'password' && open.userId === user.userId && (
              <ApiForm label="Set password" path="/api/admin/users/set-password" fixed={{ userId: user.userId }} onDone={reload} onClose={close}>
                <Field label={`New password for ${user.userId}`}>
                  <input name="password" type="password" autoComplete="new-password" required autoFocus />
                </Field>
              </ApiForm>
            )}
          </li>
        ))}
      </ul>
      {open.form === 'add' ? (
        <AddUser rooms={rooms} onDone={reload} onClose={close} />
      ) : (
        <div>
          <Button onClick={() => setOpen({ form: 'add' })}>Add user</Button>
        </div>
      )}
    </>
  )
}

/** The form for a new user. The choice of rooms is left out for an admin. */
function AddUser({ rooms, onDone, onClose }) {
  const [role, setRole] = useState('viewer')
  const [choice, setChoice] = useState(ALL_ROOMS)
  return (
    <ApiForm
      label="Add user"
      path="/api/admin/users/create"
      fixed={roomFields(role, choice, rooms)}
      validate={() => roomProblem(role, choice, rooms)}
      onDone={onDone}
      onClose={onClose}
    >
      <Field label="Name">
        <input name="name" required autoFocus />
      </Field>
      <Field label="User ID">
        <input name="userId" autoCapitalize="none" required />
      </Field>
      <Field label="Password">
        <input name="password" type="password" autoComplete="new-password" required />
      </Field>
      <Field label="Role">
        <select name="role" value={role} onChange={(event) => setRole(event.target.value)}>
          <option value="viewer">Viewer: watch data only</option>
          <option value="operator">Operator: control phones</option>
          <option value="admin">Admin: everything</option>
        </select>
      </Field>
      {role !== 'admin' && <RoomChoice rooms={rooms} choice={choice} onChange={setChoice} />}
    </ApiForm>
  )
}

/**
 * The form that changes the rooms of a viewer or operator. It carries no password, so it is sent without encryption of
 * its own.
 */
function UserRooms({ user, rooms, onDone, onClose }) {
  const [choice, setChoice] = useState(() => choiceOf(user))
  const role = user.role.toLowerCase()
  return (
    <ApiForm
      label="Save rooms"
      path="/api/admin/users/set-rooms"
      send={api}
      fixed={{ userId: user.userId, ...roomFields(role, choice, rooms) }}
      validate={() => (rooms || choice.all ? null : 'The rooms are still loading.')}
      onDone={onDone}
      onClose={onClose}
    >
      <RoomChoice rooms={rooms} choice={choice} onChange={setChoice} />
    </ApiForm>
  )
}

/**
 * All rooms or ticked ones. Its inputs have no names, so that the form does not post them; the choice goes in `fixed`.
 *
 * @param {object} props
 * @param {object[]} [props.rooms] undefined or null while they load
 * @param {{all: boolean, keys: string[]}} props.choice `keys` are the room keys of the ticked rooms
 * @param {function(object): void} props.onChange gets the new choice
 */
function RoomChoice({ rooms, choice, onChange }) {
  return (
    <>
      <Field label="Rooms">
        <select value={choice.all ? 'all' : 'selected'} onChange={(event) => onChange({ ...choice, all: event.target.value === 'all' })}>
          <option value="all">All rooms</option>
          <option value="selected">Selected rooms</option>
        </select>
      </Field>
      {!choice.all && rooms?.length > 0 && (
        <div role="group" aria-label="Selected rooms">
          {rooms.map((room) => (
            <Check
              key={room.roomKey}
              label={`${room.roomName}, ID ${room.roomId}`}
              checked={choice.keys.includes(room.roomKey)}
              onChange={(on) => onChange(withRoom(choice, room.roomKey, on))}
            />
          ))}
        </div>
      )}
    </>
  )
}
