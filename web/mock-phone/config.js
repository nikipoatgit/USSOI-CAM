/** @file The settings of the mock phone, from environment variables. */

import { randomUUID } from 'node:crypto'
import { readFileSync, writeFileSync } from 'node:fs'

/** Holds only the id. Its name ends in `.local`, which git ignores. */
const ID_FILE = new URL('device-id.local', import.meta.url)
/** Holds the event rules, as the app keeps them in its settings. */
const RULES_FILE = new URL('event-rules.local', import.meta.url)
const UUID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/

const versions = readFileSync(new URL('../../proto/version.properties', import.meta.url), 'utf8')
const version = (key) => new RegExp(`^${key}=(.+)$`, 'm').exec(versions)[1]

/** The release that this phone says it has. */
export const RELEASE = version('release')
/** The version of the messages it speaks. */
export const PROTOCOL = Number(version('protocol'))

/**
 * Reads the settings. Takes the room password out of the environment, so that no child process gets it.
 * @returns {{server: URL, room: string, password: string, deviceId: string, name: string, controlPort: number,
 *   chrome: string, rulesFile: ?URL}}
 * @throws {Error} with a text for people when something is missing or wrong
 */
export function readConfig() {
  const env = process.env
  const password = env.USSOI_ROOM_PASSWORD
  delete env.USSOI_ROOM_PASSWORD
  if (!env.USSOI_ROOM || !password) throw new Error('Set USSOI_ROOM and USSOI_ROOM_PASSWORD to a room of the ground station.')

  const address = env.USSOI_SERVER || 'http://localhost:8080'
  if (!URL.canParse(address) || !/^https?:$/.test(new URL(address).protocol)) {
    throw new Error('USSOI_SERVER must be an address such as http://localhost:8080.')
  }
  const controlPort = Number(env.USSOI_CONTROL_PORT || 8091)
  if (!Number.isInteger(controlPort) || controlPort < 1 || controlPort > 65535) {
    throw new Error('USSOI_CONTROL_PORT must be a port number.')
  }
  return {
    server: new URL(address),
    room: env.USSOI_ROOM,
    password,
    deviceId: deviceId(env.USSOI_DEVICE_ID),
    rulesFile: env.USSOI_DEVICE_ID ? null : RULES_FILE, // another phone has its own rules
    name: env.USSOI_DEVICE_NAME || 'Mock phone',
    controlPort,
    chrome: env.USSOI_CHROME || 'google-chrome',
  }
}

/** The id from the environment, else the one of the last run, else a new one that is kept. */
function deviceId(given) {
  if (given) {
    if (!UUID.test(given)) throw new Error('USSOI_DEVICE_ID must be a UUID in lower case.')
    return given
  }
  try {
    const kept = readFileSync(ID_FILE, 'utf8').trim()
    if (UUID.test(kept)) return kept
  } catch {
    // The first run.
  }
  const id = randomUUID()
  writeFileSync(ID_FILE, `${id}\n`)
  return id
}
