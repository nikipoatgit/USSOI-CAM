import { createElement as h } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { Link } from '../src/core/ControlClient.js'
import { controlReasons } from '../src/core/controlReasons.js'
import { ViewMode } from '../src/core/cameraView.js'
import { Session } from '../src/core/StreamSession.js'
import { Camera_Kind as Kind, RecordingState_Phase as RecPhase, Role, StreamMode, StreamState_Phase as Phase, ViewLayout } from '../src/gen/ussoi/v1/ussoi_pb.js'
import Controls from '../src/pages/device/Controls.jsx'
import { Panel, PanelTabs } from '../src/pages/device/Panel.jsx'
import useVideoChoices from '../src/pages/device/useVideoChoices.js'
import VideoStage from '../src/pages/device/VideoStage.jsx'

const camera = (cameraId, label) => ({ cameraId, label, sizes: [{ width: 1920, height: 1080, fps: [30] }, { width: 1280, height: 720, fps: [30] }], highSpeedSizes: cameraId === '0' ? [{ width: 1280, height: 720, fps: [120] }] : [] })
const cameras = [camera('0', 'Back'), camera('1', 'Front'), { ...camera('u', 'USB 1'), kind: Kind.USB }]
const combinations = [{ cameraIds: ['0', '1'] }]
const multiCamera = { maxViewCameras: 4, maxRecordings: 2, combinations }
const video = { cameraId: '0', width: 1280, height: 720, fps: 30, bitrateBps: 0 }

let items
beforeEach(() => {
  items = {}
  vi.stubGlobal('localStorage', { getItem: (key) => items[key] ?? null, setItem: (key, value) => { items[key] = value } })
  vi.stubGlobal('document', {})
})
afterEach(() => vi.unstubAllGlobals())
const save = (choices) => { items['ussoi.v3.video.phone'] = JSON.stringify(choices) }

/** Draws parts of the page, and gives what the operator could do with them. */
function page({ online = true, hello = { cameras }, state = {}, session = Session.IDLE, role = Role.OPERATOR, tab = 'Settings', wantedView = null }) {
  const calls = []
  const model = { command: (...call) => calls.push(call), changeView: (view) => calls.push(['view', view.cameraIds.join()]), session: { start: (config) => calls.push(['start', config]) } }
  const view = { link: Link.READY, online, role, peerId: 'me', state, deviceHello: hello, turnServers: [], telemetry: null, telemetryAtMs: 0, wantedView, session: { state: session, mode: StreamMode.WEBRTC } }
  const reasons = controlReasons({ ...view, session })
  const drawn = []
  const Page = () => {
    const choices = useVideoChoices({ deviceId: 'phone', model, view, reasons })
    drawn.push(choices)
    const parts = { model, view, reasons, choices, stats: null }
    return h('div', null, h(VideoStage, parts), h(Controls, { ...parts, setListening() {} }), h(PanelTabs, { open: tab, tunnels: [], several: Boolean(choices.several) }), h(Panel, { ...parts, tab }))
  }
  const html = renderToStaticMarkup(h(Page))
  return { html, text: html.replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' '), choices: drawn[0], calls }
}
const live = (more) => ({ stream: { phase: Phase.LIVE, mode: StreamMode.WEBRTC, ownerPeerId: 'me', video, rotationDegrees: 0, tiles: [], ...more } })
const several = { cameras, multiCamera }

describe('a phone with one camera at a time', () => {
  it('has the camera list and nothing about views', () => {
    const { html, text, choices } = page({ state: live(), session: Session.LIVE })
    expect(html).toContain('<select class="_camera')
    expect(text).toContain('Recording on the phone')
    expect(text).not.toMatch(/Slide|Grid|Layout|1 of 3/)
    expect(html).not.toContain('tabindex')
    expect(choices).toMatchObject({ several: null, stream: video, record: video })
    expect(page({ tab: 'Recording' }).text).not.toContain('Record all')
  })
  it('works the same with several cameras at a high frame rate', () => {
    save({ mode: 'h264High' })
    const { text, choices } = page({ hello: several })
    expect(choices).toMatchObject({ several: null, mode: 'h264High', stream: { cameraId: '0', fps: 120 } })
    expect(text).not.toMatch(/Slide|Grid/)
  })
})

