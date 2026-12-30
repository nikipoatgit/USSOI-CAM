import { useEffect, useRef, useState } from 'react'
import { recordingRows } from '../../core/cameraRecordings.js'
import { LAYOUTS, ViewMode, connected, namesOf, slideLabel, stepped, swapped } from '../../core/cameraView.js'
import { pictureRect, placeTiles } from '../../core/pictureGeometry.js'
import css from './CameraOverlay.module.css'
import CameraStates from './CameraStates.jsx'
import CameraTiles from './CameraTiles.jsx'

/**
 * What lies over the picture of a phone with several cameras: the arrows and the name of the camera, or the tiles of
 * the grid. Before the start it says what Start will show. It draws only what the phone reports, and says "Changing"
 * until the phone shows what was asked for.
 *
 * @param {object} props
 * @param {object} props.view snapshot of the DeviceModel
 * @param {object} props.reasons from `controlReasons`
 * @param {object} props.choices from `useVideoChoices`, with `several` set
 * @param {import('react').ReactNode} props.stats the line about the stream, for the top left corner
 * @param {boolean} props.hasPicture whether this browser shows the phone's picture now, and the phone says what is in it
 */
export default function CameraOverlay({ view, reasons, choices, hasPicture, stats }) {
  const { cameras, several } = choices
  const { shown, wanted, change } = several
  const stream = view.state?.stream
  const overlay = useRef(null)
  const box = useSize(overlay)
  const rows = recordingRows(cameras, view.state)
  const locked = reasons.changeView
  const top = <div className={css.top}>{stats}</div>

  if (shown.mode === ViewMode.GRID) {
    const picture = hasPicture && pictureRect(box, stream.video ?? {}, stream.rotationDegrees)
    return (
      <div ref={overlay} className={css.overlay}>
        {picture ? (
          <CameraTiles
            picture={picture}
            tiles={placeTiles(stream.tiles, stream.video, stream.rotationDegrees)}
            rows={rows}
            changing={Boolean(wanted)}
            locked={locked}
            stats={stats}
            onSwap={(a, b) => change((choice) => swapped(choice, a, b))}
          />
        ) : (
          top
        )}
        {!hasPicture && (
          <p className={css.label}>
            {LAYOUTS.find(({ layout }) => layout === shown.layout).name}: {namesOf(cameras, shown.cameraIds)}
          </p>
        )}
      </div>
    )
  }

  const others = connected(cameras).some((camera) => camera.cameraId !== shown.slide)
  const row = rows.find(({ cameraId }) => cameraId === shown.slide)
  const step = (by) => change((choice) => stepped(cameras, choice, by))
  return (
    <div ref={overlay} className={css.overlay}>
      {others && (
        <>
          <Arrow side="previous" locked={locked} onClick={() => step(-1)} />
          <Arrow side="next" locked={locked} onClick={() => step(1)} />
        </>
      )}
      {row && cameras.length > 1 && (
        <p className={css.label} role="status" aria-label="Camera">
          <span className={css.name}>{slideLabel(cameras, shown.slide)}</span>
          <CameraStates row={row} />
          {wanted && <span>{wanted.mode === ViewMode.SLIDE ? `Changing to ${namesOf(cameras, [wanted.slide])}…` : 'Changing…'}</span>}
        </p>
      )}
      {top}
    </div>
  )
}

/** The button at one edge of the picture. `side` is `previous` or `next`. */
function Arrow({ side, locked, onClick }) {
  return (
    <button
      type="button"
      className={`${css.arrow} ${css[side]}`}
      aria-label={side === 'next' ? 'Next camera' : 'Previous camera'}
      aria-keyshortcuts={side === 'next' ? 'ArrowRight' : 'ArrowLeft'}
      title={locked || undefined}
      disabled={Boolean(locked)}
      onClick={onClick}
    >
      <svg viewBox="0 0 12 20" aria-hidden="true">
        <path d={side === 'next' ? 'M2 2l8 8-8 8' : 'M10 2l-8 8 8 8'} />
      </svg>
    </button>
  )
}

/** The size of an element in pixels, also after it changes. 0 by 0 before the first measurement. */
function useSize(ref) {
  const [size, setSize] = useState({ width: 0, height: 0 })
  useEffect(() => {
    const observer = new ResizeObserver(([entry]) => {
      const { width, height } = entry.contentRect
      setSize({ width, height })
    })
    observer.observe(ref.current)
    return () => observer.disconnect()
  }, [ref])
  return size
}
