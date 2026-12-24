/** @file Finds out that the server was updated while this page was open. */

import { useSyncExternalStore } from 'react'
import { version } from '../../package.json'

/** Version of this website. The server that sent the page has the same one. */
export const RELEASE = version

let outdated = false
const listeners = new Set()

/** Remembers that the page no longer fits the server. It stays so until the page is loaded again. */
export function markOutdated() {
  outdated = true
  for (const listener of listeners) listener()
}

/**
 * Compares the page with the server.
 * @param {string | null | undefined} serverVersion what the server says, empty when it says nothing
 */
export function noteServerVersion(serverVersion) {
  if (serverVersion && serverVersion !== RELEASE && !outdated) markOutdated()
}

/** Calls the listener when the page becomes outdated. @returns {function(): void} ends it */
export const subscribe = (listener) => {
  listeners.add(listener)
  return () => listeners.delete(listener)
}

/** Whether the server was updated since this page was loaded. */
export const isOutdated = () => outdated

/** The same for a component, which is drawn again when it changes. @returns {boolean} */
export const useOutdated = () => useSyncExternalStore(subscribe, isOutdated)
