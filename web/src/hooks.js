import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react'
import { api } from './api.js'

/**
 * `{ user: {userId, name, role}, recheck }` for every page behind RequireUser. `recheck` asks the server again who is
 * signed in, and leads to the login page when the session has ended.
 */
export const UserContext = createContext(null)
/** Reads the UserContext: the signed-in user and `recheck`. Use it only inside RequireUser. */
export const useUser = () => useContext(UserContext)

const TIMEOUT_MS = 15_000

/**
 * Calls an API path at once, every `everyMs` while the tab is in view, and on `reload()`. It keeps the last good data
 * on errors. A 401 makes RequireUser check the session.
 *
 * @param {string} path the API path
 * @param {object} [options]
 * @param {object} [options.body] request fields; a change of their values calls again
 * @param {number} [options.everyMs] time between calls in milliseconds, 0 to call once
 * @returns {{data: any, error: ?string, reload: function(): Promise<void>}} `data` is null until the first answer;
 *   `error` is text for the operator, or null after a good call
 */
export function useApi(path, { body, everyMs = 0 } = {}) {
  const [result, setResult] = useState({ data: null, error: null })
  const { recheck } = useUser()
  const bodyJson = JSON.stringify(body ?? {})
  const newest = useRef(0)
  const shown = useRef(0) // a late answer counts unless a newer one is already shown

  const reload = useCallback(async () => {
    const call = ++newest.current
    try {
      const data = await api(path, JSON.parse(bodyJson), TIMEOUT_MS)
      if (call > shown.current) {
        shown.current = call
        setResult({ data, error: null })
      }
    } catch (error) {
      if (call > shown.current) {
        shown.current = call
        setResult((last) => ({ data: last.data, error: error.message }))
      }
      if (error.status === 401) recheck()
    }
  }, [path, bodyJson, recheck])

  useEffect(() => {
    const first = setTimeout(reload)
    if (!everyMs) return () => clearTimeout(first)
    const poll = () => document.hidden || reload()
    const timer = setInterval(poll, everyMs)
    document.addEventListener('visibilitychange', poll)
    return () => {
      clearTimeout(first)
      clearInterval(timer)
      document.removeEventListener('visibilitychange', poll)
    }
  }, [reload, everyMs])

  return { ...result, reload }
}

/**
 * Asks the operator, then removes something through an API path and calls `onDone`.
 *
 * @param {string} path the API path that removes
 * @param {function(): (Promise<void>|void)} onDone runs after a success, usually to reload the list
 * @returns {{remove: function(string, object): Promise<void>, removeError: ?string}} `remove(question, body)` does
 *   nothing when the operator says no; `removeError` is the text of the last failure
 */
export function useRemove(path, onDone) {
  const [removeError, setRemoveError] = useState(null)
  const remove = async (question, body) => {
    if (!window.confirm(question)) return
    try {
      await api(path, body)
      setRemoveError(null)
      await onDone()
    } catch (failure) {
      setRemoveError(failure.message)
    }
  }
  return { remove, removeError }
}

/**
 * The current time, which draws the component again at each step.
 *
 * @param {number} [everyMs] step in milliseconds
 * @returns {number} this computer's time in milliseconds since 1970
 */
export function useNow(everyMs = 1000) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), everyMs)
    return () => clearInterval(timer)
  }, [everyMs])
  return now
}
