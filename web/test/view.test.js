import { describe, expect, it } from 'vitest'
import { Link } from '../src/core/ControlClient.js'
import { explainNoUdpPath, h264Unavailable } from '../src/core/errors.js'
import { controlReasons } from '../src/core/gating.js'
import { Session } from '../src/core/StreamSession.js'
import { readTotals, summarise } from '../src/core/streamStats.js'
import { fitVideo, sizesOf } from '../src/core/videoSettings.js'
import { Role, StreamMode, StreamState_Phase as Phase } from '../src/gen/ussoi/v1/ussoi_pb.js'

const camera = {
  cameraId: '0',
  sizes: [{ width: 1280, height: 720, fps: [30, 60] }, { width: 1920, height: 1080, fps: [30] }],
  highSpeedSizes: [{ width: 1280, height: 720, fps: [120, 240] }],
}

describe('video settings', () => {
  it('offers high speed rates only when asked', () => {
    expect(sizesOf(camera, false).map((s) => s.fps)).toEqual([[30], [30, 60]])
    expect(sizesOf(camera, true)[1].fps).toEqual([30, 60, 120, 240])
  })
  it('falls back to the nearest real choice', () => {
    const wanted = { cameraId: 'gone', width: 1280, height: 720, fps: 240, bitrateBps: 9 }
    expect(fitVideo([camera], wanted, true)).toEqual({ cameraId: '0', width: 1280, height: 720, fps: 240, bitrateBps: 9 })
    expect(fitVideo([camera], wanted, false).fps).toBe(60)
    expect(fitVideo([], wanted, false)).toBeNull()
  })
})

describe('controlReasons', () => {
  const base = { link: Link.READY, online: true, role: Role.OPERATOR, peerId: 'me', state: null, session: Session.IDLE }
  const stream = (phase, ownerPeerId, mode = StreamMode.WEBRTC) => ({ stream: { phase, ownerPeerId, mode } })
  it('lets an operator start when all is idle', () => {
    expect(controlReasons(base)).toMatchObject({ startStream: null, startRecording: null, general: null })
  })
  it('blocks viewers, offline phones and a missing link', () => {
    expect(controlReasons({ ...base, role: Role.VIEWER }).startStream).toMatch(/Viewers/)
    expect(controlReasons({ ...base, online: false }).startStream).toMatch(/offline/)
    expect(controlReasons({ ...base, link: Link.WAITING_RETRY }).startStream).toMatch(/Not connected/)
  })
  it('lets only an admin take over', () => {
    const state = stream(Phase.LIVE, 'other')
    expect(controlReasons({ ...base, state })).toMatchObject({ foreign: true, startStream: expect.stringMatching(/Another/), takeOver: expect.any(String) })
    expect(controlReasons({ ...base, state, role: Role.ADMIN }).takeOver).toBeNull()
  })
  it('allows live changes by mode', () => {
    const mine = { ...base, session: Session.LIVE }
    expect(controlReasons({ ...mine, state: stream(Phase.LIVE, 'me') })).toMatchObject({ updateStream: null, updateWebrtc: null, stopStream: null })
    expect(controlReasons({ ...mine, state: stream(Phase.LIVE, 'me', StreamMode.H264_UDP) })).toMatchObject({ updateStream: null, updateWebrtc: 'Only in WebRTC mode.' })
  })
})

describe('messages', () => {
  it('explains a missing UDP path', () => {
    const why = (hasIceServers, local, remote) => explainNoUdpPath({ hasIceServers, localTypes: new Set(local), remoteTypes: new Set(remote) }).message
    expect(why(false, ['host'], ['host'])).toMatch(/same network/)
    expect(why(true, ['host'], ['host'])).toMatch(/probably blocks UDP/)
    expect(why(true, ['srflx'], [])).toMatch(/phone offered no/)
    expect(why(true, ['srflx'], ['srflx'])).toMatch(/TURN/)
  })
  it('explains why H264_UDP is not possible here', () => {
    expect(h264Unavailable({ isSecureContext: false })).toMatch(/HTTPS or localhost/)
    expect(h264Unavailable({ isSecureContext: true })).toMatch(/WebCodecs/)
    expect(h264Unavailable({ isSecureContext: true, VideoDecoder: class {} })).toBeNull()
  })
})

describe('stream statistics', () => {
  const report = (type, frames) => new Map([
    ['v', { type: 'inbound-rtp', kind: 'video', framesDecoded: frames, bytesReceived: frames * 1000, framesDropped: 1 }],
    ['t', { type: 'transport', selectedCandidatePairId: 'p' }],
    ['p', { type: 'candidate-pair', localCandidateId: 'l', remoteCandidateId: 'r', currentRoundTripTime: 0.0421 }],
    ['l', { type: 'local-candidate', candidateType: type }],
    ['r', { type: 'remote-candidate', candidateType: 'host' }],
  ])
  it('gives rates and path', () => {
    const first = readTotals(report('host', 10), null, 1000)
    const second = readTotals(report('host', 70), null, 3000)
    expect(summarise(first, second)).toEqual({ fps: 30, bitrateBps: 240_000, framesLost: 1, waiting: false, path: 'direct', rttMs: 42 })
    expect(readTotals(report('relay', 1), null, 0).path).toBe('relayed')
  })
  it('counts the player in H264_UDP mode', () => {
    const player = { framesDecoded: 5, bytesReceived: 6, framesLost: 7, waiting: true }
    expect(readTotals(new Map(), player, 0)).toMatchObject({ frames: 5, bytes: 6, lost: 7, waiting: true, path: null })
  })
})
