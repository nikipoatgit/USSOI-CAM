---
name: find-phone
description: Find a lost or misplaced phone with its location and, if the user agrees, with a loud sound or its light.
---

# Find a phone

1. Call `get_status`. Give the location with its accuracy and its age, and a link of the form https://www.google.com/maps?q=LATITUDE,LONGITUDE
2. If the phone is offline or the location is old, call `get_route` for the last hours that have one, and say where it was last.
3. If the phone is online and probably near, ask the user whether it may make a loud noise. Only after a yes call `start_sos` with sound. Use light instead if it must be quiet.
4. When the user has found it, call `stop_sos`. Check with `get_status` that it is off.

Never start the sound without asking: it is very loud, and the phone can be near somebody's ear or in a meeting.
