import { afterEach, expect, test, vi } from 'vitest'
import { loadSaved } from '../src/pages/admin/data/saved.js'

afterEach(() => vi.unstubAllGlobals())

test('the same question at the same moment is one request, and a later one asks again', async () => {
  const fetch = vi.fn(async () => Response.json({ reply: '', savedAt: 5, more: false, lastId: 7 }))
  vi.stubGlobal('fetch', fetch)
  const list = loadSaved('visit', 'conversations', { path: undefined })
  const sync = loadSaved('visit', 'conversations')
  const other = loadSaved('visit', 'contacts')
  expect((await list).savedAt).toBe(5)
  expect((await sync).lastId).toBe(7n)
  await other
  expect(fetch).toHaveBeenCalledTimes(2)
  await loadSaved('visit', 'conversations')
  expect(fetch).toHaveBeenCalledTimes(3)
})
