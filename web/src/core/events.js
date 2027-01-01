/** @file The events of a phone in words: what its rules watch for, and the values a new rule begins with. */

import { newArea, shapeOf, sizeOf } from './area.js'
import { EventTrigger as Trigger } from '../gen/ussoi/v1/ussoi_pb.js'

/** The size of a new area, in meters. */
export const FIRST_SIZE = 500

/** A distance for people, for example `320 m` or `1.4 km`. */
export const distanceText = (m) => (m < 1000 ? `${Math.round(m)} m` : `${Number((m / 1000).toFixed(1))} km`)

/**
 * What can be watched, in the order of the list. `unit` is that of the limit, and `limit` its first value. It fires at the limit or
 * above it, or `below` it. `highest` is the highest limit, else 100. `noAlarm`:
 * the phone cannot give an alarm for it.
 */
const KINDS = [
  { trigger: Trigger.PHONE_OFFLINE, label: 'Phone goes offline', noAlarm: true },
  { trigger: Trigger.BATTERY_LOW, label: 'Battery is low', unit: '%', limit: 20, below: true },
  { trigger: Trigger.BATTERY_HOT, label: 'Battery is hot', unit: '°C', limit: 45 },
  { trigger: Trigger.BATTERY_CHARGED, label: 'Battery is charged', unit: '%', limit: 100 },
  { trigger: Trigger.CHARGER_UNPLUGGED, label: 'Charger is unplugged' },
  { trigger: Trigger.CHARGER_PLUGGED_IN, label: 'Charger is plugged in' },
  { trigger: Trigger.AREA_LEFT, label: 'Phone leaves an area', hasArea: true },
  { trigger: Trigger.AREA_ENTERED, label: 'Phone enters an area', hasArea: true },
  { trigger: Trigger.SPEED_HIGH, label: 'Phone moves too fast', unit: 'km/h', limit: 50, highest: 1000 },
  { trigger: Trigger.MOVED, label: 'Phone is moved' },
  { trigger: Trigger.SCREEN_ON, label: 'Screen is turned on' },
  { trigger: Trigger.PHONE_RESTARTED, label: 'Phone is restarted' },
  { trigger: Trigger.WIFI_LOST, label: 'Wi-Fi is lost' },
  { trigger: Trigger.STORAGE_LOW, label: 'Storage is almost full', unit: 'GB free', limit: 2, highest: 1000, below: true },
  { trigger: Trigger.USB_UNPLUGGED, label: 'USB device is unplugged' },
]

/** One that a newer app knows and this page does not. */
const UNKNOWN = { label: 'Other event' }

/** How a trigger is called and what it needs. */
export const kindOf = (trigger) => KINDS.find((kind) => kind.trigger === trigger) ?? UNKNOWN

/**
 * The kinds that can be added on this phone. Those without a choice are left out when they are in the list already.
 * @param {?object} support `DeviceHello.event_support`
 * @param {object[]} rules
 */
export const addableKinds = (support, rules) =>
  KINDS.filter(
    (kind) =>
      support?.triggers.includes(kind.trigger) && (kind.hasArea || kind.limit || !rules.some((rule) => rule.trigger === kind.trigger)),
  )

/** Size, shape and middle of an area, in words. */
function areaText(area) {
  const shape = shapeOf(area)
  const size = sizeOf(area)
  const what = shape === 'circle' ? distanceText(size) : [shape ?? 'fence', size && distanceText(size)].filter(Boolean).join(', ')
  return `${what} around ${area.latitude.toFixed(4)}, ${area.longitude.toFixed(4)}`
}

/** What a rule adds to its kind, in words: its limit or area, and the alarm. Empty for a plain one. */
export function ruleDetail({ trigger, threshold, area, alertSound, alarmSound, alarmLight }) {
  const { unit, hasArea, below } = kindOf(trigger)
  const alarm = [alarmSound && 'sound', alarmLight && 'light'].filter(Boolean).join(' and ')
  return [
    unit && (below ? `At ${threshold} ${unit} or less` : `At ${threshold} ${unit} or more`),
    hasArea && area && [area.name, areaText(area)].filter(Boolean).join(', '),
    alertSound && 'Alert with sound',
    alarm && `SOS ${alarm}`,
  ]
    .filter(Boolean)
    .join(' · ')
}

/**
 * A new rule, switched on.
 * @param {number} trigger
 * @param {{latitude: number, longitude: number}} [location] where the phone is, for the middle of an area
 */
export function newRule(trigger, location) {
  const kind = kindOf(trigger)
  // Not randomUUID(), which plain HTTP does not have.
  const id = [...crypto.getRandomValues(new Uint8Array(8))].map((byte) => byte.toString(16).padStart(2, '0')).join('')
  const area = location && newArea('circle', location, FIRST_SIZE)
  return {
    ruleId: `user-${id}`,
    trigger,
    enabled: true,
    threshold: kind.limit ?? 0,
    alertSound: false,
    alarmSound: false,
    alarmLight: false,
    ...(kind.hasArea && { area }),
  }
}

/** Why a rule cannot be saved yet, or null. */
export function ruleProblem({ trigger, threshold, area }) {
  const { limit, hasArea, highest = 100 } = kindOf(trigger)
  if (limit && !(Number.isInteger(threshold) && threshold >= 1 && threshold <= highest)) return `The limit must be a whole number from 1 to ${highest}.`
  if (hasArea && !area) return 'Press on the map to choose the area.'
  return null
}

/** The areas of the rules that are on, each once, for the map. */
export const watchedAreas = (rules = []) => rules.filter((rule) => rule.enabled && rule.area).map((rule) => rule.area)
