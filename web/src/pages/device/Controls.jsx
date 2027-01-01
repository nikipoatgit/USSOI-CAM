import { useEffect, useEffectEvent, useState } from 'react'
import { askedChoices } from '../../core/cameraView.js'
import { adjustableCamera } from '../../core/cameraSettings.js'
import { fileTime, savePicture } from '../../core/picture.js'
import { cameraName, isOneAtATime } from '../../core/videoSettings.js'
import { Button, ErrorText, Hint } from '../../ui/ui.jsx'
import css from './Controls.module.css'
import FullScreenButton from './FullScreenButton.jsx'
import { RecordingOfAll, RecordingOfOne } from './RecordingControls.jsx'
import ViewControls from './ViewControls.jsx'

/**
 * Start, Stop and recording, then what can be changed while live. A viewer only sees whether the phone records.
 *
 * With several cameras the recording comes last, because its text changes its width and would move the other buttons,
 * and Full screen is here, because on the picture it would lie on a tile.
 *
 * @param {object} props
 * @param {import('../../core/DeviceModel.js').DeviceModel} props.model takes the commands
 * @param {object} props.view snapshot of the model
 * @param {object} props.reasons why each control is disabled, from `controlReasons`
 * @param {object} props.choices the operator's settings, from `useVideoChoices`
 * @param {boolean} props.listening whether this browser plays the phone's sound
 * @param {function(boolean): void} props.setListening
 * @param {() => void} [props.onShow] called before an AI agent starts the video, to bring it into view
 */
export default function Controls({ model, view, reasons, choices, listening, setListening, onShow }) {
  const stream = view.state?.stream
  const { mine, sound, cameras, manyCameras } = choices
  const update = (label, change) => model.command(label, 'updateStream', change)
  const oneAtATime = isOneAtATime(choices.mode)
  /** Starts the stream. At a high frame rate it first stops a recording, and gives up when that fails. */
  const begin = async (takeOver) => {
    if (oneAtATime && reasons.recording && (await model.command('Stopping the recording', 'stopRecording')) === undefined) return
    const { streamMode: mode, stream: video, audio, turnSelection, several } = choices
    model.session.start({ mode, video, audio, takeOver, turnSelection, ...(several && { view: several.view }) })
  }

  // An AI agent asks for video: its choices are set first, and the next drawing has them fitted to the phone.
  const [asked, setAsked] = useState(0)
  const showVideo = useEffectEvent((wish) => {
    if (!wish.on) {
      if (mine) model.session.stop()
      return
    }
    onShow?.()
    if (mine) return
    choices.set(askedChoices(choices, wish))
    setAsked((count) => count + 1)
  })
  useEffect(() => model.handleShowVideo((wish) => showVideo(wish)), [model])
  const startAsked = useEffectEvent(() => {
    // Nobody asked to end a recording.
    if (!reasons.startStream && !choices.missing && !(oneAtATime && reasons.recording)) begin(false)
  })
  useEffect(() => {
    if (asked) startAsked()
  }, [asked])

  const canUpdate = mine && reasons.updateStream === null
  const live = canUpdate && (
    <>
      <Button onClick={() => update(stream.paused ? 'Resuming' : 'Pausing', { paused: !stream.paused })}>{stream.paused ? 'Resume' : 'Pause'}</Button>
      {reasons.updateWebrtc === null && (
        <Button onClick={() => update('Rotating', { rotationDegrees: (stream.rotationDegrees + 90) % 360 })}>Rotate</Button>
      )}
      {!choices.several && reasons.changeCamera === null && cameras.length > 1 && (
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
      <CameraButtons model={model} camera={adjustableCamera(cameras, view.state)} />
      {sound && <Button onClick={() => setListening(!listening)}>{listening ? 'Stop listening' : 'Listen'}</Button>}
      {sound && (
        <Button onClick={() => update('Muting', { audioMuted: !stream.audioMuted })}>{stream.audioMuted ? 'Unmute mic' : 'Mute mic'}</Button>
      )}
    </>
  )
  const recording = choices.several ? (
    <RecordingOfAll model={model} view={view} reasons={reasons} choices={choices} />
  ) : (
    <RecordingOfOne model={model} view={view} reasons={reasons} choices={choices} stopsStream={oneAtATime && mine} />
  )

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
      {manyCameras && <ViewControls reasons={reasons} choices={choices} />}
      {manyCameras && mine && (
        <div className={css.live}>
          {live}
          <FullScreenButton />
        </div>
      )}
      {manyCameras && <div className={css.live}>{recording}</div>}
      {!manyCameras && recording}
      {oneAtATime && !reasons.viewer && (
        <Hint label="About recording">At a high frame rate the phone can stream or record, not both. Starting one stops the other.</Hint>
      )}
      {!manyCameras && live && <div className={css.live}>{live}</div>}
    </section>
  )
}

/**
 * Light and zoom of the camera in the picture, if it has them, and a button that saves the picture as it is now.
 *
 * @param {object} props
 * @param {import('../../core/DeviceModel.js').DeviceModel} props.model takes the commands
 * @param {?object} props.camera from `adjustableCamera`
 */
function CameraButtons({ model, camera }) {
  const [error, setError] = useState(null)
  const adjust = (label, change) => model.command(label, 'adjustCamera', { cameraId: camera.cameraId, ...change })
  const save = () => {
    const source = document.querySelector('section[aria-label="Video"] > :is(video, canvas)')
    const saving = source ? savePicture(source, `picture_${fileTime(new Date())}`) : Promise.reject(new Error('There is no picture yet.'))
    saving.then(
      () => setError(null),
      (failure) => setError(`Not saved. ${failure.message}`),
    )
  }
  return (
    <>
      {camera?.hasLight && <Button onClick={() => adjust('Switching the light', { light: !camera.light })}>{camera.light ? 'Light off' : 'Light on'}</Button>}
      {camera?.zooms.length > 0 && (
        <select className={css.camera} aria-label="Zoom" value={camera.zoom} onChange={(event) => adjust('Zooming', { zoom: Number(event.target.value) })}>
          {camera.zooms.map((zoom) => (
            <option key={zoom} value={zoom}>
              Zoom {zoom}×
            </option>
          ))}
        </select>
      )}
      <Button onClick={save}>Save picture</Button>
      <ErrorText>{error}</ErrorText>
    </>
  )
}
