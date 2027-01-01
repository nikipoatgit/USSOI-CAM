import { useState } from 'react'
import { DeviceEvent_Level as Level } from '../../gen/ussoi/v1/ussoi_pb.js'
import { distanceText, metersOutside } from '../../core/area.js'
import { recordingErrors } from '../../core/cameraRecordings.js'
import { camerasOf } from '../../core/cameraView.js'
import { Link } from '../../core/ControlClient.js'
import { noticeOf } from '../../core/notice.js'
import { Button } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Notices.module.css'

/**
 * What went wrong, in view without opening the log: the end of the link, a failed recording, a phone that left its area,
 * and the newest event that matters. Only the event can be dismissed; the others stay as long as their state.
 */
export default function Notices({ model, view, area }) {
  const [dismissedId, setDismissedId] = useState(0)
  const ended = view.link === Link.ENDED && view.linkEndReason
  const failed = recordingErrors(camerasOf(view.deviceHello, view.state), view.state)
  const outside = metersOutside(area, view.telemetry?.location)
  const event = noticeOf(view.events, dismissedId, [ended, ...failed.map((failure) => failure.error)].filter(Boolean))

  return (
    <div className={css.notices}>
      {ended && (
        <Notice text={ended}>
          <Button onClick={() => model.start()}>Connect again</Button>
        </Notice>
      )}
      {failed.map(({ text }) => (
        <Notice key={text} text={text} />
      ))}
      {outside > 0 && <Notice text={`The phone has left its area. It is ${distanceText(outside)} outside.`} warning />}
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
