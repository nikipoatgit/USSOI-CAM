import { describe, expect, it } from 'vitest'
import { planRecording, recordingErrors, recordingRequest, recordingRows, recordingSummary, recordingVideoOf, soundCameraOf } from '../src/core/cameraRecordings.js'
import { ErrorCode, RecordingState_Phase as Phase } from '../src/gen/ussoi/v1/ussoi_pb.js'

const size = (width, height, ...fps) => ({ width, height, fps })
const camera = (cameraId, more) => ({ cameraId, label: `Cam ${cameraId}`, sizes: [size(1280, 720, 30)], highSpeedSizes: [], ...more })
const all = ['a', 'b', 'c', 'd'].map((id) => camera(id))
const video = (cameraId) => ({ cameraId, width: 640, height: 480, fps: 15, bitrateBps: 1 })
const entry = (cameraId, phase, more = {}, waitingForCamera = false) => ({ cameraId, waitingForCamera, state: { phase, video: video(cameraId), startedAtMs: 0n, ...more } })
const rowsOf = (cameras, ...cameraRecordings) => recordingRows(cameras, { cameraRecordings })

describe('the size of a recording', () => {
  const best = (...sizes) => {
    const { width, height, fps } = recordingVideoOf(camera('a', { sizes }))
    return [width, height, fps]
  }
  it('is the largest up to 1920x1080 at 30 fps', () => {
    expect(best(size(3840, 2160, 30), size(1920, 1080, 30, 60), size(1280, 720, 30))).toEqual([1920, 1080, 30])
    expect(best(size(1920, 1440, 30), size(1280, 960, 30), size(640, 480, 30))).toEqual([1280, 960, 30])
    expect(best(size(1080, 1920, 30), size(720, 1280, 30))).toEqual([1080, 1920, 30])
  })
  it('prefers 30 fps to a large size that is slow', () => {
    expect(best(size(1920, 1080, 5), size(1280, 720, 10, 30), size(640, 480, 30))).toEqual([1280, 720, 30])
    expect(best(size(1920, 1080, 5), size(1280, 720, 15))).toEqual([1280, 720, 15])
  })
  it('is the smallest when all are larger, and nothing without sizes', () => {
    expect(best(size(3840, 2160, 60), size(2560, 1440, 60))).toEqual([2560, 1440, 60])
    expect(recordingVideoOf(camera('a', { sizes: [] }))).toBeNull()
  })
  it('is what the operator chose, as far as the camera can', () => {
    expect(recordingVideoOf(all[0], { width: 1280, height: 720, fps: 60 })).toMatchObject({ cameraId: 'a', width: 1280, fps: 30 })
  })
  it('has the bitrate the operator chose, or leaves it to the phone', () => {
    const saved = { width: 1280, height: 720, fps: 30 }
    expect(recordingVideoOf(all[0]).bitrateBps).toBe(0)
    expect(recordingVideoOf(all[0], saved).bitrateBps).toBe(0)
    const rows = recordingRows(all, null, { a: { ...saved, bitrateBps: 8e6 } })
    expect(recordingRequest(rows, ['a', 'b'], '', 1).cameras.map((each) => each.video.bitrateBps)).toEqual([8e6, 0])
  })
})

