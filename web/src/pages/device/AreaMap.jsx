import L from 'leaflet'
import { useEffect, useEffectEvent, useRef } from 'react'
import { DOT, createMap } from '../../ui/map.js'
import css from './Events.module.css'

/**
 * A map to choose an area: a press moves its middle. Names of places and roads show, to find the area. It shows the phone too, if it has a location.
 *
 * @param {object} props
 * @param {?{latitude: number, longitude: number, radiusM: number}} props.area
 * @param {?{latitude: number, longitude: number}} props.location where the phone is
 * @param {function({latitude: number, longitude: number}): void} props.onPick
 */
export default function AreaMap({ area, location, onPick }) {
  const element = useRef(null)
  const mapRef = useRef(null)
  const pick = useEffectEvent(onPick)
  const { latitude, longitude, radiusM } = area ?? {}

  useEffect(() => {
    const { map, remove } = createMap(element.current)
    map.setView([20, 0], 2)
    map.on('click', ({ latlng }) => {
      const { lat, lng } = latlng.wrap()
      pick({ latitude: lat, longitude: lng })
    })
    mapRef.current = map
    return remove
  }, [])

  useEffect(() => {
    if (latitude === undefined) return undefined
    const circle = L.circle([latitude, longitude], { radius: radiusM, weight: 2, color: '#fff', fillOpacity: 0.1 }).addTo(mapRef.current)
    mapRef.current.fitBounds(circle.getBounds(), { padding: [20, 20] })
    return () => circle.remove()
  }, [latitude, longitude, radiusM])

  useEffect(() => {
    if (!location) return undefined
    const dot = L.circleMarker([location.latitude, location.longitude], DOT).addTo(mapRef.current)
    return () => dot.remove()
  }, [location])

  return <div ref={element} className={css.map} />
}
