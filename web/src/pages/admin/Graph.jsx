import { useState } from 'react'
import { graphLines, timeOfDay } from '../../core/logs.js'
import css from './Logs.module.css'

/** One value over time. Point at it, or use the arrow keys, to read a moment. */
export default function Graph({ label, unit, range, span, rows, value }) {
  const [chosen, setChosen] = useState(null)
  const points = rows.map((row) => ({ at: row.at, value: value(row) })).filter((point) => point.value !== undefined)
  if (!points.length) return null
  const values = points.map((point) => point.value)
  const [low, high] = range ?? [Math.floor(Math.min(...values) - 1), Math.ceil(Math.max(...values) + 1)]
  const place = (at) => ((at - span.from) / (span.to - span.from)) * 100
  const point = points[Math.min(chosen ?? points.length - 1, points.length - 1)]
  const several = span.to - span.from > 90_000_000 // more than one day, also when the clocks change
  const when = (at) => (several ? `${new Date(at).toLocaleDateString()} ` : '') + timeOfDay(at)

  const pointAt = (event) => {
    const box = event.currentTarget.getBoundingClientRect()
    const at = span.from + ((event.clientX - box.left) / box.width) * (span.to - span.from)
    setChosen(points.reduce((best, p, i) => (Math.abs(p.at - at) < Math.abs(points[best].at - at) ? i : best), 0))
  }
  const onKeyDown = (event) => {
    const step = { ArrowLeft: -1, ArrowRight: 1 }[event.key]
    if (!step) return
    event.preventDefault()
    setChosen(Math.max(0, Math.min(points.length - 1, (chosen ?? points.length - 1) + step)))
  }

  return (
    <figure className={css.graph}>
      <figcaption>
        {label}
        <span>
          <strong>
            {point.value} {unit}
          </strong>{' '}
          {when(point.at)}
        </span>
      </figcaption>
      <div
        className={css.plot}
        tabIndex={0}
        role="slider"
        aria-label={`${label} over time`}
        aria-valuemin={low}
        aria-valuemax={high}
        aria-valuenow={point.value}
        aria-valuetext={`${point.value} ${unit}, ${when(point.at)}`}
        onPointerMove={pointAt}
        onPointerDown={pointAt}
        onPointerLeave={() => setChosen(null)}
        onKeyDown={onKeyDown}
      >
        <svg viewBox="0 0 1000 100" preserveAspectRatio="none" aria-hidden="true">
          {graphLines(points, span, low, high).map((line) => (
            <polyline key={line[0][0]} points={(line.length > 1 ? line : [line[0], line[0]]).map((xy) => xy.join()).join(' ')} />
          ))}
        </svg>
        {chosen !== null && <i style={{ left: `${place(point.at)}%` }} />}
        <small>{high}</small>
        <small>{low}</small>
      </div>
      <div className={css.times}>
        <span>{when(span.from)}</span>
        <span>{several ? new Date(span.to - 1).toLocaleDateString() : '24:00'}</span>
      </div>
    </figure>
  )
}