describe('rows', () => {
  it('say in words what each camera does', () => {
    const cameras = [...all, camera('e', { disconnected: true })]
    const rows = rowsOf(cameras, entry('a', Phase.ON, { startedAtMs: 5n }), entry('b', Phase.ON, {}, true), entry('c', Phase.FAILED, { error: { code: ErrorCode.STORAGE_ERROR, message: 'Full.' } }))
    expect(rows.map((row) => row.word)).toEqual(['Recording', 'Waiting for camera', 'Failed', 'Off', 'Unplugged'])
    expect(rows.map((row) => row.active)).toEqual([true, true, false, false, false])
    expect(rows[0]).toMatchObject({ startedAtMs: 5, video: { width: 640 } })
    expect(rows[2]).toMatchObject({ error: 'Full.', video: { width: 1280 } })
    expect(recordingRows(all, null).every((row) => row.word === 'Off')).toBe(true)
  })
  it('sum up to one line', () => {
    const cameras = [...all, camera('e', { disconnected: true })]
    const on = [entry('a', Phase.ON, { startedAtMs: 9n }), entry('b', Phase.ON, { startedAtMs: 5n })]
    expect(recordingSummary(rowsOf(cameras, ...on))).toEqual({ tone: 'bad', text: 'Recording 2 of 4', startedAtMs: 5 })
    expect(recordingSummary(rowsOf(cameras, ...on, entry('e', Phase.ON, {}, true))).text).toBe('Recording 2 of 5')
    expect(recordingSummary(rowsOf([all[0]], on[0])).text).toBe('Recording')
    expect(recordingSummary(rowsOf(all, entry('a', Phase.STARTING)))).toMatchObject({ tone: 'warn', text: 'Recording starts…' })
    expect(recordingSummary(rowsOf(all, entry('a', Phase.STOPPING))).text).toBe('Saving the recording…')
    expect(recordingSummary(rowsOf(all, entry('a', Phase.OFF, {}, true))).text).toBe('Recording waits for a camera')
    expect(recordingSummary(rowsOf(all, entry('a', Phase.FAILED)))).toBeNull()
  })
})

describe('starting', () => {
  it('takes what the phone can still record', () => {
    expect(planRecording(rowsOf(all), 4)).toEqual({ cameraIds: ['a', 'b', 'c', 'd'], idle: 4, free: 4 })
    expect(planRecording(rowsOf(all), 2)).toEqual({ cameraIds: ['a', 'b'], idle: 4, free: 2 })
    expect(planRecording(rowsOf(all, entry('a', Phase.ON), entry('b', Phase.ON, {}, true)), 3)).toEqual({ cameraIds: ['c'], idle: 2, free: 1 })
    expect(planRecording(rowsOf(all, entry('a', Phase.ON)), 0).free).toBe(0)
    expect(planRecording(rowsOf([camera('a', { disconnected: true })]), 4).cameraIds).toEqual([])
  })
  it('begins with the cameras in the picture, and leaves out what cannot run beside them', () => {
    expect(planRecording(rowsOf(all), 1, { shown: ['b'] }).cameraIds).toEqual(['b'])
    expect(planRecording(rowsOf(all, entry('b', Phase.ON)), 1, { shown: ['b'] }).cameraIds).toEqual([])
    const fits = (ids) => !(ids.includes('a') && ids.includes('b'))
    expect(planRecording(rowsOf(all), 2, { fits }).cameraIds).toEqual(['a', 'c'])
    expect(planRecording(rowsOf(all.slice(0, 2), entry('b', Phase.ON)), 2, { fits })).toEqual({ cameraIds: [], idle: 1, free: 1 })
  })
  it('names each camera with its size, and sound for one', () => {
    const request = recordingRequest(rowsOf(all), ['a', 'c'], 'c', 1)
    expect(request.mode).toBe(1)
    expect(request.cameras.map(({ video: { cameraId, width }, audio }) => [cameraId, width, audio])).toEqual([['a', 1280, false], ['c', 1280, true]])
  })
  it('puts the sound where it was chosen, and follows the older choice', () => {
    expect(soundCameraOf(all, { recordAudio: false })).toBe('')
    expect(soundCameraOf(all, { recordAudio: true })).toBe('a')
    expect(soundCameraOf(all, { recordAudio: true, soundCamera: '' })).toBe('')
    expect(soundCameraOf(all, { recordAudio: false, soundCamera: 'c' })).toBe('c')
    expect(soundCameraOf(all, { recordAudio: false, soundCamera: 'gone' })).toBe('')
  })
})

describe('failures', () => {
  const error = { code: ErrorCode.CAMERA_ERROR, message: 'Broken.' }
  it('name the camera, or not on an older app', () => {
    expect(recordingErrors(all, { recording: { phase: Phase.FAILED, error }, cameraRecordings: [entry('b', Phase.FAILED, { error })] })).toEqual([{ text: 'Recording Cam b failed. Broken.', error: 'Broken.' }])
    expect(recordingErrors(all, { recording: { phase: Phase.FAILED, error }, cameraRecordings: [] })).toEqual([{ text: 'Recording failed. Broken.', error: 'Broken.' }])
    expect(recordingErrors(all, null)).toEqual([])
  })
})
