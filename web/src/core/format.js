const UNITS = ['B', 'KB', 'MB', 'GB', 'TB']

/** Accepts the bigint of proto 64-bit fields too. */
export function bytes(value) {
  let amount = Number(value)
  let unit = 0
  while (amount >= 1000 && unit < UNITS.length - 1) {
    amount /= 1000
    unit++
  }
  return `${amount.toFixed(amount < 10 && unit > 0 ? 1 : 0)} ${UNITS[unit]}`
}

export const megabits = (bps) => `${(bps / 1e6).toFixed(1)} Mbps`

/**
 * Like toLocaleString with these options, which makes a new formatter for every call and is slow in long lists.
 * The formatter stays in UTC and gets shifted times, so that a new time zone of the computer still counts at once.
 */
function timeFormat(options) {
  const format = new Intl.DateTimeFormat([], { ...options, hour12: false, timeZone: 'UTC' })
  return (ms) => {
    const date = new Date(Number(ms))
    const local = new Date(date - date.getTimezoneOffset() * 60_000)
    return Number.isNaN(local.getTime()) ? String(local) : format.format(local)
  }
}

export const clock = timeFormat({ hour: 'numeric', minute: 'numeric', second: 'numeric' })

/** Date and time without seconds. */
export const dateTime = timeFormat({ dateStyle: 'medium', timeStyle: 'short' })

export const phoneName = ({ name }) => name || 'Unnamed phone'

/** 0:07, 12:05 or 1:02:05 */
export function duration(ms) {
  const seconds = Math.max(0, Math.floor(ms / 1000))
  const [h, m, s] = [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, String(seconds % 60).padStart(2, '0')]
  return h ? `${h}:${String(m).padStart(2, '0')}:${s}` : `${m}:${s}`
}

export function ago(ms, now = Date.now()) {
  if (!ms) return 'never'
  const seconds = Math.max(0, Math.round((now - ms) / 1000))
  if (seconds < 60) return `${seconds} s ago`
  if (seconds < 3600) return `${Math.round(seconds / 60)} min ago`
  if (seconds < 86_400) return `${Math.round(seconds / 3600)} h ago`
  return new Date(ms).toLocaleDateString()
}
