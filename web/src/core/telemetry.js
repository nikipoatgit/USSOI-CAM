/** @file Telemetry of the phone in words. */

import { bytes } from './format.js'

/** Android's thermal status, by its number. */
const THERMAL = ['normal', 'light', 'moderate', 'severe', 'critical', 'emergency', 'shutdown']
const has = (value) => value !== undefined

/**
 * Turns telemetry into rows for the page. `key` rows are always in view, and so is every alert.
 * Unknown values are left out rather than shown as zero.
 * @param {object} t a proto `Telemetry`
 * @returns {{label: string, value: string, key?: boolean, alert?: boolean}[]}
 */
export function telemetryRows(t) {
  const { location } = t
  const wifi = t.networkType === 'Wi-Fi'
  const dbm = wifi ? t.wifiSignalDbm : t.cellularSignalDbm
  const low = t.batteryPercent <= 20
  const hot = t.batteryTemperatureC >= 45
  return [
    has(t.batteryPercent) && { label: 'Battery', value: `${t.batteryPercent}%${low ? ', low' : ''}`, key: true, alert: low },
    (t.networkType || has(dbm)) && {
      label: 'Signal',
      value: [t.networkType, has(dbm) && `${dbm} dBm`].filter(Boolean).join(' '),
      key: true,
    },
    has(location?.speedMps) && { label: 'Speed', value: `${location.speedMps.toFixed(1)} m/s`, key: true },
    has(location?.altitudeM) && { label: 'Altitude', value: `${location.altitudeM.toFixed(0)} m`, key: true },
    !location && { label: 'GPS', value: 'no fix' },
    has(t.batteryTemperatureC) && { label: 'Battery temperature', value: `${t.batteryTemperatureC.toFixed(1)} °C${hot ? ', hot' : ''}`, alert: hot },
    has(t.thermalStatus) && { label: 'Phone heat', value: THERMAL[t.thermalStatus] ?? String(t.thermalStatus), alert: t.thermalStatus >= 3 },
    has(t.batteryCurrentMa) && { label: 'Battery current', value: `${t.batteryCurrentMa} mA` },
    wifi && has(t.cellularSignalDbm) && { label: 'Mobile signal', value: `${t.cellularSignalDbm} dBm` },
    !wifi && has(t.wifiSignalDbm) && { label: 'Wi-Fi signal', value: `${t.wifiSignalDbm} dBm` },
    { label: 'Upload', value: `${bytes(t.uploadBytesPerS)}/s` },
    { label: 'Download', value: `${bytes(t.downloadBytesPerS)}/s` },
    { label: 'Data used', value: bytes(t.sessionBytes) },
  ].filter(Boolean)
}
