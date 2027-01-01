import { expect, it } from 'vitest'
import { activityText } from '../src/core/adminLogs.js'
import { newArea } from '../src/core/area.js'
import { addableKinds, distanceText, newRule, ruleDetail, ruleProblem, watchedAreas } from '../src/core/events.js'
import { noticeOf } from '../src/core/notice.js'
import { newSecret, setupUri } from '../src/core/twoStep.js'
import { DeviceEvent_Level as Level, EventTrigger as Trigger } from '../src/gen/ussoi/v1/ussoi_pb.js'

const HOME = { latitude: 45, longitude: 9 }

it('writes distances for people', () => {
  expect([320.4, 1000, 1449].map(distanceText)).toEqual(['320 m', '1 km', '1.4 km'])
})

it('offers only what the phone can, and plain kinds once', () => {
  const support = { triggers: [Trigger.BATTERY_LOW, Trigger.MOVED, Trigger.AREA_LEFT] }
  const labels = (rules) => addableKinds(support, rules).map((kind) => kind.trigger)
  expect(labels([])).toEqual([Trigger.BATTERY_LOW, Trigger.AREA_LEFT, Trigger.MOVED])
  expect(labels([{ trigger: Trigger.MOVED }, { trigger: Trigger.BATTERY_LOW }])).toEqual([Trigger.BATTERY_LOW, Trigger.AREA_LEFT])
  expect(addableKinds(undefined, [])).toEqual([])
})

it('makes rules that can be saved', () => {
  const area = newRule(Trigger.AREA_LEFT, HOME)
  expect(ruleProblem(area)).toBeNull()
  expect(area.ruleId).toMatch(/^[A-Za-z0-9_-]{1,64}$/)
  expect(ruleProblem(newRule(Trigger.AREA_LEFT))).toMatch(/map/)
  expect(ruleProblem({ ...newRule(Trigger.BATTERY_LOW), threshold: 0 })).toMatch(/1 to 100/)
  expect(ruleProblem(newRule(Trigger.MOVED))).toBeNull()
  expect(ruleDetail({ trigger: Trigger.AREA_LEFT, area: newArea('square', HOME, 1000) })).toBe('square, 1 km around 45.0000, 9.0000')
  expect(watchedAreas([area, { ...area, enabled: false }, newRule(Trigger.MOVED)])).toEqual([area.area])
})

it('describes a rule', () => {
  expect(ruleDetail({ trigger: Trigger.BATTERY_LOW, threshold: 20, alarmSound: true, alarmLight: true })).toBe('At 20 % or less · SOS sound and light')
  expect(ruleDetail({ trigger: Trigger.AREA_LEFT, area: { ...HOME, radiusM: 500, name: 'Home' } })).toBe('Home, 500 m around 45.0000, 9.0000')
  expect(ruleDetail({ trigger: Trigger.MOVED })).toBe('')
  expect(ruleDetail({ trigger: Trigger.STORAGE_LOW, threshold: 2, alertSound: true })).toBe('At 2 GB free or less · Alert with sound')
  expect(ruleProblem({ ...newRule(Trigger.SPEED_HIGH), threshold: 120 })).toBeNull()
})

it('shows an alert above the controls, but not what the top line says', () => {
  const event = { id: 1, level: Level.WARN, component: 'events', message: 'x' }
  expect(noticeOf([{ ...event, trigger: Trigger.MOVED }], 0, [])).not.toBeNull()
  expect(noticeOf([{ ...event, trigger: Trigger.PHONE_OFFLINE }], 0, [])).toBeNull()
})

it('writes the activity as one line', () => {
  expect(activityText({ component: 'request', message: 'set_alarm', detail: 'sound' })).toBe('SOS: sound')
  expect(activityText({ component: 'login', message: 'logged out', detail: null })).toBe('Logged out')
})

it('makes secrets that authenticator apps read', () => {
  expect(newSecret()).toMatch(/^[A-Z2-7]{32}$/)
  expect(setupUri('ABC', 'admin', 'gs.test:80')).toBe('otpauth://totp/USSOI%20gs.test%3A80%3Aadmin?secret=ABC&issuer=USSOI%20gs.test%3A80')
})
