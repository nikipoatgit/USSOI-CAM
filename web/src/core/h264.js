const NAL_SPS = 7

/** WebCodecs codec string ("avc1.PPCCLL") from the SPS of an Annex-B access unit, or null. */
export function codecFromAnnexB(bytes) {
  for (let i = 0; i + 6 < bytes.length; i++) {
    const startCode = bytes[i] === 0 && bytes[i + 1] === 0 && bytes[i + 2] === 1
    if (startCode && (bytes[i + 3] & 0x1f) === NAL_SPS) {
      return 'avc1.' + [bytes[i + 4], bytes[i + 5], bytes[i + 6]].map((b) => b.toString(16).padStart(2, '0')).join('')
    }
  }
  return null
}
