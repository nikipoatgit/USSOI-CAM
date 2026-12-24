import { Suspense, lazy, useState } from 'react'
import { phoneName } from '../../../core/format.js'
import ApiForm from '../../../ui/ApiForm.jsx'
import { Button, Field } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'

const Browser = lazy(() => import('./Browser.jsx'))

/** Files, messages, notifications and contacts of one phone. The password holds until this is closed. */
export default function Data({ device, onClose }) {
  const [browseId, setBrowseId] = useState(null)
  return (
    <>
      <div className={ui.pageHead}>
        <h2>Data of {phoneName(device)}</h2>
        {browseId && (
          <Button kind="plain" onClick={onClose}>
            Close
          </Button>
        )}
      </div>
      {!window.isSecureContext && <p className={ui.warn}>Not encrypted: others on this network can read this.</p>}
      {browseId ? (
        <Suspense fallback={<p className={ui.muted}>Loading…</p>}>
          <Browser browseId={browseId} onAgain={() => setBrowseId(null)} />
        </Suspense>
      ) : (
        <ApiForm
          label="Open data"
          path="/api/admin/browse/open"
          fixed={{ deviceId: device.deviceId }}
          onDone={(answer) => setBrowseId(answer.browseId)}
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
