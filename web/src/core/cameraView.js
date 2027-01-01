/** @file Which cameras of a phone with several are shown, and how: the operator's choice, and every change of it. */

import { Camera_Kind as Kind, StreamMode, ViewLayout } from '../gen/ussoi/v1/ussoi_pb.js'
import { Rates, cameraName, fitVideo, isOneAtATime, sizesOf } from './videoSettings.js'

/** One camera that fills the picture, or several joined in one picture. */
export const ViewMode = Object.freeze({ SLIDE: 'slide', GRID: 'grid' })

/** The layouts of a grid in the order of the menu, with their names. */
export const LAYOUTS = [
  { layout: ViewLayout.EQUAL, name: 'Equal' },
  { layout: ViewLayout.ONE_LARGE, name: 'One large' },
  { layout: ViewLayout.SIDE_BY_SIDE, name: 'Side by side' },
]

/**
 * Whether the page offers views and a recording for each camera. False for older apps, which use one camera at a time,
 * and at a high frame rate, which works with one camera only.
 * @param {object | null} deviceHello the last `DeviceHello`
 * @param {string} mode a key of VideoMode
 * @returns {boolean}
 */
export const hasSeveral = (deviceHello, mode) => Boolean(deviceHello?.multiCamera) && !isOneAtATime(mode)

/**
 * Which cameras the phone can open at the same time.
 * @param {object[]} cameras
 * @param {{combinations: {cameraIds: string[]}[]}} multiCamera of the last `DeviceHello`
 * @returns {(cameraIds: string[]) => boolean} for the functions that take `fits`
 */
export function togetherRule(cameras, { combinations }) {
  const usb = new Set(cameras.filter((camera) => camera.kind === Kind.USB).map((camera) => camera.cameraId))
  return (cameraIds) => {
    const builtIn = cameraIds.filter((id) => !usb.has(id))
    return builtIn.length < 2 || combinations.some((set) => builtIn.every((id) => set.cameraIds.includes(id)))
  }
}

/** The first cameras, up to `max`, that fit together and beside those in `beside`. */
export function firstThatFit(cameraIds, max, fits, beside = []) {
  const chosen = []
  for (const id of cameraIds) if (chosen.length < max && fits([...beside, ...chosen, id])) chosen.push(id)
  return chosen
}

const anyFit = () => true

/**
 * All cameras the phone knows now, also those that are unplugged.
 * @param {object | null} deviceHello the last `DeviceHello`
 * @param {object | null} state the last `DeviceState`, whose list goes first because cameras come and go
 * @returns {object[]}
 */
export const camerasOf = (deviceHello, state) => state?.cameraList?.cameras ?? deviceHello?.cameras ?? []

/** The cameras that can give a picture now. */
export const connected = (cameras) => cameras.filter((camera) => !camera.disconnected)

const idsOf = (cameras) => cameras.map((camera) => camera.cameraId)
const layoutOf = (layout) => (LAYOUTS.some((known) => known.layout === layout) ? layout : ViewLayout.EQUAL)

/**
 * The saved choice, completed and limited to what the phone has now. The saved one is not changed, so that an
 * unplugged camera has its place again later.
 * @param {object[]} cameras
 * @param {object} [saved] an earlier choice, possibly of an older page or with cameras that are gone
 * @param {number} max the most cameras in one picture. With 1 there is no grid
 * @param {(cameraIds: string[]) => boolean} [fits] from togetherRule()
 * @returns {{mode: string, slide: string | null, cameraIds: string[], layout: number}} `slide` is the camera of
 *   ViewMode.SLIDE, null when the phone has none. `cameraIds` and `layout` are those of ViewMode.GRID, by place. The
 *   functions below take and return such a choice
 */
