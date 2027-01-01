import { useCallback, useEffect, useMemo, useState } from 'react'
import { clock } from '../../core/format.js'
import { gpxOf } from '../../core/gpx.js'
import { SPEEDS, locationAt, skipRest, timeline, toKmh } from '../../core/locationTrack.js'
import { saveFile } from '../../core/saveFile.js'
import { Button, ErrorText, Field, State } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Logs.module.css'
import PathMap from './PathMap.jsx'
import { useLocationTrack } from './useLocationTrack.js'

const MINUTE = 60_000
/** How much of the way to draw before the chosen time, in minutes. */
const PATHS = { 'Last 5 minutes': 5, 'Last 15 minutes': 15, 'Last hour': 60, 'Last 6 hours': 360, All: Infinity }
/** Play speeds, as multiples of real time. */
const RATES = [1, 10, 60, 300]
/** How many parts the strip above the timeline has. */
const PARTS = 300
const DAY = 24 * 60 * MINUTE

/**
 * Where the phone was: its way on a map, and a timeline to look back, play it, or follow the phone live.
 *
 * @param {object} props a new span needs a new `key`, because the chosen time belongs to it
 * @param {string} props.deviceId
 * @param {string} props.days the chosen days, for the name of a saved file
 * @param {number} props.from start in milliseconds since 1970
 * @param {number} props.to end in milliseconds since 1970; when it has not come yet, new locations are added
 */
export default function MapHistory({ deviceId, days, from, to }) {
  const { track, ready, live, error } = useLocationTrack(deviceId, from, to)
  return (
    <section className={ui.section}>
      <ErrorText>{error}</ErrorText>
      {!ready && !error && <p className={ui.muted}>Loading…</p>}
      {ready && !track.points.length && (
        <p className={ui.muted}>No locations on these days. Location must be on in the settings of the phone.</p>
      )}
      {track.points.length > 0 && <History track={track} live={live} days={days} />}
    </section>
  )
}

/**
 * The map with its speed legend, timeline and play controls.
 *
 * @param {object} props
 * @param {{points: object[], seen: object}} props.track from `useLocationTrack`, with at least one point
 * @param {boolean} props.live whether the phone sends locations at the moment
 * @param {string} props.days
 */
function History({ track, live, days }) {
  // `at` is null at the end of the timeline, which moves on while the phone sends.
  const [{ at: chosen, playing }, setTime] = useState({ at: null, playing: false })
  const [minutes, setMinutes] = useState(Infinity)
  const [rate, setRate] = useState(60)
  const [following, setFollowing] = useState(true)
  const start = track.points[0].at
  const end = track.seen.at
  const at = chosen ?? end
  const location = locationAt(track, at)
  const when = (ms) => (end - start > DAY ? `${new Date(ms).toLocaleDateString()} ` : '') + clock(ms)
  const atEnd = chosen === null

  useEffect(() => {
    if (!playing) return
    let frame
    let last = performance.now()
    const step = (now) => {
      const ms = Math.max(0, now - last) * rate
      last = now
      setTime((time) => {
        if (time.at === null) return { at: null, playing: false }
        const next = skipRest(track, time.at + ms)
        return next >= end ? { at: null, playing: false } : { at: next, playing: true }
      })
      frame = requestAnimationFrame(step)
    }
    frame = requestAnimationFrame(step)
    return () => cancelAnimationFrame(frame)
  }, [playing, rate, track, end])

  /** Goes to another time, and lets the map follow the phone again. */
  const show = (next) => {
    setFollowing(true)
    setTime(next)
  }
  const moved = useCallback(() => setFollowing(false), [])
  const speed = location.lost ? 'no location' : `${Math.round(toKmh(location.speed))} km/h`

  return (
    <>
      <PathMap track={track} from={Math.max(start, at - minutes * MINUTE)} to={at} playing={playing} following={following} onMoved={moved} />
      <ul className={css.speeds} aria-label="Speed in km/h">
        {SPEEDS.map(({ from, color }, i) => (
          <li key={from}>
            <i style={{ background: color }} />
            {i === 0 ? `Under ${SPEEDS[1].from}` : SPEEDS[i + 1] ? `${from}–${SPEEDS[i + 1].from}` : `Over ${from} km/h`}
          </li>
        ))}
      </ul>
      <div className={css.now}>
        <p>
          <strong>{when(at)}</strong> {speed}
        </p>
        {live && atEnd && <State tone="good">Live</State>}
        {live && !atEnd && <Button onClick={() => show({ at: null, playing: false })}>Go live</Button>}
      </div>
      <div>
        <Strip track={track} />
        <input
          type="range"
          className={css.time}
          aria-label="Time"
          aria-valuetext={`${when(at)}, ${speed}`}
          min={start}
          max={end}
          step={1000}
          value={at}
          onChange={(event) => {
            const value = Number(event.target.value)
            show((time) => (value > end - 1000 ? { at: null, playing: false } : { ...time, at: value }))
          }}
        />
        <div className={css.ends}>
          <span>{when(start)}</span>
          <span>{when(end)}</span>
        </div>
      </div>
      <div className={css.play}>
        <Button
          kind="primary"
          disabled={track.points.length < 2}
          onClick={() => (playing ? setTime({ at, playing: false }) : show({ at: atEnd ? start : at, playing: true }))}
        >
          {playing ? 'Pause' : 'Play'}
        </Button>
        <Field label="Play speed">
          <select value={rate} onChange={(event) => setRate(Number(event.target.value))}>
            {RATES.map((times) => (
              <option key={times} value={times}>
                {times}×
              </option>
            ))}
          </select>
        </Field>
        <Field label="Path">
          <select value={minutes} onChange={(event) => setMinutes(Number(event.target.value))}>
            {Object.entries(PATHS).map(([label, value]) => (
              <option key={label} value={value}>
                {label}
              </option>
            ))}
          </select>
        </Field>
        <Button onClick={() => saveFile(`path_${days}.gpx`, 'application/gpx+xml', [gpxOf(days, track)])}>Save as GPX</Button>
      </div>
    </>
  )
}

/** When the phone moved, in the colours of the map: tall while it moved, low at rest, empty without locations. */
function Strip({ track }) {
  const parts = useMemo(() => timeline(track, PARTS), [track])
  return (
    <svg className={css.strip} viewBox={`0 0 ${PARTS} 10`} preserveAspectRatio="none" aria-hidden="true">
      {parts.map((level, i) =>
        level === null ? null : level < 0 ? (
          <rect key={i} x={i} y={8} width={1.05} height={2} fill="#666" />
        ) : (
          <rect key={i} x={i} y={0} width={1.05} height={10} fill={SPEEDS[level].color} />
        ),
      )}
    </svg>
  )
}
