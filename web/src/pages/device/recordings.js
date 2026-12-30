import { RecordingState_Phase as RecPhase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { activeIds, planRecording, recordingRequest, recordingRows, recordingSummary } from '../../core/cameraRecordings.js'
import { namesOf } from '../../core/cameraView.js'

/** Whether a stop makes sense: not when the file is already being saved. */
const canStop = (row) => row.active && (row.waiting || row.phase !== RecPhase.STOPPING)

/**
 * The recordings of a phone with several cameras, for the main page and the Recording tab.
 *
 * @param {object} parts the props that DevicePage gives to all parts. `choices.several` must be set
 * @returns {object}
 *   - `rows`: from `recordingRows`, `summary`: from `recordingSummary`
 *   - `allLabel`: the text of the button that records all, which says so when not all can
 *   - `limit`: that in a sentence, or null when the phone can record all
 *   - `reasonAll`, `reasonStopAll`: why not, or null
 *   - `reasonFor(row)`: why this camera cannot record now, or null
 *   - `reasonStop(row)`: why its recording cannot be stopped now, or null
 *   - `start(cameraIds)`, `startAll()`, `stop(cameraIds)`, `stopAll()`: send the command, and never reject
 */
export default function recordingsOf({ model, view, reasons, choices }) {
  const { maxRecordings, soundCamera, fits, view: shown } = choices.several
  const rows = recordingRows(choices.cameras, view.state, choices.recordings)
  const plan = planRecording(rows, maxRecordings, { shown: shown?.cameraIds, fits })
  const full = plan.free === 0 && `This phone cannot record more than ${maxRecordings} at once.`
  const apart = 'This phone cannot record it beside the camera that records now.'
  const partly = plan.cameraIds.length > 0 && plan.idle > plan.cameraIds.length
  const oneOnly = maxRecordings === 1
  const noneIdle =
    (rows.some((row) => row.waiting) && 'All cameras are recording or waiting.') ||
    (rows.some((row) => row.active) && 'All cameras are recording.') ||
    'No camera is connected.'
  const start = (cameraIds) =>
    model.command('Starting the recording', 'startRecording', recordingRequest(rows, cameraIds, soundCamera, choices.streamMode))
  const stop = (cameraIds) => model.command('Stopping the recording', 'stopRecording', { cameraIds })
  return {
    rows,
    summary: recordingSummary(rows),
    allLabel: oneOnly ? 'Record' : partly ? `Record ${plan.cameraIds.length} of ${plan.idle}` : null,
    limit: partly
      ? `This phone records ${oneOnly ? 'one camera at a time' : `at most ${plan.cameraIds.length} of these cameras at once`}. Next: ${namesOf(choices.cameras, plan.cameraIds)}. For ${oneOnly ? 'another one, press Record beside it' : 'others, press Record beside them'}.`
      : null,
    reasonAll:
      reasons.general ||
      choices.missing ||
      (!plan.idle && noneIdle) ||
      full ||
      (!plan.cameraIds.length && 'This phone cannot record another camera beside the one that records now.') ||
      null,
    reasonStopAll: reasons.general || (!rows.some((row) => row.active) && 'Nothing is recording.') || (!rows.some(canStop) && 'The recording is changing.') || null,
    reasonFor: (row) => reasons.general || (row.disconnected && 'This camera is unplugged.') || (!row.video && 'This camera has reported no sizes.') || full || (!fits([...activeIds(rows), row.cameraId]) && apart) || null,
    reasonStop: (row) => reasons.general || (!canStop(row) && 'The recording is changing.') || null,
    start,
    startAll: () => start(plan.cameraIds),
    stop,
    stopAll: () => stop([]),
  }
}
