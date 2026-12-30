import { duration } from '../../core/format.js'
import { useNow } from '../../hooks.js'

/**
 * How long a recording runs. The start time is on the phone's clock, so its difference to this one is taken out.
 *
 * @param {object} props
 * @param {number | bigint} props.since epoch milliseconds of the phone
 * @param {object} props.view snapshot of the model, for its last telemetry
 */
export default function RunningTime({ since, view }) {
  const now = useNow()
  const offset = view.telemetry ? Number(view.telemetry.sentAtMs) - view.telemetryAtMs : 0
  return duration(now + offset - Number(since))
}
