import L from 'leaflet'
import { useEffect, useRef } from 'react'
import { DOT, createMap } from '../../ui/map.js'
import css from './Panel.module.css'

export default function MapView({ latitude, longitude, accuracyM = 0 }) {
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

  return <div ref={element} className={css.map} />
}
