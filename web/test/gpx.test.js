import { expect, it } from 'vitest'
import { gpxOf } from '../src/core/gpx.js'
import { EMPTY_TRACK, addLocations } from '../src/core/locationTrack.js'

it('writes a track with its times, split where locations are missing', () => {
  const track = addLocations(EMPTY_TRACK, [
    [1000, 1000, 45.5, 9.1, 4, 10],
    [3000, 3000, 45.501, 9.1, 4, 10],
    [400_000, 400_000, 46, 0.00000001, 4, 10],
  ])
  const gpx = gpxOf('A<&"> phone', track)
  expect(gpx).toContain('<name>A&lt;&amp;"&gt; phone</name>')
  const parts = gpx.split('<trkseg>').slice(1)
  expect(parts.map((part) => part.match(/<trkpt /g).length)).toEqual([track.points.length - 1, 1])
  expect(parts[0]).toContain('<trkpt lat="45.5000000" lon="9.1000000"><time>1970-01-01T00:00:01.000Z</time></trkpt>')
  expect(parts[1]).toContain('lon="0.0000000"')
})

it('writes an empty track as a file without parts', () => {
  expect(gpxOf('x', EMPTY_TRACK)).toContain('<trk><name>x</name>\n</trk>')
})
