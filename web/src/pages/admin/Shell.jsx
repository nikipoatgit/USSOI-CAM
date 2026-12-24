import { Suspense, useState } from 'react'
import { phoneName } from '../../core/format.js'
import ApiForm from '../../ui/ApiForm.jsx'
import { lazyPart } from '../../ui/lazyPart.js'
import { Button, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

const Terminal = lazyPart(() => import('./Terminal.jsx'))

/**
 * A shell on one phone. The password is asked for each one. The terminal loads only after that.
 *
 * @param {object} props
 * @param {{deviceId: string, name: string}} props.device
 * @param {function(): void} props.onClose
 */
export default function Shell({ device, onClose }) {
  const [shellId, setShellId] = useState(null)
  return (
    <>
      <div className={ui.pageHead}>
        <h2>Shell on {phoneName(device)}</h2>
        {shellId && (
          <Button kind="plain" onClick={onClose}>
            Close
          </Button>
        )}
      </div>
      {shellId ? (
        <Suspense fallback={<p className={ui.muted}>Loading…</p>}>
          <Terminal shellId={shellId} onAgain={() => setShellId(null)} />
        </Suspense>
      ) : (
        <ApiForm
          label="Open shell"
          path="/api/admin/shell/open"
          fixed={{ deviceId: device.deviceId }}
          onDone={(answer) => setShellId(answer.shellId)}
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
