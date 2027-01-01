/** @file Event rules and SOS of the mock phone. It forgets them at its end, and fires only what its control page asks for. */

import { ErrorCode, EventTrigger as Trigger } from '../src/gen/ussoi/v1/ussoi_pb.js'
import { Refusal } from './refusal.js'

const rule = (ruleId, trigger, enabled, threshold = 0) => ({ ruleId, trigger, enabled, threshold, builtIn: true })

/** What can be fired on the control page, with the words of the phone app. */
const MESSAGES = {
  [Trigger.BATTERY_LOW]: 'The battery is low: 20 %.',
  [Trigger.MOVED]: 'The phone was moved.',
  [Trigger.SCREEN_ON]: 'The screen was turned on.',
}

export class Events {
  #rules = [
    rule('phone-offline', Trigger.PHONE_OFFLINE, true),
    rule('battery-low', Trigger.BATTERY_LOW, true, 20),
    rule('battery-hot', Trigger.BATTERY_HOT, true, 45),
    rule('charger-unplugged', Trigger.CHARGER_UNPLUGGED, false),
  ]
  alarm = { sound: false, light: false }

  support = { triggers: Object.values(Trigger).filter((value) => value > 0), alarmSound: true, alarmLight: true }

  rules() {
    return { rules: this.#rules }
  }

  save(wanted) {
    const at = this.#rules.findIndex(({ ruleId }) => ruleId === wanted.ruleId)
    const saved = { ...wanted, builtIn: at >= 0 && this.#rules[at].builtIn }
    this.#rules = at < 0 ? [...this.#rules, saved] : this.#rules.with(at, saved)
  }

  remove(ruleId) {
    if (this.#rules.some((one) => one.ruleId === ruleId && one.builtIn)) {
      throw new Refusal(ErrorCode.INVALID_ARGUMENT, 'This event comes with the app. It can only be switched off.')
    }
    this.#rules = this.#rules.filter((one) => one.ruleId !== ruleId)
  }

  /** @returns {?{message: string, alertSound: boolean}} what to report, or null when no rule watches for it */
  fire(trigger) {
    const found = this.#rules.filter((one) => one.enabled && one.trigger === trigger)
    if (!found.length || !MESSAGES[trigger]) return null
    this.alarm = { sound: this.alarm.sound || found.some((one) => one.alarmSound), light: this.alarm.light || found.some((one) => one.alarmLight) }
    return { message: MESSAGES[trigger], alertSound: found.some((one) => one.alertSound) }
  }
}
