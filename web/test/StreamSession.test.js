import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { create, toBinary } from '@bufbuild/protobuf'
import { gcm } from '@noble/ciphers/aes.js'
import { hkdf } from '@noble/hashes/hkdf.js'
import { sha256 } from '@noble/hashes/sha2.js'
import { ml_kem768_x25519 as xWing } from '@noble/post-quantum/hybrid.js'
import { OperatorError } from '../src/core/errors.js'
import { Session, StreamSession } from '../src/core/StreamSession.js'
import { ErrorCode, IceServersSchema, StreamMode, StreamState_Phase as Phase } from '../src/gen/ussoi/v1/ussoi_pb.js'

const flush = async () => { for (let i = 0; i < 20; i++) await Promise.resolve() }

/** The server's side of the box, for the key in start_stream. */
function sealIce({ icePublicKey }, servers = [], purpose = 'ice for browser') {
  const { cipherText, sharedSecret } = xWing.encapsulate(icePublicKey)
  const material = hkdf(sha256, sharedSecret, undefined, new TextEncoder().encode('USSOI sealed box v1'), 44)
  const encrypted = gcm(material.subarray(0, 32), material.subarray(32), new TextEncoder().encode(purpose))
    .encrypt(toBinary(IceServersSchema, create(IceServersSchema, { servers })))
  return { sealedIceServers: Uint8Array.of(...cipherText, ...encrypted) }
}

class FakePeer {
  connectionState = 'new'
  candidates = []
  closed = false
  transceivers = []
  constructor(config) { this.config = config }
  addTransceiver(kind, options) {
    this.transceivers.push([kind, options.direction])
    return { setCodecPreferences: (codecs) => (this.videoCodecs = codecs.map(({ mimeType }) => mimeType)) }
  }
  createDataChannel(label, options) {
    this.channel = { label, options, readyState: 'connecting', sent: [], send(b) { this.sent.push(b) }, close() { this.closed = true } }
    return this.channel
  }
  async createOffer() { return { type: 'offer', sdp: 'OFFER' } }
  async setLocalDescription() {}
  async setRemoteDescription(d) { if (d.sdp === 'BAD') throw new Error('bad'); this.remote = d }
  async addIceCandidate(c) { this.candidates.push(c.candidate) }
  close() { this.closed = true }
  become(state) { this.connectionState = state; this.onconnectionstatechange?.() }
}

let control, peers, players, session, h264Problem
beforeEach(() => {
  vi.useFakeTimers()
  vi.stubGlobal('RTCRtpReceiver', { getCapabilities: () => ({ codecs: ['video/VP8', 'video/rtx', 'video/H264', 'video/AV1'].map((mimeType) => ({ mimeType })) }) })
  vi.stubGlobal('MediaStream', class { getTracks() { return [] } addTrack() {} })
  peers = []
  players = []
  h264Problem = null
  control = { commands: [], signals: [], answers: {}, request(name, value) {
    this.commands.push([name, value])
    return this.answers[name]?.(value) ?? Promise.resolve(name === 'startStream' ? sealIce(value) : {})
  }, signal(kind, value) { this.signals.push([kind, value]); return true } }
  session = new StreamSession({
    control,
    onChange: () => {},
    createPeer: (config) => peers[peers.push(new FakePeer(config)) - 1],
    createPlayer: (options) => players[players.push({ options, packets: [], start() { this.started = true }, push(p) { this.packets.push(p) }, decoded: 0, counters() { return { framesDecoded: this.decoded } }, close() { this.closed = true } }) - 1],
    checkH264: () => h264Problem,
  })
  session.phoneOnline(true)
  session.linkReady({ peerId: 'me' })
  session.deviceState({ phase: Phase.OFF, ownerPeerId: '' })
})
afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals() })

