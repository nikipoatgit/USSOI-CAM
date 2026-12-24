import { FitAddon } from '@xterm/addon-fit'
import { Terminal as XTerm } from '@xterm/xterm'
import '@xterm/xterm/css/xterm.css'
import { useEffect, useRef, useState } from 'react'
import { socketUrl } from '../../api.js'
import { ShellClient } from '../../core/ShellClient.js'
import { Button, ErrorText, State } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Terminal.module.css'

/** Buttons for keys that keyboards on a touch screen do not have, with what each sends. */
const KEYS = { Tab: '\t', Esc: '\x1b', '↑': '\x1b[A', '↓': '\x1b[B' }

/** Reads a colour of `global.css`, because xterm.js does not take CSS variables. */
const colour = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim()

/**
 * The terminal of an open shell. Its size follows the page and is sent to the phone. Closing it ends the shell.
 *
 * @param {object} props
 * @param {string} props.shellId id from `/api/admin/shell/open`, good for one connection
 * @param {function(): void} props.onAgain asks for the password again, to open another shell
 */
export default function Terminal({ shellId, onAgain }) {
  const box = useRef(null)
  const session = useRef(null)
  const [open, setOpen] = useState(false)
  const [ended, setEnded] = useState(null)

  useEffect(() => {
    const screen = new XTerm({
      cursorBlink: true,
      fontFamily: 'ui-monospace, Menlo, Consolas, "DejaVu Sans Mono", monospace',
      fontSize: 13,
      scrollback: 5000,
      theme: { background: colour('--base'), foreground: colour('--text'), cursor: colour('--text-strong') },
    })
    const fit = new FitAddon()
    screen.loadAddon(fit)
    screen.open(box.current)
    let client
    // A moment later, because a shell id works once and React may mount twice while developing.
    const timer = setTimeout(() => {
      client = new ShellClient({
        url: socketUrl('/ws/admin/shell', { shellId }),
        onOpen: () => setOpen(true),
        onData: (bytes) => screen.write(bytes),
        onEnd: (text) => {
          setOpen(false)
          setEnded(text)
          screen.options.disableStdin = true
          screen.options.cursorBlink = false
        },
      })
      session.current = {
        press(keys) {
          client.type(keys)
          screen.focus()
        },
      }
      screen.onData((text) => {
        if (!client.type(text)) screen.write('\r\n[Not pasted: more than 128 KB]\r\n')
      })
      screen.onResize(({ cols, rows }) => client.resize(cols, rows))
      fit.fit()
      client.resize(screen.cols, screen.rows)
      screen.focus()
    })
    const watcher = new ResizeObserver(() => client && fit.fit())
    watcher.observe(box.current)
    return () => {
      clearTimeout(timer)
      watcher.disconnect()
      client?.close()
      screen.dispose()
    }
  }, [shellId])

  return (
    <>
      <div ref={box} className={css.screen} />
      <div className={css.bar}>
        {open && <State tone="good">Open</State>}
        {!open && !ended && <span className={ui.muted}>Connecting…</span>}
        {open && (
          <>
            <Button onClick={() => session.current.press('\x03')}>Stop command</Button>
            <span className={css.keys}>
              {Object.entries(KEYS).map(([name, keys]) => (
                <Button key={name} kind="plain" onClick={() => session.current.press(keys)}>
                  {name}
                </Button>
              ))}
            </span>
            <span className={ui.muted}>What you type is logged.</span>
          </>
        )}
        <ErrorText>{ended}</ErrorText>
        {ended && <Button onClick={onAgain}>Open again</Button>}
      </div>
    </>
  )
}
