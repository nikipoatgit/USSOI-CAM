---
name: check-phone
description: Check whether a phone is fine and say what needs attention. Use it for questions such as how is my phone, or is everything OK.
---

# Check a phone

1. If there is a tool `list_phones`, call it. Check the phone that the user means, or all of them if they name none.
2. Call `get_status` and `get_alerts` (limit 10) for each phone. Call `get_device` if storage matters.
3. Look for what needs attention:
   - offline, or a reading that is old
   - battery below 20 percent, or hotter than 45 degrees Celsius
   - a failed recording, or less than 2 GB of free storage
   - SOS that is on
   - alerts since the last day
4. Answer with one line for each phone first: fine, or what is wrong. Then only the details that matter.

Say how old the values are when the phone is offline. Do not change anything during a check.
