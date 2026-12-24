# Shell and files of a phone

## Remote shell

Under **Admin > Phones**, **Shell** opens a terminal on a phone that is online. The user of the phone must first turn on *Allow remote shell* in the app's settings. You type your own password each time. The commands run with the rights of the app, and everything ends when you close the page.

What you type is stored in the command log of the phone, the output is not. So do not type passwords there. Without HTTPS others on the network could read along.

## Files

Under **Admin > Phones**, **Files** shows the files of a phone, and downloads files and folders. Nothing on the phone can be changed. The user of the phone must first turn on **Files** in the app's settings. You type your own password once each time you open it.

A folder arrives as a ZIP file. Files that could not be read are listed in `not-included.txt` inside it. A download that breaks off is shown as failed by the browser; start it again.

The folder lists you look at are saved on this server, so you can read them again while the phone is offline. Downloaded files are not kept here. Saved lists stay until you press **Delete saved data** or remove the phone. They are not encrypted in the `data` folder, so protect that folder and its backups.

The command log of the phone keeps who looked at the files and which were downloaded, not what was in them. Without HTTPS others on the network could read along.
