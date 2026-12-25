import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'
import { Link } from '../src/core/ControlClient.js'
import { explainNoUdpPath, h264Unavailable } from '../src/core/errors.js'
import { controlReasons } from '../src/core/controlReasons.js'
import { duration } from '../src/core/format.js'
import { noticeOf } from '../src/core/notice.js'
import { Session } from '../src/core/StreamSession.js'
import { readTotals, summarise } from '../src/core/streamStats.js'
import { telemetryRows } from '../src/core/telemetry.js'
import { Rates, fitMode, fitVideo, loadChoices, recordingVideo, saveChoices, sizesOf, withTurn } from '../src/core/videoSettings.js'
import {
  DeviceEvent_Level as Level, RecordingState_Phase as RecPhase, Role, StreamMode, StreamState_Phase as Phase, TunnelPath, TunnelState_Kind as TunnelKind,
  TunnelState_Phase as TunnelPhase, TunnelTransport,
} from '../src/gen/ussoi/v1/ussoi_pb.js'
import Network from '../src/pages/device/Network.jsx'
import { PortText, TransportChoice, Tunnel } from '../src/pages/device/Tunnels.jsx'

const camera = {
  cameraId: '0',
  sizes: [{ width: 1280, height: 720, fps: [30, 60] }, { width: 1920, height: 1080, fps: [30] }],
  highSpeedSizes: [{ width: 1280, height: 720, fps: [120, 240] }],
}

describe('video settings', () => {
  it('offers high speed rates only when asked', () => {
    expect(sizesOf(camera, Rates.NORMAL).map((s) => s.fps)).toEqual([[30], [30, 60]])
    expect(sizesOf(camera, Rates.HIGH).map((s) => s.fps)).toEqual([[120, 240]])
    expect(sizesOf(camera, Rates.ALL)[1].fps).toEqual([30, 60, 120, 240])
  })
  it('offers the high frame rate mode only with a camera that can do it', () => {
    const plain = { ...camera, cameraId: '1', highSpeedSizes: [] }
    expect(fitMode([plain, camera], 'h264High')).toBe('h264High')
    expect(fitVideo([plain, camera], { cameraId: '1' }, Rates.HIGH)).toMatchObject({ cameraId: '0', fps: 120 })
    expect(fitMode([plain], 'h264High')).toBe('h264')
    expect(fitMode([plain], 1)).toBe('webrtc')
  })
  it('falls back to the nearest real choice', () => {
    const wanted = { cameraId: 'gone', width: 1280, height: 720, fps: 240, bitrateBps: 9 }
    expect(fitVideo([camera], wanted, Rates.HIGH)).toEqual({ cameraId: '0', width: 1280, height: 720, fps: 240, bitrateBps: 9 })
    expect(fitVideo([camera], wanted, Rates.NORMAL).fps).toBe(60)
    expect(fitVideo([], wanted, Rates.NORMAL)).toBeNull()
  })
  it('records like the stream, or with its own size but the same camera', () => {
    const stream = { cameraId: '0', width: 1280, height: 720, fps: 30, bitrateBps: 0 }
    const record = { cameraId: 'other', width: 1920, height: 1080, fps: 30 }
    expect(recordingVideo([camera], { recordOwn: false, record }, stream)).toBe(stream)
    expect(recordingVideo([camera], { recordOwn: true, record }, stream)).toMatchObject({ cameraId: '0', width: 1920 })
    expect(recordingVideo([], { recordOwn: true, record }, null)).toBeNull()
  })
})

describe('saved choices', () => {
  it('start with automatic TURN and keep a chosen server, also one that was removed', () => {
    const items = {}
    vi.stubGlobal('localStorage', { getItem: (key) => items[key] ?? null, setItem: (key, value) => { items[key] = value } })
    const first = loadChoices('phone')
    expect(first.turnSelection).toBe('auto')
    saveChoices('phone', { ...first, turnSelection: '7' })
    expect(loadChoices('phone').turnSelection).toBe('7')
    expect(JSON.parse(items['ussoi.v3.video.phone'])).toEqual({ mode: 'webrtc', audio: false, turnServer: '7', stream: {}, recordOwn: false, record: {}, recordAudio: false })
    expect(loadChoices('other').turnSelection).toBe('auto')
    vi.unstubAllGlobals()
  })
})

