import { ShellMessageSchema } from '../gen/ussoi/v1/ussoi_pb.js'
import { MessageSocket } from './MessageSocket.js'

/** Bytes in one message. Longer input is split. */
const MAX_CHUNK = 4096
/**
 * The most bytes to send at once. The phone keeps only this much that no program has read yet, with some room to spare.
 */
export const MAX_INPUT = 128 * 1024

/**
 * The browser end of a remote shell, used once. `onData(bytes)` gets the output, `onEnd(text)` comes once with why it
 * ended, unless this side closed it.
 */
export class ShellClient {
  #socket
  #text = new TextEncoder()

  /**
   * Opens the socket at once.
   * @param {object} options
   * @param {string} options.url address of the shell socket, with its `shellId`
   * @param {() => void} [options.onOpen] called when the socket is open
   * @param {(bytes: Uint8Array) => void} options.onData
   * @param {(text: string) => void} options.onEnd
   * @param {(url: string) => WebSocket} [options.createSocket] replaces the real socket in tests
   */
  constructor({ url, onOpen, onData, onEnd, createSocket }) {
    this.#socket = new MessageSocket({
      url,
      schema: ShellMessageSchema,
      onOpen,
      onEnd,
      createSocket,
      onMessage: (payload) => {
        if (payload.case === 'data') onData(payload.value)
        else if (payload.case === 'exit') this.#socket.end('The shell has ended.')
      },
    })
  }

  /**
   * Sends typed or pasted text to the shell.
   * @param {string} text
   * @returns {boolean} false if it is longer than MAX_INPUT, and then nothing is sent
   */
  type(text) {
    const bytes = this.#text.encode(text)
    if (bytes.length > MAX_INPUT) return false
    for (let at = 0; at < bytes.length; at += MAX_CHUNK) this.#socket.send('data', bytes.subarray(at, at + MAX_CHUNK))
    return true
  }

  /** Tells the shell the size of the terminal, in characters. */
  resize(columns, rows) {
    this.#socket.send('size', { columns, rows })
  }

  /** Closes the socket. `onEnd` is not called. */
  close() {
    this.#socket.close()
  }
}
