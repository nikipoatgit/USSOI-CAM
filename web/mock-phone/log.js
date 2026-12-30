/** @file The log of the mock phone, in the terminal. */

/**
 * Prints one line with the time. Never pass passwords, tokens, SDP, ICE servers or whole messages.
 * @param {string} component the part that speaks, for example `stream`
 * @param {string} message
 * @param {string} [requestId] finds the request in the logs of server and browser
 */
export function log(component, message, requestId = '') {
  const time = new Date().toTimeString().slice(0, 8)
  console.log(`${time} ${component}: ${message}${requestId ? ` rid=${requestId}` : ''}`)
}
