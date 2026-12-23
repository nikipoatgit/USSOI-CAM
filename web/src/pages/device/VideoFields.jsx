import { fitVideo, sizeKey, sizesOf } from '../../core/videoSettings.js'
import { Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

/** Camera, resolution, frame rate and bitrate, limited to what the phone reported. */
export default function VideoFields({ cameras, video, highSpeed, onChange, cameraDisabled, sizeDisabled, bitrateDisabled }) {
  if (!video) return <p className={ui.muted}>The phone has not reported its cameras yet.</p>
  const camera = cameras.find((c) => c.cameraId === video.cameraId)
  const sizes = sizesOf(camera, highSpeed)
  const size = sizes.find((s) => sizeKey(s) === sizeKey(video))
  const change = (changes) => onChange(fitVideo(cameras, { ...video, ...changes }, highSpeed))
  return (
    <>
      <Field label="Camera">
        <select value={video.cameraId} disabled={cameraDisabled} onChange={(e) => change({ cameraId: e.target.value })}>
          {cameras.map((c) => (
            <option key={c.cameraId} value={c.cameraId}>
              {c.label || `Camera ${c.cameraId}`}
            </option>
          ))}
        </select>
      </Field>
      <div className={ui.pair}>
        <Field label="Resolution">
          <select
            value={sizeKey(video)}
            disabled={sizeDisabled}
            onChange={(e) => {
              const [width, height] = e.target.value.split('x').map(Number)
              change({ width, height })
            }}
          >
            {!size && <option value={sizeKey(video)}>{sizeKey(video)}</option>}
            {sizes.map((s) => (
              <option key={sizeKey(s)}>{sizeKey(s)}</option>
            ))}
          </select>
        </Field>
        <Field label="Frames per second">
          <select value={video.fps} disabled={sizeDisabled} onChange={(e) => change({ fps: Number(e.target.value) })}>
            {!size?.fps.includes(video.fps) && <option>{video.fps}</option>}
            {size?.fps.map((fps) => (
              <option key={fps}>{fps}</option>
            ))}
          </select>
        </Field>
      </div>
      <Field label="Bitrate in Mbps (0 = phone decides)">
        <input
          type="number"
          min="0"
          max="100"
          step="0.5"
          disabled={bitrateDisabled}
          value={video.bitrateBps / 1e6}
          onChange={(e) => onChange({ ...video, bitrateBps: Math.round(Math.min(100, Math.max(0, Number(e.target.value))) * 1e6) })}
        />
      </Field>
    </>
  )
}
