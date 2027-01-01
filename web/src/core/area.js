/**
 * @file The areas that events watch: a circle, or a fence with corners. All are kept as a proto `EventArea`, where a
 * circle has no corners. Around a fence, `latitude`, `longitude` and `radiusM` are the circle that holds all corners.
 */

/** The shapes to begin with, by the directions of their corners: meters to the east and north for a size of 1 m. */
const SHAPES = {
  circle: [],
  square: [[-1, 1], [1, 1], [1, -1], [-1, -1]],
  triangle: [[0, 2], [Math.sqrt(3), -1], [-Math.sqrt(3), -1]],
}
/** Sizes that are offered: from the middle to the nearest edge, in meters. */
export const SIZES = [50, 100, 500, 1000, 5000, 20_000]

const METERS_PER_DEGREE = (6_371_000 * Math.PI) / 180
const east = (middle) => METERS_PER_DEGREE * Math.cos((middle.latitude * Math.PI) / 180)

/** Where a point is, seen from another: `[east, north]` in meters. Good for distances up to some 100 km. */
export const offset = (from, to) => [
  ((((to.longitude - from.longitude + 540) % 360) + 360) % 360 - 180) * east(from),
  (to.latitude - from.latitude) * METERS_PER_DEGREE,
]
const place = (from, [x, y]) => ({ latitude: from.latitude + y / METERS_PER_DEGREE, longitude: from.longitude + x / east(from) })
const reach = (middle, corners) => Math.ceil(Math.max(...corners.map((corner) => Math.hypot(...offset(middle, corner)))))

/**
 * An area in one of the shapes.
 * @param {('circle'|'square'|'triangle')} shape
 * @param {{latitude: number, longitude: number}} middle
 * @param {number} sizeM from the middle to the nearest edge, in meters
 * @param {string} [name]
 */
export function newArea(shape, { latitude, longitude }, sizeM, name = '') {
  const middle = { latitude, longitude }
  const corners = SHAPES[shape].map(([x, y]) => place(middle, [x * sizeM, y * sizeM]))
  return { ...middle, radiusM: corners.length ? reach(middle, corners) : sizeM, name, corners }
}

/** The shape of an area: by its number of corners, also when they were moved. Null for one with more corners. */
export const shapeOf = (area) => Object.keys(SHAPES).find((shape) => SHAPES[shape].length === (area.corners?.length ?? 0)) ?? null

/** The size of an area as for `newArea`, or null when its corners were moved. */
export function sizeOf(area) {
  if (!area.corners?.length) return area.radiusM
  const shape = shapeOf(area)
  const isLike = (size) => {
    const { corners } = newArea(shape, area, size)
    return corners.every((corner, i) => Math.hypot(...offset(corner, area.corners[i])) < size / 100)
  }
  return shape && (SIZES.find(isLike) ?? null)
}

/** The same area with another middle. */
export const moveArea = (area, { latitude, longitude }) => ({
  ...area,
  latitude,
  longitude,
  corners: (area.corners ?? []).map((corner) => place({ latitude, longitude }, offset(area, corner))),
})

/** The same area with one corner at another place. */
export function moveCorner(area, index, { latitude, longitude }) {
  const corners = area.corners.with(index, { latitude, longitude })
  const mean = (at) => corners.reduce((sum, corner) => sum + offset(corners[0], corner)[at], 0) / corners.length
  const middle = place(corners[0], [mean(0), mean(1)])
  return { ...area, ...middle, radiusM: reach(middle, corners), corners }
}

/** How far a location is outside of an area, in meters. Negative inside. The app does the same in `AreaMath`. */
export function metersBeyond(area, location) {
  const [px, py] = offset(area, location)
  if (!area.corners?.length) return Math.hypot(px, py) - area.radiusM
  const points = area.corners.map((corner) => offset(area, corner))
  let inside = false
  let nearest = Infinity
  points.forEach(([x1, y1], i) => {
    const [x2, y2] = points.at(i - 1)
    if (y1 > py !== y2 > py && px < ((x2 - x1) * (py - y1)) / (y2 - y1) + x1) inside = !inside
    const length = (x2 - x1) ** 2 + (y2 - y1) ** 2
    const along = length && Math.min(1, Math.max(0, ((px - x1) * (x2 - x1) + (py - y1) * (y2 - y1)) / length))
    nearest = Math.min(nearest, Math.hypot(px - x1 - along * (x2 - x1), py - y1 - along * (y2 - y1)))
  })
  return inside ? -nearest : nearest
}
