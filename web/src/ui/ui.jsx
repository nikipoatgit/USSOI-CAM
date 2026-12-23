import { useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { api } from '../api.js'
import { useUser } from '../hooks.js'
import css from './ui.module.css'

/**
 * `reason` disables the button and says why on hover. An async onClick keeps it disabled until done,
 * so nothing can be sent twice.
 */
export function Button({ kind, reason, onClick, children, ...rest }) {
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
        disabled={Boolean(reason) || busy}
        onClick={onClick && click}
        {...rest}
      >
        {children}
      </button>
    </span>
  )
}

export function Card({ title, extra, children }) {
  return (
    <section className={css.card}>
      <header className={css.cardHead}>
        <h2>{title}</h2>
        {extra}
      </header>
      <div className={css.cardBody}>{children}</div>
    </section>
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

/** `tone` is good, warn, bad or neutral. */
export function Badge({ tone = 'neutral', children }) {
  return <span className={`${css.badge} ${css[tone]}`}>{children}</span>
}

export function ErrorText({ children }) {
  return children ? (
    <p className={css.error} role="alert">
      {children}
    </p>
  ) : null
}

export function TopBar({ children }) {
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
    <header className={css.topbar}>
      <Link to="/home" className={css.brand}>
        <img src="/ussoilogo.png" alt="" />
        USSOI
      </Link>
      {children}
      <span className={css.spacer} />
      {error && <span className={css.bad}>{error}</span>}
      {user.role === 'admin' && <Link to="/admin">Admin</Link>}
      <span className={css.muted}>
        {user.name} ({user.role})
      </span>
      <Button onClick={signOut}>Sign out</Button>
    </header>
  )
}
