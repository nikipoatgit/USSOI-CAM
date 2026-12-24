import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { PROTOCOL_VERSION } from '../src/core/ControlClient.js'
import { RELEASE } from '../src/core/release.js'

const web = fileURLToPath(new URL('..', import.meta.url))
const shared = readFileSync(new URL('../../proto/version.properties', import.meta.url), 'utf8')
const value = (key) => new RegExp(`^${key}=(.+)$`, 'm').exec(shared)[1]

describe('versions', () => {
  it('are those of the app and the server', () => {
    expect(RELEASE).toBe(value('release'))
    expect(JSON.parse(readFileSync(`${web}package-lock.json`, 'utf8')).version).toBe(RELEASE)
    expect(PROTOCOL_VERSION).toBe(Number(value('protocol')))
    expect(Number(value('oldestProtocol'))).toBeLessThanOrEqual(PROTOCOL_VERSION)
  })

  // Old apps and stored data use the messages of the baseline. What to do when this fails: "Versions" in
  // proto/README.md.
  it('go with messages that older apps and stored data still understand', () => {
    const buf = (...args) => execFileSync('node_modules/.bin/buf', args, { cwd: web, encoding: 'utf8', stdio: 'pipe' })
    try {
      buf('lint', '../proto')
      buf('breaking', '../proto', '--against', '../proto/baseline.binpb', '--config', '{"version":"v2","breaking":{"use":["WIRE"]}}')
    } catch (error) {
      throw new Error(`The contract changed in a way that is not compatible:\n${error.stdout}${error.stderr}`, { cause: error })
    }
  }, 20_000)
})

describe('an open page', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('notices that the server was updated', async () => {
    vi.resetModules()
    const release = await import('../src/core/release.js')
    const { api } = await import('../src/api.js')
    const seen = []
    release.subscribe(() => seen.push(release.isOutdated()))
    const answer = (version) => vi.stubGlobal('fetch', async () => Response.json({}, { headers: version ? { 'X-USSOI-Version': version } : {} }))
    for (const same of [null, release.RELEASE]) {
      answer(same)
      await api('/api/auth/me')
    }
    expect(release.isOutdated()).toBe(false)
    answer('99.0.0')
    await api('/api/auth/me')
    await api('/api/auth/me')
    expect(seen).toEqual([true])
  })
})
