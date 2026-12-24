/**
 * Roles and cryptography for logins. {@link ussoi.auth.Passwords} hashes passwords, {@link ussoi.auth.SealedBox} opens
 * encrypted requests, and {@link ussoi.auth.Challenges} makes sure each one counts only once.
 * {@link ussoi.auth.RateLimiter} slows down guessing. Nothing here knows the database or the network.
 */
package ussoi.auth;
