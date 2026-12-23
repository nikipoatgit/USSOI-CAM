import { duration } from '../../core/format.js'
import { readings } from '../../core/telemetry.js'
import { useNow } from '../../hooks.js'
import ui from '../../ui/ui.module.css'
import css from './KeyValues.module.css'

const STALE_MS = 6000

/** The few values an operator needs all the time. The rest is in the panel, unless something is wrong with it. */
export default function KeyValues({ telemetry, atMs, online }) {
  const now = useNow()
  if (!telemetry) return <p className={`${css.values} ${ui.muted}`}>{online && 'Waiting for telemetry…'}</p>
  const age = now - atMs
  const stale = age > STALE_MS
  return (
    <dl className={`${css.values} ${stale ? css.stale : ''}`} aria-label="Telemetry">
      {stale && <span className={ui.warn}>Old values, {duration(age)}</span>}
      {readings(telemetry)
        .filter((row) => row.key || row.alert)
        .map(({ label, value, alert }) => (
          <div key={label}>
            <dt>{label}</dt>
            <dd className={alert ? css.alert : undefined}>{value}</dd>
          </div>
        ))}
    </dl>
  )
}
