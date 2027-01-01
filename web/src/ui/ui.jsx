/**
 * @file The shared parts of all pages: buttons, fields, states, errors and the top line.
 */

import { useId, useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { api } from '../api.js'
import { disablePush } from '../core/push.js'
import { useOutdated } from '../core/release.js'
import { useUser } from '../hooks.js'
import css from './ui.module.css'

/**
 * A button. An async `onClick` keeps it disabled until done, so nothing can be sent twice.
 *
 * @param {object} props other props go to the `button` element
 * @param {string} [props.kind] `primary` for the main action of a page, `plain` for a rarely used one
 * @param {?string|false} [props.reason] disables the button and says why on hover
 * @param {function(): any} [props.onClick] gets no event
 * @param {boolean} [props.disabled]
 * @param {import('react').ReactNode} props.children
 */
export function Button({ kind, reason, onClick, disabled, children, ...rest }) {
  const [busy, setBusy] = useState(false)
  const click = async () => {
    setBusy(true)
    try {
      await onClick()
    } finally {
      setBusy(false)
    }
  }
  return (
    <span className={css.reason} title={reason || undefined}>
      <button
        type="button"
        className={`${css.button} ${kind ? css[kind] : ''}`}
        disabled={Boolean(reason) || disabled || busy}
        aria-description={reason || undefined}
        onClick={onClick && click}
        {...rest}
      >
        {children}
      </button>
    </span>
  )
}

/**
 * A small "i" that explains something on hover, focus or tap, so that it never gets in the way.
 *
 * @param {object} props
 * @param {string} props.label name of the "i" for screen readers
 * @param {import('react').ReactNode} props.children the explanation
 */
export function Hint({ label, children }) {
  const id = useId()
  return (
    <span className={css.hint}>
      <button type="button" aria-label={label} aria-describedby={id}>
        i
      </button>
      <span id={id} role="tooltip">
        {children}
      </span>
    </span>
  )
}

/** A visible label above one input or select, passed as `children`. */
export function Field({ label, children }) {
  return (
    <label className={css.field}>
      {label}
      {children}
    </label>
  )
}

/** A long value, such as an address, with a button that copies it. */
export function CopyField({ label, value }) {
  const input = useRef(null)
  const [copied, setCopied] = useState(false)
  const copy = () => {
    // navigator.clipboard is missing on plain-HTTP pages, so use the older way everywhere.
    input.current.select()
    setCopied(document.execCommand('copy'))
  }
  return (
    <div className={css.copy}>
      <Field label={label}>
        <input ref={input} readOnly value={value} onFocus={(event) => event.target.select()} />
      </Field>
      <Button aria-label={copied ? 'Copied' : `Copy ${label}`} onClick={copy}>
        {copied ? 'Copied' : 'Copy'}
      </Button>
    </div>
  )
}

/** A checkbox with its label. `onChange` gets the new value as a boolean, not the event. */
export function Check({ label, checked, disabled, onChange }) {
  return (
    <label className={css.check}>
      <input type="checkbox" checked={checked} disabled={disabled} onChange={(event) => onChange(event.target.checked)} />
      {label}
    </label>
  )
}

/**
 * A dot and a word for a state.
 *
 * @param {object} props
 * @param {('good'|'warn'|'bad'|'muted')} [props.tone] colour: green, amber, red or grey
 * @param {import('react').ReactNode} props.children the word, because a colour alone is not enough
 */
export function State({ tone = 'muted', children }) {
  return <span className={`${css.state} ${css[tone]}`}>{children}</span>
}

/** An error in red that screen readers read out. It draws nothing without children, so an empty error can be passed. */
export function ErrorText({ children }) {
  return children ? (
    <p className={css.error} role="alert">
      {children}
    </p>
  ) : null
}

/** Stands in for a part of the page that could not be loaded, see `lazyPart`. */
export function NotLoaded() {
  return (
    <div className={css.section}>
      <ErrorText>This part could not be loaded.</ErrorText>
      <Button onClick={() => window.location.reload()}>Reload</Button>
    </div>
  )
}

/** Logo and name of the product. */
export function Brand() {
  return (
    <span className={css.brand}>
      <img src="/ussoilogo.png" alt="" />
      USSOI
    </span>
  )
}

/**
 * The top line of a page, with the account menu. Without children it shows the brand. A page below home passes its own
 * title and gets a way back, and may add `actions` beside the account menu. It offers to load the page again when the
 * server was updated meanwhile.
 */
export function TopBar({ children, actions }) {
  const outdated = useOutdated()
  return (
    <header className={css.topbar}>
      {children ? (
        <Link to="/home" className={css.back}>
          ‹ Phones
        </Link>
      ) : (
        <Link to="/home">
          <Brand />
        </Link>
      )}
      {children}
      <span className={css.spacer} />
      {outdated && <Button onClick={() => window.location.reload()}>Reload to update</Button>}
      {actions}
      <AccountMenu />
    </header>
  )
}

/** Who is signed in, the link to the admin page for admins, and Sign out. */
function AccountMenu() {
  const { user } = useUser()
  const navigate = useNavigate()
  const [error, setError] = useState(null)
  const signOut = async () => {
    try {
      await disablePush().catch(() => {}) // alerts must not stop anybody from signing out
      await api('/api/auth/logout')
      navigate('/login', { replace: true })
    } catch (failure) {
      if (failure.status === 401) navigate('/login', { replace: true })
      else setError(`Not signed out. ${failure.message}`)
    }
  }
  return (
    <>
      <button type="button" className={`${css.button} ${css.plain}`} popoverTarget="account">
        Account
      </button>
      <div id="account" popover="auto" className={css.menu}>
        <p className={css.muted}>
          {user.name}, {user.role}
        </p>
        {user.role === 'admin' && <Link to="/admin">Admin</Link>}
        <button type="button" onClick={signOut}>
          Sign out
        </button>
        <ErrorText>{error}</ErrorText>
      </div>
    </>
  )
}
