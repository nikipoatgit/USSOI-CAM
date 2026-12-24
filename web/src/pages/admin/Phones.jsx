import { useState } from 'react'
import { Link } from 'react-router-dom'
import { DATA_NAME } from '../../core/features.js'
import { ago, phoneName } from '../../core/format.js'
import { useApi, useRemove } from '../../hooks.js'
import { Button, ErrorText, State } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import Data from './data/Data.jsx'
import Logs from './Logs.jsx'
import Shell from './Shell.jsx'

/**
 * The Phones tab: all phones, with their files, shell and logs. One of these replaces the list until it is closed.
 * Files and shell need the phone to be online.
 */
export default function Phones() {
  const { data: rooms, error, reload } = useApi('/api/user/devices', { everyMs: 5000 })
  const { remove, removeError } = useRemove('/api/admin/devices/remove', reload)
  const devices = rooms?.flatMap((room) => room.devices.map((device) => ({ ...device, roomName: room.roomName })))

  const [logsOf, setLogsOf] = useState(null)
  const [shellOn, setShellOn] = useState(null)
  const [dataOf, setDataOf] = useState(null)
  if (dataOf) return <Data device={dataOf} onClose={() => setDataOf(null)} />
  if (logsOf) return <Logs device={logsOf} onClose={() => setLogsOf(null)} />
  if (shellOn) return <Shell device={shellOn} onClose={() => setShellOn(null)} />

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
              {device.reinstalledAs && <small>App installed again, now {device.reinstalledAs}</small>}
            </Link>
            {device.online ? <State tone="good">Online</State> : <span className={ui.muted}>Offline</span>}
            <span className={ui.rowActions}>
              {device.online && (
                <Button kind="plain" aria-label={`${DATA_NAME} of ${device.name || device.deviceId}`} onClick={() => setDataOf(device)}>
                  {DATA_NAME}
                </Button>
              )}
              {device.online && (
                <Button kind="plain" aria-label={`Shell on ${device.name || device.deviceId}`} onClick={() => setShellOn(device)}>
                  Shell
                </Button>
              )}
              <Button kind="plain" aria-label={`Logs of ${device.name || device.deviceId}`} onClick={() => setLogsOf(device)}>
                Logs
              </Button>
              <Button
                kind="plain"
                aria-label={`Remove ${device.name || device.deviceId}`}
                onClick={() =>
                  remove(`Remove "${device.name || device.deviceId}"? It appears again if the phone signs in again.`, { deviceId: device.deviceId })
                }
              >
                Remove
              </Button>
            </span>
          </li>
        ))}
      </ul>
    </>
  )
}
