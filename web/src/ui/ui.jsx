import { useId, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { api } from '../api.js'
import { useUser } from '../hooks.js'
import css from './ui.module.css'

/**
 * `kind` is primary or plain. `reason` disables the button and says why on hover.
 * An async onClick keeps it disabled until done, so nothing can be sent twice.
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

/** A small "i" that explains something on hover, focus or tap, so that it never gets in the way. */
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

export function Field({ label, children }) {
  return (
    <label className={css.field}>
      {label}
      {children}
    </label>
  )
}

export function Check({ label, checked, disabled, onChange }) {
  return (
    <label className={css.check}>
      <input type="checkbox" checked={checked} disabled={disabled} onChange={(event) => onChange(event.target.checked)} />
      {label}
    </label>
  )
}

/** A dot and a word. `tone` is good, warn, bad or muted. */
export function State({ tone = 'muted', children }) {
  return <span className={`${css.state} ${css[tone]}`}>{children}</span>
}

export function ErrorText({ children }) {
  return children ? (
    <p className={css.error} role="alert">
      {children}
    </p>
  ) : null
}

export function Brand() {
  return (
    <span className={css.brand}>
      <img src="/ussoilogo.png" alt="" />
      USSOI
    </span>
  )
}

/** Without children it shows the brand; a page below home passes its own title and gets a way back. */
export function TopBar({ children }) {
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
      <AccountMenu />
    </header>
  )
}

function AccountMenu() {
  const { user } = useUser()
  const navigate = useNavigate()
  const [error, setError] = useState(null)
  const signOut = async () => {
    try {
      await api('/api/user/logout')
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