export function fitChoice(cameras, saved, max, fits = anyFit) {
  const here = idsOf(connected(cameras))
  const known = idsOf(cameras)
  const wanted = Array.isArray(saved?.cameraIds) ? [...new Set(saved.cameraIds)].filter((id) => known.includes(id)) : []
  // A grid of nothing but unplugged cameras would start a black picture.
  const cameraIds = wanted.some((id) => here.includes(id)) ? wanted : here
  return {
    mode: saved?.mode === ViewMode.GRID && max > 1 ? ViewMode.GRID : ViewMode.SLIDE,
    slide: here.includes(saved?.slide) ? saved.slide : (here[0] ?? known[0] ?? null),
    cameraIds: firstThatFit(cameraIds, Math.max(1, max), fits),
    layout: layoutOf(saved?.layout),
  }
}

/**
 * The choice as it is saved. A grid of all cameras is saved without their names, so that it also shows one that is
 * plugged in later.
 * @param {object[]} cameras
 * @param {object} choice
 * @param {number} max the most cameras in one picture
 * @param {(cameraIds: string[]) => boolean} [fits] from togetherRule()
 * @returns {object} for fitChoice()
 */
export function toSaved(cameras, choice, max, fits = anyFit) {
  const { cameraIds, ...rest } = choice
  return cameraIds.join() === fitChoice(cameras, null, max, fits).cameraIds.join() ? rest : choice
}

/**
 * The choice as the phone takes it.
 * @param {object} choice from fitChoice()
 * @returns {{cameraIds: string[], layout: number} | null} the fields of a `CameraView`, null without a camera
 */
export function viewOf({ mode, slide, cameraIds, layout }) {
  const ids = mode === ViewMode.GRID ? cameraIds : [slide].filter(Boolean)
  return ids.length ? { cameraIds: ids, layout: mode === ViewMode.GRID ? layout : ViewLayout.EQUAL } : null
}

/**
 * The choices of the operator with what an AI agent asks for. What it leaves out stays.
 * @param {object} choices from loadChoices()
 * @param {object} wish a proto `ShowVideo`
 * @returns {object} the changed choices only
 */
export function askedChoices(choices, { mode, highFrameRate, view, video, audio }) {
  const ids = view?.cameraIds ?? []
  const stream = { ...choices.stream }
  if (video?.width && video.height) Object.assign(stream, { width: video.width, height: video.height })
  if (video?.fps) stream.fps = video.fps
  if (video?.bitrateBps) stream.bitrateBps = video.bitrateBps
  if (ids.length) stream.cameraId = ids[0]
  const changes = { stream }
  if (mode === StreamMode.WEBRTC) changes.mode = 'webrtc'
  if (mode === StreamMode.H264_UDP) changes.mode = highFrameRate ? 'h264High' : 'h264'
  if (audio !== undefined) changes.audio = audio
  if (ids.length === 1) changes.view = { ...choices.view, mode: ViewMode.SLIDE, slide: ids[0] }
  if (ids.length > 1) changes.view = { ...choices.view, mode: ViewMode.GRID, cameraIds: ids, layout: layoutOf(view.layout) }
  return changes
}

/** Whether two views give the same picture. The layout does not matter for one camera. Either may be missing. */
export function sameView(a, b) {
  if (!a || !b) return false
  const sameIds = a.cameraIds.length === b.cameraIds.length && a.cameraIds.every((id, place) => id === b.cameraIds[place])
  return sameIds && (a.cameraIds.length < 2 || layoutOf(a.layout) === layoutOf(b.layout))
}

/**
 * The choice that belongs to what the phone shows.
 * @param {{cameraIds: string[], layout: number}} reported the `CameraView` of the phone
 * @param {object} choice the operator's own, for what a view of one camera does not say
 * @returns {object} a choice whose viewOf() is `reported`
 */
