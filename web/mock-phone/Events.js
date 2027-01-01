/**
 * @file Event rules and SOS of the mock phone. It watches battery, speed and areas by its made up readings, like the app.
 * The rest it fires only when its control page asks for it.
 */

import { readFileSync, writeFileSync } from 'node:fs'
import { create, fromJsonString, toJsonString } from '@bufbuild/protobuf'
import { metersBeyond } from '../src/core/area.js'
import { ErrorCode, EventRulesSchema, EventTrigger as Trigger } from '../src/gen/ussoi/v1/ussoi_pb.js'
import { Refusal } from './refusal.js'

const rule = (ruleId, trigger, enabled, threshold = 0) => ({ ruleId, trigger, enabled, threshold, builtIn: true })

const BUILT_IN = [
  rule('phone-offline', Trigger.PHONE_OFFLINE, true),
  rule('battery-low', Trigger.BATTERY_LOW, true, 20),
  rule('battery-hot', Trigger.BATTERY_HOT, true, 45),
  rule('charger-unplugged', Trigger.CHARGER_UNPLUGGED, false),
]

/** What can be fired on the control page, with the words of the phone app. */
const MESSAGES = {
  [Trigger.BATTERY_LOW]: 'The battery is low: 20 %.',
  [Trigger.MOVED]: 'The phone was moved.',
  [Trigger.SCREEN_ON]: 'The screen was turned on.',
}
/** How far a value must go back before a rule fires again. */
const MARGIN = 3

/** For each trigger: whether its cause is there, whether it is gone so that the rule may fire again, and the message. */
const CAUSES = {
  [Trigger.BATTERY_LOW]: ({ threshold }, now) => [now.batteryPercent <= threshold, now.batteryPercent >= threshold + MARGIN, `The battery is low: ${now.batteryPercent} %.`],
  [Trigger.BATTERY_CHARGED]: ({ threshold }, now) => [now.batteryPercent >= threshold, now.batteryPercent <= threshold - MARGIN, `The battery is charged: ${now.batteryPercent} %.`],
  [Trigger.BATTERY_HOT]: ({ threshold }, now) => [now.batteryTemperatureC >= threshold, now.batteryTemperatureC <= threshold - MARGIN, `The battery is hot: ${Math.round(now.batteryTemperatureC)} °C.`],
  [Trigger.SPEED_HIGH]: ({ threshold }, { location }) => {
    const kmh = location.speedMps * 3.6
    return [kmh >= threshold, kmh <= Math.max(0.5, threshold - MARGIN), `The phone moves fast: ${Math.round(kmh)} km/h.`]
  },
  [Trigger.AREA_LEFT]: ({ area }, { location }) => {
    const beyond = metersBeyond(area, location)
    return [beyond > location.accuracyM, beyond <= 0, `The phone is outside of ${area.name || 'its area'}.`]
  },
  [Trigger.AREA_ENTERED]: ({ area }, { location }) => {
    const beyond = metersBeyond(area, location)
    return [beyond <= 0, beyond > location.accuracyM, `The phone has entered ${area.name || 'its area'}.`]
  },
}

export class Events {
  #rules = BUILT_IN
  /** The rules whose cause is there now. A changed rule is another object, so it starts afresh. */
  #active = new Set()
  /** The rules that were compared before. */
  #seen = new WeakSet()
  #file
  alarm = { sound: false, light: false }

  support = { triggers: Object.values(Trigger).filter((value) => value > 0), alarmSound: true, alarmLight: true, areaCorners: true }

  /** @param {?URL} [file] keeps the rules for the next start. Without it they are forgotten */
  constructor(file = null) {
    this.#file = file
    if (!file) return
    try {
      this.#rules = fromJsonString(EventRulesSchema, readFileSync(file, 'utf8')).rules
    } catch {
      // The first run.
    }
  }

  rules() {
    return { rules: this.#rules }
  }

  save(wanted) {
    const at = this.#rules.findIndex(({ ruleId }) => ruleId === wanted.ruleId)
    const saved = { ...wanted, builtIn: at >= 0 && this.#rules[at].builtIn }
    this.#keep(at < 0 ? [...this.#rules, saved] : this.#rules.with(at, saved))
  }

  remove(ruleId) {
    if (this.#rules.some((one) => one.ruleId === ruleId && one.builtIn)) {
      throw new Refusal(ErrorCode.INVALID_ARGUMENT, 'This event comes with the app. It can only be switched off.')
    }
    this.#keep(this.#rules.filter((one) => one.ruleId !== ruleId))
  }

  #keep(rules) {
    this.#rules = rules
    if (this.#file) writeFileSync(this.#file, toJsonString(EventRulesSchema, create(EventRulesSchema, { rules })))
  }

  /** @returns {{trigger: number, message: string, alertSound: boolean}[]} what to report, empty when no rule watches for it */
  fire(trigger) {
    const found = this.#rules.filter((one) => one.enabled && one.trigger === trigger)
    if (!found.length || !MESSAGES[trigger]) return []
    found.forEach((one) => this.#sound(one))
    return [{ trigger, message: MESSAGES[trigger], alertSound: found.some((one) => one.alertSound) }]
  }

  /**
   * Compares the readings with the rules. Each fires once, and again after its cause was gone.
   * @param {object} now from telemetryNow()
   * @returns {object[]} what to report, as for `fire`
   */
  watch(now) {
    const fired = []
    for (const one of this.#rules) {
      if (!one.enabled || !CAUSES[one.trigger]) continue
      const [isThere, isGone, message] = CAUSES[one.trigger](one, now)
      // Inside from the start is not entering.
      const isFirst = !this.#seen.has(one)
      this.#seen.add(one)
      if (isGone) this.#active.delete(one)
      if (!isThere || this.#active.has(one)) continue
      this.#active.add(one)
      if (isFirst && one.trigger === Trigger.AREA_ENTERED) continue
      this.#sound(one)
      fired.push({ trigger: one.trigger, message, alertSound: one.alertSound })
    }
    return fired
  }

  #sound({ alarmSound, alarmLight }) {
    this.alarm = { sound: this.alarm.sound || Boolean(alarmSound), light: this.alarm.light || Boolean(alarmLight) }
  }
}