const state = () => session.snapshot().state
const starts = () => control.commands.filter(([name]) => name === 'startStream').map(([, value]) => value)
const names = () => control.commands.map(([name]) => name)
const expectSameChoiceNewKey = () => {
  const [first, second] = starts()
  expect([first.turnSelection, second.turnSelection]).toEqual(['7', '7'])
  expect(second.icePublicKey).not.toEqual(first.icePublicKey)
}
const video = { cameraId: '0', width: 1280, height: 720, fps: 30, bitrateBps: 0 }
async function negotiating(mode = StreamMode.WEBRTC) {
  session.start({ mode, video, audio: true, takeOver: false, turnSelection: '7' })
  await flush()
  expect(state()).toBe(Session.NEGOTIATING)
  session.deviceState({ phase: Phase.WAITING_FOR_PEER, ownerPeerId: 'me' })
}
async function live(mode) {
  await negotiating(mode)
  await session.signal({ payload: { case: 'answerSdp', value: 'ANSWER' } })
  if (peers.at(-1).channel) { peers.at(-1).channel.readyState = 'open'; peers.at(-1).channel.onopen() }
  peers.at(-1).become('connected')
  expect(state()).toBe(Session.LIVE)
  session.deviceState({ phase: Phase.LIVE, ownerPeerId: 'me' })
}