export function choiceFrom(reported, choice) {
  const { cameraIds } = reported
  if (cameraIds.length > 1) return { ...choice, mode: ViewMode.GRID, cameraIds: [...cameraIds], layout: layoutOf(reported.layout) }
  const gridOfOne = choice.mode === ViewMode.GRID && choice.cameraIds.length === 1 && choice.cameraIds[0] === cameraIds[0]
  return gridOfOne ? choice : { ...choice, mode: ViewMode.SLIDE, slide: cameraIds[0] }
}

/**
 * The next or previous camera fills the picture. After the last comes the first, and unplugged ones are skipped.
 * @param {object[]} cameras
 * @param {object} choice
 * @param {1 | -1} step
 * @returns {object} the same choice when there is no other camera
 */
export function stepped(cameras, choice, step) {
  const from = cameras.findIndex((camera) => camera.cameraId === choice.slide)
  for (let i = 1; i <= cameras.length; i++) {
    const camera = cameras[(((from + i * step) % cameras.length) + cameras.length) % cameras.length]
    if (!camera.disconnected && camera.cameraId !== choice.slide) return { ...choice, slide: camera.cameraId }
  }
  return choice
}

/** Two cameras of the grid change places. */
export function swapped(choice, a, b) {
  const other = { [a]: b, [b]: a }
  const both = choice.cameraIds.includes(a) && choice.cameraIds.includes(b)
  return both ? { ...choice, cameraIds: choice.cameraIds.map((id) => other[id] ?? id) } : choice
}

/**
 * Shows a camera in the grid or takes it out. A new one gets the last place.
 * @param {object} choice
 * @param {string} cameraId
 * @param {boolean} shown
 * @param {number} max the most cameras in one picture
 * @param {(cameraIds: string[]) => boolean} [fits] from togetherRule()
 * @returns {object} the same choice when the grid is full, would become empty, or has a camera that does not go with it
 */
export function withCamera(choice, cameraId, shown, max, fits = anyFit) {
  const others = choice.cameraIds.filter((id) => id !== cameraId)
  if (shown ? others.length >= max || !fits([...others, cameraId]) : !others.length) return choice
  return { ...choice, cameraIds: shown ? [...others, cameraId] : others }
}

/**
 * The name of a camera and its place among those the arrows go through, for example `USB 2, 3 of 4`.
 * @param {object[]} cameras
 * @param {string | null} cameraId
 * @returns {string} only the name for an unplugged or a single camera, and `` without one
 */
export function slideLabel(cameras, cameraId) {
  const camera = cameras.find((c) => c.cameraId === cameraId)
  if (!camera) return ''
  const here = connected(cameras)
  const place = here.indexOf(camera)
  return place < 0 || here.length < 2 ? cameraName(camera) : `${cameraName(camera)}, ${place + 1} of ${here.length}`
}

/** The names of these cameras with commas between them. */
export const namesOf = (cameras, cameraIds) =>
  cameraIds.map((id) => cameraName(cameras.find((camera) => camera.cameraId === id) ?? { cameraId: id })).join(', ')

/**
 * The sizes for the whole picture: those that any camera offers. So they stay the same when another camera is shown.
 * @param {object[]} cameras
 * @returns {{width: number, height: number, fps: number[]}[]} as sizesOf()
 */
export const pictureSizes = (cameras) => sizesOf(wholePicture(cameras), Rates.NORMAL)

/**
 * The video settings of the whole picture, nearest to what was asked.
 * @param {object[]} cameras
 * @param {object} wanted any of width, height, fps and bitrateBps
 * @param {{cameraIds: string[]} | null} view
 * @returns {object | null} as fitVideo(), with the first camera of the view
 */
export function pictureVideo(cameras, wanted, view) {
  const video = view && fitVideo([wholePicture(cameras)], wanted, Rates.NORMAL)
  return video && { ...video, cameraId: view.cameraIds[0] }
}

/** Stands in for all cameras together, for functions that take one. */
const wholePicture = (cameras) => ({ cameraId: '', sizes: cameras.flatMap((camera) => camera.sizes), highSpeedSizes: [] })
