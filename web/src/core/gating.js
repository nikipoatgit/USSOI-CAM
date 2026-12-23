import {
  RecordingState_Phase as RecPhase,
  Role,
  StreamMode,
  StreamState_Phase as Phase,
  TunnelState_Phase as TunnelPhase,
} from '../gen/ussoi/v1/ussoi_pb.js'
import { Link } from './ControlClient.js'
import { Session } from './StreamSession.js'

const STREAM_ACTIVE = [Phase.STARTING, Phase.WAITING_PEER, Phase.LIVE, Phase.STOPPING]

/**
 * Why each control is unavailable, as text for the operator, or null when it can be used.
 * Drawn only from the phone's own state, never from what was last clicked.
 */
export function controlReasons({ link, online, role, peerId, state, session }) {
  const general =
    (link !== Link.READY && 'Not connected to the ground station.') ||
    (role !== Role.OPERATOR && role !== Role.ADMIN && 'Viewers can watch the data but not control the phone.') ||
    (!online && 'The phone is offline.') ||
    null

  const stream = state?.stream
  const phase = stream?.phase ?? Phase.OFF
  const active = STREAM_ACTIVE.includes(phase)
  const foreign = active && stream.ownerPeerId !== '' && stream.ownerPeerId !== peerId
  const idle = session === Session.IDLE || session === Session.FAILED

  const startStream =
    general ||
    (!idle && 'The stream is already running or changing.') ||
    (foreign && 'Another operator is streaming.') ||
    (active && 'The phone is still changing its stream.') ||
    null
  const liveChange =
    general ||
    (foreign && 'Another operator is streaming.') ||
    (phase !== Phase.LIVE && 'Only while the stream is live.') ||
    null
  const webrtcChange = liveChange || (stream.mode !== StreamMode.WEBRTC && 'Only in WebRTC mode.') || null

  const recPhase = state?.recording?.phase ?? RecPhase.OFF
  const recBusy = (recPhase === RecPhase.STARTING || recPhase === RecPhase.STOPPING) && 'The recording is changing.'

  return {
    general,
    startStream,
    takeOver: general || (role !== Role.ADMIN && 'Only an admin can take over.') || (!idle && 'Your own stream is active.') || (!foreign && 'Nobody else is streaming.') || null,
    // Stopping needs no phone: this browser must always be able to let go of its own stream.
    stopStream: (session === Session.STOPPING && 'The stream is stopping.') || (idle && 'You have no stream running.') || null,
    editStream: !idle ? 'Stop the stream to change this.' : null,
    updateStream: liveChange,
    updateWebrtc: webrtcChange,
    startRecording: general || recBusy || (recPhase === RecPhase.ON && 'Already recording.') || null,
    stopRecording: general || recBusy || (recPhase !== RecPhase.ON && 'Not recording.') || null,
    foreign,
  }
}

export function tunnelReason(general, tunnel) {
  return general || (tunnel.phase === TunnelPhase.OPENING && 'The tunnel is opening.') || null
}
