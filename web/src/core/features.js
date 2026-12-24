/** @file Hard-coded switches for parts of the web UI. */

/**
 * Messages, notifications and contacts of a phone. Off: only files are offered. The code stays as the reference for an
 * app of its own. The phone app has the same switch in android/app/build.gradle.kts.
 */
export const PERSONAL_DATA = false

/** What the page that shows them is called. */
export const DATA_NAME = PERSONAL_DATA ? 'Data' : 'Files'