describe('Network tab', () => {
  const field = (turnSelection, turnServers, viewer = false) => {
    const html = renderToStaticMarkup(createElement(Network, { reasons: { viewer }, choices: { turnSelection, turnServers } }))
    const items = html.match(/<option.*?<\/option>|<label[^>]*><input[^>]*type="checkbox".*?<\/label>/g) ?? []
    return items.map((item) => item.replace(/<.*?>/g, '') + (/ (selected|checked)=/.test(item) ? ' *' : ''))
  }
  const office = { id: '7', name: 'Office' }
  const home = { id: '9', name: 'Home' }
  it('offers all, some or none', () => {
    expect(field('auto', [office])).toEqual(['All servers *', 'Selected servers', 'None (direct only)'])
    expect(field('9', [office, home])).toEqual(['All servers', 'Selected servers *', 'None (direct only)', 'Office', 'Home *'])
  })
  it('keeps a removed server ticked', () => {
    expect(field('7,8', [office])).toEqual(['All servers', 'Selected servers *', 'None (direct only)', 'Office *', 'Removed server *'])
  })
  it('offers nothing without servers, and to viewers', () => {
    expect(field('auto', [])).toEqual([])
    expect(field('none', [])).toEqual(['All servers', 'None (direct only) *'])
    expect(field('7', [office], true)).toEqual([])
  })
  it('ticks and unticks', () => {
    expect(withTurn('7', '9', true)).toBe('7,9')
    expect(withTurn('7,9', '7', false)).toBe('9')
    expect(withTurn('9', '9', false)).toBe('')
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
    expect(controlReasons({ ...base, role: Role.UNSPECIFIED }).startStream).toMatch(/Viewers/)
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

describe('camera choice', () => {
  const base = { link: Link.READY, online: true, role: Role.OPERATOR, peerId: 'me', state: null, session: Session.IDLE }
  const reason = (session, mode, recording = RecPhase.OFF) =>
    controlReasons({ ...base, session, state: { stream: { phase: Phase.LIVE, ownerPeerId: 'me', mode }, recording: { phase: recording } } }).changeCamera
  it('is free before the start, and while live in WebRTC only', () => {
    expect(controlReasons(base).changeCamera).toBeNull()
    expect(reason(Session.LIVE, StreamMode.WEBRTC)).toBeNull()
    expect(reason(Session.LIVE, StreamMode.H264_UDP)).toMatch(/WebRTC/)
  })
  it('is fixed while recording, because the phone opens one camera', () => {
    expect(reason(Session.LIVE, StreamMode.WEBRTC, RecPhase.ON)).toMatch(/recording/)
  })
})

describe('notice', () => {
  const event = (id, level, message = `m${id}`, component = 'x') => ({ id, level, message, component })
  it('prefers the newest error over a later warning', () => {
    const events = [event(1, Level.ERROR), event(2, Level.ERROR), event(3, Level.WARN), event(4, Level.INFO)]
    expect(noticeOf(events, 0, []).id).toBe(2)
    expect(noticeOf(events, 2, []).id).toBe(3)
    expect(noticeOf(events, 4, [])).toBeNull()
  })
  it('leaves out what is shown elsewhere', () => {
    expect(noticeOf([event(1, Level.ERROR, 'Record failed: Full.'), event(2, Level.WARN, 'Offline.', 'phone')], 0, ['Full.'])).toBeNull()
  })
  it('forgets a failed command once it is tried again', () => {
    expect(noticeOf([{ ...event(1, Level.ERROR), retried: true }], 0, [])).toBeNull()
  })
})

describe('telemetry', () => {
  const rates = { networkType: 'LTE', uploadBytesPerS: 0, downloadBytesPerS: 0, sessionBytes: 0n }
  const find = (t, label) => telemetryRows({ ...rates, ...t }).find((row) => row.label === label)
  it('leaves out unknown values', () => {
    expect(telemetryRows(rates).filter((row) => row.key).map((row) => row.value)).toEqual(['LTE'])
    expect(find({}, 'GPS').value).toBe('no fix')
  })
  it('shows the signal of the network in use', () => {
    expect(find({ cellularSignalDbm: -91, wifiSignalDbm: -50 }, 'Signal').value).toBe('LTE -91 dBm')
    expect(find({ networkType: 'Wi-Fi', cellularSignalDbm: -91, wifiSignalDbm: -50 }, 'Signal').value).toBe('Wi-Fi -50 dBm')
  })
  it('says in words what is wrong', () => {
    expect(find({ batteryPercent: 15 }, 'Battery')).toMatchObject({ value: '15%, low', alert: true })
    expect(find({ batteryTemperatureC: 50 }, 'Battery temperature')).toMatchObject({ value: '50.0 °C, hot', alert: true })
    expect(find({ batteryPercent: 80 }, 'Battery').alert).toBe(false)
  })
})

describe('duration', () => {
  it('counts up like a clock', () => {
    expect([-5, 7000, 725_000, 3_725_000].map(duration)).toEqual(['0:00', '0:07', '12:05', '1:02:05'])
  })
})

describe('messages', () => {
  it('explains a missing UDP path', () => {
    const why = (hasIceServers, local, remote) => explainNoUdpPath({ hasIceServers, localTypes: new Set(local), remoteTypes: new Set(remote) }).message
    expect(why(false, ['host'], ['host'])).toMatch(/same network/)
    expect(why(true, ['host'], ['host'])).toMatch(/probably blocks UDP/)
    expect(why(true, ['srflx'], [])).toMatch(/phone offered no/)
    expect(why(true, ['srflx'], ['srflx'])).toMatch(/TURN/)
    const turn = (...local) => explainNoUdpPath({ turnSelection: '7', hasIceServers: true, hasTurn: true, localTypes: new Set(local), remoteTypes: new Set(['host']) }).message
    expect(turn('host', 'srflx')).toMatch(/No TURN server answered/)
    expect(turn('srflx', 'relay')).toMatch(/through it/)
    expect(explainNoUdpPath({ turnSelection: 'none', hasIceServers: false, localTypes: new Set(), remoteTypes: new Set() }).message).toMatch(/You chose no TURN server/)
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

describe('tunnels', () => {
  const draw = (tunnel) => renderToStaticMarkup(createElement(Tunnel, { tunnel: { tunnelId: 'usb-0', kind: TunnelKind.USB, ...tunnel } }))
  it('says which way the bytes take', () => {
    const open = { phase: TunnelPhase.OPEN, transport: TunnelTransport.AUTO }
    expect(draw({ ...open, activePath: TunnelPath.UDP_TURN })).toContain('Open over UDP/TCP (TURN)')
    expect(draw({ ...open, activePath: TunnelPath.UNSPECIFIED })).toContain('Reconnecting')
    expect(draw({ phase: TunnelPhase.OPEN, transport: TunnelTransport.UNSPECIFIED, activePath: TunnelPath.UNSPECIFIED })).toContain('>Open<')
  })
  it('says where the port is open, or why it is not', () => {
    const text = (route) => renderToStaticMarkup(createElement(PortText, { route: { port: 5760, portError: null, ...route } }))
    expect(text({ portOpenTo: 'off' })).toBe('')
    expect(text({ portOpenTo: 'server' })).toContain('Port 5760 at 127.0.0.1')
    expect(text({ portOpenTo: 'network' })).toContain('without a password')
    expect(text({ portOpenTo: 'server', portError: 'Port 5760 cannot be opened' })).toContain('cannot be opened')
  })
  it('offers TURN only when there is a server', () => {
    const choice = (hasTurn) => renderToStaticMarkup(createElement(TransportChoice, { value: TunnelTransport.AUTO, hasTurn, disabled: false, onChange: () => {} }))
    expect(choice(false)).toContain('disabled="">UDP/TCP (TURN), no server added')
    expect(choice(true)).not.toContain('disabled')
  })
})
