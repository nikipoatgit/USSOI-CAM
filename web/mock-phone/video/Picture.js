import { drawDisconnected, drawScene, sceneOf } from './scenes.js'

/** @typedef {{cameraId: string, x: number, y: number, width: number, height: number, fps: number,
 *   connected: boolean}} Tile the place of a camera in the picture, and how many pictures a second it gets */

const even = (value) => Math.max(2, Math.round(value / 2) * 2)

/** The CPU draws, because the pictures go to encoders that need them there. */
const CONTEXT = { alpha: false, willReadFrequently: true }

/** One camera in its place. It has a canvas of its own, so that it can be drawn less often than the whole picture. */
class Place {
  #tile
  #surface
  #g
  #share // pictures of this camera for each picture of the whole
  #isNew = true

  constructor(tile, pictureFps) {
    const { width, height } = sceneOf(tile.cameraId)
    const scale = Math.min(tile.width / width, tile.height / height)
    this.#surface = new OffscreenCanvas(even(width * scale), even(height * scale))
    this.#g = this.#surface.getContext('2d', CONTEXT)
    this.#share = Math.min(1, tile.fps / pictureFps)
    this.#tile = tile
  }

  /** Draws the camera again if it is due, and puts it into the picture, with black beside it. */
  draw(target, tick, camera) {
    const isDue = Math.floor(tick * this.#share) !== Math.floor((tick - 1) * this.#share)
    if (!isDue && !this.#isNew) return
    this.#isNew = false
    const { cameraId, x, y, width, height, connected } = this.#tile
    if (connected) drawScene(this.#g, cameraId, (performance.now() - camera.openedMs) / 1000, ++camera.frames)
    else drawDisconnected(this.#g, cameraId)
    target.drawImage(
      this.#surface,
      x + Math.floor((width - this.#surface.width) / 2),
      y + Math.floor((height - this.#surface.height) / 2),
    )
  }
}

/** Joins the cameras into one picture and draws it at a steady rate. The size of the picture stays. */
export class Picture {
  #canvas
  #g
  #width
  #height
  #fps
  #onFrame
  #tiles
  #places = []
  #cameras = new Map() // camera id to when it was opened and how many pictures it gave
  #rotation = 0
  #tick = 0
  #nextMs = performance.now()
  #timer = null

  /**
   * Starts to draw at once.
   * @param {object} options
   * @param {HTMLCanvasElement} options.canvas shows the picture. Its size changes when the picture is turned
   * @param {number} options.width
   * @param {number} options.height
   * @param {number} options.fps
   * @param {Tile[]} options.tiles
   * @param {() => void} options.onFrame called after each new picture
   */
  constructor({ canvas, width, height, fps, tiles, onFrame }) {
    this.#canvas = canvas
    this.#g = canvas.getContext('2d', CONTEXT)
    this.#width = width
    this.#height = height
    this.#fps = fps
    this.#onFrame = onFrame
    this.#tiles = tiles
    this.setRotation(0)
    this.#timer = setTimeout(() => this.#draw())
  }

  /**
   * Changes cameras and places from the next picture on.
   * @param {Tile[]} tiles
   */
  setTiles(tiles) {
    this.#tiles = tiles
    this.#places = tiles.map((tile) => new Place(tile, this.#fps))
    for (const { cameraId } of tiles) {
      if (!this.#cameras.has(cameraId)) this.#cameras.set(cameraId, { openedMs: performance.now(), frames: 0 })
    }
    this.#clear()
  }

  /** @param {number} degrees clockwise: 0, 90, 180 or 270 */
  setRotation(degrees) {
    this.#rotation = degrees
    const isTurned = degrees % 180 !== 0
    this.#canvas.width = isTurned ? this.#height : this.#width
    this.#canvas.height = isTurned ? this.#width : this.#height
    this.setTiles(this.#tiles)
  }

  close() {
    clearTimeout(this.#timer)
  }

  /** Makes everything black and sets the rotation for all that is drawn later. */
  #clear() {
    const { width, height } = this.#canvas
    this.#g.setTransform(1, 0, 0, 1, 0, 0)
    this.#g.fillStyle = '#000000'
    this.#g.fillRect(0, 0, width, height)
    this.#g.translate(width / 2, height / 2)
    this.#g.rotate((this.#rotation * Math.PI) / 180)
    this.#g.translate(-this.#width / 2, -this.#height / 2)
  }

  #draw() {
    this.#tick++
    this.#places.forEach((place, i) => place.draw(this.#g, this.#tick, this.#cameras.get(this.#tiles[i].cameraId)))
    this.#onFrame()
    this.#nextMs = Math.max(this.#nextMs + 1000 / this.#fps, performance.now())
    this.#timer = setTimeout(() => this.#draw(), this.#nextMs - performance.now())
  }
}
