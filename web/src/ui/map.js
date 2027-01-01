import L from 'leaflet'
import 'leaflet/dist/leaflet.css'

/** Tiles of Esri, by the name of their service. */
const esri = (service) =>
  L.tileLayer(`https://server.arcgisonline.com/ArcGIS/rest/services/${service}/MapServer/tile/{z}/{y}/{x}`, {
    maxZoom: 19,
    attribution: 'Tiles &copy; Esri',
  })

/** The tiles to choose from. Each entry makes a new layer, because a Leaflet layer belongs to one map. */
const LAYERS = {
  // Roads and names have a clear background and lie on top of the satellite images.
  Hybrid: () => L.layerGroup([esri('World_Imagery'), esri('Reference/World_Transportation'), esri('Reference/World_Boundaries_and_Places')]),
  Satellite: () => esri('World_Imagery'),
  Street: () =>
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: '&copy; OpenStreetMap contributors',
      referrerPolicy: 'origin', // OpenStreetMap refuses requests without a referrer, and the server's pages send none
    }),
}

/**
 * Makes a map with a choice of tiles that follows the size of its element. Hybrid shows first.
 *
 * @param {HTMLElement} element an empty element with a size
 * @param {object} [options] Leaflet map options
 * @returns {{map: L.Map, remove: function(): void}} call `remove` once to end the map
 */
export function createMap(element, options) {
  const map = L.map(element, options).setView([0, 0], 17)
  const layers = Object.fromEntries(Object.entries(LAYERS).map(([name, make]) => [name, make()]))
  layers.Hybrid.addTo(map)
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

/** A Leaflet layer that draws a proto `EventArea`: a circle, or a polygon when it has corners. */
export const areaLayer = ({ latitude, longitude, radiusM, corners }, style) =>
  corners?.length
    ? L.polygon(corners.map((corner) => [corner.latitude, corner.longitude]), style)
    : L.circle([latitude, longitude], { ...style, radius: radiusM })

/** Leaflet style of the marker that shows where the phone is. */
export const DOT = { radius: 6, weight: 2, color: '#151515', fillColor: '#fff', fillOpacity: 1 }
