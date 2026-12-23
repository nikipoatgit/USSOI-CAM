import { useState } from 'react'
import { api } from '../../api.js'
import { MAX_ADDRESSES, TRANSPORTS, addressesIn, describe, urlOf } from '../../core/turnAddress.js'
import { useApi, useRemove } from '../../hooks.js'
import ApiForm from '../../ui/ApiForm.jsx'
import { Button, Check, ErrorText, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Settings.module.css'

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
              <small>{server.urls.map(describe).join(', ')}</small>
              <small>{loginOf(server)}</small>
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
        <AddTurnServer onDone={reload} onClose={() => setAdding(false)} />
      ) : (
        <div>
          <Button onClick={() => setAdding(true)}>Add TURN server</Button>
        </div>
      )}
    </section>
  )
}

function AddTurnServer({ onDone, onClose }) {
  const [addresses, setAddresses] = useState([{ host: '', transport: 'udp' }])
  return (
    <ApiForm label="Add TURN server" path="/api/admin/settings/turn/add" fixed={{ urls: addresses.map(urlOf) }} onDone={onDone} onClose={onClose}>
      <Field label="Name">
        <input name="name" maxLength={32} required autoFocus />
      </Field>
      <Addresses addresses={addresses} onChange={setAddresses} />
      <Field label="User name, empty for a shared secret">
        <input name="username" autoCapitalize="none" spellCheck="false" />
      </Field>
      <Field label="Password or shared secret">
        <input name="password" type="password" autoComplete="new-password" required />
      </Field>
    </ApiForm>
  )
}

/** All with the same login. Pasting a text with several TURN addresses fills a row for each. */
function Addresses({ addresses, onChange }) {
  const change = (index, part) => onChange(addresses.map((address, i) => (i === index ? { ...address, ...part } : address)))
  const paste = (index) => (event) => {
    const found = addressesIn(event.clipboardData.getData('text'))
    if (!found.length) return
    event.preventDefault()
    onChange(addresses.toSpliced(index, 1, ...found).slice(0, MAX_ADDRESSES))
  }
  return (
    <div className={css.addresses} role="group" aria-label="Addresses">
      <span>Addresses, like turn.example.com:3478</span>
      {addresses.map(({ host, transport }, i) => (
        <div key={i}>
          <input
            aria-label={`Address ${i + 1}`}
            value={host}
            autoCapitalize="none"
            spellCheck="false"
            required
            onChange={(event) => change(i, { host: event.target.value })}
            onPaste={paste(i)}
          />
          <select aria-label={`Transport ${i + 1}`} value={transport} onChange={(event) => change(i, { transport: event.target.value })}>
            {Object.entries(TRANSPORTS).map(([value, name]) => (
              <option key={value} value={value}>
                {name}
              </option>
            ))}
          </select>
          {addresses.length > 1 && (
            <Button kind="plain" aria-label={`Remove address ${i + 1}`} onClick={() => onChange(addresses.toSpliced(i, 1))}>
              ×
            </Button>
          )}
        </div>
      ))}
      {addresses.length < MAX_ADDRESSES && (
        <Button onClick={() => onChange([...addresses, { host: '', transport: 'udp' }])}>+ Add address</Button>
      )}
    </div>
  )
}
