/** @file Readings that change like those of a real phone. All of them are made up. */

const START = Date.now()
/** The phone drives slowly around the Royal Observatory in Greenwich, a place that everybody knows. */
const CENTER = { latitude: 51.4779, longitude: -0.0015 }
const RADIUS_M = 120
const SPEED_MPS = 7
const METERS_PER_DEGREE = 111_320

const wave = (seconds, period, size) => Math.sin((seconds / period) * 2 * Math.PI) * size

/**
 * @param {object} now
 * @param {boolean} now.isHot
 * @param {boolean} now.isWeak whether the link is weak
 * @param {number} now.uploadBytesPerS
 * @param {number} now.sessionBytes
 * @returns {object} the fields of a proto `Telemetry`
 */
export function telemetryNow({ isHot, isWeak, uploadBytesPerS, sessionBytes }) {
  const nowMs = Date.now()
  const seconds = (nowMs - START) / 1000
  const angle = (seconds * SPEED_MPS) / RADIUS_M
  return {
    sentAtMs: BigInt(nowMs),
    batteryCurrentMa: Math.round((isHot ? -1450 : -640) + wave(seconds, 23, 60)),
    batteryPercent: Math.max(5, 87 - Math.floor(seconds / 240)),
    batteryTemperatureC: Math.round(((isHot ? 45.5 : 33.2) + wave(seconds, 90, 0.4)) * 10) / 10,
    thermalStatus: isHot ? 3 : 0,
    cellularSignalDbm: Math.round(-97 + wave(seconds, 41, 4)),
    wifiSignalDbm: Math.round((isWeak ? -84 : -52) + wave(seconds, 31, 3)),
    networkType: 'Wi-Fi',
    uploadBytesPerS: Math.round(uploadBytesPerS),
    downloadBytesPerS: Math.round(650 + wave(seconds, 17, 200)),
    sessionBytes: BigInt(Math.round(sessionBytes)),
    location: {
      latitude: CENTER.latitude + (Math.sin(angle) * RADIUS_M) / METERS_PER_DEGREE,
      longitude:
        CENTER.longitude + (Math.cos(angle) * RADIUS_M) / (METERS_PER_DEGREE * Math.cos((CENTER.latitude * Math.PI) / 180)),
      accuracyM: 4,
      speedMps: SPEED_MPS + wave(seconds, 13, 0.5),
      altitudeM: 46,
      fixAtMs: BigInt(nowMs),
    },
  }
}
