import L from 'leaflet'
import { useEffect, useEffectEvent, useRef } from 'react'
import { moveCorner } from '../../core/area.js'
import { DOT, areaLayer, createMap } from '../../ui/map.js'
import css from './Events.module.css'

const STYLE = { weight: 2, color: '#fff', fillOpacity: 0.1 }
/** A dot in a larger field, so that a finger can take it. */
const CORNER = L.divIcon({ className: css.corner, iconSize: [36, 36] })

const placeOf = (latlng) => {
  const { lat, lng } = latlng.wrap()
  return { latitude: lat, longitude: lng }
}

/**
 * A map to choose an area: a press moves its middle, and the corners of a fence can be dragged. Names of places and
 * roads show, to find the area. It shows the phone too, if it has a location.
 *
 * @param {object} props
 * @param {?object} props.area a proto `EventArea`
 * @param {?{latitude: number, longitude: number}} props.location where the phone is
 * @param {function({latitude: number, longitude: number}): void} props.onPick
 * @param {function(object): void} props.onChange gets the area after a corner was dragged
 */
export default function AreaMap({ area, location, onPick, onChange }) {
  const element = useRef(null)
  const mapRef = useRef(null)
  const dragged = useRef(null) // the area that came from a drag. The map stays where it is then
  const pick = useEffectEvent(onPick)
  const change = useEffectEvent(onChange)

  useEffect(() => {
    const { map, remove } = createMap(element.current)
    map.setView([20, 0], 2)
    map.on('click', ({ latlng }) => pick(placeOf(latlng)))
    mapRef.current = map
    return remove
  }, [])

  useEffect(() => {
    if (!area) return undefined
    const map = mapRef.current
    const shape = areaLayer(area, STYLE).addTo(map)
    const handles = (area.corners ?? []).map(({ latitude, longitude }, index) => {
      const handle = L.marker([latitude, longitude], { icon: CORNER, draggable: true, keyboard: false }).addTo(map)
      const moved = () => moveCorner(area, index, placeOf(handle.getLatLng()))
      handle.on('drag', () => shape.setLatLngs(moved().corners.map((corner) => [corner.latitude, corner.longitude])))
      handle.on('dragend', () => {
        dragged.current = moved()
        change(dragged.current)
      })
      return handle
    })
    if (area !== dragged.current) map.fitBounds(shape.getBounds(), { padding: [20, 20], animate: false }) // Leaflet fails when a map goes away while it zooms
    return () => [shape, ...handles].forEach((layer) => layer.remove())
  }, [area])

  useEffect(() => {
    if (!location) return undefined
    const dot = L.circleMarker([location.latitude, location.longitude], DOT).addTo(mapRef.current)
    return () => dot.remove()
  }, [location])

  return <div ref={element} className={css.map} />
}
