import { DeviceEvent_Level as Level } from '../gen/ussoi/v1/ussoi_pb.js'

// Their state says it: the top line for `phone`, the video for `stream`, the recording line for `recording`.
const isStateShown = ({ component, level }) =>
  component === 'phone' || (level === Level.ERROR && (component === 'stream' || component === 'recording'))

/**
 * The one event that must show by itself: the newest error, or else the newest warning, that was not
 * dismissed or followed by another try. `shown` holds messages the page already shows elsewhere.
 */
export function noticeOf(events, dismissedId, shown) {
  const fresh = events.filter(
    (event) => event.id > dismissedId && !event.retried && !isStateShown(event) && !shown.some((text) => event.message.includes(text)),
  )
  return fresh.findLast((event) => event.level === Level.ERROR) ?? fresh.findLast((event) => event.level === Level.WARN) ?? null
}
