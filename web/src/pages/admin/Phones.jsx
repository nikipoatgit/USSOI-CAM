import { Link } from 'react-router-dom'
import { ago, phoneName } from '../../core/format.js'
import { useApi, useRemove } from '../../hooks.js'
import { Button, ErrorText, State } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

export default function Phones() {
  const { data: rooms, error, reload } = useApi('/api/user/devices', { everyMs: 5000 })
  const { remove, removeError } = useRemove('/api/admin/devices/remove', reload)
  const devices = rooms?.flatMap((room) => room.devices.map((device) => ({ ...device, roomName: room.roomName })))

  return (
    <>
      <ErrorText>{removeError ?? error}</ErrorText>
      {devices?.length === 0 && <p className={ui.muted}>No phones.</p>}
      <ul className={ui.list}>
        {devices?.map((device) => (
          <li key={device.deviceId} className={ui.row}>
            <Link className={ui.rowMain} to={`/device/${encodeURIComponent(device.deviceId)}`}>
              <strong>{phoneName(device)}</strong>
              <small>
                {device.roomName}
                {!device.online && `, seen ${ago(device.lastSeenMs)}`}
              </small>
              <small>{device.deviceId}</small>
            </Link>
            {device.online ? <State tone="good">Online</State> : <span className={ui.muted}>Offline</span>}
            <Button
              kind="plain"
              aria-label={`Remove ${device.name || device.deviceId}`}
              onClick={() =>
                remove(`Remove "${device.name || device.deviceId}"? It appears again if the phone signs in again.`, { deviceId: device.deviceId })
              }
            >
              Remove
            </Button>
          </li>
        ))}
      </ul>
    </>
  )
}
