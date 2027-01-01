/** @file Logs on the admin pages: days, names, CSV files and the lines of a graph. */

const DAY_PART = { hour: '2-digit', minute: '2-digit', hour12: false }

/**
 * A day as in a date field: 2026-01-31, in the time zone of this computer.
 * @param {Date} date
 * @returns {string}
 */
export function dayOf(date) {
  return [date.getFullYear(), String(date.getMonth() + 1).padStart(2, '0'), String(date.getDate()).padStart(2, '0')].join('-')
}

/**
 * From the start of one day to the end of another.
 * @param {string} first like the result of dayOf()
 * @param {string} last
 * @returns {{from: number, to: number} | null} epoch milliseconds, `to` not included. Null if they are not days in this
 *   order
 */
export function spanOf(first, last) {
  const from = new Date(`${first}T00:00`)
  const to = new Date(`${last}T00:00`)
  to.setDate(to.getDate() + 1) // not 24 h, because of summer time
  return to > from ? { from: from.getTime(), to: to.getTime() } : null
}

/** Hours and minutes in 24 hours, from epoch milliseconds. */
export const timeOfDay = (at) => new Date(at).toLocaleTimeString([], DAY_PART)

/** The commands in the log of the server, in words. */
const COMMANDS = {
  start_stream: 'Start video',
  show_video: 'Ask page for video',
  stop_stream: 'Stop video',
  update_stream: 'Change video',
  start_recording: 'Start recording',
  stop_recording: 'Stop recording',
  adjust_camera: 'Light or zoom',
  start_tunnel: 'Open tunnel',
  open_picture: 'Take picture',
  stop_tunnel: 'Close tunnel',
  save_event_rule: 'Save event',
  remove_event_rule: 'Remove event',
  set_alarm: 'SOS',
  open_shell: 'Open shell',
  shell: 'Shell',
}
/** A command in words, or its own name when it is not known here. */
export const commandName = (command) => COMMANDS[command] ?? command

/** An entry of the activity log as one line. The server writes all but commands as words already. */
export function activityText({ component, message, detail }) {
  if (component === 'request') return [commandName(message), detail].filter(Boolean).join(': ')
  return message.charAt(0).toUpperCase() + message.slice(1)
}

/**
 * The result of a command in words. A command without a result got no answer that the server saw. What was typed in a
 * shell is only sent.
 */
export const resultText = (result) => ({ ok: 'OK', sent: 'Sent' })[result] ?? (result || 'No answer')
/** Whether a result needs attention. A missing answer counts as a failure too. */
export const isFailure = (result) => result !== 'ok' && result !== 'sent'

/** Fields of a telemetry reading in the CSV file, after the time. The names say the unit. */
export const TELEMETRY_COLUMNS = [
  'batteryPercent', 'batteryTemperatureC', 'batteryCurrentMa', 'thermalStatus', 'networkType', 'wifiSignalDbm',
  'cellularSignalDbm', 'uploadBytesPerS', 'downloadBytesPerS', 'sessionBytes', 'latitude', 'longitude', 'accuracyM',
  'speedMps', 'altitudeM',
]
/** Fields of a command in the CSV file, after the time. */
export const COMMAND_COLUMNS = ['userId', 'command', 'detail', 'result']

/** One value as a CSV cell. A text that starts like a formula would run in a spreadsheet, so it gets an apostrophe. */
function cell(value) {
  if (value === undefined || value === null) return ''
  if (typeof value === 'number') return String(value)
  const text = /^[=+\-@\t\r]/.test(value) ? `'${value}` : String(value)
  return /[",\n\r]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text
}

/** The first line of a CSV file. */
export const csvHead = (columns) => `time,${columns.join(',')}\r\n`
/**
 * Rows as CSV lines, each with its time in UTC first.
 * @param {object[]} rows with `timestamp` in epoch milliseconds
 * @param {string[]} columns
 * @returns {string}
 */
export const csvRows = (rows, columns) =>
  rows.map((row) => `${[new Date(row.timestamp).toISOString(), ...columns.map((key) => cell(row[key]))].join(',')}\r\n`).join('')

/**
 * All readings of the span as pieces of a CSV file. The server gives them in batches.
 * @param {(path: string, body: object) => Promise<object[]>} api
 * @param {{deviceId: string, from: number, to: number}} span epoch milliseconds, `to` not included
 * @returns {Promise<string[]>} the head, then one piece for each batch
 */
export async function telemetryCsv(api, { deviceId, from, to }) {
  const parts = [csvHead(TELEMETRY_COLUMNS)]
  for (let next = from; next < to; ) {
    const rows = await api('/api/admin/telemetry/list', { deviceId, from: next, to })
    if (!rows.length) break
    parts.push(csvRows(rows, TELEMETRY_COLUMNS))
    next = rows.at(-1).timestamp + 1
  }
  return parts
}

/**
 * All commands of the span as pieces of a CSV file. The batches go back in time, each before the last id of the one
 * before.
 * @param {(path: string, body: object) => Promise<object[]>} api
 * @param {{deviceId: string, from: number, to: number}} span epoch milliseconds
 * @returns {Promise<string[]>} the head, then one piece for each batch
 */
export async function commandsCsv(api, { deviceId, from, to }) {
  const parts = [csvHead(COMMAND_COLUMNS)]
  for (let beforeId; ; ) {
    const rows = await api('/api/admin/commands/list', { deviceId, from, to, beforeId })
    if (!rows.length) break
    parts.push(csvRows(rows, COMMAND_COLUMNS))
    beforeId = rows.at(-1).id
  }
  return parts
}

/**
 * Lines of [x, y] in a box of 1000 by 100. The line breaks where the phone sent nothing for a while.
 * @param {{at: number, value: number}[]} points in order of time
 * @param {{from: number, to: number}} span the left and right edge, epoch milliseconds
 * @param {number} low the value at the bottom, where y is 100
 * @param {number} high the value at the top, where y is 0
 * @returns {number[][][]}
 */
export function graphLines(points, { from, to }, low, high) {
  const longGap = Math.max((3 * (to - from)) / 300, 60_000)
  const lines = []
  let last = -Infinity
  for (const { at, value } of points) {
    if (at - last > longGap) lines.push([])
    lines.at(-1).push([((at - from) / (to - from)) * 1000, 100 - ((value - low) / (high - low)) * 100])
    last = at
  }
  return lines
}
