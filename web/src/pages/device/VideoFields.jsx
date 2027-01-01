import { sizeKey } from '../../core/videoSettings.js'
import { Field } from '../../ui/ui.jsx'
import css from './Panel.module.css'

/** The bitrates to choose from, in bits per second. */
const BITRATES = [0.5, 1, 2, 3, 4, 6, 8, 12, 20, 30, 50, 100].map((mbps) => mbps * 1e6)

/**
 * Size and frame rate, limited to what is offered. A value in use that is not on offer still shows.
 *
 * @param {object} props
 * @param {{width: number, height: number, fps: number[]}[]} props.sizes from `sizesOf`
 * @param {object} props.video `{ width, height, fps }` in use
 * @param {boolean} props.disabled
 * @param {function(object): void} props.onChange gets only the changed fields
 * @param {import('react').ReactNode} [props.children] a third field, shown below the two
 */
export function SizeFields({ sizes, video, disabled, onChange, children }) {
  const size = sizes.find((s) => sizeKey(s) === sizeKey(video))
  const pickSize = (event) => {
    const [width, height] = event.target.value.split('x').map(Number)
    onChange({ width, height })
  }
  return (
    <div className={children ? `${css.pair} ${css.three}` : css.pair}>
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
      {children}
    </div>
  )
}

/** The bitrate in bits per second, where 0 lets the phone choose. `onChange` gets `{ bitrateBps }`. */
export function BitrateField({ value, disabled, onChange }) {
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
