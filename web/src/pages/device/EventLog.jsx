import { useEffect, useRef } from 'react'
import { DeviceEvent_Level as Level } from '../../gen/ussoi/v1/ussoi_pb.js'
import { clock } from '../../core/format.js'
import css from './EventLog.module.css'

const LEVEL_CLASS = { [Level.WARN]: css.warn, [Level.ERROR]: css.error }

/** The phone's events and this page's own, newest at the bottom. */
export default function EventLog({ events }) {
  const list = useRef(null)
  const atBottom = useRef(true)
  useEffect(() => {
    if (atBottom.current) list.current.scrollTop = list.current.scrollHeight
  }, [events])
  const onScroll = ({ target }) => {
    atBottom.current = target.scrollHeight - target.scrollTop - target.clientHeight < 20
  }
  return (
    <section className={css.log} ref={list} onScroll={onScroll} aria-label="Event log">
      {events.length === 0 && 'No events yet.'}
      {events.map((event) => (
        <div key={event.id} className={LEVEL_CLASS[event.level]}>
          <time>{clock(event.atMs)}</time> <span className={css.component}>{event.component}</span> {event.message}
          {event.requestId && <span className={css.rid}> rid={event.requestId}</span>}
        </div>
      ))}
    </section>
  )
}
