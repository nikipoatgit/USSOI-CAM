/** Addresses of a TURN server as { host, transport }, where host may have a port. */

export const TRANSPORTS = { udp: 'UDP', tcp: 'TCP', tls: 'TLS' }
export const MAX_ADDRESSES = 10

export function urlOf({ host, transport }) {
  return transport === 'tls' ? `turns:${host.trim()}?transport=tcp` : `turn:${host.trim()}?transport=${transport}`
}

export function addressOf(url) {
  const [, scheme, host, transport] = /^(turns?):([^?]*)(?:\?transport=(\w+))?$/i.exec(url)
  return { host, transport: scheme.toLowerCase() === 'turns' ? 'tls' : transport === 'tcp' ? 'tcp' : 'udp' }
}

export const describe = (url) => {
  const { host, transport } = addressOf(url)
  return `${host} ${TRANSPORTS[transport]}`
}

/** All TURN addresses in a pasted text, for example the JSON that a provider gives out. */
export function addressesIn(text) {
  return (text.match(/\bturns?:[A-Za-z0-9.[\]:-]+(?:\?transport=\w+)?/gi) ?? []).map(addressOf)
}
