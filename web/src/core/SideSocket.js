import { create, fromBinary, toBinary } from '@bufbuild/protobuf'
import { CloseCode } from './ControlClient.js'

/**
 * A socket beside the control socket, for one schema, used once: a remote shell, or the data of a phone.
 * `onEnd(text)` comes once with why it ended, unless this side closed it.
 */
export class SideSocket {
  #schema
  #socket
  #onEnd
  #over = false
  #waiting = []

  constructor({ url, schema, onOpen, onMessage, onEnd, createSocket = (u) => new WebSocket(u) }) {
    this.#schema = schema
    this.#onEnd = onEnd
    this.#socket = createSocket(url)
    this.#socket.binaryType = 'arraybuffer'
    this.#socket.onopen = () => {
      for (const message of this.#waiting.splice(0)) this.#socket.send(message)
      onOpen?.()
    }
    this.#socket.onmessage = (event) => {
      if (!this.#over) onMessage(fromBinary(schema, new Uint8Array(event.data)).kind)
    }
    this.#socket.onclose = (event) =>
      this.end(event.code === CloseCode.SIGNED_OUT ? 'Your session has ended. Sign in again.' : event.reason || 'The connection was lost.')
  }

  /** Kept until the socket is open. */
  send(kind, value) {
    if (this.#over) return
    const message = toBinary(this.#schema, create(this.#schema, { kind: { case: kind, value } }))
    if (this.#socket.readyState === 0) this.#waiting.push(message)
    else this.#socket.send(message)
  }

  end(text) {
    if (this.#over) return
    this.#over = true
    this.#onEnd(text)
  }

  close() {
    this.#over = true
    this.#socket.close()
  }
}
