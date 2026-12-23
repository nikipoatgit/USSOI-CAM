import { useCallback, useEffect, useState } from 'react'
import { StreamMode, StreamState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { Link } from '../../core/ControlClient.js'
import { bytes, megabits } from '../../core/format.js'
import { readings } from '../../core/telemetry.js'
import { Button } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Panel.module.css'

const MODES = { [StreamMode.WEBRTC]: 'WebRTC', [StreamMode.H264_UDP]: 'H.264 over UDP' }

export default function Details({ model, view, stats }) {
  const [info, setInfo] = useState(null)
  const { device, telemetry } = view
  const id = device?.identity
  const reason = (view.link !== Link.READY && 'Not connected to the ground station.') || (!view.online && 'The phone is offline.') || null
  const load = useCallback(async () => {
    const answer = await model.command('Reading the device details', 'getInfo')
    if (answer) setInfo(answer)
  }, [model])

  const reachable = !reason
  useEffect(() => {
    if (!reachable) return undefined
    const first = setTimeout(load)
    return () => clearTimeout(first)
  }, [reachable, load])

  return (
    <>
      <Rows title="Video" rows={videoRows(view.state?.stream, stats)} />
      <Rows title="Telemetry" rows={(telemetry ? readings(telemetry) : []).map(({ label, value, alert }) => [label, value, alert])} />
      <Rows
        title="Phone"
        extra={
          <Button kind="plain" reason={reason} onClick={load}>
            Refresh
          </Button>
        }
        rows={[
          ['Model', id && `${id.manufacturer} ${id.model}`],
          ['Android', id && `${id.androidVersion} (SDK ${id.sdk})`],
          ['Processor', id && [id.processor, `${id.cores} cores`, id.abis.join(', ')].filter(Boolean).join(', ')],
          ['SIM', id && [id.simOperator, id.simState].filter(Boolean).join(', ')],
          ['Memory', info && `${bytes(info.ramFreeBytes)} free of ${bytes(info.ramTotalBytes)}`],
          ...(info?.storage ?? []).map((s) => [`${s.label || 'Phone'} storage`, `${bytes(s.freeBytes)} free of ${bytes(s.totalBytes)}`]),
          ...(info?.cells ?? []).map((cell) => [
            `${cell.technology} cell${cell.serving ? ', in use' : ''}`,
            Object.entries(cell.metrics).map(([key, value]) => `${key} ${value}`).join(', '),
          ]),
          ['App version', device?.appVersion],
          ['Server version', view.serverVersion],
        ]}
      />
    </>
  )
}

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

/** Rows of [label, value, alert]; those without a value are left out, and so is an empty group. */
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
