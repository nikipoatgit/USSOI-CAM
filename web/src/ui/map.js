import L from 'leaflet'
import 'leaflet/dist/leaflet.css'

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

/** A map with a choice of tiles that follows the size of its element. `remove` ends it. */
export function createMap(element, options) {
  const map = L.map(element, options).setView([0, 0], 17)
  const layers = Object.fromEntries(Object.entries(LAYERS).map(([name, make]) => [name, make()]))
  layers.Satellite.addTo(map)
  L.control.layers(layers).addTo(map)
  const resized = new ResizeObserver(() => map.invalidateSize())
  resized.observe(element)
  return {
    map,
    remove() {
      resized.disconnect()
      map.remove()
    },
  }
}

export const DOT = { radius: 6, weight: 2, color: '#151515', fillColor: '#fff', fillOpacity: 1 }
