/** @file Chooses which event of the log shows above the controls. */

import { DeviceEvent_Level as Level, EventTrigger } from '../gen/ussoi/v1/ussoi_pb.js'

// Their state says it: the top line for `phone`, the video for `stream`, the recording line for `recording`.
const isStateShown = ({ component, level, trigger }) =>
  component === 'phone' ||
  trigger === EventTrigger.PHONE_OFFLINE || (level === Level.ERROR && (component === 'stream' || component === 'recording'))

/**
 * The one event that must show by itself: the newest error, or else the newest warning, that was not
 * dismissed or followed by another try.
 * @param {object[]} events the events of the DeviceModel, the oldest first
 * @param {number} dismissedId events up to this id were dismissed
 * @param {string[]} shown messages the page already shows elsewhere
 * @returns {object | null}
 */
export function noticeOf(events, dismissedId, shown) {
  const fresh = events.filter(
    (event) => event.id > dismissedId && !event.retried && !isStateShown(event) && !shown.some((text) => event.message.includes(text)),
  )
  return fresh.findLast((event) => event.level === Level.ERROR) ?? fresh.findLast((event) => event.level === Level.WARN) ?? null
}
