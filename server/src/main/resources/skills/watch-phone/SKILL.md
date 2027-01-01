---
name: watch-phone
description: Keep watching a phone for some time and tell the user as soon as something happens.
---

# Watch a phone

1. Agree on what matters and for how long. If the user says nothing, watch for all alerts for 15 minutes.
2. Call `get_status` once. Check under `events` that the phone watches for it and that this event is on. If not, tell the user; if you have `save_event`, offer to add it.
3. Call `wait_for_alert` again and again until the time is over. An empty list means that nothing happened.
4. On an alert, call `get_status` and tell the user at once what happened, when, and where the phone is now. Then go on.
5. Between two waits call `get_alerts` if an answer took long, because an alert in between is not in the next wait.
6. At the end say what happened, or that nothing did.

If the user wants to be told for days, do not keep waiting. The phone watches by itself: an event that is on alerts people also without an agent.
