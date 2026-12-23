import { useState } from 'react'
import { StreamMode } from '../../gen/ussoi/v1/ussoi_pb.js'
import { isIdle } from '../../core/StreamSession.js'
import { VideoMode, camerasWith, fitMode, fitVideo, loadChoices, recordingVideo, saveChoices } from '../../core/videoSettings.js'

/**
 * What the operator last picked for this phone, fitted to what the phone offers. `stream` and `record` are
 * null until the phone reported its cameras; `missing` then says so. A change applies at once when live.
 */
export default function useVideoChoices({ deviceId, model, view, reasons }) {
  const [choices, setChoices] = useState(() => loadChoices(deviceId))
  const set = (changes) => {
    const next = { ...choices, ...changes }
    setChoices(next)
    saveChoices(deviceId, next)
  }

  const allCameras = view.device?.cameras ?? []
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
