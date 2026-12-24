import { useCallback, useEffect, useMemo, useState } from 'react'
import { clock } from '../../core/format.js'
import { SPEEDS, kmh, placeAt, skipRest, timeline } from '../../core/track.js'
import { Button, ErrorText, Field, State } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Logs.module.css'
import PathMap from './PathMap.jsx'
import { useTrack } from './useTrack.js'

const MINUTE = 60_000
const PATHS = { 'Last 5 minutes': 5, 'Last 15 minutes': 15, 'Last hour': 60, 'Last 6 hours': 360, All: Infinity }
const RATES = [1, 10, 60, 300]
const PARTS = 300
const DAY = 24 * 60 * MINUTE

/** Where the phone was: its way on a map, and a timeline to look back, play it, or follow the phone live. */
export default function MapHistory({ deviceId, from, to }) {
  const { track, ready, live, error } = useTrack(deviceId, from, to)
  return (
    <section className={ui.section}>
      <ErrorText>{error}</ErrorText>
      {!ready && !error && <p className={ui.muted}>Loading…</p>}
      {ready && !track.points.length && (
        <p className={ui.muted}>No locations on these days. Location must be on in the settings of the phone.</p>
      )}
      {track.points.length > 0 && <History track={track} live={live} />}
    </section>
  )
}

function History({ track, live }) {
  // `at` is null at the end of the timeline, which moves on while the phone sends.
  const [{ at: chosen, playing }, setTime] = useState({ at: null, playing: false })
  const [minutes, setMinutes] = useState(Infinity)
  const [rate, setRate] = useState(60)
  const [following, setFollowing] = useState(true)
  const start = track.points[0].at
  const end = track.seen.at
  const at = chosen ?? end
  const place = placeAt(track, at)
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

  const show = (next) => {
    setFollowing(true)
    setTime(next)
  }
  const moved = useCallback(() => setFollowing(false), [])
  const speed = place.lost ? 'no location' : `${Math.round(kmh(place.speed))} km/h`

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
