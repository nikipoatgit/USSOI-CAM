import { expect, it } from 'vitest'
import { adjustableCamera } from '../src/core/cameraSettings.js'
import { fileTime } from '../src/core/picture.js'

const CAMERAS = [
  { cameraId: '0', hasLight: true, maxZoom: 4 },
  { cameraId: '1', hasLight: false, maxZoom: 1 },
]
const state = (cameraIds, cameraSettings = []) => ({ stream: { view: { cameraIds } }, cameraSettings })

it('offers light and zoom of the only camera in the picture', () => {
  expect(adjustableCamera(CAMERAS, state(['0']))).toEqual({ cameraId: '0', hasLight: true, light: false, zooms: [1, 1.5, 2, 3, 4], zoom: 1 })
  expect(adjustableCamera(CAMERAS, state(['0'], [{ cameraId: '0', light: true, zoom: 2.5 }]))).toMatchObject({ light: true, zooms: [1, 1.5, 2, 2.5, 3, 4], zoom: 2.5 })
  expect(adjustableCamera(CAMERAS, { stream: { video: { cameraId: '0' } }, cameraSettings: [] })?.cameraId).toBe('0')
})

it('offers nothing when the camera can do neither, or several are shown', () => {
  expect(adjustableCamera(CAMERAS, state(['1']))).toBeNull()
  expect(adjustableCamera(CAMERAS, state(['0', '1']))).toBeNull()
  expect(adjustableCamera([{ cameraId: '0', hasLight: false, maxZoom: 0 }], state(['0']))).toBeNull() // an older app
  expect(adjustableCamera(CAMERAS, null)).toBeNull()
})

it('names files by time', () => {
  expect(fileTime(new Date(2027, 0, 3, 4, 5, 6))).toBe('2027-01-03_04-05-06')
})
