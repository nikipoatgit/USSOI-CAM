import { duration } from '../../core/format.js'
import { telemetryRows } from '../../core/telemetry.js'
import { useNow } from '../../hooks.js'
import ui from '../../ui/ui.module.css'
import css from './KeyValues.module.css'

/** Telemetry older than this is marked as old, in milliseconds. */
const STALE_MS = 6000

/**
 * The few values an operator needs all the time. The rest is in the panel, unless something is wrong with it.
 *
 * @param {object} props
 * @param {?object} props.telemetry the last telemetry message, or null before the first
 * @param {number} props.atMs when it arrived, on this computer's clock
 * @param {boolean} props.online whether the phone is online
 */
export default function KeyValues({ telemetry, atMs, online }) {
  const now = useNow()
  if (!telemetry) return <p className={`${css.values} ${ui.muted}`}>{online && 'Waiting for telemetry…'}</p>
  const age = now - atMs
  const stale = age > STALE_MS
  return (
    <dl className={`${css.values} ${stale ? css.stale : ''}`} aria-label="Telemetry">
      {stale && <span className={ui.warn}>Old values, {duration(age)}</span>}
      {telemetryRows(telemetry)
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
