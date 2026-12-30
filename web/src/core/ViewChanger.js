import { sameView } from './cameraView.js'

/** How long to wait for the phone to show a view it has accepted. */
const CONFIRM_TIMEOUT_MS = 10_000

/**
 * Sends changes of the view one at a time. Of what is asked for meanwhile only the newest is sent, so that fast clicks
 * make no queue and end on the last one.
 *
 * DeviceModel owns it, tells it what the phone shows, and draws `wanted` as "changing".
 */
export class ViewChanger {
  /**
   * @param {object} options
   * @param {(view: object) => Promise<boolean>} options.send sends a `CameraView`; false when it failed. Must not reject
   * @param {() => void} options.onChange called when `wanted` has changed
   */
  constructor({ send, onChange }) {
    this.send = send
    this.onChange = onChange
    /** The newest view that was asked for and that the phone does not show yet, or null. */
    this.wanted = null
    this.shown = null // what the phone reported last
    this.sending = null // a token while a request is open, so that an answer after clear() does nothing
    this.timer = null
  }

  /** Asks for this view. Call it only while the phone can take changes. */
  want(view) {
    if (!this.sending && !this.wanted && sameView(view, this.shown)) return
    clearTimeout(this.timer)
    this.#set(view)
    if (!this.sending) this.#run()
  }

  /** Takes the `CameraView` that the phone shows now. */
  reported(view) {
    this.shown = view
    // While a request is open this may be the view from before it, although it looks like the newest wish.
    if (!this.sending) this.#confirm()
  }

  /** Forgets what was asked for, because the stream or the link has ended. */
  clear() {
    clearTimeout(this.timer)
    this.sending = null
    this.shown = null
    this.#set(null)
  }

  async #run() {
    const token = {}
    this.sending = token
    let sent
    let accepted
    do {
      sent = this.wanted
      accepted = await this.send(sent)
      if (this.sending !== token) return
    } while (!sameView(sent, this.wanted))
    this.sending = null
    if (!accepted) this.#set(null)
    else if (!this.#confirm()) this.timer = setTimeout(() => this.#set(null), CONFIRM_TIMEOUT_MS)
  }

  /** Ends the wait when the phone shows what was asked for. */
  #confirm() {
    if (!this.wanted || !sameView(this.shown, this.wanted)) return false
    clearTimeout(this.timer)
    this.#set(null)
    return true
  }

  #set(wanted) {
    if (this.wanted === wanted) return
    this.wanted = wanted
    this.onChange()
  }
}
