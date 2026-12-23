const PRINT = { info: console.info, warn: console.warn, error: console.error }

/** Structured console log: `component: message rid=...`. Never pass secrets or SDP bodies. */
export function log(level, component, message, requestId = '') {
  PRINT[level](`${component}: ${message}${requestId ? ` rid=${requestId}` : ''}`)
}
