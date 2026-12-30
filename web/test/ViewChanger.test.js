import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ViewChanger } from '../src/core/ViewChanger.js'

const flush = async () => { for (let i = 0; i < 10; i++) await Promise.resolve() }
const view = (...cameraIds) => ({ cameraIds, layout: 1 })

let sent, answers, changer
beforeEach(() => {
  vi.useFakeTimers()
  sent = []
  answers = []
  changer = new ViewChanger({ send: (v) => { sent.push(v.cameraIds.join('')); return new Promise((resolve) => answers.push(resolve)) }, onChange: () => {} })
  changer.reported(view('a'))
})
afterEach(() => vi.useRealTimers())

describe('ViewChanger', () => {
  it('waits for the phone to show the view, not only for its answer', async () => {
    changer.want(view('b'))
    answers[0](true)
    await flush()
    expect(changer.wanted).toEqual(view('b'))
    changer.reported(view('b'))
    expect(changer.wanted).toBeNull()
  })
  it('sends of many fast wishes only the first and the newest', async () => {
    for (const id of ['b', 'c', 'd', 'e']) changer.want(view(id))
    expect(sent).toEqual(['b'])
    answers[0](true)
    changer.reported(view('b'))
    await flush()
    expect(sent).toEqual(['b', 'e'])
    expect(changer.wanted).toEqual(view('e'))
    answers[1](true)
    changer.reported(view('e'))
    await flush()
    expect(changer.wanted).toBeNull()
    expect(sent).toHaveLength(2)
  })
  it('goes back to the first view when that was asked for last', async () => {
    changer.want(view('b'))
    changer.want(view('a'))
    changer.reported(view('a')) // still from before the first request
    expect(changer.wanted).toEqual(view('a'))
    answers[0](true)
    await flush()
    expect(sent).toEqual(['b', 'a'])
  })
  it('sends nothing for what is already shown or already asked for', async () => {
    changer.want(view('a'))
    expect(sent).toEqual([])
    changer.want(view('b'))
    changer.want(view('c'))
    changer.want(view('b'))
    answers[0](true)
    changer.reported(view('b'))
    await flush()
    expect(sent).toEqual(['b'])
    expect(changer.wanted).toBeNull()
  })
  it('gives up a refused view, but still sends a newer one', async () => {
    changer.want(view('b'))
    answers[0](false)
    await flush()
    expect(changer.wanted).toBeNull()
    changer.want(view('c'))
    changer.want(view('d'))
    answers[1](false)
    await flush()
    expect(sent).toEqual(['b', 'c', 'd'])
  })
  it('does not say for ever that it changes', async () => {
    changer.want(view('b'))
    answers[0](true)
    await flush()
    vi.advanceTimersByTime(10_000)
    expect(changer.wanted).toBeNull()
  })
  it('forgets everything when the stream ends', async () => {
    changer.want(view('b'))
    changer.want(view('c'))
    changer.clear()
    answers[0](true)
    await flush()
    expect(sent).toEqual(['b'])
    expect(changer.wanted).toBeNull()
  })
})
