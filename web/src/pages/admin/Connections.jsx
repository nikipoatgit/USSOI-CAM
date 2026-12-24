import { phoneName } from '../../core/format.js'
import { useApi } from '../../hooks.js'
import { ErrorText, State } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

/**
 * The Connections tab: phones that are connected or watched, with the browsers on each. It is read again every 5
 * seconds.
 */
export default function Connections() {
  const { data: devices, error } = useApi('/api/admin/connections/list', { everyMs: 5000 })
  return (
    <>
      <ErrorText>{error}</ErrorText>
      {devices?.length === 0 && <p className={ui.muted}>Nothing is connected.</p>}
      <ul className={ui.list}>
        {devices?.map((device) => (
          <li key={device.deviceId} className={ui.row}>
            <span className={ui.rowMain}>
              <strong>{phoneName(device)}</strong>
              <small>
                Room {device.roomName}, {device.deviceId}
              </small>
              {device.browsers.length === 0 && <small>No browsers</small>}
              {device.browsers.map((browser) => (
                <small key={browser.peerId}>
                  Browser of {browser.userId}, {browser.role.toLowerCase()} ({browser.peerId})
                </small>
              ))}
            </span>
            <State tone={device.online ? 'good' : 'muted'}>{device.online ? 'Online' : 'Offline'}</State>
          </li>
        ))}
      </ul>
    </>
  )
}
