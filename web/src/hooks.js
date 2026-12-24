import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react'
import { api } from './api.js'

/** { user: {userId, name, role}, recheck } for every page behind RequireUser. */
export const UserContext = createContext(null)
export const useUser = () => useContext(UserContext)

const TIMEOUT_MS = 15_000

/**
 * Calls an API path now, every `everyMs` while the tab is in view, and on reload(). Keeps the last good data on errors.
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

/** Asks the operator, then removes something through an API path and calls `onDone`. */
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

export function useNow(everyMs = 1000) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), everyMs)
    return () => clearInterval(timer)
  }, [everyMs])
  return now
}
