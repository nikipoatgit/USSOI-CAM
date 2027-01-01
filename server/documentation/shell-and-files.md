# Shell and data of a phone

## Remote shell

Under **Admin > Phones**, **Shell** opens a terminal on a phone that is online. The user of the phone must first turn on *Allow remote shell* in the app's settings. You type your own password each time. The commands run with the rights of the app, and everything ends when you close the page.

What you type is stored in the command log of the phone, the output is not. So do not type passwords there. Without HTTPS others on the network could read along.

## Files, messages, calls, notifications and contacts

Under **Admin > Phones**, **Data** shows these, and downloads files and folders. Nothing on the phone can be changed. The user of the phone must first turn on each of the five in the app's settings. You type your own password once each time you open it.

Messages are SMS only, without MMS and chat messages. Calls are the list of calls, not recordings of them. Notifications are kept on the phone from the moment the switch is turned on, also dismissed ones.

All of this is encrypted on its way from the phone to the server and to your browser, also without HTTPS. Only downloaded files are not: use HTTPS for those outside a trusted network.

A folder arrives as a ZIP file. Files that could not be read are listed in `not-included.txt` inside it. A download that breaks off is shown as failed by the browser; start it again.

What you look at is saved on this server: folder lists, contacts, and all text messages, calls and notifications, also those deleted on the phone later. So you can read them again while the phone is offline, and next time the phone sends only what is new. New messages, calls and notifications arrive when somebody opens the page, not by themselves. Downloaded files are not kept here.

Saved data stays until you press **Delete saved data** or remove the phone. It is encrypted in the database with the key in `data/saved-data.key`; only times and the paths of folders can be read there. Whoever has the whole `data` folder has the key too, so protect that folder and its backups: text messages often hold login codes.

The command log of the phone keeps who looked at what kind of data and which files were downloaded, not what was in them.
