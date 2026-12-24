import { Suspense, lazy, useState } from 'react'
import { api } from '../../../api.js'
import { phoneName } from '../../../core/format.js'
import ApiForm from '../../../ui/ApiForm.jsx'
import { Button, ErrorText, Field } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'

const Browser = lazy(() => import('./Browser.jsx'))

/** Files, messages, notifications and contacts of one phone. The password holds until this is closed. */
export default function Data({ device, onClose }) {
  // { browseId, problem }, where the problem is why the phone did not open it.
  const [opened, setOpened] = useState(null)
  const [failed, setFailed] = useState(null)
  const forget = async () => {
    if (!window.confirm('Delete everything that was saved from this phone? Messages and notifications that are no longer on the phone are lost.')) return
    try {
      await api('/api/admin/browse/forget', { browseId: opened.browseId })
      onClose()
    } catch (failure) {
      setFailed(`Not deleted. ${failure.message}`)
    }
  }
  return (
    <>
      <div className={ui.pageHead}>
        <h2>Data of {phoneName(device)}</h2>
        {opened && (
          <span className={ui.actions}>
            <Button kind="plain" onClick={forget}>
              Delete saved data
            </Button>
            <Button kind="plain" onClick={onClose}>
              Close
            </Button>
          </span>
        )}
      </div>
      <ErrorText>{failed}</ErrorText>
      {!window.isSecureContext && <p className={ui.warn}>Not encrypted: others on this network can read this.</p>}
      {opened ? (
        <Suspense fallback={<p className={ui.muted}>Loading…</p>}>
          <Browser {...opened} onAgain={() => setOpened(null)} />
        </Suspense>
      ) : (
        <ApiForm
          label="Open data"
          path="/api/admin/browse/open"
          fixed={{ deviceId: device.deviceId }}
          onDone={setOpened}
          onCancel={onClose}
        >
          <Field label="Your password">
            <input name="password" type="password" autoComplete="current-password" required autoFocus />
          </Field>
        </ApiForm>
      )}
    </>
  )
}
