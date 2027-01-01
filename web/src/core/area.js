/** @file The circle that a phone should not leave. It is kept in this browser, and watched while the page is open. */

import { meters } from './locationTrack.js'

/** Sizes that are offered: the radius in metres. */
export const RADII = [100, 500, 1000, 5000, 20_000]

const storageKey = (deviceId) => `ussoi.v3.area.${deviceId}`

/** A distance for people, for example `320 m` or `1.4 km`. */
export const distanceText = (m) => (m < 1000 ? `${Math.round(m)} m` : `${Number((m / 1000).toFixed(1))} km`)

/**
 * The saved circle of one phone.
 * @param {string} deviceId
 * @returns {{latitude: number, longitude: number, radiusM: number} | null} null when there is none, or it is unreadable
 */
export function loadArea(deviceId) {
  try {
    const area = JSON.parse(localStorage.getItem(storageKey(deviceId)))
    return [area.latitude, area.longitude, area.radiusM].every(Number.isFinite) ? area : null
  } catch {
    return null
  }
}

/**
 * Keeps the circle of one phone.
 * @param {string} deviceId
 * @param {{latitude: number, longitude: number, radiusM: number} | null} area null removes it
 */
export function saveArea(deviceId, area) {
  try {
    if (area) localStorage.setItem(storageKey(deviceId), JSON.stringify(area))
    else localStorage.removeItem(storageKey(deviceId))
  } catch {
    // Storage may be full or blocked; the circle then lasts until the page is closed.
  }
}

/**
 * How far the phone is outside of its circle. What the accuracy of the location can explain does not count.
 * @param {{latitude: number, longitude: number, radiusM: number} | null} area
 * @param {{latitude: number, longitude: number, accuracyM?: number}} [location]
 * @returns {number} metres beyond the edge, 0 when it is inside or not known
 */
export function metersOutside(area, location) {
  if (!area || !location) return 0
  const beyond = meters(area, location) - area.radiusM
  return beyond > (location.accuracyM ?? 0) ? beyond : 0
}
