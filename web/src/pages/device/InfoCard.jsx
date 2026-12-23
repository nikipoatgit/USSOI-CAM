import { useState } from 'react'
import { Link } from '../../core/ControlClient.js'
import { bytes } from '../../core/format.js'
import { Button, Card } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './InfoCard.module.css'

export default function InfoCard({ model, view }) {
  const [info, setInfo] = useState(null)
  const { device } = view
  const id = device?.identity
  const load = async () => {
    const answer = await model.command('Get device info', 'getInfo')
    if (answer) setInfo(answer)
  }
  const reason = (view.link !== Link.READY && 'Not connected to the ground station.') || (!view.online && 'The phone is offline.') || null
  const rows = [
    ['Phone', id && `${id.manufacturer} ${id.model}`],
    ['Android', id && `${id.androidVersion} (SDK ${id.sdk})`],
    ['Processor', id && [id.processor, `${id.cores} cores`, id.abis.join(', ')].filter(Boolean).join(', ')],
    ['SIM', id && [id.simOperator, id.simState].filter(Boolean).join(', ')],
    ['App', device?.appVersion],
    ['Ground station', view.serverVersion],
    ['Memory', info && `${bytes(info.ramFreeBytes)} free of ${bytes(info.ramTotalBytes)}`],
    ...(info?.storage ?? []).map((s) => [s.label || 'Storage', `${bytes(s.freeBytes)} free of ${bytes(s.totalBytes)}`]),
    ...(info?.cells ?? []).map((cell) => [
      `${cell.technology} cell${cell.serving ? ' (in use)' : ''}`,
      Object.entries(cell.metrics).map(([key, value]) => `${key} ${value}`).join(', '),
    ]),
  ].filter(([, value]) => value)

  return (
    <Card title="Device info" extra={<Button reason={reason} onClick={load}>{info ? 'Refresh' : 'More'}</Button>}>
      {!device && <p className={ui.muted}>This phone has not reported its details yet.</p>}
      <dl className={css.rows}>
        {rows.map(([label, value], index) => (
          <div key={index}>
            <dt>{label}</dt>
            <dd>{value}</dd>
          </div>
        ))}
      </dl>
    </Card>
  )
}
