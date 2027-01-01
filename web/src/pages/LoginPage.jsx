import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { sealedApi } from '../api.js'
import { Brand, Button, ErrorText, Field } from '../ui/ui.jsx'
import ui from '../ui/ui.module.css'

/**
 * Signs a user in and goes to the home page. With two-step login the server then asks for a code, which goes with the
 * password in a second request. The password travels encrypted, also on plain HTTP.
 */
export default function LoginPage() {
  const navigate = useNavigate()
  const [error, setError] = useState(null)
  const [busy, setBusy] = useState(false)
  const [needsCode, setNeedsCode] = useState(false)

  const signIn = async (event) => {
    event.preventDefault()
    const form = new FormData(event.target)
    setBusy(true)
    setError(null)
    try {
      const answer = await sealedApi('/api/auth/login', { userId: form.get('userId'), password: form.get('password'), code: form.get('code') ?? '' })
      if (answer.needsCode) {
        setNeedsCode(true)
        setBusy(false)
        return
      }
      navigate('/home', { replace: true })
    } catch (failure) {
      setError(failure.message)
      setBusy(false)
    }
  }

  return (
    <main className={ui.centered}>
      <h1>
        <Brand />
      </h1>
      <form className={ui.form} onSubmit={signIn}>
        <Field label="User ID">
          <input name="userId" autoComplete="username" autoCapitalize="none" required autoFocus readOnly={needsCode} />
        </Field>
        <Field label="Password">
          <input name="password" type="password" autoComplete="current-password" required readOnly={needsCode} />
        </Field>
        {needsCode && (
          <Field label="Code from your authenticator app">
            <input name="code" inputMode="numeric" autoComplete="one-time-code" required autoFocus />
          </Field>
        )}
        <ErrorText>{error}</ErrorText>
        <button type="submit" className={`${ui.button} ${ui.primary}`} disabled={busy}>
          {busy ? 'Signing in…' : 'Sign in'}
        </button>
      </form>
    </main>
  )
}
