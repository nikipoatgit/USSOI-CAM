import { RecordingState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { fromProtoError } from '../../core/errors.js'
import { clock } from '../../core/format.js'
import { fitVideo } from '../../core/videoSettings.js'
import { Badge, Button, Card, ErrorText } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import VideoFields from './VideoFields.jsx'

const PHASES = {
  [Phase.STARTING]: ['warn', 'Starting'],
  [Phase.ON]: ['bad', 'Recording'],
  [Phase.STOPPING]: ['warn', 'Saving'],
  [Phase.FAILED]: ['bad', 'Failed'],
}

/** Recording runs on the phone and is independent of the stream and of this browser. */
export default function RecordingCard({ model, view, reasons, choices }) {
  const recording = view.state?.recording
  const cameras = view.device?.cameras ?? []
  const chosen = fitVideo(cameras, choices.record, true)
  const busy = [Phase.STARTING, Phase.ON, Phase.STOPPING].includes(recording?.phase)
  const [tone, text] = PHASES[recording?.phase] ?? ['neutral', 'Off']

  return (
    <Card title="Record on the phone" extra={<Badge tone={tone}>{text}</Badge>}>
      {recording?.phase === Phase.FAILED && recording.error && <ErrorText>{fromProtoError(recording.error).message}</ErrorText>}
      <VideoFields
        cameras={cameras}
        video={(busy && recording.video) || chosen}
        highSpeed
        onChange={(video) => choices.set({ record: video })}
        cameraDisabled={busy}
        sizeDisabled={busy}
        bitrateDisabled={busy}
      />
      <label className={ui.check}>
        <input type="checkbox" checked={choices.recordAudio} disabled={busy} onChange={(e) => choices.set({ recordAudio: e.target.checked })} />
        With sound
      </label>
      {recording?.phase === Phase.ON && <p className={ui.muted}>Recording since {clock(recording.startedAtMs)}</p>}
      <div className={ui.row}>
        {busy ? (
          <Button kind="danger" reason={reasons.stopRecording} onClick={() => model.command('Stop recording', 'stopRecording')}>
            Stop recording
          </Button>
        ) : (
          <Button
            reason={reasons.startRecording || (!chosen && 'The phone has not reported its cameras yet.')}
            onClick={() => model.command('Start recording', 'startRecording', { video: chosen, audio: choices.recordAudio })}
          >
            Start recording
          </Button>
        )}
      </div>
    </Card>
  )
}
