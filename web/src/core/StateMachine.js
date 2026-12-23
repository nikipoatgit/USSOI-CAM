import { log } from './log.js'

/**
 * A table-driven state machine. `table[state][event]` is the next state.
 * An event the current state does not list is ignored, logged, and returns false.
 */
export class StateMachine {
  constructor(component, initial, table) {
    this.component = component
    this.state = initial
    this.table = table
  }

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
