import { useEffect, useRef } from 'react'
import { ViewLayout } from '../../gen/ussoi/v1/ussoi_pb.js'
import { LAYOUTS, ViewMode, withCamera } from '../../core/cameraView.js'
import { cameraName } from '../../core/videoSettings.js'
import { Button, Check } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './ViewControls.module.css'

/** The tiles of each drawn layout, as x, y, width and height in a picture of 24 by 16. */
const DRAWN = {
  [ViewLayout.EQUAL]: [[0, 0, 11, 7], [13, 0, 11, 7], [0, 9, 11, 7], [13, 9, 11, 7]],
  [ViewLayout.ONE_LARGE]: [[0, 0, 16, 16], [18, 0, 6, 4], [18, 6, 6, 4], [18, 12, 6, 4]],
  [ViewLayout.SIDE_BY_SIDE]: [[0, 0, 11, 10], [13, 0, 11, 10], [4, 12, 7, 4], [13, 12, 7, 4]],
}

/** Name of each mode on its button. */
const MODES = [
  [ViewMode.SLIDE, 'Slide'],
  [ViewMode.GRID, 'Grid'],
]

/**
 * One camera or several at once, and for several the Layout menu. It draws what the phone shows, or before the start
 * what it will show. Nothing for viewers, and nothing for a phone that has or runs only
 * one camera at a time: there the arrows on the picture are enough.
 */
export default function ViewControls({ reasons, choices }) {
  const { cameras, several } = choices
  if (reasons.viewer || cameras.length < 2 || several.maxView < 2) return null
  const { shown, change } = several
  return (
    <div className={css.view}>
      <div role="group" aria-label="Cameras in the picture" title={reasons.changeView || undefined}>
        {MODES.map(([mode, name]) => (
          <button
            key={mode}
            type="button"
            className={ui.tab}
            aria-pressed={shown.mode === mode}
            disabled={Boolean(reasons.changeView)}
            onClick={() => change((choice) => (choice.mode === mode ? choice : { ...choice, mode }))}
          >
            {name}
          </button>
        ))}
      </div>
      {shown.mode === ViewMode.GRID && <LayoutMenu reasons={reasons} choices={choices} />}
    </div>
  )
}

/**
 * The button Layout with its menu: the layouts, and a tick for each camera in the picture. Every change applies at
 * once. The browser closes a popover on Escape and on a click outside.
 */
function LayoutMenu({ reasons, choices }) {
  const { cameras, several } = choices
  const { shown, change, maxView, fits } = several
  const locked = Boolean(reasons.changeView)
  const button = useRef(null)
  const menu = useRef(null)

  // Its place is worked out when it opens, so it must not stay open when the page changes its size.
  useEffect(() => {
    const element = menu.current
    const close = () => element.hidePopover?.()
    window.addEventListener('resize', close)
    return () => window.removeEventListener('resize', close)
  }, [])
  // The button says why, the menu does not.
  useEffect(() => {
    if (locked) menu.current.hidePopover?.()
  }, [locked])
  const place = ({ newState, currentTarget }) => {
    if (newState !== 'open') return
    const { left, top } = button.current.getBoundingClientRect()
    currentTarget.style.left = `${Math.max(12, Math.min(left, window.innerWidth - 292))}px`
    currentTarget.style.bottom = `${window.innerHeight - top + 6}px`
    currentTarget.style.maxHeight = `${top - 18}px`
  }

  return (
    <>
      <Button ref={button} popoverTarget="layout" reason={reasons.changeView}>
        Layout
      </Button>
      <div ref={menu} id="layout" popover="auto" className={css.menu} aria-label="Layout" onBeforeToggle={place}>
        <div className={css.layouts} role="group" aria-label="Layout">
          {LAYOUTS.map(({ layout, name }) => (
            <button
              key={layout}
              type="button"
              aria-pressed={shown.layout === layout}
              disabled={locked}
              onClick={() => change((choice) => (choice.layout === layout ? choice : { ...choice, layout }))}
            >
              <svg viewBox="0 0 24 16" aria-hidden="true">
                {DRAWN[layout].map(([x, y, width, height]) => (
                  <rect key={`${x} ${y}`} x={x} y={y} width={width} height={height} rx="1" />
                ))}
              </svg>
              {name}
            </button>
          ))}
        </div>
        <div className={css.cameras} role="group" aria-label="Cameras">
          {cameras.map((camera) => {
            const ticked = shown.cameraIds.includes(camera.cameraId)
            const next = withCamera(shown, camera.cameraId, !ticked, maxView, fits)
            return (
              <Check
                key={camera.cameraId}
                label={camera.disconnected ? `${cameraName(camera)}, unplugged` : cameraName(camera)}
                checked={ticked}
                disabled={locked || next === shown}
                onChange={(on) => change((choice) => withCamera(choice, camera.cameraId, on, maxView, fits))}
              />
            )
          })}
        </div>
        {cameras.length > maxView && <p className={ui.muted}>At most {maxView} cameras at once.</p>}
        {!fits(cameras.map((camera) => camera.cameraId)) && <p className={ui.muted}>Some cameras cannot run together.</p>}
      </div>
    </>
  )
}
