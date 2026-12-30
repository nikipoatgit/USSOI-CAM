/** @file The cameras of the mock phone: what they can do, and which ones are plugged in. */

import { create } from '@bufbuild/protobuf'
import { Camera_Kind, CameraSchema, ErrorCode } from '../src/gen/ussoi/v1/ussoi_pb.js'
import { Refusal } from './refusal.js'

const size = (width, height, ...fps) => ({ width, height, fps })

/** The first size of each camera has its native shape. `video/scenes.js` has a scene for each id. */
const CAMERAS = [
  {
    cameraId: '0',
    label: 'Back',
    kind: Camera_Kind.BUILT_IN,
    sizes: [size(1920, 1080, 30, 60), size(1280, 720, 30, 60), size(640, 480, 30)],
    highSpeedSizes: [size(1280, 720, 120)],
  },
  { cameraId: 'usb-1', label: 'USB 1', kind: Camera_Kind.USB, sizes: [size(1280, 960, 30), size(640, 480, 15, 30)] },
  {
    cameraId: 'usb-2',
    label: 'USB 2',
    kind: Camera_Kind.USB,
    sizes: [size(1920, 1080, 30), size(1280, 720, 30), size(640, 360, 30)],
  },
  { cameraId: 'usb-3', label: 'USB 3', kind: Camera_Kind.USB, sizes: [size(1280, 800, 30), size(640, 400, 30)] },
]

const offers = (sizes = [], { width, height, fps }) =>
  sizes.some((s) => s.width === width && s.height === height && s.fps.includes(fps))

/** The four cameras. The built-in one is always there, the others can be unplugged and plugged in again. */
export class Cameras {
  #unplugged = new Set()

  /** All cameras for `DeviceState.camera_list`, with `disconnected` for the unplugged ones. */
  list() {
    return CAMERAS.map((camera) => create(CameraSchema, { ...camera, disconnected: this.#unplugged.has(camera.cameraId) }))
  }

  /** Those that are there now, for `DeviceHello`. */
  connected() {
    return this.list().filter((camera) => !camera.disconnected)
  }

  /** @returns {object | undefined} what the camera can do, with the fields of the proto `Camera` */
  find(cameraId) {
    return CAMERAS.find((camera) => camera.cameraId === cameraId)
  }

  isConnected(cameraId) {
    return !!this.find(cameraId) && !this.#unplugged.has(cameraId)
  }

  /**
   * Plugs a USB camera in or out.
   * @returns {boolean} false when nothing changed, also for an unknown or built-in camera
   */
  setPlugged(cameraId, plugged) {
    if (this.find(cameraId)?.kind !== Camera_Kind.USB || plugged === this.isConnected(cameraId)) return false
    if (plugged) this.#unplugged.delete(cameraId)
    else this.#unplugged.add(cameraId)
    return true
  }

  /** Whether the camera has this size and rate only as a high-speed one. */
  isHighSpeed(video) {
    const camera = this.find(video.cameraId)
    return !!camera && !offers(camera.sizes, video) && offers(camera.highSpeedSizes, video)
  }

  /**
   * @param {object} video a proto `VideoConfig`
   * @throws {Refusal} when its camera does not have this size and rate
   */
  requireSupport(video) {
    const camera = this.find(video.cameraId)
    if (camera && (offers(camera.sizes, video) || offers(camera.highSpeedSizes, video))) return
    throw new Refusal(
      ErrorCode.UNSUPPORTED,
      `This camera cannot do ${video.width}x${video.height} at ${video.fps} fps.`,
    )
  }
}
