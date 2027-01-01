import { create } from '@bufbuild/protobuf'
import { describe, expect, it } from 'vitest'
import {
  ViewMode, askedChoices, camerasOf, choiceFrom, fitChoice, hasSeveral, pictureSizes, pictureVideo, sameView, slideLabel, stepped, swapped, toSaved, togetherRule, viewOf, withCamera,
} from '../src/core/cameraView.js'
import { Camera_Kind as Kind, ShowVideoSchema, StreamMode, ViewLayout } from '../src/gen/ussoi/v1/ussoi_pb.js'

const camera = (cameraId, more = {}) => ({ cameraId, label: `Cam ${cameraId}`, sizes: [{ width: 1280, height: 720, fps: [30] }], highSpeedSizes: [], ...more })
const all = ['a', 'b', 'c', 'd'].map((id) => camera(id))
const without = (id) => all.map((c) => (c.cameraId === id ? { ...c, disconnected: true } : c))
const grid = (cameraIds, layout = ViewLayout.EQUAL) => ({ mode: ViewMode.GRID, slide: 'a', cameraIds, layout })

describe('phones with several cameras', () => {
  it('are those that say so, and not at a high frame rate', () => {
    const hello = { multiCamera: { maxViewCameras: 4, maxRecordings: 4 } }
    expect(hasSeveral(hello, 'webrtc')).toBe(true)
    expect(hasSeveral(hello, 'h264')).toBe(true)
    expect(hasSeveral(hello, 'h264High')).toBe(false)
    expect(hasSeveral({ cameras: all }, 'webrtc')).toBe(false)
    expect(hasSeveral(null, 'webrtc')).toBe(false)
  })
  it('have the cameras of their state, else of their greeting', () => {
    expect(camerasOf({ cameras: all }, { cameraList: { cameras: [all[0]] } })).toEqual([all[0]])
    expect(camerasOf({ cameras: all }, {})).toBe(all)
    expect(camerasOf(null, null)).toEqual([])
  })
})

describe('the choice to start with', () => {
  it('is the first camera, and a grid of all', () => {
    expect(fitChoice(all, undefined, 3)).toEqual({ mode: ViewMode.SLIDE, slide: 'a', cameraIds: ['a', 'b', 'c'], layout: ViewLayout.EQUAL })
    expect(viewOf(fitChoice(all, undefined, 4))).toEqual({ cameraIds: ['a'], layout: ViewLayout.EQUAL })
    expect(viewOf(fitChoice([], undefined, 4))).toBeNull()
  })
  it('survives unplugged and unknown cameras, and nonsense', () => {
    expect(fitChoice(without('b'), { slide: 'b' }, 4).slide).toBe('a')
    expect(fitChoice(without('b'), grid(['gone', 'b', 'c', 'c']), 4).cameraIds).toEqual(['b', 'c'])
    expect(fitChoice(without('b'), grid(['b']), 4).cameraIds).toEqual(['a', 'c', 'd'])
    expect(fitChoice(all, { mode: 7, cameraIds: 'x', layout: 'y', slide: {} }, 4)).toEqual(fitChoice(all, undefined, 4))
  })
  it('is saved so that a grid of all also shows a new camera', () => {
    const three = all.slice(0, 3)
    expect(fitChoice(all, toSaved(three, grid(['a', 'b', 'c']), 4), 4).cameraIds).toEqual(['a', 'b', 'c', 'd'])
    expect(fitChoice(all, toSaved(three, grid(['b', 'a', 'c']), 4), 4).cameraIds).toEqual(['b', 'a', 'c'])
  })
})

describe('cameras that do not go together', () => {
  const some = [...all.slice(0, 3), camera('u', { kind: Kind.USB })]
  const fits = togetherRule(some, { combinations: [{ cameraIds: ['b', 'c'] }] })
  it('are built-in ones outside of one combination', () => {
    expect([['a'], ['b', 'c'], ['a', 'u'], ['c', 'b', 'u'], []].every(fits)).toBe(true)
    expect([['a', 'b'], ['a', 'b', 'c']].some(fits)).toBe(false)
    expect(togetherRule(some, { combinations: [] })(['b', 'c'])).toBe(false)
  })
  it('are left out of the grid', () => {
    expect(fitChoice(some, grid(), 4, fits).cameraIds).toEqual(['a', 'u'])
    expect(fitChoice(some, grid(['b', 'a', 'c']), 4, fits).cameraIds).toEqual(['b', 'c'])
    expect(withCamera(grid(['a']), 'b', true, 4, fits).cameraIds).toEqual(['a'])
    expect(withCamera(grid(['a']), 'u', true, 4, fits).cameraIds).toEqual(['a', 'u'])
  })
  it('leave no grid at all on a phone that runs one at a time', () => {
    expect(fitChoice(all, { ...grid(['a', 'b']), slide: 'b' }, 1)).toMatchObject({ mode: ViewMode.SLIDE, slide: 'b' })
  })
})

