import { useState } from 'react'
import { DeviceEvent_Level as Level, RecordingState_Phase as RecPhase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { Link } from '../../core/ControlClient.js'
import { fromProtoError } from '../../core/errors.js'
import { noticeOf } from '../../core/notice.js'
import { Button } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Notices.module.css'

/**
 * What went wrong, in view without opening the log: the end of the link, a failed recording, and the newest event that
 * matters. Only the event can be dismissed; the others stay as long as their state.
 */
export default function Notices({ model, view }) {
  const [dismissedId, setDismissedId] = useState(0)
  const recording = view.state?.recording
  const ended = view.link === Link.ENDED && view.linkEndReason
  const recordingError = recording?.phase === RecPhase.FAILED && recording.error && fromProtoError(recording.error).message
  const event = noticeOf(view.events, dismissedId, [ended, recordingError].filter(Boolean))

  return (
    <div className={css.notices}>
      {ended && (
        <Notice text={ended}>
          <Button onClick={() => model.start()}>Connect again</Button>
        </Notice>
      )}
      {recordingError && <Notice text={`Recording failed. ${recordingError}`} />}
      {event && (
        <Notice key={event.id} text={event.message} warning={event.level === Level.WARN}>
          <Button kind="plain" onClick={() => setDismissedId(view.events.at(-1).id)}>
            Dismiss
          </Button>
        </Notice>
      )}
    </div>
  )
}

/** One message, red or, with `warning`, amber. `children` are its buttons. */
function Notice({ text, warning, children }) {
  return (
    <div className={css.notice} role="alert">
      <p className={warning ? ui.warn : ui.bad}>{text}</p>
      {children}
    </div>
  )
}
