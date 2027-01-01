---
name: set-up-alerts
description: Set up what a phone watches for, such as leaving home, a low battery or being moved, so that people get alerts.
---

# Set up alerts

1. Call `get_status` and read `events`. Do not add what is there already: switch it on with `set_event`, or change it with `save_event` and its `event_id`.
2. Turn the wish into an event:
   - leaves home or a place: `area_left`; arrives: `area_entered`. Use the location of the phone only if the user says that it is there now. 200 m or more avoids false alerts.
   - someone takes it: `moved`, `screen_on` or `charger_unplugged`
   - driven too fast: `speed_high`
   - power: `battery_low`, `battery_hot`, `battery_charged`
   - connection: `phone_offline`, `wifi_lost`
3. Say in one sentence what you will add, then call `save_event`. Use `sos_sound` only if the user asks for a loud alarm on the phone.
4. Call `get_status` and check that the event is there and on.
5. Tell the user that alerts reach them in the browser only after they have allowed them there.

Use `remove_event` only for events that the user names. To stop one for a while, switch it off.
