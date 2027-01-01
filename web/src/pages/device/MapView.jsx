import L from 'leaflet'
import { useEffect, useRef } from 'react'
import { DOT, createMap } from '../../ui/map.js'
import css from './Panel.module.css'

/**
 * A map centred on the phone, with a circle for the accuracy. It moves with each new location.
 *
 * @param {object} props
 * @param {number} props.latitude in degrees
 * @param {number} props.longitude in degrees
 * @param {number} [props.accuracyM] radius of the circle in metres
 * @param {object[]} props.areas the areas that events watch
 */
export default function MapView({ latitude, longitude, accuracyM = 0, areas }) {
  const element = useRef(null)
  const parts = useRef(null)

  useEffect(() => {
    const { map, remove } = createMap(element.current)
    const accuracy = L.circle([0, 0], { radius: 0, weight: 1, color: '#fff' }).addTo(map)
    const dot = L.circleMarker([0, 0], DOT).addTo(map)
    parts.current = { map, accuracy, dot }
    return remove
  }, [])

  useEffect(() => {
    const { map, accuracy, dot } = parts.current
    const position = [latitude, longitude]
    accuracy.setLatLng(position).setRadius(accuracyM)
    dot.setLatLng(position)
    map.setView(position)
  }, [latitude, longitude, accuracyM])

  useEffect(() => {
    const circles = areas.map((area) =>
      L.circle([area.latitude, area.longitude], { radius: area.radiusM, weight: 2, color: '#fff', dashArray: '4 6', fill: false }).addTo(parts.current.map),
    )
    return () => circles.forEach((circle) => circle.remove())
  }, [areas])

  return <div ref={element} className={css.map} />
}
