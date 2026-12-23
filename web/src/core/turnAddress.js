/** Addresses of a STUN or TURN server as { host, kind }, where host may have a port. */

export const KINDS = { udp: 'TURN UDP', tcp: 'TURN TCP', tls: 'TURN TLS', stun: 'STUN' }
export const MAX_ADDRESSES = 10

const URLS = { udp: (h) => `turn:${h}?transport=udp`, tcp: (h) => `turn:${h}?transport=tcp`, tls: (h) => `turns:${h}?transport=tcp`, stun: (h) => `stun:${h}` }
export const urlOf = ({ host, kind }) => URLS[kind](host.trim())

export const isStun = (url) => /^stuns?:/i.test(url)

export function describe(url) {
  const match = /^(\w+):([^?]*)(?:\?transport=(\w+))?$/.exec(url)
  if (!match) return url // the config file is checked less strictly
  const [, scheme, host, transport] = match
  if (isStun(url)) return `${host} STUN`
  return `${host} TURN ${scheme === 'turns' ? 'TLS' : (transport ?? 'udp').toUpperCase()}`
}
