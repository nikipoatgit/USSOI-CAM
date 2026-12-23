import { StreamMode, StreamState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { h264Unavailable } from '../../core/errors.js'
import { megabits } from '../../core/format.js'
import { Session } from '../../core/StreamSession.js'
import { allowsHighSpeed, fitVideo } from '../../core/videoSettings.js'
import { Badge, Button, Card, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import VideoFields from './VideoFields.jsx'

const PHASES = {
  [Phase.STARTING]: ['warn', 'Starting'],
  [Phase.WAITING_PEER]: ['warn', 'Connecting'],
  [Phase.LIVE]: ['good', 'Live'],
  [Phase.STOPPING]: ['warn', 'Stopping'],
  [Phase.FAILED]: ['bad', 'Failed'],
}

export default function StreamCard({ model, view, reasons, choices }) {
  const stream = view.state?.stream
  const cameras = view.device?.cameras ?? []
  const session = view.session.state
  const mine = session !== Session.IDLE && session !== Session.FAILED
  const mode = mine ? view.session.mode || choices.mode : choices.mode
  const highSpeed = allowsHighSpeed(mode)
  const chosen = fitVideo(cameras, choices.stream, highSpeed)
  const live = reasons.updateStream === null && stream.video
  // While live, camera and size are what the phone reports; the bitrate field stays editable.
  const shown = live && chosen ? { ...stream.video, bitrateBps: chosen.bitrateBps } : chosen
  const h264Problem = h264Unavailable()

  const begin = (takeOver) => model.session.start({ mode, video: chosen, audio: choices.audio, takeOver })
  const update = (label, change) => model.command(label, 'updateStream', change)
  const edit = (video) => {
    if (live && video.cameraId !== stream.video.cameraId) update('Change camera', { cameraId: video.cameraId })
    choices.set({ stream: video })
  }
  const noCamera = !chosen && 'The phone has not reported its cameras yet.'
  const [tone, text] = PHASES[stream?.phase] ?? ['neutral', 'Off']

  return (
    <Card title="Stream" extra={<Badge tone={tone}>{text}</Badge>}>
      <Field label="Mode">
        <select value={mode} disabled={Boolean(reasons.editStream)} onChange={(e) => choices.set({ mode: Number(e.target.value) })}>
          <option value={StreamMode.WEBRTC}>WebRTC: adaptive, with audio</option>
          <option value={StreamMode.H264_UDP} disabled={Boolean(h264Problem)}>
            H.264 over UDP: high frame rate
          </option>
        </select>
      </Field>
      {h264Problem && <p className={ui.muted}>{h264Problem}</p>}
      <VideoFields
        cameras={cameras}
        video={shown}
        highSpeed={highSpeed}
        onChange={edit}
        cameraDisabled={mine && Boolean(reasons.updateWebrtc)}
        sizeDisabled={mine}
      />
      {mode === StreamMode.WEBRTC && (
        <label className={ui.check}>
          <input type="checkbox" checked={choices.audio} disabled={mine} onChange={(e) => choices.set({ audio: e.target.checked })} />
          Send sound from the phone
        </label>
      )}
      <div className={ui.row}>
        {mine ? (
          <Button kind="danger" reason={reasons.stopStream} onClick={() => model.session.stop()}>
            Stop
          </Button>
        ) : (
          <Button kind="primary" reason={reasons.startStream || noCamera} onClick={() => begin(false)}>
            Start
          </Button>
        )}
        {reasons.takeOver === null && (
          <Button reason={noCamera} onClick={() => begin(true)}>
            Take over
          </Button>
        )}
      </div>
      {mine && (
        <div className={ui.pair}>
          <Button reason={reasons.updateStream} onClick={() => update(stream.paused ? 'Resume' : 'Pause', { paused: !stream.paused })}>
            {stream?.paused ? 'Resume' : 'Pause'}
          </Button>
          <Button reason={reasons.updateStream} onClick={() => update('Change bitrate', { bitrateBps: shown.bitrateBps })}>
            Apply bitrate
          </Button>
          <Button
            reason={reasons.updateWebrtc || (!choices.audio && 'This stream has no sound.')}
            onClick={() => update('Mute', { audioMuted: !stream.audioMuted })}
          >
            {stream?.audioMuted ? 'Unmute phone' : 'Mute phone'}
          </Button>
          <Button reason={reasons.updateWebrtc} onClick={() => update('Rotate', { rotationDegrees: (stream.rotationDegrees + 90) % 360 })}>
            Rotate
          </Button>
        </div>
      )}
      {stream?.phase === Phase.LIVE && stream.video && (
        <p className={ui.muted}>
          Phone sends {stream.video.width}x{stream.video.height} at {stream.video.fps} fps
          {stream.video.bitrateBps > 0 && `, ${megabits(stream.video.bitrateBps)}`}
        </p>
      )}
    </Card>
  )
}
