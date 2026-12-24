/** @file Parts of the website that are loaded when they are needed. */

import { lazy } from 'react'
import { markOutdated } from '../core/release.js'
import { NotLoaded } from './ui.jsx'

/**
 * Like React's `lazy`, but a failure shows a message instead of an empty page. After an update of the server the files
 * of an open page are gone, because their names change with their content.
 *
 * @param {function(): Promise<{default: import('react').ComponentType}>} load for example `() => import('./Map.jsx')`
 * @returns {import('react').ComponentType}
 */
export const lazyPart = (load) =>
  lazy(() =>
    load().catch(() => {
      markOutdated()
      return { default: NotLoaded }
    }),
  )
