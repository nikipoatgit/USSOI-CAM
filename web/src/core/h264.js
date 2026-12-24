/** @file Reads what WebCodecs must know from an H.264 stream. */

/** NAL unit type of a sequence parameter set, which holds profile and level. */
const NAL_SPS = 7

/**
 * Finds the codec of a video in the SPS of a keyframe.
 * @param {Uint8Array} bytes one Annex-B access unit
 * @returns {string | null} WebCodecs codec string ("avc1.PPCCLL"), or null when there is no SPS
 */
export function codecFromAnnexB(bytes) {
  for (let i = 0; i + 6 < bytes.length; i++) {
    const startCode = bytes[i] === 0 && bytes[i + 1] === 0 && bytes[i + 2] === 1
    if (startCode && (bytes[i + 3] & 0x1f) === NAL_SPS) {
      return 'avc1.' + [bytes[i + 4], bytes[i + 5], bytes[i + 6]].map((b) => b.toString(16).padStart(2, '0')).join('')
    }
  }
  return null
}
