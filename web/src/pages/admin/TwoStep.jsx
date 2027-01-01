import qrcode from 'qrcode-generator'
import { useState } from 'react'
import { newSecret, readable, setupUri } from '../../core/twoStep.js'
import ApiForm from '../../ui/ApiForm.jsx'
import { Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

/** Draws the code dark on white with a margin, because cameras need both. */
function Qr({ text }) {
  const code = qrcode(0, 'M')
  code.addData(text)
  code.make()
  return <img src={code.createDataURL(4, 16)} alt="QR code for the authenticator app" width="220" height="220" />
}

/** Switches two-step login on for the admin who is signed in. The other logins of this user end. */
export default function TwoStep({ userId, onDone, onClose }) {
  const [secret] = useState(newSecret)
  return (
    <ApiForm label="Turn on two-step login" path="/api/admin/two-step/enable" fixed={{ secret }} onDone={onDone} onClose={onClose}>
      <p>Scan this with an authenticator app.</p>
      <Qr text={setupUri(secret, userId, window.location.host)} />
      <p className={ui.muted}>Or type this key into the app: {readable(secret)}</p>
      <Field label="Code that the app shows">
        <input name="code" inputMode="numeric" autoComplete="one-time-code" required />
      </Field>
      <Field label="Your password">
        <input name="password" type="password" autoComplete="current-password" required />
      </Field>
    </ApiForm>
  )
}
