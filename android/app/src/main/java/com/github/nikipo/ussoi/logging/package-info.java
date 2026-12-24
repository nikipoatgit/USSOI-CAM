/**
 * The log of the app. {@link com.github.nikipo.ussoi.logging.AppLog} is the main class and the only public one.
 * Each line goes to logcat at once and through a queue to one writer thread. The thread appends it to rotating files in
 * the folder the user chose, or in the app's own storage.
 */
package com.github.nikipo.ussoi.logging;
