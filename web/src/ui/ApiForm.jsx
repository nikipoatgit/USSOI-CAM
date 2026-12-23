import { useState } from 'react'
import { sealedApi } from '../api.js'
import { Button, ErrorText } from './ui.jsx'
import css from './ui.module.css'

/**
 * A form that posts its named fields, together with `fixed`, to an API path and closes when that worked.
 * `send` is how: encrypted unless told otherwise, because most forms carry a password.
 * `toBody` makes the request out of the fields, when they are not sent as they are. What it throws shows as an error.
 * `validate` returns why the form cannot be sent yet, or null; the text shows below the last field.
 * `label` names the form and its submit button. It cannot be sent again while an answer is pending.
 */
export default function ApiForm({ label, path, fixed, validate, toBody = (fields) => fields, send = sealedApi, onDone, onClose, children }) {
  const [error, setError] = useState(null)
  const [busy, setBusy] = useState(false)

  const submit = async (event) => {
    event.preventDefault()
    if (busy) return
    const problem = validate?.() ?? null
    setError(problem)
    if (problem) return
    const fields = Object.fromEntries(new FormData(event.target))
    setBusy(true)
    try {
      await send(path, toBody({ ...fixed, ...fields }))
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