describe('StreamSession', () => {
  it('keeps what was changed live when it starts again by itself', async () => {
    await live()
    const changed = { ...video, cameraId: '1', bitrateBps: 1_000_000 }
    session.deviceState({ phase: Phase.LIVE, ownerPeerId: 'me', video: changed, audioMuted: true, paused: true, rotationDegrees: 90 })
    session.linkLost()
    session.linkReady({ peerId: 'me2' })
    session.deviceState({ phase: Phase.OFF, ownerPeerId: '' })
    await flush()
    expect(starts()[1].video).toEqual(changed)
    control.answers.updateStream = () => Promise.reject(new OperatorError(ErrorCode.TIMEOUT, 'lost'))
    const fresh = { phase: Phase.LIVE, ownerPeerId: 'me2', video: changed, audioMuted: false, paused: false, rotationDegrees: 0 }
    session.deviceState(fresh)
    await flush()
    delete control.answers.updateStream
    session.deviceState(fresh)
    await flush()
    session.deviceState({ ...fresh, audioMuted: true, paused: true, rotationDegrees: 90 })
    await flush()
    const updates = control.commands.filter(([name]) => name === 'updateStream').map(([, value]) => value)
    expect(updates).toEqual([1, 2].map(() => ({ paused: true, audioMuted: true, rotationDegrees: 90 })))
  })

  it('starts again by itself with the view that was last live', async () => {
    const view = (...cameraIds) => ({ cameraIds, layout: 2 })
    session.start({ mode: StreamMode.H264_UDP, video, audio: false, takeOver: false, turnSelection: '7', view: view('0', 'usb-1') })
    await flush()
    peers[0].channel.readyState = 'open'
    peers[0].become('connected')
    peers[0].channel.onopen()
    expect(state()).toBe(Session.LIVE)
    session.deviceState({ phase: Phase.LIVE, ownerPeerId: 'me', video, view: view('0', 'usb-1') })
    session.deviceState({ phase: Phase.LIVE, ownerPeerId: 'me', video: { ...video, cameraId: 'usb-1' }, view: view('usb-1', '0') })
    session.linkLost()
    session.linkReady({ peerId: 'me2' })
    session.deviceState({ phase: Phase.OFF, ownerPeerId: '' })
    await flush()
    expect(starts().map((start) => start.view)).toEqual([view('0', 'usb-1'), view('usb-1', '0')])
  })

  it('names no view to a phone with one camera at a time', async () => {
    await live()
    session.linkLost()
    session.linkReady({ peerId: 'me2' })
    session.deviceState({ phase: Phase.OFF, ownerPeerId: '' })
    await flush()
    expect(starts()).toHaveLength(2)
    expect(starts().some((start) => 'view' in start)).toBe(false)
  })

  it('sends no update after a restart when nothing was changed', async () => {
    await live()
    session.linkLost()
    session.linkReady({ peerId: 'me2' })
    session.deviceState({ phase: Phase.OFF, ownerPeerId: '' })
    await flush()
    session.deviceState({ phase: Phase.LIVE, ownerPeerId: 'me2', video })
    await flush()
    expect(names()).not.toContain('updateStream')
  })

  it('runs WebRTC from request to live to stop', async () => {
    session.start({ mode: StreamMode.WEBRTC, video, audio: true })
    expect(state()).toBe(Session.REQUESTING)
    await flush()
    expect(control.commands[0]).toMatchObject(['startStream', { mode: StreamMode.WEBRTC, audio: true, video }])
    expect(peers[0].transceivers).toEqual([['video', 'recvonly'], ['audio', 'recvonly']])
    expect(peers[0].videoCodecs).toEqual(['video/H264', 'video/VP8', 'video/rtx', 'video/AV1'])
    expect(control.signals[0]).toEqual(['offerSdp', 'OFFER'])
    await session.signal({ payload: { case: 'answerSdp', value: 'ANSWER' } })
    peers[0].become('connected')
    expect(state()).toBe(Session.LIVE)
    await session.stop()
    expect(names()).toEqual(['startStream', 'stopStream'])
    expect(state()).toBe(Session.IDLE)
    expect(peers[0].closed).toBe(true)
  })

  it('uses one unreliable channel for H264_UDP and is live only when it is open', async () => {
    await negotiating(StreamMode.H264_UDP)
    const { channel } = peers[0]
    expect(channel).toMatchObject({ label: 'video', options: { ordered: false, maxRetransmits: 0 } })
    expect(control.commands[0][1].audio).toBe(false)
    peers[0].become('connected')
    expect(state()).toBe(Session.NEGOTIATING)
    channel.readyState = 'open'
    channel.onopen()
    expect(state()).toBe(Session.LIVE)
    expect(players[0].started).toBe(true)
    players[0].options.requestKeyframe()
    expect([...channel.sent[0]]).toEqual([1])
    channel.onmessage({ data: 'p' })
    expect(players[0].packets).toEqual(['p'])
    players[0].options.onFatal(new OperatorError(ErrorCode.UNSUPPORTED, 'cannot decode'))
    await flush()
    expect(session.snapshot()).toMatchObject({ state: Session.FAILED, player: null })
    expect([channel.closed, players[0].closed, peers[0].closed]).toEqual([true, true, true])
    expect(names()).toEqual(['startStream', 'stopStream'])
  })

  it('refuses H264_UDP at once when the browser cannot do it', async () => {
    h264Problem = 'needs HTTPS'
    session.start({ mode: StreamMode.H264_UDP, video })
    await flush()
    expect(session.snapshot()).toMatchObject({ state: Session.FAILED, error: { message: 'needs HTTPS' } })
    expect(control.commands).toEqual([])
  })

  it('holds phone candidates until the answer and never sends TCP ones', async () => {
    await negotiating()
    await session.signal({ payload: { case: 'iceCandidate', value: { candidate: 'candidate:1 1 udp 1 1.2.3.4 5 typ host', sdpMid: '0', sdpMlineIndex: 0 } } })
    expect(peers[0].candidates).toEqual([])
    await session.signal({ payload: { case: 'answerSdp', value: 'ANSWER' } })
    expect(peers[0].candidates.length).toBe(1)
    peers[0].onicecandidate({ candidate: { candidate: 'a', protocol: 'udp', type: 'host', sdpMid: '0', sdpMLineIndex: 0 } })
    peers[0].onicecandidate({ candidate: { candidate: 'b', protocol: 'tcp', type: 'host' } })
    peers[0].onicecandidate({ candidate: null })
    expect(control.signals.filter(([k]) => k === 'iceCandidate').map(([, v]) => v.candidate)).toEqual(['a'])
  })

  it('reports a refusal by the phone and may start again', async () => {
    control.answers.startStream = () => Promise.reject(new OperatorError(ErrorCode.CAMERA_ERROR, 'Camera in use'))
    session.start({ mode: StreamMode.WEBRTC, video })
    await flush()
    expect(session.snapshot()).toMatchObject({ state: Session.FAILED, error: { message: 'Camera in use' } })
    expect(names()).toEqual(['startStream'])
    control.answers = {}
    await negotiating()
    expect(session.snapshot().error).toBeNull()
  })

  it('tells the phone to stop after a timeout, because it may have started', async () => {
    control.answers.startStream = () => Promise.reject(new OperatorError(ErrorCode.TIMEOUT, 'late'))
    session.start({ mode: StreamMode.WEBRTC, video })
    await flush()
    expect(names()).toEqual(['startStream', 'stopStream'])
  })

  it('stops only after a pending start was answered', async () => {
    let accept
    control.answers.startStream = () => new Promise((resolve) => { accept = resolve })
    session.start({ mode: StreamMode.WEBRTC, video })
    await flush()
    const stopped = session.stop()
    await flush()
    expect(state()).toBe(Session.STOPPING)
    expect(names()).toEqual(['startStream'])
    accept(null)
    await stopped
    expect(names()).toEqual(['startStream', 'stopStream'])
    expect(state()).toBe(Session.IDLE)
    expect(peers.length).toBe(0)
  })

  it.each([
    ['15 s without a connection', () => vi.advanceTimersByTime(15_000)],
    ['ICE failure', () => peers[0].become('failed')],
  ])('fails with NO_UDP_PATH after %s', async (_, cause) => {
    await negotiating()
    cause()
    expect(session.snapshot()).toMatchObject({ state: Session.FAILED, error: { code: ErrorCode.NO_UDP_PATH } })
    expect(session.snapshot().error.message).toMatch(/no STUN or TURN server/)
    expect(peers[0].closed).toBe(true)
  })

  it('gives the browser the ICE servers from the box', async () => {
    const turn = { urls: ['turn:t'], username: 'u', credential: 'c' }
    control.answers.startStream = (value) => Promise.resolve(sealIce(value, [{ urls: ['stun:s'] }, turn]))
    await negotiating()
    expect(peers[0].config).toEqual({ iceServers: [{ urls: ['stun:s'] }, turn] })
    expect(starts()[0].turnSelection).toBe('7')
    expect(starts()[0].icePublicKey.length).toBe(1216)
  })

  it.each([
    ['missing', () => ({ sealedIceServers: new Uint8Array() })],
    ['for somebody else', (value) => sealIce(value, [], 'ice for phone x')],
  ])('stops the phone when the box is %s', async (_, answer) => {
    control.answers.startStream = (value) => Promise.resolve(answer(value))
    session.start({ mode: StreamMode.WEBRTC, video, turnSelection: 'auto' })
    await flush()
    expect(session.snapshot()).toMatchObject({ state: Session.FAILED, error: { code: ErrorCode.INTERNAL } })
    expect(session.snapshot().error.message).toMatch(/could not read the answer/)
    expect(names()).toEqual(['startStream', 'stopStream'])
    expect(peers.length).toBe(0)
  })

  it('says so when no TURN server was chosen and there is no direct path', async () => {
    session.start({ mode: StreamMode.WEBRTC, video, turnSelection: 'none' })
    await flush()
    peers[0].become('failed')
    expect(session.snapshot().error.message).toMatch(/You chose no TURN server/)
  })

  const noPath = { phase: Phase.FAILED, ownerPeerId: '', error: { code: ErrorCode.NO_UDP_PATH, message: 'lost' } }

  it('starts again by itself when the phone lost its network and came back', async () => {
    await live()
    peers[0].become('disconnected')
    session.phoneOnline(false)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(state()).toBe(Session.RECOVERING)
    expect(names()).toEqual(['startStream'])
    session.phoneOnline(true)
    session.deviceState(noPath)
    await flush()
    expect(state()).toBe(Session.NEGOTIATING)
    expect(names()).toEqual(['startStream', 'startStream'])
    expectSameChoiceNewKey()
    await session.signal({ payload: { case: 'answerSdp', value: 'ANSWER' } })
    peers[1].become('connected')
    expect(state()).toBe(Session.LIVE)
  })

  it('tries again when an automatic start finds no path, but not for ever', async () => {
    await live()
    session.deviceState(noPath)
    await flush()
    session.deviceState({ phase: Phase.WAITING_FOR_PEER, ownerPeerId: 'me' })
    session.deviceState(noPath)
    expect(state()).toBe(Session.RECOVERING)
    await vi.advanceTimersByTimeAsync(3_000)
    expect(state()).toBe(Session.NEGOTIATING)
    expect(starts().length).toBe(3)
    for (let i = 0; i < 40; i++) {
      await vi.advanceTimersByTimeAsync(10_000)
      if (state() === Session.NEGOTIATING) session.deviceState(noPath)
    }
    expect(state()).toBe(Session.FAILED)
    const tries = starts().length
    await vi.advanceTimersByTimeAsync(600_000)
    expect(starts().length).toBe(tries)
    expect(peers.every((p) => p.closed)).toBe(true)
  })

  it('does not try again after Stop, a real error or somebody else', async () => {
    await live()
    session.phoneOnline(false)
    peers[0].become('failed')
    await session.stop()
    session.phoneOnline(true)
    session.deviceState(noPath)
    await vi.advanceTimersByTimeAsync(60_000)
    expect([state(), starts().length]).toEqual([Session.IDLE, 1])
    await live()
    session.deviceState(noPath)
    control.answers.startStream = () => Promise.reject(new OperatorError(ErrorCode.BUSY, 'taken'))
    await flush()
    await vi.advanceTimersByTimeAsync(60_000)
    expect(state()).toBe(Session.FAILED)
  })

  it('a first start that finds no path is reported at once', async () => {
    await negotiating()
    session.deviceState(noPath)
    expect(state()).toBe(Session.FAILED)
  })

  it('recovers from a short interruption, and asks for a new stream after a long one', async () => {
    await live()
    peers[0].become('disconnected')
    expect(state()).toBe(Session.RECOVERING)
    vi.advanceTimersByTime(9_000)
    peers[0].become('connected')
    expect(state()).toBe(Session.LIVE)
    vi.advanceTimersByTime(20_000)
    expect(state()).toBe(Session.LIVE)
    peers[0].become('disconnected')
    vi.advanceTimersByTime(10_000)
    expect(state()).toBe(Session.RECOVERING)
    expect(names().at(-1)).toBe('stopStream')
    session.deviceState({ phase: Phase.OFF, ownerPeerId: '' })
    await flush()
    expect(state()).toBe(Session.NEGOTIATING)
  })

  it('follows the phone: failure, stop and take over', async () => {
    await live()
    session.deviceState({ phase: Phase.FAILED, ownerPeerId: '', error: { code: ErrorCode.ENCODER_ERROR, message: 'encoder died' } })
    expect(session.snapshot()).toMatchObject({ state: Session.FAILED, error: { message: 'encoder died' } })
    await live()
    session.deviceState({ phase: Phase.OFF, ownerPeerId: '' })
    expect(state()).toBe(Session.IDLE)
    await live()
    session.deviceState({ phase: Phase.STARTING, ownerPeerId: 'other' })
    await flush()
    expect(session.snapshot()).toMatchObject({ state: Session.FAILED, error: { code: ErrorCode.BUSY } })
    expect(names()).not.toContain('stopStream')
    expect(peers.every((p) => p.closed)).toBe(true)
  })

  it('keeps the picture through a control drop and restarts once the phone is free', async () => {
    await live()
    session.linkLost()
    expect(state()).toBe(Session.LIVE)
    session.deviceState({ phase: Phase.LIVE, ownerPeerId: 'me' })
    session.linkReady({ peerId: 'me2' })
    expect(state()).toBe(Session.LIVE)
    peers[0].become('failed')
    expect(state()).toBe(Session.RECOVERING)
    session.deviceState({ phase: Phase.OFF, ownerPeerId: '' })
    await flush()
    expect(state()).toBe(Session.NEGOTIATING)
    expect(peers.length).toBe(2)
    expect(names()).toEqual(['startStream', 'startStream'])
    expectSameChoiceNewKey()
  })

  it('connects again when H.264 shows no picture, but not while the phone holds the video', async () => {
    await live(StreamMode.H264_UDP)
    session.deviceState({ phase: Phase.LIVE, ownerPeerId: 'me', pausedByLink: true })
    vi.advanceTimersByTime(20_000)
    expect(names()).toEqual(['startStream'])
    session.deviceState({ phase: Phase.LIVE, ownerPeerId: 'me' })
    for (let i = 0; i < 10; i++) { players[0].decoded++; vi.advanceTimersByTime(1_000) }
    expect(names()).toEqual(['startStream'])
    vi.advanceTimersByTime(6_000)
    await flush()
    expect(names()).toEqual(['startStream', 'stopStream'])
    session.deviceState({ phase: Phase.STOPPING, ownerPeerId: 'me' })
    session.deviceState({ phase: Phase.OFF, ownerPeerId: '' })
    await flush()
    expect(names()).toEqual(['startStream', 'stopStream', 'startStream'])
    expectSameChoiceNewKey()
    expect(state()).toBe(Session.NEGOTIATING)
    expect(peers[0].closed).toBe(true)
  })

  it.each([ErrorCode.DEVICE_OFFLINE, ErrorCode.TIMEOUT])('survives a stalled picture when the phone misses the stop, code %i', async (code) => {
    await live(StreamMode.H264_UDP)
    control.answers.stopStream = () => Promise.reject(new OperatorError(code, 'lost'))
    await vi.advanceTimersByTimeAsync(7_000)
    expect(names()).toEqual(['startStream', 'stopStream'])
    expect(state()).toBe(Session.LIVE)
    session.phoneOnline(false)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(names().length).toBe(2)
    session.phoneOnline(true)
    session.deviceState({ phase: Phase.LIVE, ownerPeerId: 'me' })
    await vi.advanceTimersByTimeAsync(7_000)
    expect(names()).toEqual(['startStream', 'stopStream', 'stopStream'])
    session.deviceState({ phase: Phase.OFF, ownerPeerId: '' })
    await flush()
    expect(names().at(-1)).toBe('startStream')
    expect(state()).toBe(Session.NEGOTIATING)
  })

  it('still tells the phone when the operator stops after a missed stop, and notices a take over', async () => {
    const lost = () => Promise.reject(new OperatorError(ErrorCode.TIMEOUT, 'lost'))
    await live(StreamMode.H264_UDP)
    control.answers.stopStream = lost
    await vi.advanceTimersByTimeAsync(7_000)
    control.answers = {}
    await session.stop()
    expect(names()).toEqual(['startStream', 'stopStream', 'stopStream'])
    expect(state()).toBe(Session.IDLE)

    await vi.advanceTimersByTimeAsync(20_000)
    await live(StreamMode.H264_UDP)
    control.answers.stopStream = lost
    await vi.advanceTimersByTimeAsync(7_000)
    session.deviceState({ phase: Phase.STARTING, ownerPeerId: 'other' })
    expect(session.snapshot()).toMatchObject({ state: Session.FAILED, error: { code: ErrorCode.BUSY } })
  })

  it('does not trust the last known state while the phone is away', async () => {
    await live()
    session.linkLost()
    session.phoneOnline(false)
    session.linkReady({ peerId: 'me2' })
    expect(state()).toBe(Session.LIVE)
    session.phoneOnline(true)
    session.linkReady({ peerId: 'me2' })
    expect(state()).toBe(Session.LIVE)
    session.deviceState({ phase: Phase.LIVE, ownerPeerId: 'me' })
    expect(state()).toBe(Session.LIVE)
    session.deviceState({ phase: Phase.OFF, ownerPeerId: '' })
    await flush()
    expect(state()).toBe(Session.NEGOTIATING)
  })

  it('lets everyone who stops wait for the same stop', async () => {
    await live()
    let confirm
    control.answers.stopStream = () => new Promise((resolve) => { confirm = resolve })
    session.stop()
    let done = false
    const second = session.stop().then(() => { done = true })
    await flush()
    expect(done).toBe(false)
    confirm(null)
    await second
    expect(state()).toBe(Session.IDLE)
    expect(names()).toEqual(['startStream', 'stopStream'])
  })

  it('fails when the control link drops during negotiation', async () => {
    await negotiating()
    session.linkLost()
    expect(state()).toBe(Session.FAILED)
    expect(names()).toEqual(['startStream'])
  })

  it('says when the phone did not confirm a stop, and ignores illegal events', async () => {
    await session.stop()
    expect(state()).toBe(Session.IDLE)
    await live()
    session.start({ mode: StreamMode.WEBRTC, video })
    expect(state()).toBe(Session.LIVE)
    control.answers.stopStream = () => Promise.reject(new OperatorError(ErrorCode.TIMEOUT, 'no answer'))
    await session.stop()
    expect(session.snapshot()).toMatchObject({ state: Session.FAILED })
    expect(session.snapshot().error.message).toMatch(/did not confirm.*no answer/)
  })

  it('fails cleanly on an unusable answer', async () => {
    await negotiating()
    await session.signal({ payload: { case: 'answerSdp', value: 'BAD' } })
    expect(state()).toBe(Session.FAILED)
  })
})
