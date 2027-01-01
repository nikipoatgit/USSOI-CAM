import { describe, expect, it } from 'vitest'
import { FrameAssembler } from '../src/core/FrameAssembler.js'
import { newArea } from '../src/core/area.js'
import { EventTrigger as Trigger, ViewLayout } from '../src/gen/ussoi/v1/ussoi_pb.js'
import { Drive, FASTEST, SLOWEST } from './Drive.js'
import { Events } from './Events.js'
import { ratesFor, tilesFor } from './layout.js'
import { FrameSender } from './video/packets.js'

const { EQUAL, ONE_LARGE, SIDE_BY_SIDE } = ViewLayout
const IDS = ['a', 'b', 'c', 'd']
const area = ({ width, height }) => width * height

describe('the drive', () => {
  it('goes from Milan to Zurich and back on another way, at changing speeds and without jumps', () => {
    let seed = 1
    const random = () => (seed = (seed * 16_807) % 2_147_483_647) / 2_147_483_647
    const drive = new Drive(random)
    const meters = (a, b) => Math.hypot((b.latitude - a.latitude) * 111_320, (b.longitude - a.longitude) * 76_770)
    const milan = { latitude: 45.4642, longitude: 9.19 }
    const zurich = { latitude: 47.3769, longitude: 8.5417 }
    const trips = [[]]
    for (let i = 0; i < 40_000 && trips.length < 3; i++) {
      const place = drive.advance(2)
      trips.at(-1).push(place)
      if (trips.at(-1).length > 500 && meters(place, trips.length % 2 ? zurich : milan) < 300) trips.push([])
    }
    expect(trips).toHaveLength(3)
    const places = trips.flat()
    const speeds = places.map(({ speedMps }) => speedMps)
    expect(Math.min(...speeds)).toBeCloseTo(SLOWEST)
    expect(Math.max(...speeds)).toBeLessThanOrEqual(FASTEST)
    expect(Math.max(...speeds)).toBeGreaterThan(FASTEST * 0.9)
    expect(Math.max(...places.slice(1).map((place, i) => meters(places[i], place)))).toBeLessThan(2 * FASTEST + 1)
    const fromFirst = trips[1].filter((_, i) => i % 50 === 0).map((place) => Math.min(...trips[0].map((other) => meters(place, other))))
    expect(Math.max(...fromFirst)).toBeGreaterThan(5000)
  })
})

describe('places in the picture', () => {
  it('are inside it, even, and never cover each other', () => {
    for (const layout of [EQUAL, ONE_LARGE, SIDE_BY_SIDE]) {
      for (const count of [1, 2, 3, 4]) {
        for (const [width, height] of [[1920, 1080], [1280, 720], [640, 480], [640, 360]]) {
          const tiles = tilesFor({ cameraIds: IDS.slice(0, count), layout }, width, height)
          expect(tiles.map((tile) => tile.cameraId)).toEqual(IDS.slice(0, count))
          for (const { x, y, width: w, height: h } of tiles) {
            expect([x, y, w, h].every((n) => n >= 0 && n % 2 === 0)).toBe(true)
            expect(w > 0 && h > 0 && x + w <= width && y + h <= height).toBe(true)
          }
          for (const a of tiles) {
            for (const b of tiles) {
              if (a !== b) expect(a.x + a.width <= b.x || b.x + b.width <= a.x || a.y + a.height <= b.y || b.y + b.height <= a.y).toBe(true)
            }
          }
        }
      }
    }
  })

  it('are as large as the layout says', () => {
    const areas = (layout) => tilesFor({ cameraIds: IDS, layout }, 1280, 720).map(area)
    expect(new Set(areas(EQUAL)).size).toBe(1)
    const [large, ...small] = areas(ONE_LARGE)
    expect(small.every((size) => size < large / 4)).toBe(true)
    const [first, second, third] = areas(SIDE_BY_SIDE)
    expect(first).toBe(second)
    expect(third).toBeLessThan(first)
  })

  it('get fewer pictures when small, and most of all on a hot phone', () => {
    const rates = (cameraIds, layout, hot) => ratesFor(tilesFor({ cameraIds, layout }, 1280, 720), 30, hot)
    expect(rates(IDS, ONE_LARGE, false)).toEqual([30, 15, 15, 15])
    expect(rates(IDS, ONE_LARGE, true)).toEqual([30, 5, 5, 5])
    expect(rates(IDS, EQUAL, true)).toEqual([10, 10, 10, 10])
    expect(rates(['a'], EQUAL, true)).toEqual([30])
  })
})

describe('FrameSender', () => {
  const setUp = (options) => {
    const received = []
    const requests = []
    const assembler = new FrameAssembler({ onFrame: (frame) => received.push(frame) })
    const channel = { readyState: 'open', bufferedAmount: 0, send: (packet) => assembler.push(packet) }
    const clock = { now: 0 }
    const sender = new FrameSender({
      channel,
      requestKeyframe: () => requests.push(clock.now),
      bitrateBps: 1_000_000,
      paused: false,
      now: () => clock.now,
      ...options,
    })
    return { sender, channel, clock, received, requests }
  }
  const frame = (length, seed) => Uint8Array.from({ length }, (_, i) => (i * 7 + seed) % 256)

  it('sends packets that the web UI puts together again', () => {
    const { sender, received } = setUp()
    const frames = [frame(5000, 1), frame(1184, 2), frame(1, 3)]
    frames.forEach((data, i) => sender.offer(data, i === 0, 1_800_000_000_000 + i))
    expect(received.map(({ data }) => [...data])).toEqual(frames.map((data) => [...data]))
    expect(received.map(({ keyframe }) => keyframe)).toEqual([true, false, false])
    expect(received[2].captureMs).toBe(1_800_000_000_002)
  })

  it('waits for a keyframe at the start and after a full channel, and asks for it at most every 250 ms', () => {
    const { sender, channel, clock, received, requests } = setUp()
    sender.offer(frame(10, 0), false, 1)
    clock.now = 100
    sender.offer(frame(10, 0), false, 2)
    expect(requests).toEqual([0])
    sender.offer(frame(10, 0), true, 3)
    channel.bufferedAmount = 100_000
    sender.offer(frame(10, 0), false, 4)
    channel.bufferedAmount = 0
    clock.now = 300
    sender.offer(frame(10, 0), false, 5)
    expect(requests).toEqual([0, 300])
    expect(received.map(({ captureMs }) => captureMs)).toEqual([3])
  })
})

it('notices when it leaves and enters an area, once each time', () => {
  const events = new Events()
  const area = { ...newArea('triangle', { latitude: 45, longitude: 9 }, 100), name: 'Field' }
  events.save({ ruleId: 'out', trigger: Trigger.AREA_LEFT, enabled: true, area, alertSound: true, alarmSound: true })
  events.save({ ruleId: 'in', trigger: Trigger.AREA_ENTERED, enabled: true, area })
  const at = (latitude) => events.watch({ batteryPercent: 80, batteryTemperatureC: 30, location: { latitude, longitude: 9, accuracyM: 4, speedMps: 5 } }).map(({ message }) => message)
  expect([45, 45.01, 45.02, 45, 45.01].map(at)).toEqual([[], ['The phone is outside of Field.'], [], ['The phone has entered Field.'], ['The phone is outside of Field.']])
  expect(events.alarm.sound).toBe(true)
})
