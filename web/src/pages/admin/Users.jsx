import { useState } from 'react'
import { useApi, useUser } from '../../hooks.js'
import ApiForm from '../../ui/ApiForm.jsx'
import { Button, ErrorText, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

const ROLES = { viewer: 'Viewer', operator: 'Operator', admin: 'Admin' }

export default function Users() {
  const me = useUser().user
  const { data: users, error, reload } = useApi('/api/admin/users')
  const [removeError, setRemoveError] = useState(null)
  const [open, setOpen] = useState(null) // the one open form: 'add', or the user whose password changes
  const close = () => setOpen(null)

  const remove = async (userId) => {
    if (!window.confirm(`Remove user "${userId}"?`)) return
    try {
      await api('/api/admin/users/remove', { userId })
      setRemoveError(null)
      await reload()
    } catch (failure) {
      setRemoveError(failure.message)
    }
  }

  return (
    <>
      <ErrorText>{removeError ?? error}</ErrorText>
      <ul className={ui.list}>
        {users?.map((user) => (
          <li key={user.userId}>
            <div className={ui.row}>
              <span className={ui.rowMain}>
                <strong>{user.name}</strong>
                <small>
                  {ROLES[user.role.toLowerCase()]}, ID {user.userId}
                  {user.createdAt && `, added ${new Date(user.createdAt).toLocaleDateString()}`}
                </small>
              </span>
              <Button kind="plain" aria-label={`Change password of ${user.userId}`} onClick={() => setOpen(user.userId)}>
                Password
              </Button>
              {user.userId !== me.userId && (
                <Button kind="plain" aria-label={`Remove ${user.userId}`} onClick={() => remove(user.userId)}>
                  Remove
                </Button>
              )}
            </div>
            {open === user.userId && (
              <ApiForm label="Set password" path="/api/admin/users/password" fixed={{ userId: user.userId }} onDone={reload} onClose={close}>
                <Field label={`New password for ${user.userId}`}>
                  <input name="password" type="password" autoComplete="new-password" required autoFocus />
                </Field>
              </ApiForm>
            )}
          </li>
        ))}
      </ul>
      {open !== 'add' && (
        <div>
          <Button onClick={() => setOpen('add')}>Add user</Button>
        </div>
      )}
      {open === 'add' && (
        <ApiForm label="Add user" path="/api/admin/users/add" onDone={reload} onClose={close}>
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
            <select name="role" defaultValue="viewer">
              <option value="viewer">Viewer: watch data only</option>
              <option value="operator">Operator: control phones</option>
              <option value="admin">Admin: everything</option>
            </select>
          </Field>
        </ApiForm>
      )}
    </>
  )
}
