/**
 * Stores everything the server keeps, in one SQLite file. {@link ussoi.db.Database} owns the file and the only thread
 * that runs SQL. Each store or log hands its work to that thread and returns a future, so callers on an event loop
 * never block. Phones and what belongs to them are in {@link ussoi.db.DeviceStore}, users and logins in
 * {@link ussoi.db.UserStore}.
 */
package ussoi.db;
