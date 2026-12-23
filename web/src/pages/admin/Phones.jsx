import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../../api.js'
import { ago } from '../../core/format.js'
import { useApi } from '../../hooks.js'
import { Button, ErrorText, State } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

export default function Phones() {
  const { data: rooms, error, reload } = useApi('/api/user/devices', { everyMs: 5000 })
  const [actionError, setActionError] = useState(null)
  const devices = rooms?.flatMap((room) => room.devices.map((device) => ({ ...device, roomName: room.roomName })))

  const remove = async ({ deviceId, name }) => {
    if (!window.confirm(`Remove "${name || deviceId}"? It appears again if the phone signs in again.`)) return
    try {
      await api('/api/admin/devices/remove', { deviceId })
      setActionError(null)
      await reload()
    } catch (failure) {
      setActionError(failure.message)
    }
  }

  return (
    <>
      <ErrorText>{actionError ?? error}</ErrorText>
      {devices?.length === 0 && <p className={ui.muted}>No phones.</p>}
      <ul className={ui.list}>
        {devices?.map((device) => (
          <li key={device.deviceId} className={ui.row}>
            <Link className={ui.rowMain} to={`/device/${encodeURIComponent(device.deviceId)}`}>
              <strong>{device.name || 'Unnamed phone'}</strong>
              <small>
                {device.roomName}
                {!device.online && `, seen ${ago(device.lastSeenMs)}`}
              </small>
              <small>{device.deviceId}</small>
            </Link>
            {device.online ? <State tone="good">Online</State> : <span className={ui.muted}>Offline</span>}
            <Button kind="plain" aria-label={`Remove ${device.name || device.deviceId}`} onClick={() => remove(device)}>
              Remove
            </Button>
          </li>
        ))}
      </ul>
    </>
  )
}
