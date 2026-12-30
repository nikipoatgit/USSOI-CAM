/** @file Default bitrates and their limits, the same as in the phone app. */

import { ErrorCode } from '../src/gen/ussoi/v1/ussoi_pb.js'
import { Refusal } from './refusal.js'

const MIN = 100_000
const MAX = 200_000_000

/** From the pixel rate. Frames above 30 fps count half, because they differ less. */
function rate({ width, height, fps }, bitsPerPixel, ceiling) {
  const effectiveFps = fps <= 30 ? fps : 30 + (fps - 30) / 2
  const rounded = Math.round((width * height * effectiveFps * bitsPerPixel) / 100_000) * 100_000
  return Math.max(500_000, Math.min(ceiling, rounded))
}

/** The video of a stream, with a bitrate also when the request left it to the phone. */
export const withStreamDefault = (video) => ({ ...video, bitrateBps: video.bitrateBps || rate(video, 0.08, 25_000_000) })

/** The same for a recording, which gets more because no network limits it. */
export const withRecordingDefault = (video) => ({ ...video, bitrateBps: video.bitrateBps || rate(video, 0.2, 100_000_000) })

/** @throws {Refusal} when a bitrate is out of range. 0 asks for the default and is allowed */
export function requireBitrate(bitrateBps) {
  if (bitrateBps === 0 || (bitrateBps >= MIN && bitrateBps <= MAX)) return
  throw new Refusal(ErrorCode.INVALID_ARGUMENT, 'Bitrate must be between 100 kbit/s and 200 Mbit/s.')
}
