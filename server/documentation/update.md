# Backup and update

Stop the server and copy the [`data` folder](settings.md#where-the-files-are). It holds the accounts, rooms, tunnel addresses and TURN passwords, so keep the copy private. Copy the whole folder: without `saved-data.key` the saved messages, calls, notifications, contacts and folder lists of the phones cannot be read any more. A database of version 2 is not taken over: it is renamed to `users.db.v2-backup`, and you start with an empty one.

The server looks for a new version on GitHub when it starts and once a day. If there is one, it prints both versions, and the bell on the **Admin** page shows it. It installs nothing by itself, and without internet it says nothing.

To update an installed server, stop it and install the new file over it. The Linux service restarts by itself.

**Update the server first, then the phones.** A newer server also works with apps that are a little older; if not, the phone says which side to update and connects by itself afterwards. Pages that were open during the update show *Reload to update*.

If a new version changes the database, the server first copies it to `data/ussoi-schema-N.db`. A copy from a server before saved data was encrypted holds it unencrypted; such copies are deleted after 30 days. To go back to the version before, stop the server, delete `ussoi.db`, `ussoi.db-wal` and `ussoi.db-shm`, rename the copy to `ussoi.db` and start the old server. What was saved after the update is then lost. The copy is as private as the database, and is deleted after 30 days.
