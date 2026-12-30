import { spawn } from 'node:child_process'
import { mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { log } from './log.js'

const START_LIMIT_MS = 20_000
const CLOSE_LIMIT_MS = 4_000

const FLAGS = [
  '--headless=new',
  '--remote-debugging-pipe', // no port that other programs could use
  '--no-first-run',
  '--no-default-browser-check',
  '--disable-extensions',
  '--disable-sync',
  '--disable-component-update',
  '--disable-background-networking',
  '--password-store=basic',
  '--mute-audio',
  '--autoplay-policy=no-user-gesture-required',
  // The page is never in view, but has to draw at full speed.
  '--disable-background-timer-throttling',
  '--disable-backgrounding-occluded-windows',
  '--disable-renderer-backgrounding',
  // A phone sends its real addresses. The .local names of a browser are not found from every computer.
  '--disable-features=WebRtcHideLocalIpsWithMdns,MediaRouter',
]

/**
 * A headless Chrome with one page, for the video. It has a profile of its own in the temporary folder, which close()
 * removes. When this program dies, Chrome ends too, because the pipe between them closes.
 */
export class ChromePage {
  #process
  #profile
  #session
  #lastId = 0
  #pending = new Map()
  #onReport
  #isClosing = false
  #exited

  /**
   * Starts Chrome and opens the page.
   * @param {object} options
   * @param {string} options.program name or path of Chrome
   * @param {string} options.url the page, which must call `report('{"type":"ready"}')` when it is loaded
   * @param {(event: object) => void} options.onReport gets what the page reports
   * @param {() => void} options.onExit Chrome has ended by itself, or the page has crashed
   * @returns {Promise<ChromePage>}
   * @throws {Error} with a text for people
   */
  static async open({ program, url, onReport, onExit }) {
    const chrome = new ChromePage()
    chrome.#profile = await mkdtemp(join(tmpdir(), 'ussoi-mock-phone-'))
    try {
      await chrome.#start(program, url, onReport, onExit)
      return chrome
    } catch (error) {
      await chrome.close()
      throw new Error(`Chrome could not be started: ${error.message}`, { cause: error })
    }
  }

  /**
   * Calls a function of `window.phone` in the page. Calls arrive in order.
   * @param {string} name
   * @param {...any} args as JSON
   * @returns {Promise<any>} rejects when the function throws or Chrome has ended
   */
  async call(name, ...args) {
    const expression = `window.phone.${name}(${args.map((arg) => JSON.stringify(arg)).join()})`
    const { result, exceptionDetails } = await this.#send('Runtime.evaluate', {
      expression,
      awaitPromise: true,
      returnByValue: true,
    })
    // Without the text of the exception, which could quote the arguments.
    if (exceptionDetails) throw new Error(`The video page failed in ${name}.`)
    return result.value
  }

  /** Ends Chrome and removes its profile. It can be called more than once. */
  async close() {
    this.#isClosing = true
    if (this.#process?.pid && this.#process.exitCode === null && this.#process.signalCode === null) {
      this.#send('Browser.close', {}, null).catch(() => {})
      const timer = setTimeout(() => this.#kill(), CLOSE_LIMIT_MS)
      await this.#exited
      clearTimeout(timer)
    }
    await rm(this.#profile, { recursive: true, force: true, maxRetries: 10, retryDelay: 100 })
  }

  async #start(program, url, onReport, onExit) {
    const env = Object.fromEntries(Object.entries(process.env).filter(([key]) => !key.startsWith('USSOI_')))
    // A process group of its own, so that Ctrl+C in the terminal reaches only this program, which then ends it.
    this.#process = spawn(program, [...FLAGS, `--user-data-dir=${this.#profile}`, 'about:blank'], {
      stdio: ['ignore', 'ignore', 'ignore', 'pipe', 'pipe'],
      detached: true,
      env,
    })
    const { promise: ready, resolve, reject } = Promise.withResolvers()
    ready.catch(() => {}) // it may fail before anybody waits for it
    this.#exited = new Promise((done) => {
      this.#process.once('error', (error) => {
        reject(error.code === 'ENOENT' ? new Error(`${program} is not installed. Set USSOI_CHROME to its path.`) : error)
        done()
      })
      this.#process.once('exit', done)
    })
    let isReady = false
    const ended = () => {
      reject(new Error('it ended at once'))
      this.#pending.forEach((request) => request.reject(new Error('Chrome has ended')))
      this.#pending.clear()
      if (this.#isClosing) return
      this.#isClosing = true
      if (isReady) onExit()
    }
    this.#exited.then(ended)
    this.#process.stdio[3].on('error', () => {}) // Chrome is gone; `exit` tells it
    this.#readMessages(this.#process.stdio[4], ended)
    this.#onReport = (event) => {
      if (event.type === 'ready') resolve()
      else onReport(event)
    }

    const timer = setTimeout(() => reject(new Error('it did not answer in time')), START_LIMIT_MS)
    try {
      await Promise.race([ready, this.#openPage(url)])
      await ready
      isReady = true
    } finally {
      clearTimeout(timer)
    }
  }

  async #openPage(url) {
    const { targetId } = await this.#send('Target.createTarget', { url: 'about:blank' }, null)
    this.#session = (await this.#send('Target.attachToTarget', { targetId, flatten: true }, null)).sessionId
    await this.#send('Runtime.enable')
    await this.#send('Inspector.enable')
    await this.#send('Runtime.addBinding', { name: 'report' })
    const { errorText } = await this.#send('Page.navigate', { url })
    if (errorText) throw new Error(errorText)
  }

  /** Sends one command to the page, or to Chrome itself with `session` null. */
  #send(method, params = {}, session = this.#session) {
    const id = ++this.#lastId
    const { promise, resolve, reject } = Promise.withResolvers()
    this.#pending.set(id, { resolve, reject })
    const message = JSON.stringify({ id, method, params, ...(session && { sessionId: session }) })
    this.#process.stdio[3].write(`${message}\0`)
    return promise
  }

  /** Messages end with a zero byte. */
  #readMessages(stream, onCrash) {
    let rest = ''
    stream.setEncoding('utf8')
    stream.on('error', () => {})
    stream.on('data', (text) => {
      const messages = (rest + text).split('\0')
      rest = messages.pop()
      for (const message of messages) this.#receive(JSON.parse(message), onCrash)
    })
  }

  #receive({ id, result, error, method, params }, onCrash) {
    if (id) {
      const request = this.#pending.get(id)
      this.#pending.delete(id)
      if (error) request?.reject(new Error(error.message))
      else request?.resolve(result)
    } else if (method === 'Runtime.bindingCalled') {
      this.#onReport(JSON.parse(params.payload))
    } else if (method === 'Runtime.exceptionThrown') {
      const { url = '', lineNumber } = params.exceptionDetails
      log('video', `error in the video page, ${url.split('/').at(-1)}:${lineNumber + 1}`)
    } else if (method === 'Inspector.targetCrashed') {
      onCrash()
    }
  }

  /** Only the group that was started here. */
  #kill() {
    try {
      process.kill(-this.#process.pid, 'SIGKILL')
    } catch {
      // It has ended meanwhile.
    }
  }
}
