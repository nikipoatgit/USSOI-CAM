import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { H264Player } from '../src/core/H264Player.js'

const SPS = [0, 0, 0, 1, 0x67, 0x42, 0xe0, 0x1f]
let decoders, frameNumber, player, requests, fatal

function send(key) {
  const payload = key ? SPS : [0, 0, 1, 0x41]
  const buffer = new ArrayBuffer(16 + payload.length)
  const view = new DataView(buffer)
  view.setUint8(0, 1)
  view.setUint8(1, key ? 1 : 0)
  view.setUint16(4, 1)
  view.setUint32(6, frameNumber++)
  new Uint8Array(buffer).set(payload, 16)
  player.push(buffer)
}
const picture = () => ({ displayWidth: 2, displayHeight: 1, close: vi.fn() })

beforeEach(() => {
  vi.useFakeTimers()
  decoders = []
  frameNumber = 0
  requests = 0
  fatal = null
  vi.stubGlobal('EncodedVideoChunk', class { constructor(init) { Object.assign(this, init) } })
  vi.stubGlobal('VideoDecoder', class {
    decodeQueueSize = 0
    chunks = []
    state = 'unconfigured'
    constructor(callbacks) { Object.assign(this, callbacks); decoders.push(this) }
    configure(config) { this.config = config; this.state = 'configured' }
    decode(chunk) { this.chunks.push(chunk.type) }
    close() { this.state = 'closed' }
  })
  vi.stubGlobal('requestAnimationFrame', (f) => setTimeout(f, 16))
  vi.stubGlobal('cancelAnimationFrame', clearTimeout)
  player = new H264Player({ requestKeyframe: () => requests++, onFatal: (e) => { fatal = e } })
})
afterEach(() => { player.close(); vi.useRealTimers(); vi.unstubAllGlobals() })

it('asks for a keyframe every 300 ms until it comes', () => {
  player.start()
  vi.advanceTimersByTime(650)
  expect(requests).toBe(3)
  send(true)
  vi.advanceTimersByTime(1000)
  expect(requests).toBe(3)
  expect(decoders[0].config).toEqual({ codec: 'avc1.42e01f', optimizeForLatency: true })
})

it('makes a new decoder at the next keyframe after an error', () => {
  send(true); send(false)
  decoders[0].error(new Error('boom'))
  expect(requests).toBe(1)
  send(false); send(true); send(false)
  expect(decoders.length).toBe(2)
  expect(decoders[1].chunks).toEqual(['key', 'delta'])
})

it('gives up with a plain message when no picture ever comes out', () => {
  for (let i = 0; i < 5; i++) { send(true); decoders.at(-1).error(new Error('boom')) }
  expect(fatal.message).toMatch(/cannot decode/)
})

it('skips to a keyframe instead of building up delay', () => {
  send(true)
  decoders[0].decodeQueueSize = 9
  send(false)
  expect(decoders[0].state).toBe('closed')
  send(true)
  expect(decoders.length).toBe(2)
})

it('draws only the newest picture and closes every one', () => {
  const drawImage = vi.fn()
  const canvas = { width: 0, height: 0, getContext: () => ({ drawImage }) }
  player.attach(canvas)
  send(true)
  const [old, latest] = [picture(), picture()]
  decoders[0].output(old)
  decoders[0].output(latest)
  vi.advanceTimersByTime(16)
  expect(drawImage.mock.calls.map(([p]) => p)).toEqual([latest])
  expect(canvas).toMatchObject({ width: 2, height: 1 })
  expect(old.close).toHaveBeenCalled()
  expect(latest.close).toHaveBeenCalled()
})
