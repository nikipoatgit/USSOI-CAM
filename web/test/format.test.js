import process from 'node:process'
import { afterEach, expect, it } from 'vitest'
import { clock, dateTime } from '../src/core/format.js'

const zone = process.env.TZ
afterEach(() => {
  if (zone === undefined) delete process.env.TZ
  else process.env.TZ = zone
})

it('writes times like toLocaleString, also in summer time and after the time zone changed', () => {
  for (const [name, offset] of [['UTC', 0], ['Asia/Kolkata', -330], ['America/New_York', 300], ['Australia/Lord_Howe', -660]]) {
    process.env.TZ = name
    expect(new Date(2026, 0, 1).getTimezoneOffset()).toBe(offset)
    for (const at of [0, 1_767_225_599_000, 1_783_000_000_123, Date.UTC(2026, 2, 8, 6, 59, 59), Date.UTC(2026, 2, 8, 7)]) {
      expect(clock(at)).toBe(new Date(at).toLocaleTimeString([], { hour12: false }))
      expect(dateTime(BigInt(at))).toBe(new Date(at).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short', hour12: false }))
    }
  }
})

it('does not fail for a time that a phone made up', () => {
  expect(dateTime(2n ** 62n)).toBe('Invalid Date')
})
