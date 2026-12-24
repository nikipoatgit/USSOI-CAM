import { Suspense, useState } from 'react'
import { api } from '../../api.js'
import { phoneName } from '../../core/format.js'
import { commandName, commandsCsv, dayOf, isFailure, resultText, spanOf, telemetryCsv } from '../../core/adminLogs.js'
import { useApi } from '../../hooks.js'
import { lazyPart } from '../../ui/lazyPart.js'
import { Button, ErrorText, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import Graph from './Graph.jsx'
import css from './Logs.module.css'

const MapHistory = lazyPart(() => import('./MapHistory.jsx'))

const TABS = ['Readings', 'Map history']
/** Commands in the list before "Show more". */
const SHOWN = 20

/**
 * Telemetry and commands of one phone, or the way it went, on a day or several. Days are in this computer's time zone.
 *
 * @param {object} props
 * @param {{deviceId: string, name: string}} props.device
 * @param {function(): void} props.onClose
 */
export default function Logs({ device, onClose }) {
  const today = dayOf(new Date())
  const [first, setFirst] = useState(today)
  const [last, setLast] = useState(today)
  const [tab, setTab] = useState(TABS[0])
  const span = spanOf(first, last)
  const days = `${first}_${last}`

  return (
    <>
      <div className={ui.pageHead}>
        <h2>Logs of {phoneName(device)}</h2>
        <nav className={css.tabs} aria-label="Logs">
          {TABS.map((name) => (
            <button key={name} type="button" className={ui.tab} aria-pressed={name === tab} onClick={() => setTab(name)}>
              {name}
            </button>
          ))}
        </nav>
        <Button kind="plain" onClick={onClose}>
          Close
        </Button>
      </div>
      <div className={css.days}>
        <Field label="From">
          <input type="date" value={first} max={today} onChange={(event) => setFirst(event.target.value)} />
        </Field>
        <Field label="To">
          <input type="date" value={last} max={today} onChange={(event) => setLast(event.target.value)} />
        </Field>
      </div>
      {!span && <ErrorText>The first day must not be after the last.</ErrorText>}
      {span && tab === 'Readings' && (
        <>
          <Telemetry key={`t${days}`} deviceId={device.deviceId} span={span} days={days} />
          <Commands key={`c${days}`} deviceId={device.deviceId} span={span} days={days} />
        </>
      )}
      {span && tab === 'Map history' && (
        <Suspense fallback={<p className={ui.muted}>Loading map…</p>}>
          <MapHistory key={days} deviceId={device.deviceId} {...span} />
        </Suspense>
      )}
    </>
  )
}

/** Signal of the network in use, in dBm. */
const signal = (r) => (r.networkType === 'Wi-Fi' ? r.wifiSignalDbm : r.cellularSignalDbm)

/** Graphs of the readings of the span, with a CSV file of all of them. `days` goes into the file name. */
function Telemetry({ deviceId, span, days }) {
  const { data, error } = useApi('/api/admin/telemetry/samples', { body: { deviceId, ...span } })
  return (
    <section className={ui.section}>
      <Head title="Telemetry" empty={!data?.length} file={`telemetry_${days}.csv`} load={() => telemetryCsv(api, { deviceId, ...span })} />
      <ErrorText>{error}</ErrorText>
      {data?.length === 0 && <p className={ui.muted}>No telemetry on these days.</p>}
      {data?.length > 0 && (
        <>
          <Graph label="Battery" unit="%" range={[0, 100]} span={span} rows={data} value={(r) => r.batteryPercent} />
          <Graph label="Battery temperature" unit="°C" span={span} rows={data} value={(r) => r.batteryTemperatureC} />
          <Graph label="Signal" unit="dBm" span={span} rows={data} value={signal} />
        </>
      )}
    </section>
  )
}

/** The commands that users sent to the phone, with a CSV file. `days` goes into the file name. */
function Commands({ deviceId, span, days }) {
  const { data, error } = useApi('/api/admin/commands/list', { body: { deviceId, ...span } })
  const [all, setAll] = useState(false)
  return (
    <section className={ui.section}>
      <Head title="Commands" empty={!data?.length} file={`commands_${days}.csv`} load={() => commandsCsv(api, { deviceId, ...span })} />
      <ErrorText>{error}</ErrorText>
      {data?.length === 0 && <p className={ui.muted}>No commands on these days.</p>}
      <ul className={ui.list}>
        {data?.slice(0, all ? undefined : SHOWN).map((c) => (
          <li key={c.id} className={ui.row}>
            <span className={ui.rowMain}>
              <strong>{commandName(c.command)}</strong>
              {c.detail && <small>{c.detail}</small>}
              <small>
                {new Date(c.timestamp).toLocaleString([], { hour12: false })}, {c.userId}
              </small>
            </span>
            <span className={isFailure(c.result) ? css.failed : ui.muted}>{resultText(c.result)}</span>
          </li>
        ))}
      </ul>
      {!all && data?.length > SHOWN && (
        <div>
          <Button onClick={() => setAll(true)}>Show more</Button>
        </div>
      )}
    </section>
  )
}

/**
 * A heading with a button that saves a CSV file.
 *
 * @param {object} props
 * @param {string} props.title
 * @param {boolean} props.empty whether there is nothing to download
 * @param {string} props.file name of the file
 * @param {function(): Promise<string[]>} props.load gives the pieces of the file
 */
function Head({ title, empty, file, load }) {
  const [error, setError] = useState(null)
  const download = async () => {
    try {
      const url = URL.createObjectURL(new Blob(await load(), { type: 'text/csv' }))
      Object.assign(document.createElement('a'), { href: url, download: file }).click()
      setTimeout(() => URL.revokeObjectURL(url), 10_000)
      setError(null)
    } catch (failure) {
      setError(`Not downloaded. ${failure.message}`)
    }
  }
  return (
    <>
      <div className={ui.pageHead}>
        <h2>{title}</h2>
        <Button aria-label={`Download ${title.toLowerCase()}`} disabled={empty} onClick={download}>
          Download
        </Button>
      </div>
      <ErrorText>{error}</ErrorText>
    </>
  )
}
