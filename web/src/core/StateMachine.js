import { log } from './log.js'

/**
 * A table-driven state machine. `table[state][event]` is the next state.
 * An event the current state does not list is ignored, logged, and returns false.
 */
export class StateMachine {
  /**
   * @param {string} component the name in the log
   * @param {string} initial the first state
   * @param {Object<string, Object<string, string>>} table must have an entry for every state
   */
  constructor(component, initial, table) {
    this.component = component
    this.state = initial
    this.table = table
  }

  /**
   * Applies one event and logs the change.
   * @param {string} event
   * @param {string} [reason] for the log
   * @param {string} [requestId] for the log
   * @returns {boolean} false if the current state ignores the event
   */
  fire(event, reason = event, requestId = '') {
    const next = this.table[this.state][event]
    if (!next) {
      log('warn', this.component, `${event} ignored in ${this.state} (${reason})`, requestId)
      return false
    }
    log('info', this.component, `${this.state} -> ${next} (${reason})`, requestId)
    this.state = next
    return true
  }
}
