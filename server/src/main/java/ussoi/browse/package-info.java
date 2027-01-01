/**
 * Lets an admin look at the files, messages, calls, notifications and contacts of a phone, and download files.
 * {@link ussoi.browse.BrowseSession} passes requests to the phone and its answers to the browser, and saves the answers
 * on the way. {@link ussoi.browse.BrowseGrantRegistry} remembers which login gave the password, so that saved data can
 * be read while the phone is offline. {@link ussoi.browse.Download} streams one file or folder from the phone into an
 * HTTP answer and never stores it.
 */
package ussoi.browse;
