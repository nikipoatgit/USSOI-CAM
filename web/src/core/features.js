/** @file Hard-coded switches for parts of the web UI. */

/**
 * Messages (SMS), calls, notifications and contacts of a phone. If false, only files are offered. The phone app has the same
 * switch in android/app/build.gradle.kts; change both together.
 */
export const PERSONAL_DATA = true

/** What the page that shows them is called. */
export const DATA_NAME = PERSONAL_DATA ? 'Data' : 'Files'
