import { useApi } from '../../hooks.js'
import { Badge, Card, ErrorText } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

export default function Connections() {
  const { data: devices, error } = useApi('/api/admin/connections', { everyMs: 5000 })
  return (
    <>
      <ErrorText>{error}</ErrorText>
      <Card title="Open connections">
        {devices?.length === 0 && <p className={ui.muted}>Nothing is connected.</p>}
        <div className={ui.tableWrap}>
          <table className={ui.table}>
            <tbody>
              {devices?.map((device) => (
                <tr key={device.deviceId}>
                  <td>
                    {device.name || 'Unnamed phone'}
                    <div className={ui.id}>{device.deviceId}</div>
                  </td>
                  <td>{device.roomId}</td>
                  <td>
                    <Badge tone={device.online ? 'good' : 'neutral'}>{device.online ? 'Phone online' : 'Phone offline'}</Badge>
                  </td>
                  <td>
                    {device.browsers.length === 0 && <span className={ui.muted}>no browsers</span>}
                    {device.browsers.map((browser) => (
                      <div key={browser.peerId}>
                        {browser.userId} ({browser.role.toLowerCase()}) <span className={ui.id}>{browser.peerId}</span>
                      </div>
                    ))}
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
