import { useState } from 'react'
import { api } from '../../api.js'
import { namesFor, parseIceServers } from '../../core/iceJson.js'
import { KINDS, MAX_ADDRESSES, describe, isStun, urlOf } from '../../core/turnAddress.js'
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

const loginOf = ({ id, urls, sharedSecret }) => {
  if (id === null) return 'From the config file'
  if (urls.every(isStun)) return 'No login needed'
  return sharedSecret ? 'Shared secret' : 'User name and password'
}

function TurnServers({ servers, reload }) {
  const { remove, removeError } = useRemove('/api/admin/settings/turn/remove', reload)
  const [Adding, setAdding] = useState(null) // the open form
  return (
    <section className={ui.section}>
      <h2>STUN and TURN servers</h2>
      <p className={ui.muted}>STUN helps phone and browser to find a direct path. TURN relays the video when there is none.</p>
      <ErrorText>{removeError}</ErrorText>
      <ul className={ui.list}>
        {servers.map((server) => (
          <li key={server.id ?? 'config'} className={ui.row}>
            <span className={ui.rowMain}>
              <strong>{server.name}</strong>
              {server.urls.map((url) => (
                <small key={url}>{describe(url)}</small>
              ))}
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
      {Adding ? (
        <Adding onDone={reload} onClose={() => setAdding(null)} />
      ) : (
        <div className={ui.actions}>
          <Button onClick={() => setAdding(() => TypedServer)}>Add server</Button>
          <Button onClick={() => setAdding(() => PastedServers)}>Paste JSON</Button>
        </div>
      )}
    </section>
  )
}

const ADD = '/api/admin/settings/turn/add'

function PastedServers(form) {
  const toBody = ({ name, json }) => {
    const servers = parseIceServers(json)
    const names = namesFor(name.trim(), servers.length)
    return { servers: servers.map((server, i) => ({ ...server, name: names[i] })) }
  }
  return (
    <ApiForm label="Add server" path={ADD} toBody={toBody} {...form}>
      <NameField />
      <Field label="JSON from your provider, with the addresses and the login">
        <textarea name="json" rows={8} autoCapitalize="none" autoComplete="off" spellCheck="false" required />
      </Field>
    </ApiForm>
  )
}

const NameField = () => (
  <Field label="Name">
    <input name="name" maxLength={32} required autoFocus />
  </Field>
)

function TypedServer(form) {
  const [addresses, setAddresses] = useState([NEW_ADDRESS])
  // Kept here, because the fields go away while every address is STUN.
  const [login, setLogin] = useState({ username: '', password: '' })
  const loginField = (name) => ({ name, value: login[name], onChange: (event) => setLogin({ ...login, [name]: event.target.value }) })
  const urls = addresses.map(urlOf)
  return (
    <ApiForm label="Add server" path={ADD} toBody={(fields) => ({ servers: [{ ...fields, urls }] })} {...form}>
      <NameField />
      <Addresses addresses={addresses} onChange={setAddresses} />
      {!urls.every(isStun) && (
        <>
          <Field label="User name, empty for a shared secret">
            <input {...loginField('username')} autoCapitalize="none" spellCheck="false" />
          </Field>
          <Field label="Password or shared secret">
            <input {...loginField('password')} type="password" autoComplete="new-password" required />
          </Field>
        </>
      )}
    </ApiForm>
  )
}

const NEW_ADDRESS = { host: '', kind: 'udp' }

/** All with the same login. */
function Addresses({ addresses, onChange }) {
  const change = (index, part) => onChange(addresses.map((address, i) => (i === index ? { ...address, ...part } : address)))
  return (
    <div className={css.addresses} role="group" aria-label="Addresses">
      <span>Addresses, like turn.example.com:3478</span>
      {addresses.map(({ host, kind }, i) => (
        <div key={i}>
          <input
            aria-label={`Address ${i + 1}`}
            value={host}
            autoCapitalize="none"
            spellCheck="false"
            required
            onChange={(event) => change(i, { host: event.target.value })}
          />
          <select aria-label={`Kind of address ${i + 1}`} value={kind} onChange={(event) => change(i, { kind: event.target.value })}>
            {Object.entries(KINDS).map(([value, name]) => (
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
      {addresses.length < MAX_ADDRESSES && <Button onClick={() => onChange([...addresses, NEW_ADDRESS])}>+ Add address</Button>}
    </div>
  )
}
