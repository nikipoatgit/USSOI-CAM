import { useState } from 'react'
import { api } from '../../api.js'
import { useApi, useUser } from '../../hooks.js'
import { Badge, Button, Card, ErrorText, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './AdminPage.module.css'

export default function Users() {
  const me = useUser().user
  const { data: users, error, reload } = useApi('/api/admin/users')
  const [actionError, setActionError] = useState(null)
  const [changing, setChanging] = useState(null)

  /** Runs one change and shows its outcome. Returns whether it worked. */
  const change = async (path, body) => {
    try {
      await api(path, body)
      setActionError(null)
      await reload()
      return true
    } catch (failure) {
      setActionError(failure.message)
      return false
    }
  }
  const add = async (event) => {
    event.preventDefault()
    const form = event.target
    if (await change('/api/admin/users/add', Object.fromEntries(new FormData(form)))) form.reset()
  }
  const setPassword = async (event) => {
    event.preventDefault()
    const password = new FormData(event.target).get('password')
    if (await change('/api/admin/users/password', { userId: changing, password })) setChanging(null)
  }
  const remove = (userId) => window.confirm(`Remove user "${userId}"?`) && change('/api/admin/users/remove', { userId })

  return (
    <>
      <ErrorText>{actionError ?? error}</ErrorText>
      <Card title="Users">
        <div className={ui.tableWrap}>
          <table className={ui.table}>
            <thead>
              <tr>
                <th>User ID</th>
                <th>Name</th>
                <th>Role</th>
                <th>Created</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {users?.map((user) => (
                <tr key={user.userId}>
                  <td>{user.userId}</td>
                  <td>{user.name}</td>
                  <td>
                    <Badge tone={user.role.toLowerCase() === 'admin' ? 'warn' : 'neutral'}>{user.role.toLowerCase()}</Badge>
                  </td>
                  <td>{user.createdAt ? new Date(user.createdAt).toLocaleDateString() : ''}</td>
                  <td>
                    <span className={css.actions}>
                      <Button onClick={() => setChanging(user.userId)}>Password</Button>
                      <Button kind="danger" reason={user.userId === me.userId && 'You cannot remove yourself.'} onClick={() => remove(user.userId)}>
                        Remove
                      </Button>
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </Card>
      {changing && (
        <Card title={`New password for ${changing}`} extra={<Button onClick={() => setChanging(null)}>Cancel</Button>}>
          <form key={changing} className={ui.formRow} onSubmit={setPassword}>
            <Field label="Password">
              <input name="password" type="password" autoComplete="new-password" required autoFocus />
            </Field>
            <button type="submit" className={`${ui.button} ${ui.primary}`}>
              Set password
            </button>
          </form>
        </Card>
      )}
      <Card title="Add a user">
        <form className={ui.formRow} onSubmit={add} autoComplete="off">
          <Field label="User ID">
            <input name="userId" required />
          </Field>
          <Field label="Name">
            <input name="name" required />
          </Field>
          <Field label="Password">
            <input name="password" type="password" autoComplete="new-password" required />
          </Field>
          <Field label="Role">
            <select name="role" defaultValue="viewer">
              <option value="viewer">viewer: watch data only</option>
              <option value="operator">operator: control phones</option>
              <option value="admin">admin: everything</option>
            </select>
          </Field>
          <button type="submit" className={`${ui.button} ${ui.primary}`}>
            Add user
          </button>
        </form>
      </Card>
    </>
  )
}
