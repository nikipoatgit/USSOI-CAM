/** @file Addresses of a STUN or TURN server as { host, kind }, where host may have a port. */

/** The kinds of address an admin can choose, with their labels. */
export const KINDS = { any: 'TURN UDP/TCP', udp: 'TURN UDP', tcp: 'TURN TCP', tls: 'TURN TLS', stun: 'STUN' }
/** The most addresses for one added server. */
export const MAX_ADDRESSES = 10

/** Without a transport the server offers both, and WebRTC chooses. */
const URLS = { any: (h) => `turn:${h}`, udp: (h) => `turn:${h}?transport=udp`, tcp: (h) => `turn:${h}?transport=tcp`, tls: (h) => `turns:${h}?transport=tcp`, stun: (h) => `stun:${h}` }
/**
 * The STUN or TURN URL of an address.
 * @param {{host: string, kind: string}} address `kind` is a key of KINDS
 * @returns {string} for example `turn:example.org:3478`
 */
export const urlOf = ({ host, kind }) => URLS[kind](host.trim())

/** Whether a URL is one of a STUN server, which needs no login. */
export const isStun = (url) => /^stuns?:/i.test(url)

/**
 * A STUN or TURN URL in words, for example `example.org:3478 TURN UDP`.
 * @param {string} url
 * @returns {string} the URL itself when it has another form
 */
export function describe(url) {
  const match = /^(\w+):([^?]*)(?:\?transport=(\w+))?$/.exec(url)
  if (!match) return url // the config file is checked less strictly
  const [, scheme, host, transport] = match
  if (isStun(url)) return `${host} STUN`
  if (scheme === 'turns') return `${host} TURN TLS`
  return `${host} TURN ${transport ? transport.toUpperCase() : 'UDP/TCP'}`
}
