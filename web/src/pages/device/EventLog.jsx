import { DeviceEvent_Level as Level } from '../../gen/ussoi/v1/ussoi_pb.js'
import { clock } from '../../core/format.js'
import ui from '../../ui/ui.module.css'
import css from './Panel.module.css'

const LEVEL_CLASS = { [Level.WARN]: ui.warn, [Level.ERROR]: ui.bad }
const LEVEL_WORD = { [Level.WARN]: 'warning', [Level.ERROR]: 'error' }

/** The Log tab: the phone's events and this page's own, newest first. */
export default function EventLog({ view }) {
  if (!view.events.length) return <p className={ui.muted}>No events yet.</p>
  return (
    <ul className={css.log}>
      {view.events.toReversed().map((event) => (
        <li key={event.id}>
          <span className={LEVEL_CLASS[event.level]}>{event.message}</span>
          <small>{[clock(event.timestampMs), event.component, LEVEL_WORD[event.level], event.requestId].filter(Boolean).join(' · ')}</small>
        </li>
      ))}
    </ul>
  )
}
