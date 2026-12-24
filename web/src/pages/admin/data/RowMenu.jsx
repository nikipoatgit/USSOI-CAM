import { useEffect, useLayoutEffect, useRef } from 'react'
import { nextMenuIndex } from '../../../core/browseUtils.js'
import ui from '../../../ui/ui.module.css'
import css from './data.module.css'

/** Smallest distance to the edge of the window, in pixels. */
const EDGE = 8

/**
 * The menu of a right click, the menu key or a long press. It closes on a click outside, on scrolling, and when the
 * window changes its size or loses the focus. It places itself once for each position.
 *
 * @param {object} props
 * @param {number} props.x wanted place in the window, in pixels
 * @param {number} props.y
 * @param {string} props.label name of the menu for screen readers
 * @param {Object<string, function(): void>} props.items names with what they do
 * @param {HTMLElement} [props.returnTo] gets the focus back after a choice or Escape
 * @param {function(): void} props.onClose
 */
export default function RowMenu({ x, y, label, items, returnTo, onClose }) {
  const box = useRef(null)

  useLayoutEffect(() => {
    const menu = box.current
    menu.style.left = `${Math.max(EDGE, Math.min(x, window.innerWidth - menu.offsetWidth - EDGE))}px`
    menu.style.top = `${Math.max(EDGE, Math.min(y, window.innerHeight - menu.offsetHeight - EDGE))}px`
    menu.querySelector('button').focus({ preventScroll: true })
  }, [x, y])

  useEffect(() => {
    const outside = (event) => box.current?.contains(event.target) || onClose()
    document.addEventListener('pointerdown', outside)
    window.addEventListener('scroll', onClose, true)
    window.addEventListener('resize', onClose)
    window.addEventListener('blur', onClose)
    return () => {
      document.removeEventListener('pointerdown', outside)
      window.removeEventListener('scroll', onClose, true)
      window.removeEventListener('resize', onClose)
      window.removeEventListener('blur', onClose)
    }
  }, [onClose])

  const leave = () => {
    onClose()
    returnTo?.focus({ preventScroll: true })
  }
  const onKeyDown = (event) => {
    if (event.key === 'Escape' || event.key === 'Tab') {
      event.preventDefault()
      leave()
      return
    }
    const buttons = [...box.current.querySelectorAll('button')]
    const next = nextMenuIndex(event.key, buttons.indexOf(document.activeElement), buttons.length)
    if (next === null) return
    event.preventDefault()
    buttons[next].focus()
  }

  return (
    <div ref={box} role="menu" aria-label={label} className={`${ui.menu} ${css.rowMenu}`} onKeyDown={onKeyDown} onContextMenu={(event) => event.preventDefault()}>
      {Object.entries(items).map(([name, action]) => (
        <button
          key={name}
          type="button"
          role="menuitem"
          tabIndex={-1}
          onClick={() => {
            leave()
            action()
          }}
        >
          {name}
        </button>
      ))}
    </div>
  )
}
