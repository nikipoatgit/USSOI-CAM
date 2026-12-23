import { StreamMode } from '../../gen/ussoi/v1/ussoi_pb.js'
import { h264Unavailable } from '../../core/errors.js'
import { Rates, VideoMode, cameraName, fitVideo, sizeKey, sizesOf } from '../../core/videoSettings.js'
import { Check, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Panel.module.css'

const BITRATES = [0.5, 1, 2, 3, 4, 6, 8, 12, 20, 30, 50, 100].map((mbps) => mbps * 1e6)

export default function Settings({ reasons, choices }) {
  const { cameras, mine, mode, modes, stream, record, set, setStream } = choices
  if (reasons.viewer) return <p className={ui.muted}>{reasons.general}</p>
  if (!stream) return <p className={ui.muted}>{choices.missing}</p>
  const h264Problem = h264Unavailable()
  const setRecord = (changes) => set({ record: fitVideo(cameras, { ...record, ...changes }, Rates.ALL) })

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
        <Field label="Camera">
          <select value={stream.cameraId} disabled={Boolean(reasons.changeCamera)} onChange={(e) => setStream({ cameraId: e.target.value })}>
            {cameras.map((camera) => (
              <option key={camera.cameraId} value={camera.cameraId}>
                {cameraName(camera)}
              </option>
            ))}
          </select>
        </Field>
        <SizeFields cameras={cameras} video={stream} rates={VideoMode[mode].rates} disabled={mine} onChange={setStream} />
        <BitrateField value={stream.bitrateBps} onChange={setStream} />
        {VideoMode[mode].stream === StreamMode.WEBRTC && <Check label="Sound" checked={choices.audio} disabled={mine} onChange={(audio) => set({ audio })} />}
        <TurnField value={choices.turnServer} servers={choices.turnServers} disabled={mine} onChange={set} />
      </section>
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
            <SizeFields cameras={cameras} video={record} rates={Rates.ALL} disabled={reasons.recording} onChange={setRecord} />
            <BitrateField value={record.bitrateBps} disabled={reasons.recording} onChange={setRecord} />
          </>
        )}
        <Check label="Record sound" checked={choices.recordAudio} disabled={reasons.recording} onChange={(recordAudio) => set({ recordAudio })} />
      </section>
    </>
  )
}

/** Size and frame rate, limited to what the phone offers for this camera. */
function SizeFields({ cameras, video, rates, disabled, onChange }) {
  const sizes = sizesOf(cameras.find((camera) => camera.cameraId === video.cameraId), rates)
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

/** Left out while there is nothing to choose. A chosen server that was removed stays chosen, and Start then says so. */
function TurnField({ value, servers, disabled, onChange }) {
  if (!servers.length && value === 'auto') return null
  const known = value === 'auto' || value === 'none' || servers.some((server) => server.id === value)
  return (
    <Field label="TURN server">
      <select value={value} disabled={disabled} onChange={(e) => onChange({ turnServer: e.target.value })}>
        <option value="auto">Automatic</option>
        {!known && <option value={value}>Removed server</option>}
        {servers.map((server) => (
          <option key={server.id} value={server.id}>
            {server.name}
          </option>
        ))}
        <option value="none">None (direct only)</option>
      </select>
    </Field>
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
