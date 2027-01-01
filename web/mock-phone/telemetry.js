/** @file Readings that change like those of a real phone. All of them are made up. */

import { Drive } from './Drive.js'

const START = Date.now()
const drive = new Drive()
let drivenUntilMs = START

const wave = (seconds, period, size) => Math.sin((seconds / period) * 2 * Math.PI) * size

/**
 * The readings of this moment. Each call drives on by the time since the last one.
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
  const place = drive.advance((nowMs - drivenUntilMs) / 1000)
  drivenUntilMs = nowMs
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
      ...place,
      accuracyM: 4,
      altitudeM: 46,
      fixAtMs: BigInt(nowMs),
    },
  }
}
