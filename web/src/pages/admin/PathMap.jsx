import L from 'leaflet'
import { useEffect, useRef } from 'react'
import { SPEEDS, pathLines, placeAt } from '../../core/track.js'
import { DOT, createMap } from '../../ui/map.js'
import css from './Logs.module.css'

const REDRAW_MS = 100

/** The way from one time to another, with the phone at its end. The map follows the phone until someone moves it. */
export default function PathMap({ track, from, to, playing, following, onMoved }) {
  const element = useRef(null)
  const parts = useRef(null)

  useEffect(() => {
    const { map, remove } = createMap(element.current, { preferCanvas: true })
    const line = (options) => L.polyline([], { interactive: false, ...options }).addTo(map)
    const edge = line({ color: '#151515', weight: 7, opacity: 0.7 }) // keeps every colour visible on every map
    const gaps = line({ color: '#bbb', weight: 2, dashArray: '4 8' })
    const levels = SPEEDS.map(({ color }) => line({ color, weight: 4 }))
    const dot = L.circleMarker([0, 0], { ...DOT, radius: 8, interactive: false }).addTo(map)
    parts.current = { map, edge, gaps, levels, dot, fitted: false, drawnAt: 0 }
    return remove
  }, [])

  useEffect(() => {
    const { map } = parts.current
    map.on('dragstart', onMoved)
    return () => map.off('dragstart', onMoved)
  }, [onMoved])

  useEffect(() => {
    const shown = parts.current
    const place = placeAt(track, to)
    const position = [place.latitude, place.longitude]
    shown.dot.setLatLng(position).setStyle({ fillOpacity: place.lost ? 0.3 : 1 })
    if (!shown.fitted) {
      shown.fitted = true
      shown.map.fitBounds(track.points.map(({ latitude, longitude }) => [latitude, longitude]), { maxZoom: 17, padding: [30, 30], animate: false })
    } else if (following) {
      shown.map.panInside(position, { padding: [60, 60], animate: false })
    }
    const now = performance.now()
    if (playing && now - shown.drawnAt < REDRAW_MS) return
    shown.drawnAt = now
    const { levels, gaps } = pathLines(track, from, to)
    shown.edge.setLatLngs(levels.flat())
    shown.gaps.setLatLngs(gaps)
    levels.forEach((lines, i) => shown.levels[i].setLatLngs(lines))
  }, [track, from, to, playing, following])

  return <div ref={element} className={css.map} />
}
