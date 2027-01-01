import { create, fromBinary, toBinary } from '@bufbuild/protobuf'
import { CloseCode } from './ControlClient.js'

/**
 * A socket beside the control socket, for one schema, used once: a remote shell, or the data of a phone.
 * `onEnd(text)` comes once with why it ended, unless this side closed it.
 */
export class MessageSocket {
  #schema
  #cipher
  #socket
  #onEnd
  #over = false
  #waiting = []

  /**
   * Opens the socket at once.
   * @param {object} options
   * @param {string} options.url
   * @param {object} options.schema the protobuf schema of every message. It has one oneof, named `payload`
   * @param {import('./FrameCipher.js').FrameCipher} [options.cipher] encrypts both ways
   * @param {() => void} [options.onOpen]
   * @param {(payload: {case: string, value: *}) => void} options.onMessage
   * @param {(text: string) => void} options.onEnd
   * @param {(url: string) => WebSocket} [options.createSocket] replaces the real socket in tests
   */
  constructor({ url, schema, cipher, onOpen, onMessage, onEnd, createSocket = (u) => new WebSocket(u) }) {
    this.#schema = schema
    this.#cipher = cipher
    this.#onEnd = onEnd
    this.#socket = createSocket(url)
    this.#socket.binaryType = 'arraybuffer'
    this.#socket.onopen = () => {
      for (const message of this.#waiting.splice(0)) this.#socket.send(message)
      onOpen?.()
    }
    this.#socket.onmessage = (event) => {
      if (this.#over) return
      let bytes = new Uint8Array(event.data)
      try {
        if (cipher) bytes = cipher.open(bytes)
      } catch {
        this.end('A message could not be decrypted. Open it again.')
        this.#socket.close()
        return
      }
      onMessage(fromBinary(schema, bytes).payload)
    }
    this.#socket.onclose = (event) =>
      this.end(event.code === CloseCode.SIGNED_OUT ? 'Your session has ended. Sign in again.' : event.reason || 'The connection was lost.')
  }

  /**
   * Sends one message. It is kept until the socket is open, and dropped after the end.
   * @param {string} payloadCase the case name in the oneof
   * @param {*} value
   */
  send(payloadCase, value) {
    if (this.#over) return
    const plain = toBinary(this.#schema, create(this.#schema, { payload: { case: payloadCase, value } }))
    const message = this.#cipher ? this.#cipher.seal(plain) : plain
    if (this.#socket.readyState === 0) this.#waiting.push(message)
    else this.#socket.send(message)
  }

  /**
   * Reports the end with this text, once. It does not close the socket.
   * @param {string} text for the operator
   */
  end(text) {
    if (this.#over) return
    this.#over = true
    this.#onEnd(text)
  }

  /** Closes the socket from this side, without a call of `onEnd`. */
  close() {
    this.#over = true
    this.#socket.close()
  }
}
