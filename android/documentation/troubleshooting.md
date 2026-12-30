# Phone problems

| What you see | What to do |
|---|---|
| The server refused this phone | Check room and password |
| "Update the app" or "Update the server" | Update that side. The phone then connects by itself within a minute |
| The ground station is not listed | Phone and server must be on the same network, and some guest Wi-Fi networks keep devices apart. Use **Enter address** |
| It is listed, but there is no connection | A firewall on the server computer probably blocks its port, 8080 by default |
| No connection, trying again | The line below it gives the reason. Check the address and the network |
| Online, but no video | A firewall blocks UDP between phone and browser. Use another network, or let an administrator add a TURN server on the ground station. If one is there, set *TURN servers* to *All servers* under *Network* in the browser |
| A USB camera is not listed | Many phones do not support USB cameras; the app can use only those that Android itself offers. Try another cable or a powered hub |
| Some cameras cannot be shown or recorded together | The phone cannot run them at the same time. Show or record one of them at a time |
| It stops when the screen is off | Allow *Background use* under Needs attention. Some makers have an extra battery setting |
| It does not come back after the phone restarts | Turn on *Stay connected* in Settings and allow *Auto launch* if it is listed there. Unlock the phone once. After *Force stop*, open the app |

Logs are in the `log` folder inside the folder you chose.
