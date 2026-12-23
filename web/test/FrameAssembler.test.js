import { describe, expect, it } from 'vitest'
import { FrameAssembler, parsePacket } from '../src/core/FrameAssembler.js'
import { codecFromAnnexB } from '../src/core/h264.js'

function packet(frameNumber, { key = false, index = 0, count = 1, version = 1, captureMs = 0, payload = [frameNumber & 0xff, index] } = {}) {
  const buffer = new ArrayBuffer(16 + payload.length)
  const view = new DataView(buffer)
  view.setUint8(0, version)
  view.setUint8(1, key ? 1 : 0)
  view.setUint16(2, index)
  view.setUint16(4, count)
  view.setUint32(6, frameNumber)
  view.setUint16(10, Math.floor(captureMs / 2 ** 32))
  view.setUint32(12, captureMs >>> 0)
  new Uint8Array(buffer).set(payload, 16)
  return buffer
}

function setup() {
  const out = []
  const waiting = []
  const assembler = new FrameAssembler({
    onFrame: (f) => out.push(`${f.keyframe ? 'K' : 'd'}${f.data[0]}`),
    onWaiting: (w) => waiting.push(w),
  })
  return { out, waiting, assembler }
}

describe('parsePacket', () => {
  it('reads big-endian fields', () => {
    const captureMs = 1_790_000_000_123
    expect(parsePacket(packet(0x01020304, { key: true, index: 2, count: 300, captureMs }))).toMatchObject({
      keyframe: true, index: 2, count: 300, frameNumber: 0x01020304, captureMs,
    })
  })
  it('rejects malformed packets', () => {
    expect(parsePacket(new ArrayBuffer(16))).toBeNull()
    expect(parsePacket(new ArrayBuffer(3))).toBeNull()
    expect(parsePacket(packet(1, { version: 2 }))).toBeNull()
    expect(parsePacket(packet(1, { index: 1, count: 1 }))).toBeNull()
  })
})

describe('FrameAssembler', () => {
  it('drops deltas until the first keyframe', () => {
    const { out, waiting, assembler } = setup()
    ;[packet(1), packet(2), packet(3, { key: true }), packet(4)].forEach((p) => assembler.push(p))
    expect(out).toEqual(['K3', 'd4'])
    expect(waiting).toEqual([false])
    expect(assembler.framesLost).toBe(0)
  })

  it('joins packets that arrive out of order and ignores duplicates', () => {
    const frames = []
    const assembler = new FrameAssembler({ onFrame: (f) => frames.push([...f.data]) })
    const part = (index) => packet(7, { key: true, index, count: 3, payload: [index] })
    ;[part(2), part(0), part(0)].forEach((p) => assembler.push(p))
    expect(frames).toEqual([])
    assembler.push(part(1))
    expect(frames).toEqual([[0, 1, 2]])
  })

  it('puts reordered frames back in order', () => {
    const { out, assembler } = setup()
    ;[packet(1, { key: true }), packet(3), packet(2), packet(4)].forEach((p) => assembler.push(p))
    expect(out).toEqual(['K1', 'd2', 'd3', 'd4'])
  })

  it('holds a delta that overtakes the tail of its keyframe', () => {
    const { out, assembler } = setup()
    assembler.push(packet(1, { key: true, index: 0, count: 2 }))
    assembler.push(packet(2))
    assembler.push(packet(1, { key: true, index: 1, count: 2 }))
    expect(out).toEqual(['K1', 'd2'])
  })

  it('drops an incomplete frame and waits for the next keyframe', () => {
    const { out, waiting, assembler } = setup()
    assembler.push(packet(1, { key: true }))
    assembler.push(packet(2, { index: 0, count: 2 }))
    ;[3, 4, 5, 6].forEach((n) => assembler.push(packet(n)))
    expect(out).toEqual(['K1'])
    expect(waiting).toEqual([false, true])
    assembler.push(packet(7, { key: true }))
    assembler.push(packet(8))
    expect(out).toEqual(['K1', 'K7', 'd8'])
    expect(assembler.framesLost).toBe(5)
    expect(assembler.frames.size).toBe(0)
  })

  it('jumps to a complete keyframe that is already waiting behind the gap', () => {
    const { out, assembler } = setup()
    ;[packet(1, { key: true }), packet(3), packet(4, { key: true }), packet(5)].forEach((p) => assembler.push(p))
    expect(out).toEqual(['K1', 'K4', 'd5'])
  })

  it('continues over the 32-bit wrap of frame numbers', () => {
    const { out, assembler } = setup()
    ;[packet(0xfffffffe, { key: true }), packet(0xffffffff), packet(1), packet(0), packet(2)].forEach((p) => assembler.push(p))
    expect(out).toEqual(['K254', 'd255', 'd0', 'd1', 'd2'])
    expect(assembler.framesLost).toBe(0)
  })

  it('ignores late packets and stops on requireKeyframe from inside onFrame', () => {
    const out = []
    const assembler = new FrameAssembler({
      onFrame: (f) => {
        out.push(f.data[0])
        if (f.data[0] === 2) assembler.requireKeyframe()
      },
    })
    ;[packet(1, { key: true }), packet(3), packet(2), packet(1), packet(4), packet(5, { key: true })].forEach((p) => assembler.push(p))
    expect(out).toEqual([1, 2, 5])
  })

  it('keeps a bounded number of frames while no keyframe comes', () => {
    const { assembler } = setup()
    for (let n = 0; n < 500; n++) assembler.push(packet(n, { index: 0, count: 2 }))
    expect(assembler.frames.size).toBeLessThanOrEqual(3)
  })
})

describe('codecFromAnnexB', () => {
  it('finds the SPS after other units and after both start code lengths', () => {
    expect(codecFromAnnexB(Uint8Array.of(0, 0, 0, 1, 9, 0xf0, 0, 0, 0, 1, 0x67, 0x42, 0xe0, 0x2a, 1))).toBe('avc1.42e02a')
    expect(codecFromAnnexB(Uint8Array.of(0, 0, 1, 0x67, 0x64, 0, 0x33, 1))).toBe('avc1.640033')
  })
  it('returns null without one', () => {
    expect(codecFromAnnexB(Uint8Array.of(0, 0, 1, 0x65, 1, 2, 3, 4))).toBeNull()
  })
})
