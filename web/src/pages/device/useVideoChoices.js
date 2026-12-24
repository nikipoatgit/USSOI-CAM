import { useState } from 'react'
import { StreamMode } from '../../gen/ussoi/v1/ussoi_pb.js'
import { isIdle } from '../../core/StreamSession.js'
import { VideoMode, camerasWith, fitMode, fitVideo, loadChoices, recordingVideo, saveChoices } from '../../core/videoSettings.js'

/**
 * What the operator last picked for this phone, fitted to what the phone offers. The choices are saved in this browser,
 * one set for each phone. A change of camera or bitrate applies at once when live.
 *
 * @param {object} options
 * @param {string} options.deviceId
 * @param {import('../../core/DeviceModel.js').DeviceModel} options.model takes the changes while live
 * @param {object} options.view snapshot of the model
 * @param {object} options.reasons from `controlReasons`
 * @returns {object} the saved choices (`turnSelection`, `audio`, `recordOwn`, `recordAudio`) and:
 *   - `cameras`: the phone's cameras that fit the mode, `modes`: keys of the modes this phone can do
 *   - `turnServers`: `{ id, name }` of the servers to choose from
 *   - `mine`: whether this browser's stream runs or changes
 *   - `mode`: key of `VideoMode`, `streamMode`: the same for the phone
 *   - `sound`: whether the stream carries sound
 *   - `stream`, `record`: camera, size, fps and bitrate; null until the phone reported its cameras
 *   - `missing`: text that says so, or null
 *   - `set(changes)` saves choices, `setStream(changes)` changes the video and applies it when live
 */
export default function useVideoChoices({ deviceId, model, view, reasons }) {
  const [choices, setChoices] = useState(() => loadChoices(deviceId))
  const set = (changes) => {
    const next = { ...choices, ...changes }
    setChoices(next)
    saveChoices(deviceId, next)
  }

  const allCameras = view.deviceHello?.cameras ?? []
  const { session, state } = view
  const mine = !isIdle(session.state)
  // The mode cannot be changed while the stream runs.
  const mode = fitMode(allCameras, choices.mode)
  const { stream: streamMode, rates } = VideoMode[mode]
  const cameras = camerasWith(allCameras, rates)
  const inUse = (reasons.updateStream === null && state.stream.video) || null
  const recording = reasons.changeCamera && state?.recording?.video
  const wanted = fitVideo(cameras, recording ? { ...choices.stream, cameraId: recording.cameraId } : choices.stream, rates)
  // While live, camera and size are what the phone reports.
  const stream = inUse && wanted ? { ...inUse, bitrateBps: wanted.bitrateBps } : wanted

  const setStream = (changes) => {
    if (inUse && 'cameraId' in changes) model.command('Changing the camera', 'updateStream', { cameraId: changes.cameraId })
    if (inUse && 'bitrateBps' in changes) model.command('Changing the bitrate', 'updateStream', { bitrateBps: changes.bitrateBps })
    set({ stream: fitVideo(cameras, { ...stream, ...changes }, rates) })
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
    record: recordingVideo(cameras, choices, stream),
    missing: stream ? null : 'The phone has not reported its cameras yet.',
    set,
    setStream,
  }
}
