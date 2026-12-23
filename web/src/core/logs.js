const DAY_PART = { hour: '2-digit', minute: '2-digit', hour12: false }

/** 2026-01-31, in the time zone of this computer. */
export function dayOf(date) {
  return [date.getFullYear(), String(date.getMonth() + 1).padStart(2, '0'), String(date.getDate()).padStart(2, '0')].join('-')
}

/** From the start of one day to the end of another, or null if they are not days in this order. */
export function spanOf(first, last) {
  const from = new Date(`${first}T00:00`)
  const to = new Date(`${last}T00:00`)
  to.setDate(to.getDate() + 1) // not 24 h, because of summer time
  return to > from ? { from: from.getTime(), to: to.getTime() } : null
}

export const timeOfDay = (at) => new Date(at).toLocaleTimeString([], DAY_PART)

const COMMANDS = {
  start_stream: 'Start video',
  stop_stream: 'Stop video',
  update_stream: 'Change video',
  start_recording: 'Start recording',
  stop_recording: 'Stop recording',
  start_tunnel: 'Open tunnel',
  stop_tunnel: 'Close tunnel',
  open_shell: 'Open shell',
  shell: 'Shell',
}
export const commandName = (command) => COMMANDS[command] ?? command

/** A command without a result got no answer that the server saw. What was typed in a shell is only sent. */
export const resultText = (result) => ({ ok: 'OK', sent: 'Sent' })[result] ?? (result || 'No answer')
export const isFailure = (result) => result !== 'ok' && result !== 'sent'

export const TELEMETRY_COLUMNS = [
  'batteryPercent', 'batteryTempC', 'batteryCurrentMa', 'thermalStatus', 'network', 'wifiDbm', 'cellDbm', 'uploadBytesPerS',
  'downloadBytesPerS', 'sessionBytes', 'latitude', 'longitude', 'accuracyM', 'speedMps', 'altitudeM',
]
export const COMMAND_COLUMNS = ['userId', 'command', 'detail', 'result']

/** A text that starts like a formula would run in a spreadsheet, so it gets an apostrophe. */
function cell(value) {
  if (value === undefined || value === null) return ''
  if (typeof value === 'number') return String(value)
  const text = /^[=+\-@\t\r]/.test(value) ? `'${value}` : String(value)
  return /[",\n\r]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text
}

export const csvHead = (columns) => `time,${columns.join(',')}\r\n`
export const csvRows = (rows, columns) =>
  rows.map((row) => `${[new Date(row.at).toISOString(), ...columns.map((key) => cell(row[key]))].join(',')}\r\n`).join('')

/** All readings of the span as pieces of a CSV file. The server gives them in batches. */
export async function telemetryCsv(api, { deviceId, from, to }) {
  const parts = [csvHead(TELEMETRY_COLUMNS)]
  for (let next = from; next < to; ) {
    const rows = await api('/api/admin/logs/telemetry', { deviceId, from: next, to })
    if (!rows.length) break
    parts.push(csvRows(rows, TELEMETRY_COLUMNS))
    next = rows.at(-1).at + 1
  }
  return parts
}

export async function commandsCsv(api, { deviceId, from, to }) {
  const parts = [csvHead(COMMAND_COLUMNS)]
  for (let beforeId; ; ) {
    const rows = await api('/api/admin/logs/commands', { deviceId, from, to, beforeId })
    if (!rows.length) break
    parts.push(csvRows(rows, COMMAND_COLUMNS))
    beforeId = rows.at(-1).id
  }
  return parts
}

/** Lines of [x, y] in a box of 1000 by 100. The line breaks where the phone sent nothing for a while. */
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
