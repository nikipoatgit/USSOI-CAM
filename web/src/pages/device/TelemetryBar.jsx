import { bytes } from '../../core/format.js'
import { useNow } from '../../hooks.js'
import css from './TelemetryBar.module.css'

const STALE_MS = 6000
const THERMAL = ['normal', 'light', 'moderate', 'severe', 'critical', 'emergency', 'shutdown']

/** Unknown values are left out rather than shown as zero. */
function readings(t) {
  const has = (value) => value !== undefined
  const list = []
  if (has(t.batteryPercent)) list.push(['Battery', `${t.batteryPercent}%`, t.batteryPercent <= 20])
  if (has(t.batteryCurrentMa)) list.push(['Current', `${t.batteryCurrentMa} mA`])
  if (has(t.batteryTempC)) list.push(['Battery temp', `${t.batteryTempC.toFixed(1)} °C`, t.batteryTempC >= 45])
  if (has(t.thermalStatus)) list.push(['Thermal', THERMAL[t.thermalStatus] ?? String(t.thermalStatus), t.thermalStatus >= 3])
  if (t.networkLabel) list.push(['Network', t.networkLabel])
  if (has(t.cellDbm)) list.push(['Cell', `${t.cellDbm} dBm`])
  if (has(t.wifiDbm)) list.push(['Wi-Fi', `${t.wifiDbm} dBm`])
  list.push(['Up', `${bytes(t.uploadBytesPerS)}/s`], ['Down', `${bytes(t.downloadBytesPerS)}/s`], ['Session', bytes(t.sessionBytes)])
  const { location } = t
  if (location && has(location.speedMps)) list.push(['Speed', `${location.speedMps.toFixed(1)} m/s`])
  if (location && has(location.altitudeM)) list.push(['Altitude', `${location.altitudeM.toFixed(0)} m`])
  if (!location) list.push(['GPS', 'no fix'])
  return list
}

export default function TelemetryBar({ telemetry, atMs, online }) {
  const now = useNow()
  if (!telemetry) return <div className={css.bar}>{online ? 'Waiting for telemetry…' : 'No telemetry: the phone is offline.'}</div>
  const age = now - atMs
  const stale = age > STALE_MS
  return (
    <div className={`${css.bar} ${stale ? css.stale : ''}`}>
      {stale && <span className={css.alert}>Old data, {Math.round(age / 1000)} s</span>}
      {readings(telemetry).map(([label, value, alert]) => (
        <span key={label} className={css.item}>
          <small>{label}</small>
          <span className={alert ? css.alert : css.value}>{value}</span>
        </span>
      ))}
    </div>
  )
}