describe('changes of the view', () => {
  it('slides around, past unplugged cameras', () => {
    const at = (slide) => ({ mode: ViewMode.SLIDE, slide, cameraIds: ['a'], layout: ViewLayout.EQUAL })
    expect(stepped(all, at('d'), 1).slide).toBe('a')
    expect(stepped(all, at('a'), -1).slide).toBe('d')
    expect(stepped(without('b'), at('a'), 1).slide).toBe('c')
    expect(stepped(without('b'), at('b'), -1).slide).toBe('a')
    const only = at('a')
    expect(stepped([all[0], { ...all[1], disconnected: true }], only, 1)).toBe(only)
    expect(stepped([], only, 1)).toBe(only)
  })
  it('swaps two cameras and nothing else', () => {
    const choice = grid(['a', 'b', 'c'], ViewLayout.ONE_LARGE)
    expect(swapped(choice, 'c', 'a')).toEqual(grid(['c', 'b', 'a'], ViewLayout.ONE_LARGE))
    expect(swapped(choice, 'a', 'gone')).toBe(choice)
  })
  it('keeps at least one camera and at most what the phone can show', () => {
    expect(withCamera(grid(['a']), 'a', false, 4)).toEqual(grid(['a']))
    expect(withCamera(grid(['a', 'b']), 'a', false, 4).cameraIds).toEqual(['b'])
    expect(withCamera(grid(['a', 'b']), 'c', true, 3).cameraIds).toEqual(['a', 'b', 'c'])
    expect(withCamera(grid(['a', 'b']), 'c', true, 2).cameraIds).toEqual(['a', 'b'])
  })
})

describe('what the phone shows', () => {
  it('decides between slide and grid', () => {
    const mine = grid(['a', 'b'])
    expect(choiceFrom({ cameraIds: ['c', 'd'], layout: 0 }, { ...mine, mode: ViewMode.SLIDE })).toEqual(grid(['c', 'd']))
    expect(choiceFrom({ cameraIds: ['c'], layout: 1 }, mine)).toMatchObject({ mode: ViewMode.SLIDE, slide: 'c', cameraIds: ['a', 'b'] })
    expect(choiceFrom({ cameraIds: ['c'], layout: 1 }, grid(['c'])).mode).toBe(ViewMode.GRID)
  })
  it('is compared by place, and by layout only for several', () => {
    expect(sameView({ cameraIds: ['a', 'b'], layout: 0 }, { cameraIds: ['a', 'b'], layout: 1 })).toBe(true)
    expect(sameView({ cameraIds: ['a', 'b'], layout: 1 }, { cameraIds: ['b', 'a'], layout: 1 })).toBe(false)
    expect(sameView({ cameraIds: ['a', 'b'], layout: 1 }, { cameraIds: ['a', 'b'], layout: 2 })).toBe(false)
    expect(sameView({ cameraIds: ['a'], layout: 1 }, { cameraIds: ['a'], layout: 2 })).toBe(true)
    expect(sameView(undefined, null)).toBe(false)
  })
  it('names the camera and its position', () => {
    expect(slideLabel(all, 'c')).toBe('Cam c, 3 of 4')
    expect(slideLabel(without('b'), 'c')).toBe('Cam c, 2 of 3')
    expect(slideLabel(without('b'), 'b')).toBe('Cam b')
    expect(slideLabel(all, null)).toBe('')
  })
})

describe('the whole picture', () => {
  const small = camera('u', { sizes: [{ width: 640, height: 480, fps: [15, 30] }] })
  it('offers the sizes of all cameras, whichever is shown', () => {
    expect(pictureSizes([all[0], small, all[1]])).toEqual([{ width: 1280, height: 720, fps: [30] }, { width: 640, height: 480, fps: [15, 30] }])
    expect(pictureVideo([all[0], small], { width: 1280, height: 720, bitrateBps: 5 }, { cameraIds: ['u'] })).toEqual({ cameraId: 'u', width: 1280, height: 720, fps: 30, bitrateBps: 5 })
    expect(pictureVideo([], {}, null)).toBeNull()
  })
})

describe('askedChoices', () => {
  const choices = { mode: 'h264', audio: false, stream: { cameraId: '0', width: 1280, height: 720, fps: 30 }, view: { mode: ViewMode.GRID, cameraIds: ['0', 'u'], layout: 2 } }
  it('shows one camera and keeps everything else', () => {
    const wish = create(ShowVideoSchema, { on: true, view: { cameraIds: ['1'] } })
    expect(askedChoices(choices, wish)).toEqual({
      stream: { ...choices.stream, cameraId: '1' },
      view: { ...choices.view, mode: ViewMode.SLIDE, slide: '1' },
    })
  })
  it('takes mode, size, sound and several cameras', () => {
    const wish = create(ShowVideoSchema, { on: true, mode: StreamMode.WEBRTC, audio: true, video: { width: 640, height: 480, fps: 15, bitrateBps: 9 }, view: { cameraIds: ['1', '0'], layout: 3 } })
    expect(askedChoices(choices, wish)).toEqual({
      mode: 'webrtc',
      audio: true,
      stream: { cameraId: '1', width: 640, height: 480, fps: 15, bitrateBps: 9 },
      view: { mode: ViewMode.GRID, cameraIds: ['1', '0'], layout: 3 },
    })
    expect(askedChoices(choices, create(ShowVideoSchema, { mode: StreamMode.H264_UDP, highFrameRate: true })).mode).toBe('h264High')
  })
})