describe('a phone with several cameras', () => {
  it('starts with the camera of an older page, and keeps old choices', () => {
    save({ mode: 'h264', stream: { cameraId: '1', width: 1920, height: 1080, fps: 30 }, recordAudio: true, turnServer: '7' })
    const { text, choices } = page({ hello: several })
    expect(choices).toMatchObject({ mode: 'h264', turnSelection: '7', stream: { cameraId: '1', width: 1920 } })
    expect(choices.several).toMatchObject({ view: { cameraIds: ['1'] }, soundCamera: '0' })
    expect(text).toContain('Front, 2 of 3')
    expect(text).not.toContain('Recording on the phone')
  })
  it('starts although the saved camera is unplugged', () => {
    save({ view: { mode: ViewMode.SLIDE, slide: 'u' } })
    const list = cameras.map((c) => ({ ...c, disconnected: c.cameraId === 'u' }))
    const { choices } = page({ hello: several, state: { cameraList: { cameras: list } } })
    expect(choices.several.view.cameraIds).toEqual(['0'])
    expect(choices.stream).not.toBeNull()
  })
  it('applies a change at once while live, and saves it', () => {
    save({ view: { mode: ViewMode.GRID } })
    const state = live({ view: { cameraIds: ['0', '1', 'u'], layout: ViewLayout.EQUAL } })
    const { choices, calls } = page({ hello: several, state, session: Session.LIVE })
    choices.several.change((choice) => ({ ...choice, cameraIds: ['u', '1', '0'] }))
    expect(calls).toEqual([['view', 'u,1,0']])
    expect(JSON.parse(items['ussoi.v3.video.phone']).view.cameraIds).toEqual(['u', '1', '0'])
    choices.several.change((choice) => choice)
    expect(calls).toHaveLength(1)
  })
  it('draws what the phone shows, says what changes, and goes on from there', () => {
    save({ view: { mode: ViewMode.SLIDE, slide: 'u' } })
    const { text, choices, calls } = page({ hello: several, state: live({ view: { cameraIds: ['0'] } }), session: Session.LIVE, wantedView: { cameraIds: ['1'], layout: 1 } })
    expect(text).toContain('Back, 1 of 3')
    expect(text).toContain('Changing to Front…')
    choices.several.change((choice) => ({ ...choice, slide: choice.slide === '1' ? 'u' : 'wrong' }))
    expect(calls).toEqual([['view', 'u']])
  })
  it('names what the phone reported last while its picture goes on without it, not what was clicked', () => {
    save({ view: { mode: ViewMode.SLIDE, slide: 'u' } })
    const away = { hello: several, state: live({ view: { cameraIds: ['0'] } }), online: false }
    expect(page({ ...away, session: Session.LIVE }).text).toContain('Back, 1 of 3')
    expect(page({ ...away, session: Session.RECOVERING }).text).toContain('Back, 1 of 3')
    // Without a picture this is only what the server remembers.
    expect(page({ ...away, session: Session.REQUESTING }).text).toContain('USB 1, 3 of 3')
  })
  it('keeps the name of an unplugged camera, and leaves the rest to the phone\'s picture', () => {
    const list = cameras.map((c) => ({ ...c, disconnected: c.cameraId === 'u' }))
    const { text } = page({ hello: several, state: { ...live({ view: { cameraIds: ['u'] } }), cameraList: { cameras: list } }, session: Session.LIVE })
    expect(text).toContain('USB 1 Unplugged')
    expect(text).not.toMatch(/Disconnected|This camera is unplugged/)
  })
  it('puts Full screen beside the controls, and the recording last', () => {
    vi.stubGlobal('document', { fullscreenEnabled: true })
    const order = (hello) => {
      const { html } = page({ hello, state: live({ view: { cameraIds: ['0'] } }), session: Session.LIVE })
      return html.slice(0, html.indexOf('</section><nav')).match(/>(Grid|Pause|Full screen|Record all|Record)</g).map((found) => found.slice(1, -1))
    }
    const all = { cameras, multiCamera: { maxViewCameras: 4, maxRecordings: 4, combinations } }
    expect(order(all)).toEqual(['Grid', 'Pause', 'Full screen', 'Record all'])
    expect(order({ cameras })).toEqual(['Full screen', 'Record', 'Pause'])
    // One camera alone looks as it always did.
    expect(order({ cameras: [cameras[0]], multiCamera })).toEqual(['Full screen', 'Record', 'Pause'])
  })
  it('says before the start of a recording that not all fit', () => {
    const { text } = page({ hello: several, tab: 'Recording' })
    expect(text.match(/Record 2 of 3/g)).toHaveLength(2)
    expect(text).toContain('at most 2 of these cameras at once. Next: Back, Front.')
  })
  it('has only the arrows, and records what is shown, when it runs one camera at a time', () => {
    const hello = { cameras: cameras.slice(0, 2), multiCamera: { maxViewCameras: 1, maxRecordings: 1, combinations: [] } }
    save({ view: { mode: ViewMode.GRID, slide: '1' } })
    const { text, choices } = page({ hello, tab: 'Recording' })
    expect(choices.several.view.cameraIds).toEqual(['1'])
    expect(text).toContain('Front, 2 of 2')
    expect(text).not.toMatch(/Slide|Grid|Layout|Record all|Record 1 of/)
    expect(text).toContain('one camera at a time. Next: Front. For another one')
  })
  it('offers only cameras that go together', () => {
    save({ view: { mode: ViewMode.GRID } })
    const hello = { cameras, multiCamera: { maxViewCameras: 2, maxRecordings: 2, combinations: [] } }
    const { text, html, choices } = page({ hello, tab: 'Recording' })
    expect(choices.several.view.cameraIds).toEqual(['0', 'u'])
    expect(text).toContain('Next: Back, USB 1.')
    expect(text).toContain('Some cameras cannot run together.')
    const state = { cameraRecordings: [{ cameraId: '0', state: { phase: RecPhase.ON, video, startedAtMs: 1n } }] }
    expect(html).not.toContain('beside the camera that records now')
    expect(page({ hello, state, tab: 'Recording' }).html).toContain('This phone cannot record it beside the camera that records now.')
  })
  it('leaves the sound free while another camera records', () => {
    const state = { cameraRecordings: [{ cameraId: '0', state: { phase: RecPhase.ON, video, startedAtMs: 1n } }] }
    const { html } = page({ hello: several, state, tab: 'Recording' })
    expect(html).toMatch(/Record sound with<select>/)
    expect(html).toMatch(/<select disabled="">/)
  })
  it('says that the others wait when nothing more can record', () => {
    const recording = (cameraId, waitingForCamera) => ({ cameraId, waitingForCamera, state: { phase: RecPhase.ON, video: { ...video, cameraId }, startedAtMs: 1n } })
    const list = cameras.map((c) => ({ ...c, disconnected: c.cameraId !== '0' }))
    const state = (waits) => ({ cameraList: { cameras: waits ? list : cameras }, cameraRecordings: [recording('0', false), recording('1', waits), recording('u', waits)] })
    expect(page({ hello: several, state: state(true), tab: 'Recording' }).html).toContain('All cameras are recording or waiting.')
    expect(page({ hello: several, state: state(false), tab: 'Recording' }).html).toContain('All cameras are recording.')
  })
  it('says why Layout cannot be opened', () => {
    const state = live({ view: { cameraIds: ['0', '1'], layout: ViewLayout.EQUAL } })
    const layout = (online) => page({ hello: several, state, session: Session.LIVE, online }).html.match(/<button[^>]*popoverTarget="layout"[^>]*>/i)[0]
    expect(layout(true)).not.toContain('disabled')
    expect(layout(false)).toMatch(/disabled=""[^>]*The phone is offline\./)
  })
  it('shows a viewer the recordings and no controls', () => {
    const state = { cameraRecordings: [{ cameraId: '0', state: { phase: RecPhase.ON, video, startedAtMs: 1n } }] }
    const { html, text } = page({ hello: several, state, role: Role.VIEWER, tab: 'Recording' })
    expect(text).toContain('Recording 1 of 3')
    expect(text).not.toMatch(/Slide|Grid|Record all|Stop|Advanced/)
    expect(html).not.toContain('Next camera')
  })
})
