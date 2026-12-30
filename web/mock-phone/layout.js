/** @file Where each camera is in the picture, and how often it is drawn. Pure functions. */

import { ViewLayout } from '../src/gen/ussoi/v1/ussoi_pb.js'

/** Encoders want even numbers. */
const even = (value) => Math.floor(value / 2) * 2

/** Tiles of one size in a row, centred between `left` and `left + width`. */
function row(count, left, width, y, tileWidth, tileHeight) {
  const start = left + even((width - count * tileWidth) / 2)
  return Array.from({ length: count }, (_, i) => ({ x: start + i * tileWidth, y, width: tileWidth, height: tileHeight }))
}

/** Two in a row. An odd one is in the middle of the last row. */
function equal(count, width, height) {
  const rows = Math.ceil(count / 2)
  const [w, h] = [even(width / 2), even(height / rows)]
  return Array.from({ length: rows }, (_, i) => row(Math.min(2, count - i * 2), 0, width, i * h, w, h)).flat()
}

/** The large one takes three quarters of the width. The others are one below the other at its right. */
function oneLarge(count, width, height) {
  const large = { x: 0, y: 0, width: even((width * 3) / 4), height }
  const [w, h] = [width - large.width, even(height / 3)]
  const top = even((height - (count - 1) * h) / 2)
  const small = Array.from({ length: count - 1 }, (_, i) => ({ x: large.width, y: top + i * h, width: w, height: h }))
  return [large, ...small]
}

/** The two large ones take two thirds of the height. */
function sideBySide(count, width, height) {
  const largeHeight = even((height * 2) / 3)
  return [
    ...row(2, 0, width, 0, even(width / 2), largeHeight),
    ...row(count - 2, 0, width, largeHeight, even(width / 4), height - largeHeight),
  ]
}

/**
 * Places the cameras of a view.
 * @param {{cameraIds: string[], layout: number}} view a proto `CameraView` with at least one camera
 * @param {number} width of the whole picture in pixels
 * @param {number} height
 * @returns {{cameraId: string, x: number, y: number, width: number, height: number}[]} in the order of the view
 */
export function tilesFor({ cameraIds, layout }, width, height) {
  const count = cameraIds.length
  let places
  if (count === 1) places = [{ x: 0, y: 0, width, height }]
  else if (layout === ViewLayout.ONE_LARGE) places = oneLarge(count, width, height)
  else if (layout === ViewLayout.SIDE_BY_SIDE && count > 2) places = sideBySide(count, width, height)
  else places = equal(count, width, height)
  return places.map((place, i) => ({ cameraId: cameraIds[i], ...place }))
}

/**
 * How many pictures a second each tile gets. A small place gets fewer, and on a hot phone much fewer. With tiles of
 * one size a hot phone slows down all of them, and a single camera never.
 * @param {{width: number, height: number}[]} tiles from tilesFor()
 * @param {number} fps of the whole picture
 * @param {boolean} hot
 * @returns {number[]} in the order of `tiles`
 */
export function ratesFor(tiles, fps, hot) {
  const areas = tiles.map((tile) => tile.width * tile.height)
  const largest = Math.max(...areas)
  const allEqual = tiles.length > 1 && areas.every((area) => area === largest)
  return areas.map((area) => {
    if (area < largest / 2) return Math.min(fps, hot ? 5 : 15)
    return hot && allEqual ? Math.min(fps, 10) : fps
  })
}
