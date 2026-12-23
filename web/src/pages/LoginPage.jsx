import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { api } from '../api.js'
import { Card, ErrorText, Field } from '../ui/ui.jsx'
import ui from '../ui/ui.module.css'
import css from './LoginPage.module.css'

export default function LoginPage() {
  const navigate = useNavigate()
  const [error, setError] = useState(null)
  const [busy, setBusy] = useState(false)

  const signIn = async (event) => {
    event.preventDefault()
    const form = new FormData(event.target)
    setBusy(true)
    setError(null)
    try {
      await api('/api/user/login', { userId: form.get('userId'), password: form.get('password') })
      navigate('/home', { replace: true })
    } catch (failure) {
      setError(failure.message)
      setBusy(false)
    }
  }

  return (
    <main className={ui.centered}>
      <div className={ui.brand}>
        <img src="/ussoilogo.png" alt="" />
        USSOI
      </div>
      <form className={css.form} onSubmit={signIn}>
        <Card title="Sign in">
          <Field label="User ID">
            <input name="userId" autoComplete="username" autoCapitalize="none" required autoFocus />
          </Field>
          <Field label="Password">
            <input name="password" type="password" autoComplete="current-password" required />
          </Field>
          <button type="submit" className={`${ui.button} ${ui.primary}`} disabled={busy}>
            {busy ? 'Signing in…' : 'Sign in'}
          </button>
          <ErrorText>{error}</ErrorText>
        </Card>
      </form>
    </main>
  )
}
