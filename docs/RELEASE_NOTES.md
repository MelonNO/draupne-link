<!-- The release page text: only the version being released. Older versions are in CHANGELOG.md. -->
## New in 1.0.73

With the phone app **DRAUPNE Flight 2.3.0-pc.64** - update the phones (UPDATE PHONE APP, or SETUP > Set up a new drone). 1.0.72's Drone setup fix is in it too.

**A week on the test bench** (the real app with made-up drones, the real phone app in an Android emulator on Android 8 to 15 and on one real phone, Betaflight as a program, nights of flying, sleeping and bad links, the link's packets fuzzed for hours) - **not yet flown on a drone.** Fly it props off first.

**Tailscale only:** the phone app answers, and the PC listens for phones and other PCs, on Tailscale only. Keep Tailscale on on the PC and on every drone's phone.

**Before UPDATE PHONE APP:** on each drone's phone allow "Install unknown apps" for DRAUPNE Flight once (Android settings).

### Safety
- The motor test, CALIBRATE and Drone setup's tools work only on the board Drone setup read, and write nothing to an armed drone.
- A test motor stops even when the window hangs. A motor's direction is saved only with "Propellers removed" ticked, after one question.
- Right after a (re)connect, "armed: not known yet" counts as armed.
- Phone app: the ARM switch left on, a late stick frame or an app just restarted no longer arms a resting drone. While armed the touch lock is on by itself, and Stop needs a 3 s hold.

### Link
- After a short fade, commands are done once: no black picture, no camera swap, no second RECORD.
- A damaged or stray answer counts for nothing. LINK READY no longer comes 4 s late after a cut.
- PILOT UAV unanswered says why it likely is.
- Phone app: it comes back by itself after an error on Android 8 and 9 and on a phone with no screen lock; after PILOT UAV wakes it, its screen stays over the lock screen.

### Drone setup
- No lost-link beeping while Drone setup is open (1.0.72).
- The ESC row turns red, with words, when an ESC doesn't answer Read ESCs.
- "Betaflight set up" only when every row is set. BY HAND names the cell count it writes.
- ANGLE stays on the flight mode switch on Betaflight older than 2025.12; a Betaflight built without GPS is no longer taken as GPS on.
- The orientation check asks before it saves a compass alignment.

### Map, files and screen
- NOTAMs copied from web pages are read whole. KML from Google Earth, My Maps and QGIS comes in whole. DOWNLOAD AREA's PAUSE works.
- Ground above 3,277 m is read at its height; out at sea the ground is the sea.
- On a full disk the app opens, a recording that stops says so and starts again when there is room, and no broken or empty files are left.
- OSD: LINK HISTORY (the last 30 s), LINK LOST only after a link was up, "RC OFF - TURN ARM OFF", "LINK BACK - MOVE ROLL OR PITCH TO FLY".
- COPY says so when the clipboard is busy.
- The app no longer closes by itself on some picture sizes or a damaged stream.

### Phone app 2.3.0-pc.64
- Its main screen scrolls when the cards don't fit. Its data goes to no backup; recordings stay out of the gallery.
- The beeper comes back after a sleep. A phone clock set back no longer stops the sticks.

### Known
- **Read ESCs** after CONFIRM, or after the flight controller restarted with the battery in, can leave motor 1 without power although its ESC looks fine: unplug and plug the battery before flying.
