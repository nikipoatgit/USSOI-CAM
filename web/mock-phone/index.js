/** @file Starts the mock phone, see README.md. */

import { readConfig } from './config.js'
import { startControlServer } from './controlServer.js'
import { log } from './log.js'
import { Phone } from './Phone.js'

let phone = null
let server = null
let isStopping = false

/** Closes Chrome and removes its profile, then ends this program. */
async function stop(code) {
  if (isStopping) return
  isStopping = true
  log('phone', 'stopping')
  server?.close()
  server?.closeAllConnections()
  await started.catch(() => {}) // Chrome may still be starting
  await phone?.stop()
  process.exit(code)
}

async function start() {
  const config = readConfig()
  server = await startControlServer(config.controlPort, () => phone)
  const address = `http://127.0.0.1:${config.controlPort}`
  phone = new Phone(config, `${address}/video/index.html`, (reason) => {
    log('phone', reason)
    stop(1)
  })
  await phone.start()
  log('phone', `control page: ${address}`)
}

process.on('SIGINT', () => stop(0))
process.on('SIGTERM', () => stop(0))
process.on('SIGHUP', () => stop(0))

const started = start()
started.catch((error) => {
  log('phone', error.message)
  stop(1)
})
