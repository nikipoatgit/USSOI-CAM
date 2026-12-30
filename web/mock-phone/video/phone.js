/**
 * @file The page that makes the video of the mock phone, in a headless Chrome. `ChromePage` calls the functions of
 * `window.phone`, and events go back through `window.report`, which it adds.
 */

import { H264UdpPath, WebRtcPath } from './paths.js'
import { PeerSession } from './PeerSession.js'
import { Picture } from './Picture.js'

let current = null

function close() {
  if (!current) return
  current.isClosed = true
  current.picture?.close()
  current.path?.close()
  current.peer?.close()
  current.canvas.remove()
  current = null
}

window.phone = {
  /**
   * Starts to draw and waits for the browser's offer. A stream that is still open is closed first.
   * @param {object} options
   * @param {number} options.id given back with every event, so that late ones of an older stream can be told apart
   * @param {boolean} options.isWebRtc else H264_UDP
   * @param {RTCIceServer[]} options.iceServers
   * @param {object} options.settings width, height, fps, bitrateBps and audio
   * @param {object[]} options.tiles see `Tile` in Picture.js
   */
  open({ id, isWebRtc, iceServers, settings, tiles }) {
    close()
    const canvas = document.createElement('canvas')
    document.body.append(canvas)
    const session = { canvas, isClosed: false }
    current = session
    const emit = (event) => {
      if (!session.isClosed) window.report(JSON.stringify({ id, ...event }))
    }
    const path = isWebRtc ? new WebRtcPath(canvas, settings) : new H264UdpPath(canvas, settings, emit)
    session.path = path
    session.peer = new PeerSession({
      iceServers,
      emit,
      onOffer: (peer) => path.onOffer(peer),
      onAnswer: () => path.onAnswer(),
      onChannel: (channel) => path.onChannel(channel),
    })
    session.picture = new Picture({ ...settings, canvas, tiles, onFrame: () => path.onFrame() })
  },
  offer: (sdp) => void current?.peer.offer(sdp),
  candidate: (candidate) => current?.peer.candidate(candidate),
  setTiles: (tiles) => current?.picture.setTiles(tiles),
  setBitrate: (bitrateBps) => current?.path.setBitrate(bitrateBps),
  setPaused: (paused) => current?.path.setPaused(paused),
  setMuted: (muted) => current?.path.setMuted(muted),
  setRotation: (degrees) => current?.picture.setRotation(degrees),
  /** @returns {Promise<number>} bytes sent by the open stream */
  bytesSent: async () => (await current?.peer.bytesSent()) ?? 0,
  close,
}
window.report(JSON.stringify({ type: 'ready' }))
