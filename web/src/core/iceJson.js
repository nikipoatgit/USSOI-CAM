/** @file Reads the pasted JSON of a STUN or TURN provider. */

import { MAX_ADDRESSES, isStun } from './turnAddress.js'

/** A host name, an IPv4 address or an IPv6 address in brackets, with or without a port. */
const HOST = String.raw`(?:\[[0-9a-f:.]+\]|[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?)(?::\d{1,5})?`
const URL_FORMAT = new RegExp(`^(?:stuns?:${HOST}|turns?:${HOST}(?:\\?transport=(?:udp|tcp))?)$`, 'i')
const isObject = (value) => typeof value === 'object' && value !== null && !Array.isArray(value)

/**
 * Reads what a provider gives out for WebRTC, checks all of it, and sorts it by login. It knows these shapes:
 * - { "iceServers": [...] } of WebRTC, the list alone, or one server alone; "iceServers" may also be one server
 * - "urls" as a text or a list, and the older "url"
 * - { "username", "password", "uris": [...] } of the TURN REST API
 * - the same inside "v" (Xirsys) or as "ice_servers" (Twilio)
 * @param {string} text the pasted text
 * @returns {{urls: string[], username: string, password: string}[]} one for each login. With STUN only, the login is
 *   empty
 * @throws {Error} with text for the admin
 */
export function parseIceServers(text) {
  const servers = findServers(readJson(text))
  if (!servers.length) throw new Error('There is no STUN or TURN server in this JSON.')
  const byLogin = new Map()
  const stun = []
  for (const server of servers) {
    const { urls, username, password } = readServer(server)
    if (urls.every(isStun)) {
      stun.push(...urls)
      continue
    }
    const login = JSON.stringify([username, password])
    if (!byLogin.has(login)) byLogin.set(login, { urls: [], username, password })
    byLogin.get(login).urls.push(...urls)
  }
  const result = [...byLogin.values()]
  // STUN needs no login, so it goes with the first TURN server.
  if (!result.length) result.push({ urls: [], username: '', password: '' })
  result[0].urls.unshift(...stun)
  for (const server of result) {
    server.urls = [...new Set(server.urls)]
    if (server.urls.length > MAX_ADDRESSES) throw new Error(`There are more than ${MAX_ADDRESSES} addresses for one login.`)
  }
  return result
}

/** Parses the JSON in a text. Text around it, such as a command prompt copied with it, does not matter. */
function readJson(text) {
  const start = text.search(/[[{]/)
  const end = Math.max(text.lastIndexOf('}'), text.lastIndexOf(']'))
  try {
    return JSON.parse(text.slice(start < 0 ? 0 : start, end + 1))
  } catch {
    throw new Error('This is not valid JSON. Copy all of it, from the first bracket to the last.')
  }
}

/** All server objects in the JSON, whatever they are wrapped in. */
function findServers(node) {
  if (Array.isArray(node)) return node.flatMap(findServers)
  if (!isObject(node)) throw new Error('A server in this JSON is not an object.')
  const inner = node.iceServers ?? node.ice_servers ?? node.v
  if (inner !== undefined) return findServers(inner)
  if (node.urls === undefined && node.url === undefined && node.uris === undefined) {
    throw new Error('This JSON has no "iceServers" and no "urls".')
  }
  return [node]
}

/** Checks one server. The login is left out when it has STUN addresses only. */
function readServer(server) {
  const urls = [server.urls ?? server.uris ?? server.url].flat()
  if (!urls.length) throw new Error('A server in this JSON has no address.')
  for (const url of urls) {
    if (typeof url !== 'string' || !URL_FORMAT.test(url)) throw new Error(`${JSON.stringify(url)} is not a STUN or TURN address.`)
  }
  if (urls.every(isStun)) return { urls }
  const { username } = server
  const password = server.credential ?? server.password
  if ((server.credentialType ?? 'password') !== 'password') throw new Error('Only logins with a user name and password work here.')
  if (typeof username !== 'string' || !username || typeof password !== 'string' || !password) {
    throw new Error(`${JSON.stringify(urls.find((url) => !isStun(url)))} has no "username" or no "credential".`)
  }
  return { urls, username, password }
}

/**
 * Names for servers added together: "Home", "Home 2", "Home 3".
 * @param {string} name shortened to 29 characters where a number follows
 * @param {number} count
 * @returns {string[]}
 */
export const namesFor = (name, count) => Array.from({ length: count }, (_, i) => (i ? `${name.slice(0, 29).trim()} ${i + 1}` : name))
