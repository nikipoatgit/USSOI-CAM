import { Suspense, useState } from 'react'
import { api } from '../../../api.js'
import { DATA_NAME, PERSONAL_DATA } from '../../../core/features.js'
import { phoneName } from '../../../core/format.js'
import ApiForm from '../../../ui/ApiForm.jsx'
import { lazyPart } from '../../../ui/lazyPart.js'
import { Button, ErrorText, Field } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'

const BrowseSession = lazyPart(() => import('./BrowseSession.jsx'))

/**
 * Files of one phone, and with PERSONAL_DATA its messages, notifications and contacts. The password holds until this is
 * closed. Admins can also delete here what the server saved from the phone.
 *
 * @param {object} props
 * @param {{deviceId: string, name: string}} props.device
 * @param {function(): void} props.onClose
 */
export default function DeviceData({ device, onClose }) {
  // { browseSessionId, unavailableReason }, where the reason says why the phone did not open it.
  const [opened, setOpened] = useState(null)
  const [failed, setFailed] = useState(null)
  /** Deletes everything the server saved from this phone, after a question. Nothing on the phone changes. */
  const deleteSavedData = async () => {
    const lost = PERSONAL_DATA ? ' Messages and notifications that are no longer on the phone are lost.' : ''
    if (!window.confirm(`Delete everything that was saved from this phone?${lost}`)) return
    try {
      await api('/api/admin/browse/delete-saved-data', { browseSessionId: opened.browseSessionId })
      onClose()
    } catch (failure) {
      setFailed(`Not deleted. ${failure.message}`)
    }
  }
  return (
    <>
      <div className={ui.pageHead}>
        <h2>
          {DATA_NAME} of {phoneName(device)}
        </h2>
        {opened && (
          <span className={ui.actions}>
            <Button kind="plain" onClick={deleteSavedData}>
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
          <BrowseSession {...opened} onAgain={() => setOpened(null)} />
        </Suspense>
      ) : (
        <ApiForm
          label={`Open ${DATA_NAME.toLowerCase()}`}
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
