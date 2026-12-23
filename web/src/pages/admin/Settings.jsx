import { useState } from 'react'
import { api } from '../../api.js'
import { useApi, useRemove } from '../../hooks.js'
import ApiForm from '../../ui/ApiForm.jsx'
import { Button, Check, ErrorText, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

const DAYS = [7, 14, 30, 90, 365]

/** Settings of the ground station. They count for all phones, at once. */
export default function Settings() {
  const { data, error, reload } = useApi('/api/admin/settings')
  return (
    <>
      <ErrorText>{error}</ErrorText>
      {data && <LogSettings settings={data} reload={reload} />}
      {data && <TurnServers servers={data.turnServers} reload={reload} />}
    </>
  )
}

function LogSettings({ settings: { logTelemetry, keepDays }, reload }) {
  const [error, setError] = useState(null)
  const [busy, setBusy] = useState(false)
  const save = async (change) => {
    if (change.keepDays < keepDays && !window.confirm(`Delete all logs older than ${change.keepDays} days?`)) return
    setBusy(true)
    try {
      await api('/api/admin/settings/logs', { logTelemetry, keepDays, ...change })
      setError(null)
      await reload()
    } catch (failure) {
      setError(`Not saved. ${failure.message}`)
    }
    setBusy(false)
  }
  return (
    <section className={ui.form}>
      <h2>Logs</h2>
      <Check label="Log telemetry of all phones" checked={logTelemetry} disabled={busy} onChange={(on) => save({ logTelemetry: on })} />
      <Field label="Keep logs for">
        <select value={keepDays} disabled={busy} onChange={(event) => save({ keepDays: Number(event.target.value) })}>
          {[...new Set([...DAYS, keepDays])]
            .sort((a, b) => a - b)
            .map((days) => (
              <option key={days} value={days}>
                {days} days
              </option>
            ))}
        </select>
      </Field>
      <ErrorText>{error}</ErrorText>
    </section>
  )
}

const loginOf = ({ id, sharedSecret }) => {
  if (id === null) return 'From the config file'
  return sharedSecret ? 'Shared secret' : 'User name and password'
}

function TurnServers({ servers, reload }) {
  const { remove, removeError } = useRemove('/api/admin/settings/turn/remove', reload)
  const [adding, setAdding] = useState(false)
  return (
    <section className={ui.section}>
      <h2>TURN servers</h2>
      <p className={ui.muted}>They relay video when phone and browser cannot reach each other directly.</p>
      <ErrorText>{removeError}</ErrorText>
      <ul className={ui.list}>
        {servers.map((server) => (
          <li key={server.id ?? 'config'} className={ui.row}>
            <span className={ui.rowMain}>
              <strong>{server.name}</strong>
              <small>
                {server.url.replace(/\bturn:/g, '')} · {loginOf(server)}
              </small>
            </span>
            {server.id !== null && (
              <Button kind="plain" aria-label={`Remove ${server.name}`} onClick={() => remove(`Remove "${server.name}"?`, { id: server.id })}>
                Remove
              </Button>
            )}
          </li>
        ))}
      </ul>
      {adding ? (
        <ApiForm label="Add TURN server" path="/api/admin/settings/turn/add" onDone={reload} onClose={() => setAdding(false)}>
          <Field label="Name">
            <input name="name" maxLength={32} required autoFocus />
          </Field>
          <Field label="Address, like turn.example.com:3478">
            <input name="url" autoCapitalize="none" spellCheck="false" required />
          </Field>
          <Field label="User name, empty for a shared secret">
            <input name="username" autoCapitalize="none" spellCheck="false" />
          </Field>
          <Field label="Password or shared secret">
            <input name="password" type="password" autoComplete="new-password" required />
          </Field>
        </ApiForm>
      ) : (
        <div>
          <Button onClick={() => setAdding(true)}>Add TURN server</Button>
        </div>
      )}
    </section>
  )
}
