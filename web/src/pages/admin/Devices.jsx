import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../../api.js'
import { ago } from '../../core/format.js'
import { useApi } from '../../hooks.js'
import { Badge, Button, Card, ErrorText } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

export default function Devices() {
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
      <Card title="Devices">
        {devices?.length === 0 && <p className={ui.muted}>No devices.</p>}
        <div className={ui.tableWrap}>
          <table className={ui.table}>
            <tbody>
              {devices?.map((device) => (
                <tr key={device.deviceId}>
                  <td>
                    <Link to={`/device/${encodeURIComponent(device.deviceId)}`}>{device.name || 'Unnamed phone'}</Link>
                    <div className={ui.id}>{device.deviceId}</div>
                  </td>
                  <td>{device.roomName}</td>
                  <td>{device.online ? <Badge tone="good">Online</Badge> : <span className={ui.muted}>seen {ago(device.lastSeenMs)}</span>}</td>
                  <td>
                    <Button kind="danger" onClick={() => remove(device)}>
                      Remove
                    </Button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </Card>
    </>
  )
}
