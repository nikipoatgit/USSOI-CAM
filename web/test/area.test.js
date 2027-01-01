import { expect, test } from 'vitest'
import { metersBeyond, moveArea, moveCorner, newArea, shapeOf, sizeOf } from '../src/core/area.js'

const HOME = { latitude: 45, longitude: 9 }
const at = (north, east, from = HOME) => ({ latitude: from.latitude + north / 111_195, longitude: from.longitude + east / 111_195 / Math.cos((from.latitude * Math.PI) / 180) })

test('each shape reaches as far as its size, and has its corners outside', () => {
  for (const [shape, corners, radius] of [['circle', 0, 500], ['square', 4, 708], ['triangle', 3, 1000]]) {
    const area = newArea(shape, HOME, 500)
    expect(area.corners).toHaveLength(corners)
    expect(Math.abs(area.radiusM - radius)).toBeLessThanOrEqual(1)
    expect([shapeOf(area), sizeOf(area)]).toEqual([shape, 500])
    expect(metersBeyond(area, HOME)).toBeCloseTo(-500, 0)
    expect(metersBeyond(area, at(-700, 0))).toBeCloseTo(200, 0)
  }
  expect(metersBeyond(newArea('square', HOME, 500), at(450, 450))).toBeCloseTo(-50, 0)
  expect(metersBeyond(newArea('circle', HOME, 500), at(450, 450))).toBeGreaterThan(100)
})

test('an area keeps its shape when it moves, and not when a corner does', () => {
  const moved = moveArea(newArea('triangle', HOME, 100, 'Field'), { latitude: -33, longitude: 179.9999 })
  expect([shapeOf(moved), sizeOf(moved), moved.name]).toEqual(['triangle', 100, 'Field'])
  expect(metersBeyond(moved, at(0, 20, moved))).toBeLessThan(0)
  const pulled = moveCorner(newArea('square', HOME, 100), 1, at(900, 900))
  expect([shapeOf(pulled), sizeOf(pulled)]).toEqual(['square', null])
  expect(metersBeyond(pulled, at(800, 800))).toBeLessThan(0)
  for (const corner of pulled.corners) expect(metersBeyond({ ...pulled, corners: [] }, corner)).toBeLessThanOrEqual(1)
})
