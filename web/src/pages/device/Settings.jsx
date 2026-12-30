import { StreamMode } from '../../gen/ussoi/v1/ussoi_pb.js'
import { h264Unavailable } from '../../core/errors.js'
import { Rates, VideoMode, cameraName, fitVideo, sizesOf } from '../../core/videoSettings.js'
import { Check, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Panel.module.css'
import { BitrateField, SizeFields } from './VideoFields.jsx'

/**
 * The Settings tab: video and recording of this phone. Camera and bitrate apply at once while live. The other video
 * settings are locked while this browser's stream runs, and those of the recording while the phone records.
 *
 * With several cameras size and bitrate mean the whole picture. The cameras are then chosen at the video, and their
 * recordings have a tab of their own.
 */
export default function Settings({ reasons, choices }) {
  const { cameras, mine, mode, modes, stream, set, setStream } = choices
  if (reasons.viewer) return <p className={ui.muted}>{reasons.general}</p>
  if (!stream) return <p className={ui.muted}>{choices.missing}</p>
  const h264Problem = h264Unavailable()

  return (
    <>
      <section className={css.group}>
        <h2>Video</h2>
        {mine && <p className={ui.muted}>{reasons.editStream}</p>}
        <Field label="Mode">
          <select value={mode} disabled={mine} onChange={(e) => set({ mode: e.target.value })}>
            {modes.map((key) => (
              <option key={key} value={key} disabled={h264Problem && VideoMode[key].stream === StreamMode.H264_UDP}>
                {VideoMode[key].label}
              </option>
            ))}
          </select>
        </Field>
        {h264Problem && <p className={`${ui.muted} ${ui.small}`}>{h264Problem}</p>}
        {!choices.several && (
          <Field label="Camera">
            <select value={stream.cameraId} disabled={Boolean(reasons.changeCamera)} onChange={(e) => setStream({ cameraId: e.target.value })}>
              {cameras.map((camera) => (
                <option key={camera.cameraId} value={camera.cameraId}>
                  {cameraName(camera)}
                </option>
              ))}
            </select>
          </Field>
        )}
        <SizeFields sizes={choices.sizes} video={stream} disabled={mine} onChange={setStream} />
        <BitrateField value={stream.bitrateBps} onChange={setStream} />
        {VideoMode[mode].stream === StreamMode.WEBRTC && <Check label="Sound" checked={choices.audio} disabled={mine} onChange={(audio) => set({ audio })} />}
      </section>
      {!choices.several && <RecordingSettings reasons={reasons} choices={choices} />}
    </>
  )
}

/** What a phone records that uses one camera for stream and recording together. */
function RecordingSettings({ reasons, choices }) {
  const { cameras, record, set } = choices
  const camera = cameras.find((c) => c.cameraId === record.cameraId)
  /** Changes the recording's own settings, fitted to what the camera offers. */
  const setRecord = (changes) => set({ record: fitVideo(cameras, { ...record, ...changes }, Rates.ALL) })
  return (
    <section className={css.group}>
      <h2>Recording on the phone</h2>
      <Check
        label="Same size and bitrate as the video"
        checked={!choices.recordOwn}
        disabled={reasons.recording}
        onChange={(same) => set({ recordOwn: !same, record })}
      />
      {choices.recordOwn && (
        <>
          <SizeFields sizes={camera ? sizesOf(camera, Rates.ALL) : []} video={record} disabled={reasons.recording} onChange={setRecord} />
          <BitrateField value={record.bitrateBps} disabled={reasons.recording} onChange={setRecord} />
        </>
      )}
      <Check label="Record sound" checked={choices.recordAudio} disabled={reasons.recording} onChange={(recordAudio) => set({ recordAudio })} />
    </section>
  )
}
