/** @file The log of the web UI, in the browser console. */

const PRINT = { info: console.info, warn: console.warn, error: console.error }

/**
 * Structured console log: `component: message rid=...`. Never pass secrets or SDP bodies.
 * @param {'info' | 'warn' | 'error'} level
 * @param {string} component the part that speaks, for example `control`
 * @param {string} message
 * @param {string} [requestId] finds the request in the logs of all three sides
 */
export function log(level, component, message, requestId = '') {
  PRINT[level](`${component}: ${message}${requestId ? ` rid=${requestId}` : ''}`)
}
