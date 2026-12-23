import L from 'leaflet'
import 'leaflet/dist/leaflet.css'
import { useEffect, useRef } from 'react'
import css from './Panel.module.css'

const LAYERS = {
  Satellite: () =>
    L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}', {
      maxZoom: 19,
      attribution: 'Tiles &copy; Esri',
    }),
  Street: () =>
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: '&copy; OpenStreetMap contributors',
      referrerPolicy: 'origin', // OpenStreetMap refuses requests without a referrer, and the server's pages send none
    }),
}

export default function MapView({ latitude, longitude, accuracyM = 0 }) {
  const element = useRef(null)
  const parts = useRef(null)

  useEffect(() => {
    const map = L.map(element.current).setView([0, 0], 17)
    const layers = Object.fromEntries(Object.entries(LAYERS).map(([name, make]) => [name, make()]))
    layers.Satellite.addTo(map)
    L.control.layers(layers).addTo(map)
    const accuracy = L.circle([0, 0], { radius: 0, weight: 1, color: '#fff' }).addTo(map)
    const dot = L.circleMarker([0, 0], { radius: 6, weight: 2, color: '#151515', fillColor: '#fff', fillOpacity: 1 }).addTo(map)
    parts.current = { map, accuracy, dot }
    const resized = new ResizeObserver(() => map.invalidateSize())
    resized.observe(element.current)
    return () => {
      resized.disconnect()
      map.remove()
    }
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
