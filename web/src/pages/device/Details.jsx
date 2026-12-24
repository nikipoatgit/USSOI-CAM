import { useCallback, useEffect, useState } from 'react'
import { StreamMode, StreamState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { bytes, megabits } from '../../core/format.js'
import { telemetryRows } from '../../core/telemetry.js'
import { Button } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Panel.module.css'

const MODES = { [StreamMode.WEBRTC]: 'WebRTC', [StreamMode.H264_UDP]: 'H.264 over UDP' }

/**
 * The Details tab: numbers of the running stream, all telemetry, and what the phone is. Memory, storage and cells are
 * asked from the phone when the tab opens, when the phone comes back, and on Refresh.
 */
export default function Details({ model, view, reasons, stats }) {
  const [info, setInfo] = useState(null)
  const { deviceHello, telemetry } = view
  const id = deviceHello?.identity
  const load = useCallback(async () => {
    const answer = await model.command('Reading the device details', 'getDeviceInfo')
    if (answer) setInfo(answer)
  }, [model])

  const reachable = reasons.unreachable === null
  useEffect(() => {
    if (!reachable) return undefined
    const first = setTimeout(load)
    return () => clearTimeout(first)
  }, [reachable, load])

  return (
    <>
      <Rows title="Video" rows={videoRows(view.state?.stream, stats)} />
      <Rows title="Telemetry" rows={(telemetry ? telemetryRows(telemetry) : []).map(({ label, value, alert }) => [label, value, alert])} />
      <Rows
        title="Phone"
        extra={
          <Button kind="plain" reason={reasons.unreachable} onClick={load}>
            Refresh
          </Button>
        }
        rows={[
          ['Model', id && `${id.manufacturer} ${id.model}`],
          ['Android', id && `${id.androidVersion} (SDK ${id.sdkVersion})`],
          ['Processor', id && [id.processor, `${id.cpuCoreCount} cores`, id.abis.join(', ')].filter(Boolean).join(', ')],
          ['SIM', id && [id.simOperator, id.simState].filter(Boolean).join(', ')],
          ['Memory', info && `${bytes(info.ramFreeBytes)} free of ${bytes(info.ramTotalBytes)}`],
          ...(info?.storage ?? []).map((s) => [`${s.label || 'Phone'} storage`, `${bytes(s.freeBytes)} free of ${bytes(s.totalBytes)}`]),
          ...(info?.cells ?? []).map((cell) => [
            `${cell.technology} cell${cell.serving ? ', in use' : ''}`,
            Object.entries(cell.metrics).map(([key, value]) => `${key} ${value}`).join(', '),
          ]),
          ['App version', deviceHello?.appVersion],
          ['Server version', view.serverVersion],
        ]}
      />
    </>
  )
}

/**
 * Rows about the live stream, or none when nothing is live.
 *
 * @param {object} [stream] stream part of the phone's state
 * @param {?object} stats from `useStreamStats`, null when this browser does not play the stream
 * @returns {Array<[string, ?string]>}
 */
function videoRows(stream, stats) {
  if (stream?.phase !== Phase.LIVE) return []
  const { video, mode } = stream
  return [
    ['Mode', MODES[mode]],
    ['Phone sends', video && `${video.width}x${video.height} at ${video.fps} fps${video.bitrateBps > 0 ? `, ${megabits(video.bitrateBps)}` : ''}`],
    ['Frames lost', stats && String(stats.framesLost)],
    ['Path', stats?.path],
  ]
}

/**
 * A titled group of rows of [label, value, alert]. Rows without a value are left out, and so is an empty group.
 * `extra` stands beside the title. A row with `alert` is red.
 */
function Rows({ title, extra, rows }) {
  const known = rows.filter(([, value]) => value)
  if (!known.length) return null
  return (
    <section className={css.group}>
      <header className={css.head}>
        <h2>{title}</h2>
        {extra}
      </header>
      <dl className={css.rows}>
        {known.map(([label, value, alert], index) => (
          <div key={index}>
            <dt>{label}</dt>
            <dd className={alert ? ui.bad : undefined}>{value}</dd>
          </div>
        ))}
      </dl>
    </section>
  )
}
