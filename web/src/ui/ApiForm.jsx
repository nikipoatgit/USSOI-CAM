import { useState } from 'react'
import { sealedApi } from '../api.js'
import { Button, ErrorText } from './ui.jsx'
import css from './ui.module.css'

/**
 * A form with a password. It posts its named fields, together with `fixed`, encrypted to an API path, and closes when
 * that worked.
 * `label` names the form and its submit button. It cannot be sent again while an answer is pending.
 */
export default function ApiForm({ label, path, fixed, onDone, onClose, children }) {
  const [error, setError] = useState(null)
  const [busy, setBusy] = useState(false)

  const submit = async (event) => {
    event.preventDefault()
    if (busy) return
    const fields = Object.fromEntries(new FormData(event.target))
    setBusy(true)
    try {
      await sealedApi(path, { ...fixed, ...fields })
      await onDone()
      onClose()
    } catch (failure) {
      setError(failure.message)
      setBusy(false)
    }
  }

  return (
    <form className={css.form} onSubmit={submit} autoComplete="off" aria-label={label}>
      {children}
      <ErrorText>{error}</ErrorText>
      <div className={css.actions}>
        <Button type="submit" kind="primary" disabled={busy}>
          {label}
        </Button>
        <Button kind="plain" onClick={onClose}>
          Cancel
        </Button>
      </div>
    </form>
  )
}
