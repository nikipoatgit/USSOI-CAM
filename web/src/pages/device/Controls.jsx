import { useState } from 'react'
import { RecordingState_Phase as RecPhase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { duration } from '../../core/format.js'
import { Session } from '../../core/StreamSession.js'
import { cameraName, isOneAtATime } from '../../core/videoSettings.js'
import { useNow } from '../../hooks.js'
import { Button, Hint, State } from '../../ui/ui.jsx'
import css from './Controls.module.css'

/**
 * Start, Stop and recording, then what can be changed while live. A viewer only sees whether the phone records.
 *
 * @param {object} props
 * @param {import('../../core/DeviceModel.js').DeviceModel} props.model takes the commands
 * @param {object} props.view snapshot of the model
 * @param {object} props.reasons why each control is disabled, from `controlReasons`
 * @param {object} props.choices the operator's settings, from `useVideoChoices`
 * @param {boolean} props.listening whether this browser plays the phone's sound
 * @param {function(boolean): void} props.setListening
 */
export default function Controls({ model, view, reasons, choices, listening, setListening }) {
  const stream = view.state?.stream
  const { mine, sound, cameras } = choices
  const update = (label, change) => model.command(label, 'updateStream', change)
  const oneAtATime = isOneAtATime(choices.mode)
  /** Starts the stream. At a high frame rate it first stops a recording, and gives up when that fails. */
  const begin = async (takeOver) => {
    if (oneAtATime && reasons.recording && (await model.command('Stopping the recording', 'stopRecording')) === undefined) return
    model.session.start({ mode: choices.streamMode, video: choices.stream, audio: choices.audio, takeOver, turnSelection: choices.turnSelection })
  }

  return (
    <section className={css.controls} aria-label="Controls">
      {!reasons.viewer && (
        <>
          {mine ? (
            <Button kind="primary" reason={reasons.stopStream} onClick={() => model.session.stop()}>
              Stop
            </Button>
          ) : (
            <Button kind="primary" reason={reasons.startStream || choices.missing} onClick={() => begin(false)}>
              Start
            </Button>
          )}
          {reasons.takeOver === null && (
            <Button reason={choices.missing} onClick={() => begin(true)}>
              Take over
            </Button>
          )}
        </>
      )}
      <Recording model={model} view={view} reasons={reasons} choices={choices} stopsStream={oneAtATime && mine} />
      {oneAtATime && !reasons.viewer && (
        <Hint label="About recording">At a high frame rate the phone can stream or record, not both. Starting one stops the other.</Hint>
      )}
      {mine && reasons.updateStream === null && (
        <div className={css.live}>
          <Button onClick={() => update(stream.paused ? 'Resuming' : 'Pausing', { paused: !stream.paused })}>{stream.paused ? 'Resume' : 'Pause'}</Button>
          {reasons.updateWebrtc === null && (
            <Button onClick={() => update('Rotating', { rotationDegrees: (stream.rotationDegrees + 90) % 360 })}>Rotate</Button>
          )}
          {reasons.changeCamera === null && cameras.length > 1 && (
            <select
              className={css.camera}
              aria-label="Camera"
              value={choices.stream?.cameraId}
              onChange={(event) => choices.setStream({ cameraId: event.target.value })}
            >
              {cameras.map((camera) => (
                <option key={camera.cameraId} value={camera.cameraId}>
                  {cameraName(camera)}
                </option>
              ))}
            </select>
          )}
          {sound && <Button onClick={() => setListening(!listening)}>{listening ? 'Stop listening' : 'Listen'}</Button>}
          {sound && (
            <Button onClick={() => update('Muting', { audioMuted: !stream.audioMuted })}>{stream.audioMuted ? 'Unmute mic' : 'Mute mic'}</Button>
          )}
        </div>
      )}
    </section>
  )
}

/**
 * Recording runs on the phone and is independent of the stream and of this browser. With `stopsStream`, Record first
 * stops this browser's stream, because the phone cannot do both at a high frame rate.
 */
function Recording({ model, view, reasons, choices, stopsStream }) {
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

/** How long the recording runs. The start time is on the phone's clock, so its difference to this one is taken out. */
function RunningTime({ since, view }) {
  const now = useNow()
  const offset = view.telemetry ? Number(view.telemetry.sentAtMs) - view.telemetryAtMs : 0
  return duration(now + offset - Number(since))
}
