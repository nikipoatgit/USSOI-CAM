---
name: phone-report
description: Write a report about a phone for a day or another time, with battery, connection, places, alerts and what was done.
---

# Report about a phone

1. Settle the time. If the user names none, take the last 24 hours. Tools use UTC; write the times in the time zone of the user if you know it.
2. Call `get_history` for the time. Ask again for a shorter part where something changed suddenly.
3. Call `get_route`, for at most 24 hours at once.
4. Call `get_alerts` and `get_commands`, and leave out what is outside the time.
5. Write the report:
   - the summary in two sentences
   - battery: lowest, highest, when it charged
   - connection: networks, and gaps without readings
   - places: where it stayed and about how far it went
   - alerts and commands, oldest first

A gap in the readings can mean that the phone was offline or that the log was off. Say that it is a gap, not why. Do not guess names of places from coordinates unless you can look them up.
