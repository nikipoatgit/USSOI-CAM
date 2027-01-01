import { useEffect, useState } from 'react'
import { bytes } from '../../core/format.js'
import { cameraName, sizeKey, sizesOf, Rates } from '../../core/videoSettings.js'
import { Button, Field, State } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Panel.module.css'
import recordingsOf from './recordings.js'
import RunningTime from './RunningTime.jsx'
import { BitrateField, SizeFields } from './VideoFields.jsx'

/** How often the free storage is asked for, in milliseconds. */
const STORAGE_EVERY_MS = 10_000

/**
 * The Recording tab of a phone with several cameras: one row for each, all of them together, and the free storage. A
 * recording does not depend on the video or on which cameras it shows. A viewer sees the rows without buttons.
 */
export default function Recordings(parts) {
  const { model, view, reasons, choices } = parts
  const recordings = recordingsOf(parts)
  const { rows } = recordings
  const storage = useStorage(model, reasons.unreachable === null)
  const free = storage?.map(({ label, freeBytes }) => (storage.length > 1 ? `${label || 'Phone'} ${bytes(freeBytes)}` : bytes(freeBytes))).join(', ')

  return (
    <>
      <section className={css.group}>
        {!reasons.viewer && (
          <div className={ui.actions}>
            <Button reason={recordings.reasonAll} onClick={recordings.startAll}>
              {recordings.allLabel ?? 'Record all'}
            </Button>
            <Button reason={recordings.reasonStopAll} onClick={recordings.stopAll}>
              Stop all
            </Button>
          </div>
        )}
        {!reasons.viewer && recordings.limit && <p>{recordings.limit}</p>}
        <p className={ui.muted}>Free storage: {free || 'not known yet'}</p>
      </section>
      <ul className={ui.list}>
        {rows.map((row) => (
          <Row key={row.cameraId} row={row} view={view}>
            {!reasons.viewer &&
              (row.active ? (
                <Button aria-label={`Stop ${row.name}`} reason={recordings.reasonStop(row)} onClick={() => recordings.stop([row.cameraId])}>
                  Stop
                </Button>
              ) : (
                <Button aria-label={`Record ${row.name}`} reason={recordings.reasonFor(row)} onClick={() => recordings.start([row.cameraId])}>
                  Record
                </Button>
              ))}
          </Row>
        ))}
      </ul>
      {!reasons.viewer && <Advanced rows={rows} choices={choices} />}
    </>
  )
}

/** One camera: its name, what it does in words, and the size of its file. `children` is its button. */
function Row({ row, view, children }) {
  return (
    <li className={ui.row}>
      <div className={ui.rowMain}>
        <strong>{row.name}</strong>
        <div>
          <State tone={row.tone}>
            {row.word} {row.recording && <RunningTime since={row.startedAtMs} view={view} />}
          </State>
        </div>
        {row.error && <p className={ui.bad}>{row.error}</p>}
        {row.video && (
          <small>
            {sizeKey(row.video)} at {row.video.fps} fps
          </small>
        )}
      </div>
      <div>{children}</div>
    </li>
  )
}

/** Size, rate and bitrate of each camera, and which file gets the sound. Only the sound can change while it records. */
function Advanced({ rows, choices }) {
  const { cameras, recordings, several, set } = choices
  const recording = rows.some((row) => row.active)
  const setVideo = (row, changes) => {
    const { width, height, fps, bitrateBps } = { ...row.video, ...changes }
    set({ recordings: { ...recordings, [row.cameraId]: { width, height, fps, bitrateBps } } })
  }
  return (
    <details className={css.advanced}>
      <summary>Advanced</summary>
      <Field label="Record sound with">
        <select value={several.soundCamera} onChange={(event) => set({ soundCamera: event.target.value })}>
          <option value="">None</option>
          {cameras.map((camera) => (
            <option key={camera.cameraId} value={camera.cameraId}>
              {cameraName(camera)}
            </option>
          ))}
        </select>
      </Field>
      {recording && <p className={ui.muted}>Stop a recording to change its size or bitrate. The sound counts for recordings that start later.</p>}
      {rows.map(
        (row, index) =>
          row.video && (
            <section key={row.cameraId} className={css.camera} aria-label={row.name}>
              <h2>{row.name}</h2>
              <SizeFields sizes={sizesOf(cameras[index], Rates.NORMAL)} video={row.video} disabled={row.active} onChange={(changes) => setVideo(row, changes)}>
                <BitrateField value={row.video.bitrateBps} disabled={row.active} onChange={(changes) => setVideo(row, changes)} />
              </SizeFields>
            </section>
          ),
      )}
    </details>
  )
}

/**
 * The storage of the phone, asked again and again while the tab is open and in view.
 *
 * @param {import('../../core/DeviceModel.js').DeviceModel} model
 * @param {boolean} reachable whether the phone can answer
 * @returns {?object[]} the last `StorageVolume`s, null before the first answer
 */
function useStorage(model, reachable) {
  const [storage, setStorage] = useState(null)
  useEffect(() => {
    if (!reachable) return undefined
    let closed = false
    const ask = async () => {
      if (document.hidden) return
      const info = await model.readDeviceInfo()
      if (info && !closed) setStorage(info.storage)
    }
    ask()
    const timer = setInterval(ask, STORAGE_EVERY_MS)
    return () => {
      closed = true
      clearInterval(timer)
    }
  }, [model, reachable])
  return storage
}
