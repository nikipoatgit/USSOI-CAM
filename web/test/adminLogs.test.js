import { expect, it } from 'vitest'
import { COMMAND_COLUMNS, commandsCsv, csvRows, graphLines, spanOf, telemetryCsv } from '../src/core/adminLogs.js'

it('covers whole days', () => {
  const span = spanOf('2026-01-31', '2026-02-01')
  expect(new Date(span.from).getHours()).toBe(0)
  expect(span.to - span.from).toBe(48 * 3_600_000)
  expect(spanOf('2026-02-02', '2026-02-01')).toBeNull()
  expect(spanOf('', '2026-02-01')).toBeNull()
})

it('downloads every batch once', async () => {
  const stored = [1, 2, 3, 4, 5].map((n) => ({ timestamp: n * 10, id: n, batteryPercent: n, userId: 'u', command: 'stop_stream' }))
  const api = async (path, { from, beforeId = Infinity }) =>
    path === '/api/admin/telemetry/list' ? stored.filter((r) => r.timestamp >= from).slice(0, 2) : stored.filter((r) => r.id < beforeId).reverse().slice(0, 2)
  const lines = async (csv) => (await csv).join('').trim().split('\r\n')
  const telemetry = await lines(telemetryCsv(api, { deviceId: 'd', from: 0, to: 100 }))
  expect(telemetry).toHaveLength(6)
  expect(telemetry[5]).toMatch(/^1970-01-01T00:00:00.050Z,5,,/)
  expect(await lines(commandsCsv(api, { deviceId: 'd', from: 0, to: 100 }))).toHaveLength(6)
})

it('writes text that a spreadsheet does not run', () => {
  const row = { timestamp: 0, userId: '=1+1', command: 'a', detail: 'x, "y"', result: null }
  expect(csvRows([row], COMMAND_COLUMNS)).toBe('1970-01-01T00:00:00.000Z,\'=1+1,a,"x, ""y""",\r\n')
})

it('breaks the line where nothing was sent', () => {
  const points = [0, 60_000, 600_000].map((at) => ({ at, value: 50 }))
  expect(graphLines(points, { from: 0, to: 1_000_000 }, 0, 100)).toEqual([[[0, 50], [60, 50]], [[600, 50]]])
})
