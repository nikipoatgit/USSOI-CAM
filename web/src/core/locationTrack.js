/** @file Where a phone was: from the locations the server saved to what the map and its timeline draw. Speeds: m/s. */

/** Meters a position may always be off without a move, however exact the phone says it is. */
const NOISE_M = 8
/** Below this speed the phone counts as hardly moving. */
const REST_MPS = 0.5
const STAY_MS = 60_000 // shorter stops are part of the way
/** After this long without a location the way between is not known. */
const GAP_MS = 120_000

/** `from` is the lowest speed of a colour, in km/h. The first is an ordinary walk. */
export const SPEEDS = [
  { from: 0, color: '#e8e8e8' },
  { from: 7, color: '#f7d354' },
  { from: 25, color: '#f59a32' },
  { from: 50, color: '#ee5a2a' },
  { from: 80, color: '#e0182d' },
]
/** Meters per second to km/h. */
export const toKmh = (mps) => mps * 3.6
/** The index in SPEEDS for a speed in m/s. */
export const speedLevel = (mps) => SPEEDS.findLastIndex(({ from }) => toKmh(mps) >= from)

/** The distance between two locations in meters, on a round earth. Both have `latitude` and `longitude` in degrees. */
export function meters(a, b) {
  const rad = Math.PI / 180
  const h =
    Math.sin(((b.latitude - a.latitude) * rad) / 2) ** 2 +
    Math.cos(a.latitude * rad) * Math.cos(b.latitude * rad) * Math.sin(((b.longitude - a.longitude) * rad) / 2) ** 2
  return 12_742_000 * Math.asin(Math.sqrt(h))
}

/**
 * A track without locations. `points` are the corners of the way. The part that ends at a point has its `speed`, and is
 * a `stay` or a `gap` without locations, or else a move. `seen` is the newest location, which may be too close to the
 * last point to be one. A track is never changed; addLocations() makes a new one.
 */
export const EMPTY_TRACK = { points: [], seen: null }

/**
 * Adds locations as the server lists them. A phone at rest reports positions around it, which do not count as moves.
 * @param {{points: object[], seen: object | null}} track
 * @param {Array[]} locations in order of time, each as [at, fixAt, latitude, longitude, accuracyM, speedMps]. `at` is the
 *   time of the server and `fixAt` that of the location, both in epoch milliseconds. Accuracy and speed may be null
 * @returns {{points: object[], seen: object | null}} a new track, or the same one without new locations
 */
export function addLocations(track, locations) {
  if (!locations.length) return track
  const points = track.points.slice()
  let { seen } = track
  for (const [at, fixAt, latitude, longitude, accuracyM, speedMps] of locations) {
    const location = { at, fixAt, latitude, longitude, accuracyM: accuracyM ?? 0, speed: speedMps }
    const last = points.at(-1)
    if (!last) {
      points.push({ ...location, speed: 0 })
    } else if (at - seen.at > GAP_MS) {
      if (seen.at > last.at) points.push(stay(last, seen))
      points.push({ ...location, speed: 0, gap: true })
    } else {
      const way = meters(last, location)
      if (way > noise(location)) {
        const start = seen.at - last.at >= STAY_MS ? stay(last, seen) : last
        if (start !== last) points.push(start)
        const ms = fixAt > start.fixAt && start.fixAt ? fixAt - start.fixAt : at - start.at
        // Without a speed from the phone, only what the accuracy cannot explain counts.
        const speed = speedMps ?? Math.sqrt(Math.max(0, way ** 2 - last.accuracyM ** 2 - location.accuracyM ** 2)) / (ms / 1000)
        points.push({ ...location, speed })
      }
    }
    seen = location
  }
  return { points, seen }
}

/** How far off a position may be without a move. More when the phone itself says that it hardly moves. */
const noise = ({ accuracyM, speed }) => Math.max(NOISE_M, accuracyM * 1.5) * (speed !== null && speed < REST_MPS ? 3 : 1)

/** The end of a rest at a point: the same location with a later time. */
const stay = (point, { at, fixAt }) => ({ ...point, at, fixAt, speed: 0, gap: false, stay: true })

/** The index of the first point after a time, or the number of points when there is none. */
function after(points, at) {
  let low = 0
  let high = points.length
  while (low < high) {
    const middle = (low + high) >> 1
    if (points[middle].at > at) high = middle
    else low = middle + 1
  }
  return low
}

/**
 * Where the phone was at a time, and how fast. In a gap it is `lost`, at its last location.
 * @param {{points: object[], seen: object}} track must have at least one point
 * @param {number} at epoch milliseconds. Before the first point it is that point
 * @returns {{latitude: number, longitude: number, speed: number, lost: boolean}}
 */
export function locationAt({ points, seen }, at) {
  const i = after(points, at)
  const a = points[Math.max(0, i - 1)]
  const b = points[i]
  if (!b) return { latitude: a.latitude, longitude: a.longitude, speed: seen.speed ?? (seen.at > a.at ? 0 : a.speed), lost: false }
  if (b.gap) return { latitude: a.latitude, longitude: a.longitude, speed: 0, lost: at > a.at }
  const part = Math.max(0, (at - a.at) / (b.at - a.at))
  const between = (key) => a[key] + (b[key] - a[key]) * part
  return { latitude: between('latitude'), longitude: between('longitude'), speed: b.speed, lost: false }
}

/**
 * For playing: the same time, or the end of the stay or gap it is in.
 * @param {{points: object[]}} track
 * @param {number} at epoch milliseconds
 * @returns {number}
 */
export function skipRest({ points }, at) {
  let i = after(points, at)
  while (points[i]?.gap || points[i]?.stay) at = points[i++].at
  return at
}

/**
 * The way between two times as lines of [latitude, longitude].
 * @param {{points: object[], seen: object}} track must have at least one point
 * @param {number} from epoch milliseconds
 * @param {number} to
 * @returns {{levels: Array[], gaps: Array}} `levels` has one list of lines for each entry of SPEEDS, and `gaps` the
 *   lines across times without locations
 */
export function pathLines(track, from, to) {
  const { points } = track
  const levels = SPEEDS.map(() => [])
  const gaps = []
  const position = ({ latitude, longitude }) => [latitude, longitude]
  let before = position(locationAt(track, from))
  let last = null
  for (let i = Math.max(1, after(points, from)); i < points.length && points[i - 1].at < to; i++) {
    const point = points[i]
    if (point.gap && point.at > to) break
    const end = position(point.at > to ? locationAt(track, to) : point)
    if (!point.stay) {
      const lines = point.gap ? gaps : levels[speedLevel(point.speed)]
      if (lines === last) lines.at(-1).push(end)
      else lines.push([before, end])
      last = lines
    }
    before = end
  }
  return { levels, gaps }
}

/**
 * The timeline in equal parts, from the first point to the newest location.
 * @param {{points: object[], seen: object | null}} track
 * @param {number} parts how many
 * @returns {(number | null)[]} the highest speed level of each part, -1 at rest, null without locations
 */
export function timeline({ points, seen }, parts) {
  const result = Array(parts).fill(null)
  if (!points.length) return result
  const start = points[0].at
  const length = seen.at - start || 1
  const part = (at) => Math.min(parts - 1, Math.floor(((at - start) / length) * parts))
  const mark = (from, to, level) => {
    for (let i = part(from); i <= part(to); i++) result[i] = Math.max(result[i] ?? -1, level)
  }
  points.forEach((point, i) => {
    if (i && !point.gap) mark(points[i - 1].at, point.at, point.stay ? -1 : speedLevel(point.speed))
  })
  mark(points.at(-1).at, seen.at, -1)
  return result
}
