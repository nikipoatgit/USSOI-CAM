import { describe, expect, it } from 'vitest'
import { cameraAt, dragOf, pictureRect, placeTiles } from '../src/core/pictureGeometry.js'

const video = { width: 1600, height: 900 }
/** Rounded, because a part of a picture is seldom a round number. */
const round = (tiles) => tiles.map(({ cameraId, ...rest }) => [cameraId, ...['left', 'top', 'width', 'height'].map((key) => Number(rest[key].toFixed(3)))])

describe('pictureRect', () => {
  it('has bars at the sides of a wide box and above and below in a narrow one', () => {
    expect(pictureRect({ width: 1000, height: 450 }, video)).toEqual({ left: 100, top: 0, width: 800, height: 450 })
    expect(pictureRect({ width: 400, height: 500 }, video)).toEqual({ left: 0, top: 137.5, width: 400, height: 225 })
  })
  it('turns with the picture', () => {
    expect(pictureRect({ width: 1000, height: 800 }, video, 90)).toEqual({ left: 275, top: 0, width: 450, height: 800 })
    expect(pictureRect({ width: 1600, height: 900 }, video, 180)).toEqual({ left: 0, top: 0, ...video })
  })
  it('is unknown without a size', () => {
    expect(pictureRect({ width: 0, height: 0 }, video)).toBeNull()
    expect(pictureRect({ width: 10, height: 10 }, {})).toBeNull()
  })
})

describe('placeTiles', () => {
  // One large at the left, two small ones at the right, below each other.
  const tiles = [
    { cameraId: 'a', x: 0, y: 0, width: 1200, height: 900 },
    { cameraId: 'b', x: 1200, y: 0, width: 400, height: 450 },
    { cameraId: 'c', x: 1200, y: 450, width: 400, height: 450 },
  ]
  it('follows each rotation, clockwise', () => {
    expect(round(placeTiles(tiles, video))).toEqual([['a', 0, 0, 0.75, 1], ['b', 0.75, 0, 0.25, 0.5], ['c', 0.75, 0.5, 0.25, 0.5]])
    expect(round(placeTiles(tiles, video, 90))).toEqual([['a', 0, 0, 1, 0.75], ['b', 0.5, 0.75, 0.5, 0.25], ['c', 0, 0.75, 0.5, 0.25]])
    expect(round(placeTiles(tiles, video, 180))).toEqual([['a', 0.25, 0, 0.75, 1], ['b', 0, 0.5, 0.25, 0.5], ['c', 0, 0, 0.25, 0.5]])
    expect(round(placeTiles(tiles, video, 270))).toEqual([['a', 0, 0.25, 1, 0.75], ['b', 0, 0, 0.5, 0.25], ['c', 0.5, 0, 0.5, 0.25]])
  })
  it('finds the camera under a point, also when turned', () => {
    expect(cameraAt(placeTiles(tiles, video), 0.9, 0.1)).toBe('b')
    expect(cameraAt(placeTiles(tiles, video, 90), 0.1, 0.9)).toBe('c')
    expect(cameraAt(placeTiles(tiles, video), 1.2, 0.5)).toBeNull()
  })
  it('gives nothing without the size of the picture', () => {
    expect(placeTiles(tiles, undefined)).toEqual([])
  })
})

describe('dragOf', () => {
  const placed = placeTiles([
    { cameraId: 'a', x: 0, y: 0, width: 800, height: 900 },
    { cameraId: 'b', x: 800, y: 0, width: 800, height: 900 },
  ], video)
  const picture = { left: 100, top: 50, width: 400, height: 225 }
  const press = { cameraId: 'a', x: 150, y: 100, dragging: false }
  it('is no drag for a small move, but stays one once it was', () => {
    expect(dragOf(press, { x: 155, y: 102 }, picture, placed)).toBeNull()
    expect(dragOf({ ...press, dragging: true }, { x: 155, y: 102 }, picture, placed)).toEqual({ cameraId: 'a', over: null, x: 55, y: 52 })
  })
  it('knows its target from one point alone, so that a quick release is enough', () => {
    expect(dragOf(press, { x: 450, y: 100 }, picture, placed)).toEqual({ cameraId: 'a', over: 'b', x: 350, y: 50 })
    expect(dragOf(press, { x: 600, y: 100 }, picture, placed).over).toBeNull()
  })
})
