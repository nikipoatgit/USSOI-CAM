import { useEffect, useLayoutEffect, useRef } from 'react'
import { menuStep } from '../../../core/browse.js'
import ui from '../../../ui/ui.module.css'
import css from './data.module.css'

const EDGE = 8

/** The menu of a right click, the menu key or a long press. `items` are names with what they do. */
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
    const next = menuStep(event.key, buttons.indexOf(document.activeElement), buttons.length)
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
