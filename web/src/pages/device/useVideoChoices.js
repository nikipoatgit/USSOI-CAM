import { useState } from 'react'
import { StreamMode } from '../../gen/ussoi/v1/ussoi_pb.js'
import { Session } from '../../core/StreamSession.js'
import { allowsHighSpeed, fitVideo, loadChoices, recordingVideo, saveChoices } from '../../core/videoSettings.js'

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

  const cameras = view.device?.cameras ?? []
  const { session, state } = view
  const mine = session.state !== Session.IDLE && session.state !== Session.FAILED
  const mode = (mine && session.mode) || choices.mode
  const inUse = (reasons.updateStream === null && state.stream.video) || null
  const recording = reasons.changeCamera && state?.recording?.video
  const wanted = fitVideo(cameras, recording ? { ...choices.stream, cameraId: recording.cameraId } : choices.stream, allowsHighSpeed(mode))
  // While live, camera and size are what the phone reports.
  const stream = inUse && wanted ? { ...inUse, bitrateBps: wanted.bitrateBps } : wanted

  const setStream = (changes) => {
    if (inUse && 'cameraId' in changes) model.command('Changing the camera', 'updateStream', { cameraId: changes.cameraId })
    if (inUse && 'bitrateBps' in changes) model.command('Changing the bitrate', 'updateStream', { bitrateBps: changes.bitrateBps })
    set({ stream: fitVideo(cameras, { ...stream, ...changes }, allowsHighSpeed(mode)) })
  }

  return {
    ...choices,
    cameras,
    mine,
    mode,
    sound: choices.audio && mode === StreamMode.WEBRTC,
    stream,
    record: recordingVideo(cameras, choices, stream),
    missing: stream ? null : 'The phone has not reported its cameras yet.',
    set,
    setStream,
  }
}
