/** @file Saves what the video shows at the moment. */

import { saveBlob } from './saveFile.js'

const QUALITY = 0.95

/**
 * Saves the present picture as a JPEG file, in the size in which it was received.
 * @param {HTMLVideoElement | HTMLCanvasElement} source
 * @param {string} name of the file, without its ending
 * @returns {Promise<void>}
 * @throws {Error} when there is no picture yet
 */
export async function savePicture(source, name) {
  const canvas = document.createElement('canvas')
  canvas.width = source.videoWidth ?? source.width
  canvas.height = source.videoHeight ?? source.height
  if (!canvas.width || !canvas.height) throw new Error('There is no picture yet.')
  canvas.getContext('2d').drawImage(source, 0, 0)
  const blob = await new Promise((resolve) => canvas.toBlob(resolve, 'image/jpeg', QUALITY))
  if (!blob) throw new Error('The browser could not make the picture.')
  saveBlob(`${name}.jpg`, blob)
}

/**
 * A time for the name of a file, for example `2027-01-31_14-05-09`.
 * @param {Date} date
 * @returns {string} in the time zone of this browser
 */
export function fileTime(date) {
  const two = (n) => String(n).padStart(2, '0')
  return (
    [date.getFullYear(), two(date.getMonth() + 1), two(date.getDate())].join('-') +
    `_${[date.getHours(), date.getMinutes(), date.getSeconds()].map(two).join('-')}`
  )
}
