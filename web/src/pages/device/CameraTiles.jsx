import { useEffect, useRef, useState } from 'react'
import { dragOf } from '../../core/pictureGeometry.js'
import css from './CameraOverlay.module.css'
import CameraStates from './CameraStates.jsx'

const percent = (part) => `${part * 100}%`

/**
 * The tiles of the grid over the picture. Two cameras change places by dragging one onto the other, or by selecting
 * first one and then the other. Escape cancels both.
 *
 * @param {object} props
 * @param {{left: number, top: number, width: number, height: number}} props.picture from `pictureRect`
 * @param {object[]} props.tiles from `placeTiles`, by place
 * @param {object[]} props.rows from `recordingRows`, for the names and states
 * @param {boolean} props.changing whether the phone does not show yet what was asked for
 * @param {?string} props.locked why nothing can be changed, or null
 * @param {import('react').ReactNode} props.stats the line about the stream, above what is said here
 * @param {function(string, string): void} props.onSwap gets the ids of the two cameras
 */
export default function CameraTiles({ picture, tiles, rows, changing, locked, stats, onSwap }) {
  const area = useRef(null)
  const press = useRef(null) // { cameraId, x, y, dragging } while a pointer is down
  const [chosen, setChosen] = useState(null) // the camera that was selected first
  const [drag, setDrag] = useState(null) // from `dragOf`, only to draw it
  const [last, setLast] = useState(null) // the last swap, to say when it is done

  const ids = tiles.map((tile) => tile.cameraId)
  const selected = ids.includes(chosen) && !locked ? chosen : null
  const rowOf = (cameraId) => rows.find((row) => row.cameraId === cameraId) ?? { name: `Camera ${cameraId}` }
  const active = Boolean(selected || drag)

  const cancel = () => {
    press.current = null
    setChosen(null)
    setDrag(null)
  }
  useEffect(() => {
    if (!active) return undefined
    const onKey = (event) => event.key === 'Escape' && cancel()
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [active])

  const swap = (a, b) => {
    cancel()
    setLast({ a, b, placeOfB: ids.indexOf(b) })
    onSwap(a, b)
  }
  const select = (cameraId) => {
    if (!selected) setChosen(cameraId)
    else if (selected === cameraId) setChosen(null)
    else swap(selected, cameraId)
  }

  const onPointerDown = (event, cameraId) => {
    if (!event.isPrimary || event.button !== 0) return
    // This press only closes the Layout menu. Without a press the click after it does nothing.
    if (document.querySelector('[popover]:popover-open')) return
    press.current = { cameraId, x: event.clientX, y: event.clientY, dragging: false }
    event.currentTarget.setPointerCapture(event.pointerId)
  }
  /** Draws the drag at this point and returns it, null while the press is still a click. */
  const follow = (event) => {
    if (!press.current) return null
    const next = dragOf(press.current, { x: event.clientX, y: event.clientY }, area.current.getBoundingClientRect(), tiles)
    if (!next) return null
    press.current.dragging = true
    setDrag(next)
    return next
  }
  const onPointerMove = (event) => {
    if (event.buttons) follow(event)
  }
  // Works out the end by itself, because the last move may not be drawn yet, or never came.
  const onPointerUp = (event) => {
    const end = follow(event)
    if (!end) return // the click comes next
    press.current = null
    setDrag(null)
    if (end.over) swap(end.cameraId, end.over)
  }
  const onClick = (event, cameraId) => {
    // A drag also ends with a click, but then its press is over. A click from the keyboard has no detail and no press.
    const dragged = event.detail > 0 && !press.current
    press.current = null
    if (!dragged) select(cameraId)
  }

  let text = ''
  if (selected) text = `${rowOf(selected).name} selected. Select the camera to change places with.`
  else if (changing) text = 'Changing…'
  const done = !text && last && ids[last.placeOfB] === last.a
  if (done) text = `${rowOf(last.a).name} and ${rowOf(last.b).name} have changed places.`

  return (
    <>
      <div ref={area} className={css.picture} style={picture}>
        {tiles.map(({ cameraId, left, top, width, height }, place) => {
          const row = rowOf(cameraId)
          const marks = [
            css.tile,
            selected === cameraId && css.selected,
            drag?.cameraId === cameraId && css.dragged,
            drag?.over === cameraId && css.target,
          ]
          return (
            // By place, so that the focus stays where it is when two cameras change places.
            <button
              key={place}
              type="button"
              className={marks.filter(Boolean).join(' ')}
              style={{ left: percent(left), top: percent(top), width: percent(width), height: percent(height) }}
              aria-pressed={selected === cameraId}
              disabled={Boolean(locked) || tiles.length < 2}
              title={locked || undefined}
              onPointerDown={(event) => onPointerDown(event, cameraId)}
              onPointerMove={onPointerMove}
              onPointerUp={onPointerUp}
              onPointerCancel={cancel}
              onClick={(event) => onClick(event, cameraId)}
            >
              <span className={css.label}>
                <span className={css.name}>{row.name}</span>
                <span className={css.hidden}>
                  , place {place + 1} of {tiles.length}
                </span>
                <CameraStates row={row} />
              </span>
            </button>
          )
        })}
        {drag && (
          <span className={css.moving} style={{ left: drag.x, top: drag.y }} aria-hidden="true">
            {rowOf(drag.cameraId).name}
          </span>
        )}
      </div>
      <div className={css.top}>
        {stats}
        <p className={done ? css.hidden : css.say} role="status" aria-label="Changing places">
          {text}
        </p>
      </div>
    </>
  )
}
