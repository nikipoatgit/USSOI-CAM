---
name: look-around
description: See what is around a phone by taking photos with its cameras, once or again and again, and say what changed.
---

# Look around with a phone

1. Call `get_status`. The phone must be online. Look at `cameras` for the names, such as Back and Front.
2. Call `take_photo`. If the user names no camera, take the back one. To see everything, take one with each camera, one after the other.
3. Describe what matters for the question, not everything. Say if it is dark, blurred or covered. A black picture usually means that the phone lies on that camera.
4. For small text or something far away, take it again with a larger `long_side`.
5. To watch something, take a photo every minute or as often as the user wants, compare it with the last one, and only speak when something changed. Agree first on how long.

The photo is not stored on the phone. People may be in it: do not try to find out who they are.
