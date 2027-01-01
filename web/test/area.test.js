import { afterEach, expect, it, vi } from 'vitest'
import { distanceText, loadArea, metersOutside, saveArea } from '../src/core/area.js'

const AREA = { latitude: 45, longitude: 9, radiusM: 500 }
const north = (m, accuracyM) => ({ latitude: 45 + m / 111_195, longitude: 9, accuracyM })

afterEach(() => vi.unstubAllGlobals())

it('tells how far a phone is outside, but not when the accuracy explains it', () => {
  expect(metersOutside(AREA, north(499))).toBe(0)
  expect(metersOutside(AREA, north(800, 20))).toBeCloseTo(300, 0)
  expect(metersOutside(AREA, north(520, 30))).toBe(0)
  expect(metersOutside(null, north(800))).toBe(0)
  expect(metersOutside(AREA, undefined)).toBe(0)
})

it('writes distances for people', () => {
  expect([320.4, 1000, 1449].map(distanceText)).toEqual(['320 m', '1 km', '1.4 km'])
})

it('keeps the area of each phone', () => {
  const items = new Map([['ussoi.v3.area.bad', '{"latitude":1}']])
  vi.stubGlobal('localStorage', { getItem: (k) => items.get(k) ?? null, setItem: (k, v) => items.set(k, v), removeItem: (k) => items.delete(k) })
  saveArea('a', AREA)
  expect([loadArea('a'), loadArea('b'), loadArea('bad')]).toEqual([AREA, null, null])
  saveArea('a', null)
  expect(loadArea('a')).toBeNull()
})
