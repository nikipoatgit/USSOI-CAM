import { useState } from 'react'
import { RecordingState_Phase as RecPhase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { Session } from '../../core/StreamSession.js'
import { Button, State } from '../../ui/ui.jsx'
import recordingsOf from './recordings.js'
import RunningTime from './RunningTime.jsx'

/**
 * Record and Stop for all cameras of a phone with several, and how many record. Single cameras are in the Recording
 * tab.
 */
export function RecordingOfAll(parts) {
  const { view, reasons } = parts
  const { rows, summary, allLabel, reasonAll, reasonStopAll, startAll, stopAll } = recordingsOf(parts)
  const several = rows.filter((row) => !row.disconnected).length > 1
  return (
    <>
      {summary && (
        <State tone={summary.tone}>
          <span>
            {summary.text}
            {summary.startedAtMs > 0 && (
              <>
                , <RunningTime since={summary.startedAtMs} view={view} />
              </>
            )}
          </span>
        </State>
      )}
      {!reasons.viewer &&
        (summary ? (
          <Button reason={reasonStopAll} onClick={stopAll}>
            Stop recording
          </Button>
        ) : (
          <Button reason={reasonAll} onClick={startAll}>
            {allLabel ?? (several ? 'Record all' : 'Record')}
          </Button>
        ))}
    </>
  )
}

/**
 * Recording of a phone that uses one camera at a time. It runs on the phone and is independent of the stream and of
 * this browser. With `stopsStream`, Record first stops this browser's stream, because the phone cannot do both at a
 * high frame rate.
 */
export function RecordingOfOne({ model, view, reasons, choices, stopsStream }) {
  const recording = view.state?.recording
  const [waiting, setWaiting] = useState(false)
  const start = async () => {
    const request = { video: choices.record, audio: choices.recordAudio, mode: choices.streamMode }
    if (stopsStream) {
      setWaiting(true)
      await model.session.stop()
      setWaiting(false)
      if (model.session.snapshot().state !== Session.IDLE) return // it says why
    }
    await model.command('Starting the recording', 'startRecording', request)
  }
  if (recording?.phase === RecPhase.STARTING) return <State tone="warn">Recording starts…</State>
  if (recording?.phase === RecPhase.STOPPING) return <State tone="warn">Saving the recording…</State>
  if (recording?.phase === RecPhase.ON) {
    return (
      <>
        <State tone="bad">
          Recording <RunningTime since={recording.startedAtMs} view={view} />
        </State>
        {!reasons.viewer && (
          <Button reason={reasons.stopRecording} onClick={() => model.command('Stopping the recording', 'stopRecording')}>
            Stop recording
          </Button>
        )}
      </>
    )
  }
  if (reasons.viewer) return null
  return (
    <Button reason={(waiting && 'The stream is stopping.') || reasons.startRecording || choices.missing} onClick={start}>
      Record
    </Button>
  )
}
