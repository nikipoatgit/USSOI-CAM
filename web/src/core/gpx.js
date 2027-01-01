/** @file A track as a GPX file, which other map apps can open. */

const ESCAPES = { '&': '&amp;', '<': '&lt;', '>': '&gt;' }
/** Numbers in XML must not be written like 1e-7. Seven decimals are about a centimetre. */
const degrees = (value) => value.toFixed(7)

/**
 * Writes the way of a phone as GPX 1.1. Times without locations split it, so that no map draws a line across them.
 * @param {string} name what other apps call the track
 * @param {{points: object[]}} track as made by addLocations()
 * @returns {string} the text of the file
 */
export function gpxOf(name, { points }) {
  const parts = []
  for (const point of points) {
    if (!parts.length || point.gap) parts.push([])
    const time = new Date(point.at).toISOString()
    parts.at(-1).push(`<trkpt lat="${degrees(point.latitude)}" lon="${degrees(point.longitude)}"><time>${time}</time></trkpt>\n`)
  }
  const title = name.replace(/[&<>]/g, (sign) => ESCAPES[sign])
  return (
    '<?xml version="1.0" encoding="UTF-8"?>\n<gpx version="1.1" creator="USSOI" xmlns="http://www.topografix.com/GPX/1/1">\n' +
    `<trk><name>${title}</name>\n${parts.map((lines) => `<trkseg>\n${lines.join('')}</trkseg>\n`).join('')}</trk>\n</gpx>\n`
  )
}
