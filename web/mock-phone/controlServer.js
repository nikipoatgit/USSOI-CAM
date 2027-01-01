/** @file The control page of the mock phone, for this computer only, and the files of the video page. */

import { readFileSync } from 'node:fs'
import { createServer } from 'node:http'
import { extname } from 'node:path'
import { log } from './log.js'

const TYPES = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8' }
/** Only these are served, so that no path from outside is ever used to open a file. */
const FILES = new Map(
  [
    ['/', 'control/index.html'],
    ...['control/control.js', 'control/control.css'].map((file) => [`/${file}`, file]),
    ...['index.html', 'phone.js', 'Picture.js', 'scenes.js', 'PeerSession.js', 'paths.js', 'packets.js'].map((name) => [
      `/video/${name}`,
      `video/${name}`,
    ]),
  ].map(([path, file]) => [path, { type: TYPES[extname(file)], body: readFileSync(new URL(file, import.meta.url)) }]),
)
const MAX_BODY = 1_000

/** What the page can do: the name of the action, and how it is carried out with its value. */
const ACTIONS = {
  plug: (phone, cameraId) => phone.setPlugged(cameraId, true),
  unplug: (phone, cameraId) => phone.setPlugged(cameraId, false),
  hot: (phone, isHot) => phone.setHot(isHot === true),
  link: (phone, link) => phone.setLink(link),
  happen: (phone, trigger) => phone.happen(trigger),
  offline: (phone) => phone.goOffline(),
}

/**
 * Starts the control page on 127.0.0.1. Other websites cannot use it: `Host` must be this address, also against names
 * that suddenly lead here, and a change must be a POST with the `Origin` of the page.
 * @param {number} port
 * @param {() => import('./Phone.js').Phone} phone
 * @returns {Promise<import('node:http').Server>} rejects when the port is taken
 */
export function startControlServer(port, phone) {
  const hosts = [`127.0.0.1:${port}`, `localhost:${port}`]
  const server = createServer(async (request, response) => {
    response.setHeader('Cache-Control', 'no-store')
    response.setHeader('X-Content-Type-Options', 'nosniff')
    response.setHeader('Content-Security-Policy', "default-src 'self'; frame-ancestors 'none'; form-action 'none'")
    const { host, origin } = request.headers
    const { url, method } = request
    if (!hosts.includes(host)) return send(response, 403, { error: 'Open this page under its own address.' })
    if (method === 'GET' && url === '/state') return send(response, 200, phone().status())
    if (method === 'GET' && FILES.has(url)) {
      const { type, body } = FILES.get(url)
      response.writeHead(200, { 'Content-Type': type })
      return response.end(body)
    }
    if (url !== '/action') return send(response, 404, { error: 'There is nothing here.' })
    if (method !== 'POST') return send(response, 405, { error: 'Use POST.' })
    if (origin !== `http://${host}`) return send(response, 403, { error: 'Only the page itself may do this.' })
    const { action, value } = (await readJson(request)) ?? {}
    if (!Object.hasOwn(ACTIONS, action)) return send(response, 400, { error: 'This action does not exist.' })
    log('control page', `${action} ${value ?? ''}`)
    ACTIONS[action](phone(), value)
    send(response, 200, phone().status())
  })
  return new Promise((resolve, reject) => {
    server.once('error', (error) =>
      reject(error.code === 'EADDRINUSE' ? new Error(`Port ${port} is taken. Set USSOI_CONTROL_PORT to another one.`) : error),
    )
    server.listen(port, '127.0.0.1', () => resolve(server))
  })
}

function send(response, status, value) {
  response.writeHead(status, { 'Content-Type': 'application/json' })
  response.end(JSON.stringify(value))
}

/** @returns {Promise<object | null>} null when it is too long or no JSON */
async function readJson(request) {
  let text = ''
  try {
    for await (const chunk of request) {
      text += chunk
      if (text.length > MAX_BODY) return null
    }
    return JSON.parse(text)
  } catch {
    return null
  }
}
