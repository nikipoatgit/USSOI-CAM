import { useEffect, useRef, useState } from 'react'
import { sealedApi } from '../api.js'
import { Button, ErrorText } from './ui.jsx'
import css from './ui.module.css'

/**
 * A form that posts its named inputs to an API path and closes when that worked. It cannot be sent again while an
 * answer is pending.
 *
 * @param {object} props
 * @param {string} props.label name of the form and text of its submit button
 * @param {string} props.path the API path
 * @param {object} [props.fixed] fields to send besides the inputs; an input with the same name wins
 * @param {function(): ?string} [props.validate] why the form cannot be sent yet, or null; the text shows below the last
 *   field
 * @param {function(object): object} [props.toBody] makes the request out of the fields, when they are not sent as they
 *   are; what it throws shows as an error
 * @param {function(string, object): Promise<any>} [props.send] how to send: encrypted unless told otherwise, because
 *   most forms carry a password
 * @param {function(any): any} props.onDone gets the server's answer and is awaited before the form closes
 * @param {function(): void} [props.onClose] closes the form after a success; without it, but with `onCancel`, the page
 *   decides what follows
 * @param {function(): void} [props.onCancel] runs on Cancel; the same as `onClose` by default
 * @param {import('react').ReactNode} props.children the fields
 */
export default function ApiForm({ label, path, fixed, validate, toBody = (fields) => fields, send = sealedApi, onDone, onClose, onCancel = onClose, children }) {
  const [error, setError] = useState(null)
  const [busy, setBusy] = useState(false)
  const shown = useRef(false)
  useEffect(() => {
    shown.current = true
    return () => {
      shown.current = false
    }
  }, [])

  const submit = async (event) => {
    event.preventDefault()
    if (busy) return
    const problem = validate?.() ?? null
    setError(problem)
    if (problem) return
    const fields = Object.fromEntries(new FormData(event.target))
    setBusy(true)
    try {
      const answer = await send(path, toBody({ ...fixed, ...fields }))
      await onDone(answer)
      // After Cancel another form may be open in its place.
      if (shown.current) onClose?.()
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
        <Button kind="plain" onClick={onCancel}>
          Cancel
        </Button>
      </div>
    </form>
  )
}
