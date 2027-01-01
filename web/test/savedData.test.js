import { afterEach, expect, test, vi } from 'vitest'
import { gcm } from '@noble/ciphers/aes.js'
import { loadSavedData } from '../src/pages/admin/data/savedData.js'

afterEach(() => vi.unstubAllGlobals())

test('the same question at the same moment is one request, and a later one asks again', async () => {
  const visit = { browseSessionId: 'visit', key: new Uint8Array(32) }
  const nonce = Uint8Array.of(3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)
  const response = btoa(String.fromCharCode(...nonce, ...gcm(visit.key, nonce).encrypt(new Uint8Array())))
  const fetch = vi.fn(async () => Response.json({ response, savedAt: 5, hasMore: false, lastId: 7 }))
  vi.stubGlobal('fetch', fetch)
  const list = loadSavedData(visit, 'conversations', { path: undefined })
  const sync = loadSavedData(visit, 'conversations')
  const other = loadSavedData(visit, 'contacts')
  expect((await list).savedAt).toBe(5)
  expect((await sync).lastId).toBe(7n)
  await other
  expect(fetch).toHaveBeenCalledTimes(2)
  await loadSavedData(visit, 'conversations')
  expect(fetch).toHaveBeenCalledTimes(3)
})
