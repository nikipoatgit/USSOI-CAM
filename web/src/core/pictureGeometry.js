/** @file Where the tiles of the phone's picture are on the page, with the black bars around it and its rotation. */

/**
 * Where a picture is inside its box, as `object-fit: contain` draws it.
 * @param {{width: number, height: number}} box the element on the page
 * @param {{width: number, height: number}} video the size the phone sends
 * @param {number} [rotation] 0, 90, 180 or 270 degrees clockwise, already done by the phone
 * @returns {{left: number, top: number, width: number, height: number} | null} in pixels of the box, null as long as
 *   one of them has no size
 */
export function pictureRect(box, video, rotation = 0) {
  const { width, height } = turnedSize(video, rotation)
  if (!(box.width > 0 && box.height > 0 && width > 0 && height > 0)) return null
  const scale = Math.min(box.width / width, box.height / height)
  const shown = { width: width * scale, height: height * scale }
  return { left: (box.width - shown.width) / 2, top: (box.height - shown.height) / 2, ...shown }
}

/** The size of a picture after turning it. */
const turnedSize = ({ width, height }, rotation) => (rotation % 180 ? { width: height, height: width } : { width, height })

/**
 * The tiles as parts of the turned picture, from 0 to 1, so that they fit it at any size on the page.
 * @param {{cameraId: string, x: number, y: number, width: number, height: number}[]} tiles from `StreamState`, before
 *   the rotation
 * @param {{width: number, height: number}} video the size of the picture before the rotation
 * @param {number} [rotation] 0, 90, 180 or 270 degrees clockwise
 * @returns {{cameraId: string, left: number, top: number, width: number, height: number}[]} in the same order
 */
export function placeTiles(tiles, video, rotation = 0) {
  if (!(video?.width > 0 && video?.height > 0)) return []
  return tiles.map(({ cameraId, x, y, width, height }) => {
    const [left, top, w, h] = [x / video.width, y / video.height, width / video.width, height / video.height]
    switch (((rotation % 360) + 360) % 360) {
      case 90:
        return { cameraId, left: 1 - top - h, top: left, width: h, height: w }
      case 180:
        return { cameraId, left: 1 - left - w, top: 1 - top - h, width: w, height: h }
      case 270:
        return { cameraId, left: top, top: 1 - left - w, width: h, height: w }
      default:
        return { cameraId, left, top, width: w, height: h }
    }
  })
}

/** How far a finger or the mouse moves before a press becomes a drag, in pixels. */
const DRAG_FROM_PX = 8

/**
 * What a pointer does that was pressed on a tile.
 * @param {{cameraId: string, x: number, y: number, dragging: boolean}} press where it began. Once it was a drag it
 *   stays one, also back at the start
 * @param {{x: number, y: number}} pointer where it is now, measured from the same corner as `press`
 * @param {{left: number, top: number, width: number, height: number}} picture its place from that corner
 * @param {object[]} placed from placeTiles()
 * @returns {{cameraId: string, over: ?string, x: number, y: number} | null} null while it is no drag. `over` is the
 *   other camera under the pointer, `x` and `y` count from the corner of the picture
 */
export function dragOf(press, pointer, picture, placed) {
  if (!press.dragging && Math.hypot(pointer.x - press.x, pointer.y - press.y) < DRAG_FROM_PX) return null
  const [x, y] = [pointer.x - picture.left, pointer.y - picture.top]
  const over = cameraAt(placed, x / picture.width, y / picture.height)
  return { cameraId: press.cameraId, over: over === press.cameraId ? null : over, x, y }
}

/**
 * The camera under a point.
 * @param {object[]} placed from placeTiles()
 * @param {number} x from 0 to 1, from the left of the picture
 * @param {number} y from 0 to 1, from its top
 * @returns {string | null} its id, or null beside the tiles
 */
export function cameraAt(placed, x, y) {
  const hit = placed.find((tile) => x >= tile.left && x < tile.left + tile.width && y >= tile.top && y < tile.top + tile.height)
  return hit?.cameraId ?? null
}
