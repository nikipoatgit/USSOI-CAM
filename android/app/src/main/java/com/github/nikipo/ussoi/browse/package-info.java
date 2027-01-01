/**
 * Lets an admin look at the files, messages, calls, notifications and contacts of this phone, read only.
 * {@link com.github.nikipo.ussoi.browse.BrowseManager} is the main class. It opens one session and a few downloads,
 * each with a socket and a thread of its own. A session passes each request to a reader and sends the answer in parts.
 * Each kind of data has its own switch in the settings of the app. Builds without {@code personalData} offer files
 * only; the other kinds are then always off.
 */
package com.github.nikipo.ussoi.browse;
