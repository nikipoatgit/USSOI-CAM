import { create, fromBinary, toBinary } from '@bufbuild/protobuf'
import { ShellMessageSchema } from '../gen/ussoi/v1/ussoi_pb.js'
import { CloseCode } from './ControlClient.js'

const MAX_CHUNK = 4096
/** The phone keeps only this much that no program has read yet, with some room to spare. */
export const MAX_INPUT = 128 * 1024

/**
 * The browser end of a remote shell, used once. `onData(bytes)` gets the output, `onEnd(text)` comes once with why it
 * ended, unless this side closed it.
 */
export class ShellClient {
  #socket
  #over = false
  #waiting = []
  #text = new TextEncoder()

  constructor({ url, onOpen, onData, onEnd, createSocket = (u) => new WebSocket(u) }) {
    const end = (text) => {
      if (this.#over) return
      this.#over = true
      onEnd(text)
    }
    this.#socket = createSocket(url)
    this.#socket.binaryType = 'arraybuffer'
    this.#socket.onopen = () => {
      for (const message of this.#waiting.splice(0)) this.#socket.send(message)
      onOpen()
    }
    this.#socket.onmessage = (event) => {
      if (this.#over) return
      const { kind } = fromBinary(ShellMessageSchema, new Uint8Array(event.data))
      if (kind.case === 'data') onData(kind.value)
      else if (kind.case === 'exit') end('The shell has ended.')
    }
    this.#socket.onclose = (event) =>
      end(event.code === CloseCode.SIGNED_OUT ? 'Your session has ended. Sign in again.' : event.reason || 'The connection was lost.')
  }

  /** False if it is too long, and then nothing is sent. */
  type(text) {
    const bytes = this.#text.encode(text)
    if (bytes.length > MAX_INPUT) return false
    for (let at = 0; at < bytes.length; at += MAX_CHUNK) this.#send('data', bytes.subarray(at, at + MAX_CHUNK))
    return true
  }

  resize(columns, rows) {
    this.#send('size', { columns, rows })
  }

  close() {
    this.#over = true
    this.#socket.close()
  }

  #send(kind, value) {
    if (this.#over) return
    const message = toBinary(ShellMessageSchema, create(ShellMessageSchema, { kind: { case: kind, value } }))
    if (this.#socket.readyState === 0) this.#waiting.push(message)
    else this.#socket.send(message)
  }
}
