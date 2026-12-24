import { expect, it } from 'vitest'
import { EMPTY_TRACK, addLocations, toKmh, pathLines, locationAt, skipRest, speedLevel, timeline } from '../src/core/locationTrack.js'

const M = 1 / 111_195 // a meter in degrees of latitude
const at = (s, m, { accuracy = 5, speed = null } = {}) => [s * 1000, s * 1000, 10 + m * M, 20, accuracy, speed]
const every = (from, to, step, make) => Array.from({ length: Math.floor((to - from) / step) + 1 }, (_, i) => make(from + i * step))
/** Still for 5 min, then 20 m/s for 100 s. */
const trip = [...every(0, 300, 2, (s) => at(s, (s % 4) - 2)), ...every(302, 400, 2, (s) => at(s, (s - 300) * 20))]

it('makes one stay of a phone at rest, and moves from its end', () => {
  const { points, seen } = addLocations(EMPTY_TRACK, trip)
  expect(points[1]).toMatchObject({ at: 300_000, stay: true, speed: 0, latitude: points[0].latitude })
  expect(points[2].at).toBe(302_000)
  expect(points.filter((p) => p.stay)).toHaveLength(1)
  expect(seen.at).toBe(400_000)
  expect(toKmh(points.at(-1).speed)).toBeCloseTo(71, 0) // 40 m in 2 s, less what the accuracy of both ends explains
})

it('gives the same track in parts as at once', () => {
  let track = EMPTY_TRACK
  for (const location of trip) track = addLocations(track, [location])
  expect(track).toEqual(addLocations(EMPTY_TRACK, trip))
  expect(addLocations(track, [])).toBe(track)
})

it('keeps the pace of a slow walk, prefers the speed of the phone and ignores a rough position', () => {
  const walk = addLocations(EMPTY_TRACK, every(0, 100, 2, (s) => at(s, s * 1.2, { accuracy: 8, speed: 1.2 })))
  expect(walk.points.some((p) => p.stay)).toBe(false)
  expect((locationAt(walk, 50_000).latitude - 10) / M).toBeCloseTo(60, 0)
  expect(locationAt(walk, 50_000).speed).toBe(1.2)
  const drift = addLocations(EMPTY_TRACK, every(0, 100, 2, (s) => at(s, (s % 20) - 10, { speed: 0.1 })))
  expect(drift.points).toHaveLength(1)
  const rough = addLocations(EMPTY_TRACK, [at(0, 0), at(20, 800, { accuracy: 1500 }), at(40, 0)])
  expect(rough.points).toHaveLength(1)
  const precise = addLocations(EMPTY_TRACK, [at(0, 0, { accuracy: 1500 }), at(2, 800)])
  expect(precise.points[1].speed).toBe(0)
})

it('stays at the last place in a gap, and playing skips it with every rest', () => {
  const track = addLocations(EMPTY_TRACK, [...trip, at(4000, 9000), at(4002, 9040)])
  expect(locationAt(track, 1_000_000)).toMatchObject({ lost: true, latitude: 10 + 2000 * M })
  expect(locationAt(track, 400_000).lost).toBe(false)
  expect(skipRest(track, 1000)).toBe(300_000)
  expect(skipRest(track, 350_000)).toBe(350_000)
  expect(skipRest(track, 500_000)).toBe(4_000_000)
  expect(pathLines(track, 0, 1_000_000).gaps).toHaveLength(0)
  expect(pathLines(track, 0, 4_002_000).gaps).toHaveLength(1)
  const strip = timeline(track, 100)
  expect(strip[3]).toBe(-1)
  expect(strip[9]).toBeGreaterThan(0)
  expect(strip[50]).toBeNull()
})

it('cuts the path at both times and starts a line for each colour', () => {
  const speeds = [0, 1, 1, 30, 30, 1]
  const track = addLocations(EMPTY_TRACK, speeds.map((speed, i) => at(i * 10, i * 100, { speed })))
  const { levels } = pathLines(track, 5_000, 45_000)
  const inMeters = (lines) => lines.map((line) => line.map(([latitude]) => Math.round((latitude - 10) / M)))
  expect(inMeters(levels[0])).toEqual([[50, 100, 200], [400, 450]])
  expect(inMeters(levels[4])).toEqual([[200, 300, 400]])
  expect(pathLines(track, 0, 0).levels.flat()).toEqual([])
})

it('names the colours by speed', () => {
  expect([0, 5, 10, 30, 60, 200].map((speed) => speedLevel(speed / 3.6))).toEqual([0, 0, 1, 2, 3, 4])
})
