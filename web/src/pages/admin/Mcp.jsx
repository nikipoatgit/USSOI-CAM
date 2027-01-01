import { useState } from 'react'
import { api } from '../../api.js'
import { ago, phoneName } from '../../core/format.js'
import { useApi } from '../../hooks.js'
import ApiForm from '../../ui/ApiForm.jsx'
import { Button, Check, CopyField, ErrorText, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Mcp.module.css'

/** The choice in the form for the link that reaches several phones. */
const SEVERAL = 'several'

/** What a link can allow, with the field of the API. Without any, an agent only looks at the state of the phone. */
const RIGHTS = [
  { field: 'canControl', label: 'Control', detail: 'control' },
  { field: 'canTakePictures', label: 'Take pictures', detail: 'pictures' },
  { field: 'canReadFiles', label: 'Read files', detail: 'files' },
  { field: 'canUseShell', label: 'Run shell commands', detail: 'shell' },
]

const rightsOf = (link) => Object.fromEntries(RIGHTS.map(({ field }) => [field, link[field]]))

const withId = (ids, id, on) => (on ? [...ids, id] : ids.filter((other) => other !== id))

/**
 * The MCP tab: links that let an AI agent use phones. There can be one link for several phones, which the admin ticks,
 * and one for each single phone. The token in a link gives access, so it must not be logged.
 */
export default function Mcp() {
  const { data, error, reload } = useApi('/api/admin/mcp/list', { everyMs: 10_000 })
  const { data: rooms, error: roomsError } = useApi('/api/rooms/list', { everyMs: 10_000 })
  const [adding, setAdding] = useState(false)
  const [changeError, setChangeError] = useState(null)
  const ready = data && rooms
  const phones = (rooms ?? []).flatMap((room) => room.devices.map((device) => ({ ...device, roomName: room.roomName })))
  const free = phones.filter((phone) => !data?.links.some((link) => link.deviceId === phone.deviceId))

  const send = async (path, body) => {
    try {
      await api(path, body)
      setChangeError(null)
    } catch (failure) {
      setChangeError(failure.message)
    }
    await reload()
  }
  const remove = (what, path, body) => window.confirm(`Remove the MCP link of ${what}? Agents that use it lose access.`) && send(path, body)
  const full = ready && data.shared && !free.length

  return (
    <>
      <p className={ui.muted}>Let an AI agent use your phones. Copy a link into the agent as an MCP server, or open it to see how. Whoever has the link can use the phones, so keep it private.</p>
      <ErrorText>{changeError ?? error ?? roomsError}</ErrorText>
      {adding ? (
        <AddMcp phones={phones} free={free} hasShared={Boolean(data.shared)} onDone={reload} onClose={() => setAdding(false)} />
      ) : (
        <div>
          <Button reason={(ready && !phones.length && 'There is no phone yet.') || (full && 'Every phone has a link.') || null} disabled={!ready} onClick={() => setAdding(true)}>
            Add MCP
          </Button>
        </div>
      )}
      <ul className={ui.list}>
        {data?.shared && (
          <SharedLink
            link={data.shared}
            phones={phones}
            onChange={(fields) => {
              const { deviceIds, enabled } = data.shared
              return send('/api/admin/mcp/update-shared', { deviceIds, enabled, ...rightsOf(data.shared), ...fields })
            }}
            onRemove={() => remove('several phones', '/api/admin/mcp/delete-shared')}
          />
        )}
        {data?.links.map((link) => (
          <LinkRow
            key={link.deviceId}
            link={link}
            name={phoneName(link)}
            onChange={(fields) => send('/api/admin/mcp/update', { deviceId: link.deviceId, enabled: link.enabled, ...rightsOf(link), ...fields })}
            onRemove={() => remove(`"${phoneName(link)}"`, '/api/admin/mcp/delete', { deviceId: link.deviceId })}
          />
        ))}
      </ul>
    </>
  )
}

/**
 * One link with its switches.
 *
 * @param {object} props
 * @param {object} props.link from `/api/admin/mcp/list`
 * @param {string} props.name what it reaches
 * @param {string} [props.detail] shown before the time of the last use
 * @param {function(object): void} props.onChange gets `enabled` or one of RIGHTS
 * @param {import('react').ReactNode} [props.actions] more buttons
 * @param {import('react').ReactNode} [props.children] shown below the link
 */
function LinkRow({ link, name, detail, onChange, onRemove, actions, children }) {
  const [open, setOpen] = useState(false)
  const allowed = RIGHTS.filter(({ field }) => link[field]).map((right) => right.detail)
  return (
    <li>
      <div className={ui.row}>
        <span className={ui.rowMain}>
          <strong>{name}</strong>
          <small>{[detail, allowed.length ? `May use: ${allowed.join(', ')}` : 'May only look', link.lastUsedAt ? `Used ${ago(link.lastUsedAt)}` : 'Not used yet'].filter(Boolean).join('. ')}</small>
        </span>
        <span className={ui.rowActions}>
          {actions}
          <Button kind="plain" aria-expanded={open} aria-label={`Access of ${name}`} onClick={() => setOpen(!open)}>
            Access
          </Button>
          <Button kind="plain" aria-label={`Remove MCP of ${name}`} onClick={onRemove}>
            Remove
          </Button>
          <span className={css.switches}>
            <Check label={link.enabled ? 'On' : 'Off'} checked={link.enabled} onChange={(enabled) => onChange({ enabled })} />
          </span>
        </span>
      </div>
      {open && <RightsChoice rights={link} onChange={onChange} />}
      {link.enabled && link.token && (
        <div className={css.link}>
          <CopyField label="MCP link" value={`${window.location.origin}/mcp/${link.token}`} />
        </div>
      )}
      {!link.token && <ErrorText>This link cannot be read any more. Remove it and add it again.</ErrorText>}
      {children}
    </li>
  )
}

/** Ticks for what an agent may do. Files and the shell also need their switch in the app. */
function RightsChoice({ rights, onChange }) {
  return (
    <div className={css.phones} role="group" aria-label="What the agent may do">
      {RIGHTS.map(({ field, label }) => (
        <Check key={field} label={label} checked={rights[field]} onChange={(on) => onChange({ [field]: on })} />
      ))}
      {(rights.canReadFiles || rights.canUseShell) && <p className={ui.muted}>Files and the shell must also be on in the app.</p>}
    </div>
  )
}

/** The link for several phones. Its phones can be ticked at any time and count at once. */
function SharedLink({ link, phones, onChange, onRemove }) {
  const [open, setOpen] = useState(false)
  const count = link.deviceIds.length
  return (
    <LinkRow
      link={link}
      name="Several phones"
      detail={`${count} of ${phones.length} phones`}
      onChange={onChange}
      onRemove={onRemove}
      actions={
        <Button kind="plain" aria-expanded={open} onClick={() => setOpen(!open)}>
          Choose phones
        </Button>
      }
    >
      {open && <PhoneChoice phones={phones} chosen={link.deviceIds} onChange={(deviceIds) => onChange({ deviceIds })} />}
    </LinkRow>
  )
}

/** Ticks for the phones that the shared link reaches. */
function PhoneChoice({ phones, chosen, onChange }) {
  return (
    <div className={css.phones} role="group" aria-label="Phones that the agent can use">
      {phones.map((phone) => (
        <Check key={phone.deviceId} label={`${phoneName(phone)}, ${phone.roomName}`} checked={chosen.includes(phone.deviceId)} onChange={(on) => onChange(withId(chosen, phone.deviceId, on))} />
      ))}
    </div>
  )
}

/** The form for a new link: for several phones, if there is no such link yet, or for one of the phones without one. */
function AddMcp({ phones, free, hasShared, onDone, onClose }) {
  const [target, setTarget] = useState(hasShared ? free[0].deviceId : SEVERAL)
  const [chosen, setChosen] = useState(() => phones.map((phone) => phone.deviceId))
  const [rights, setRights] = useState({ canControl: true, canTakePictures: false, canReadFiles: false, canUseShell: false })
  const several = target === SEVERAL
  return (
    <ApiForm
      label="Add"
      path={several ? '/api/admin/mcp/create-shared' : '/api/admin/mcp/create'}
      send={api}
      fixed={{ ...rights, ...(several ? { deviceIds: chosen } : { deviceId: target }) }}
      validate={() => (several && !chosen.length ? 'Choose at least one phone.' : null)}
      onDone={onDone}
      onClose={onClose}
    >
      <Field label="Link for">
        <select value={target} onChange={(event) => setTarget(event.target.value)} autoFocus>
          {!hasShared && <option value={SEVERAL}>Several phones</option>}
          {free.map((phone) => (
            <option key={phone.deviceId} value={phone.deviceId}>
              Only {phoneName(phone)}, {phone.roomName}
            </option>
          ))}
        </select>
      </Field>
      {several && <PhoneChoice phones={phones} chosen={chosen} onChange={setChosen} />}
      <RightsChoice rights={rights} onChange={(change) => setRights({ ...rights, ...change })} />
    </ApiForm>
  )
}
