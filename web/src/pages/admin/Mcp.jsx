import { useState } from 'react'
import { api } from '../../api.js'
import { ago, phoneName } from '../../core/format.js'
import { useApi, useRemove } from '../../hooks.js'
import ApiForm from '../../ui/ApiForm.jsx'
import { Button, Check, CopyField, ErrorText, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Mcp.module.css'

/**
 * The MCP tab: links that let an AI agent use a phone, one for each phone. The token in a link gives access, so it must
 * not be logged.
 */
export default function Mcp() {
  const { data: links, error, reload } = useApi('/api/admin/mcp/list', { everyMs: 10_000 })
  const { data: rooms, error: roomsError } = useApi('/api/rooms/list', { everyMs: 10_000 })
  const { remove, removeError } = useRemove('/api/admin/mcp/delete', reload)
  const [adding, setAdding] = useState(false)
  const [changeError, setChangeError] = useState(null)
  const free = (rooms ?? [])
    .flatMap((room) => room.devices.map((device) => ({ ...device, roomName: room.roomName })))
    .filter((device) => !links?.some((link) => link.deviceId === device.deviceId))

  const change = async ({ deviceId, enabled, canControl }, fields) => {
    try {
      await api('/api/admin/mcp/update', { deviceId, enabled, canControl, ...fields })
      setChangeError(null)
    } catch (failure) {
      setChangeError(failure.message)
    }
    await reload()
  }

  return (
    <>
      <p className={ui.muted}>Let an AI agent use a phone. Copy its link into the agent as an MCP server. Whoever has the link can use the phone, so keep it private.</p>
      <ErrorText>{removeError ?? changeError ?? error ?? roomsError}</ErrorText>
      {adding ? (
        <AddMcp devices={free} onDone={reload} onClose={() => setAdding(false)} />
      ) : (
        <div>
          <Button reason={links && rooms && !free.length ? (links.length ? 'Every phone has a link.' : 'There is no phone yet.') : null} disabled={!links || !rooms} onClick={() => setAdding(true)}>
            Add MCP
          </Button>
        </div>
      )}
      <ul className={ui.list}>
        {links?.map((link) => (
          <li key={link.deviceId}>
            <div className={ui.row}>
              <span className={ui.rowMain}>
                <strong>{phoneName(link)}</strong>
                <small>{link.lastUsedAt ? `Used ${ago(link.lastUsedAt)}` : 'Not used yet'}</small>
              </span>
              <span className={ui.rowActions}>
                <Button kind="plain" aria-label={`Remove MCP of ${phoneName(link)}`} onClick={() => remove(`Remove the MCP link of "${phoneName(link)}"? Agents that use it lose the phone.`, { deviceId: link.deviceId })}>
                  Remove
                </Button>
                <span className={css.switches}>
                  <Check label="May control" checked={link.canControl} onChange={(canControl) => change(link, { canControl })} />
                  <Check label={link.enabled ? 'On' : 'Off'} checked={link.enabled} onChange={(enabled) => change(link, { enabled })} />
                </span>
              </span>
            </div>
            {link.enabled && link.token && (
              <div className={css.link}>
                <CopyField label="MCP link" value={`${window.location.origin}/mcp/${link.token}`} />
              </div>
            )}
            {!link.token && <ErrorText>This link cannot be read any more. Remove it and add it again.</ErrorText>}
          </li>
        ))}
      </ul>
    </>
  )
}

/** The form that makes a link for one of the phones without one. */
function AddMcp({ devices, onDone, onClose }) {
  const [canControl, setCanControl] = useState(true)
  return (
    <ApiForm label="Add" path="/api/admin/mcp/create" send={api} fixed={{ canControl }} onDone={onDone} onClose={onClose}>
      <Field label="Phone">
        <select name="deviceId" autoFocus>
          {devices.map((device) => (
            <option key={device.deviceId} value={device.deviceId}>
              {phoneName(device)}, {device.roomName}
            </option>
          ))}
        </select>
      </Field>
      <Check label="May control the phone, not only look" checked={canControl} onChange={setCanControl} />
    </ApiForm>
  )
}
