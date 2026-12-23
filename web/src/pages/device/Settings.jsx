import { RecordingState_Phase as RecPhase, StreamMode } from '../../gen/ussoi/v1/ussoi_pb.js'
import { h264Unavailable } from '../../core/errors.js'
import { allowsHighSpeed, fitVideo, sizeKey, sizesOf } from '../../core/videoSettings.js'
import { Check, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Panel.module.css'

const BITRATES = [0.5, 1, 2, 3, 4, 6, 8, 12, 20, 30, 50, 100].map((mbps) => mbps * 1e6)

export default function Settings({ view, reasons, choices }) {
  const { cameras, mine, mode, stream, record, set, setStream } = choices
  if (reasons.viewer) return <p className={ui.muted}>{reasons.general}</p>
  if (!stream) return <p className={ui.muted}>{choices.missing}</p>
  const h264Problem = h264Unavailable()
  const recording = [RecPhase.STARTING, RecPhase.ON, RecPhase.STOPPING].includes(view.state?.recording?.phase)
  const setRecord = (changes) => set({ record: fitVideo(cameras, { ...record, ...changes }, true) })

  return (
    <>
      <section className={css.group}>
        <h2>Video</h2>
        {mine && <p className={ui.muted}>{reasons.editStream}</p>}
        <Field label="Mode">
          <select value={mode} disabled={mine} onChange={(e) => set({ mode: Number(e.target.value) })}>
            <option value={StreamMode.WEBRTC}>Steady, with sound (WebRTC)</option>
            <option value={StreamMode.H264_UDP} disabled={Boolean(h264Problem)}>
              High frame rate (H.264)
            </option>
          </select>
        </Field>
        {h264Problem && <p className={`${ui.muted} ${ui.small}`}>{h264Problem}</p>}
        <Field label="Camera">
          <select value={stream.cameraId} disabled={Boolean(reasons.changeCamera)} onChange={(e) => setStream({ cameraId: e.target.value })}>
            {cameras.map((camera) => (
              <option key={camera.cameraId} value={camera.cameraId}>
                {camera.label || `Camera ${camera.cameraId}`}
              </option>
            ))}
          </select>
        </Field>
        <SizeFields cameras={cameras} video={stream} highSpeed={allowsHighSpeed(mode)} disabled={mine} onChange={setStream} />
        <BitrateField value={stream.bitrateBps} onChange={setStream} />
        {mode === StreamMode.WEBRTC && <Check label="Sound" checked={choices.audio} disabled={mine} onChange={(audio) => set({ audio })} />}
      </section>
      <section className={css.group}>
        <h2>Recording on the phone</h2>
        <Check
          label="Same size and bitrate as the video"
          checked={!choices.recordOwn}
          disabled={recording}
          onChange={(same) => set({ recordOwn: !same, record })}
        />
        {choices.recordOwn && (
          <>
            <SizeFields cameras={cameras} video={record} highSpeed disabled={recording} onChange={setRecord} />
            <BitrateField value={record.bitrateBps} disabled={recording} onChange={setRecord} />
          </>
        )}
        <Check label="Record sound" checked={choices.recordAudio} disabled={recording} onChange={(recordAudio) => set({ recordAudio })} />
      </section>
    </>
  )
}

/** Size and frame rate, limited to what the phone offers for this camera. */
function SizeFields({ cameras, video, highSpeed, disabled, onChange }) {
  const sizes = sizesOf(cameras.find((camera) => camera.cameraId === video.cameraId), highSpeed)
  const size = sizes.find((s) => sizeKey(s) === sizeKey(video))
  const pickSize = (event) => {
    const [width, height] = event.target.value.split('x').map(Number)
    onChange({ width, height })
  }
  return (
    <div className={css.pair}>
      <Field label="Size">
        <select value={sizeKey(video)} disabled={disabled} onChange={pickSize}>
          {!size && <option>{sizeKey(video)}</option>}
          {sizes.map((s) => (
            <option key={sizeKey(s)}>{sizeKey(s)}</option>
          ))}
        </select>
      </Field>
      <Field label="Frames per second">
        <select value={video.fps} disabled={disabled} onChange={(e) => onChange({ fps: Number(e.target.value) })}>
          {!size?.fps.includes(video.fps) && <option>{video.fps}</option>}
          {size?.fps.map((fps) => (
            <option key={fps}>{fps}</option>
          ))}
        </select>
      </Field>
    </div>
  )
}

function BitrateField({ value, disabled, onChange }) {
  return (
    <Field label="Bitrate">
      <select value={value} disabled={disabled} onChange={(e) => onChange({ bitrateBps: Number(e.target.value) })}>
        <option value={0}>Automatic</option>
        {value > 0 && !BITRATES.includes(value) && <option value={value}>{value / 1e6} Mbps</option>}
        {BITRATES.map((bps) => (
          <option key={bps} value={bps}>
            {bps / 1e6} Mbps
          </option>
        ))}
      </select>
    </Field>
  )
}
