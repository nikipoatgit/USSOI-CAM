import { useState } from 'react'
import { StreamMode, StreamState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { camerasOf, choiceFrom, connected, fitChoice, hasSeveral, pictureSizes, pictureVideo, toSaved, togetherRule, viewOf } from '../../core/cameraView.js'
import { soundCameraOf } from '../../core/cameraRecordings.js'
import { Session, isIdle } from '../../core/StreamSession.js'
import { VideoMode, camerasWith, fitMode, fitVideo, loadChoices, recordingVideo, saveChoices, sizesOf } from '../../core/videoSettings.js'

/**
 * What the operator last picked for this phone, fitted to what the phone offers. The choices are saved in this browser,
 * one set for each phone. A change of camera, view or bitrate applies at once when live.
 *
 * @param {object} options
 * @param {string} options.deviceId
 * @param {import('../../core/DeviceModel.js').DeviceModel} options.model takes the changes while live
 * @param {object} options.view snapshot of the model
 * @param {object} options.reasons from `controlReasons`
 * @returns {object} the saved choices (`turnSelection`, `audio`, `recordOwn`, `recordAudio`, `recordings`) and:
 *   - `cameras`: the phone's cameras that fit the mode, `modes`: keys of the modes this phone can do
 *   - `turnServers`: `{ id, name }` of the servers to choose from
 *   - `mine`: whether this browser's stream runs or changes
 *   - `mode`: key of `VideoMode`, `streamMode`: the same for the phone
 *   - `sound`: whether the stream carries sound
 *   - `stream`, `record`: camera, size, fps and bitrate; null until the phone reported its cameras
 *   - `sizes`: the sizes to choose from for the stream
 *   - `several`: null for a phone or mode with one camera at a time, else see `severalChoices`
 *   - `manyCameras`: whether the page has the controls for several cameras
 *   - `missing`: text that says why there is no `stream`, or null
 *   - `set(changes)` saves choices, `setStream(changes)` changes the video and applies it when live
 */
export default function useVideoChoices({ deviceId, model, view, reasons }) {
  const [choices, setChoices] = useState(() => loadChoices(deviceId))
  const set = (changes) => {
    const next = { ...choices, ...changes }
    setChoices(next)
    saveChoices(deviceId, next)
  }

  const allCameras = camerasOf(view.deviceHello, view.state)
  const { session, state } = view
  const mine = !isIdle(session.state)
  // The mode cannot be changed while the stream runs.
  const mode = fitMode(allCameras, choices.mode)
  const { stream: streamMode, rates } = VideoMode[mode]
  const several = hasSeveral(view.deviceHello, mode) ? severalChoices({ cameras: allCameras, choices, model, view, reasons, set }) : null
  const cameras = several ? allCameras : camerasWith(connected(allCameras), rates)
  const inUse = (reasons.updateStream === null && state.stream.video) || null
  const recording = reasons.changeCamera && state?.recording?.video
  /** The nearest valid video. With several cameras it is the whole picture, else that of its camera. */
  const fit = (video) => (several ? pictureVideo(cameras, video, several.view) : fitVideo(cameras, video, rates))
  const wanted = fit(recording ? { ...choices.stream, cameraId: recording.cameraId } : choices.stream)
  // While live, camera and size are what the phone reports.
  const stream = inUse && wanted ? { ...inUse, bitrateBps: wanted.bitrateBps } : wanted
  const camera = cameras.find((c) => c.cameraId === stream?.cameraId)

  const setStream = (changes) => {
    if (inUse && 'cameraId' in changes) model.command('Changing the camera', 'updateStream', { cameraId: changes.cameraId })
    if (inUse && 'bitrateBps' in changes) model.command('Changing the bitrate', 'updateStream', { bitrateBps: changes.bitrateBps })
    const next = fit({ ...stream, ...changes })
    // The cameras of a view are saved with the view. This one stays the choice for one camera at a time.
    set({ stream: several ? { ...next, cameraId: choices.stream.cameraId } : next })
  }

  return {
    ...choices,
    cameras,
    modes: Object.keys(VideoMode).filter((key) => fitMode(allCameras, key) === key),
    turnServers: view.turnServers,
    mine,
    mode,
    streamMode,
    sound: choices.audio && streamMode === StreamMode.WEBRTC,
    stream,
    record: several ? null : recordingVideo(cameras, choices, stream),
    sizes: several ? pictureSizes(cameras) : camera ? sizesOf(camera, rates) : [],
    several,
    manyCameras: Boolean(several) && cameras.length > 1,
    missing: stream ? null : 'The phone has not reported its cameras yet.',
    set,
    setStream,
  }
}

/**
 * The view of a phone with several cameras, and what it can do.
 *
 * @returns {object}
 *   - `shown`: the choice (see `fitChoice`) that belongs to the phone's picture as long as there is one, else the one to start with
 *   - `view`: the same as a `CameraView`, null without a camera
 *   - `wanted`: the choice that was sent and that the phone does not show yet, or null
 *   - `change(edit)`: saves `edit(choice)` and applies it when live. `edit` gets the newest choice, so that fast clicks
 *     add up
 *   - `maxView`, `maxRecordings`: how many cameras at once
 *   - `fits(cameraIds)`: whether the phone can open these at the same time
 *   - `soundCamera`: id of the camera whose recording gets the sound, `` for none
 */
function severalChoices({ cameras, choices, model, view, reasons, set }) {
  const { maxViewCameras, maxRecordings } = view.deviceHello.multiCamera
  const maxView = Math.max(1, maxViewCameras)
  const fits = togetherRule(cameras, view.deviceHello.multiCamera)
  // Pages before several cameras saved only the camera of the stream.
  const chosen = fitChoice(cameras, { slide: choices.stream.cameraId, ...choices.view }, maxView, fits)
  const stream = view.state?.stream
  const { online, session } = view
  const streams = !isIdle(session.state) && !reasons.foreign && stream?.phase === Phase.LIVE
  const live = online && streams
  // Without the phone a picture that goes on is still the one it reported last, whatever was clicked since. Without a
  // picture its state is only what the server remembers of an earlier stream.
  const isKnown = live || (streams && [Session.LIVE, Session.RECOVERING].includes(session.state))
  const reported = isKnown && stream.view?.cameraIds.length ? stream.view : null
  const shown = reported ? choiceFrom(reported, chosen) : chosen
  const wanted = view.wantedView && choiceFrom(view.wantedView, chosen)
  const change = (edit) => {
    const before = wanted ?? shown
    const next = edit(before)
    if (next === before) return
    set({ view: toSaved(cameras, next, maxView, fits) })
    if (live) model.changeView(viewOf(next))
  }
  return { shown, view: viewOf(shown), wanted, change, maxView, fits, maxRecordings: Math.max(1, maxRecordings), soundCamera: soundCameraOf(cameras, choices) }
}
