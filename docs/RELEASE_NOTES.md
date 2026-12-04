<!-- The release page text: only the version being released. Older versions are in CHANGELOG.md. -->
## New in 1.0.74 (beta)

**A beta pre-release, not Latest:** UPDATE and the phones don't offer it. Install it by hand to try it. With the phone app **DRAUPNE Flight 2.3.0-pc.67-beta** (attached): install it on each drone's phone by hand.

**Not flown.** Drones: tested on the bench, in ArduPilot SITL with the real phone app in Android emulators, and with virtual fleets. Fly it props off first. Rovers: see below.

### New: rovers (ArduRover, a Raspberry Pi 5 in place of the phone)
- A rover in the same DEVICE list, map and FLEET as the drones: **CONTROL ROVER**, camera picture, its own OSD (every element movable).
- Xbox pad: Menu held 1 s arms and disarms, triggers and left stick drive, right stick aims the camera, LB / RB zoom, A tracks what is at the crosshair, X / B diff locks, Y lights, D-pad the throttle limit.
- Link lost for 1 s: the rover stops and holds. Throttle is blocked while a diff lock is moving.
- **ROVER** menu (driving, camera, home, parked, warnings per rover, boot); SETUP > Set up a new vehicle > ROVER installs the Pi's program over SSH and checks the Pixhawk.
- DEMO and the tour have virtual rovers.

**Driven for real** (one rover, pad, over the mobile network): arming, steering, throttle and its limit, camera aim and zoom, TRACK, DISCONNECT; the Pi install on a fresh Pi.
**Built, not yet tried on a rover:** everything self-driving (GO HERE, routes, home, drive back after link loss, roads and trails), ROVER > BOOT (level, compass, steering reversed), overwatch, the controller remap, keyboard and TX16S driving, the setup's router, camera and Pixhawk pages. Wheels off the ground first.
**Not in the installer:** the Pi's program. Build it from source (`gradlew roverBundle`); the Pi install page says so.

### Changed for drones
- The controller card under the video is gone: SETUP > Set up the controller.
- DISPATCH, the ArduPilot flight-log download and the Mission Planner bridge are removed.
- Video modes are HIGH / MEDIUM / LOW / SURVIVAL. PICTURE AGE and STICKS AGE are off by default.
- The heading's number sits under the strip. "Phone" is "drone" or "device" in the texts.
- DEMO sits in the DEVELOPER menu (Advanced); Name map and Latency test are under Advanced.
- The tour starts with ROVER or DRONE and has no step counter.

### ArduPilot and the fleet (as prepared on 1 Dec)
- ArduPilot drones: modes on the OSD, PreArm texts in RC CHECK, the phone's own link-loss rule, SETUP > ArduPilot drone setup.
- MAP TOOLS > ROUTE: terrain routes, uploaded and read back, GO.
- FOLLOW GROUP (the WEDGE), DISCARD LEAD, SAFE TO AUTOLAUNCH and CALL RESERVE.
- DEMO: the airport with ten flyable WEDGE drones; call them with CALL RESERVE.

### Safety
- An ArduPilot drone no longer arms at PILOT UAV with the radio's ARM already on (also wrong in 1.0.73: until you update, ARM off before PILOT UAV). Proven in the SITL lab.
- Group flight: no deadlock after DISCARD LEAD with the point cut off.
- Watching another PC's armed flight no longer counts as a drone flying here.

### Fixes
- A drone lost while flown here shows its red LOST sign.
- PC setup opens on the first step not done.
- FLEET confirms a mode when the phone takes it; no stale TAKEOFF sign.
- Phone app: Betaflight's MSP API 1.48 (2026.6) shows green.

### From the evening of 1 Dec
- Faster wedge joins: reserves come in low, several at once, clear of the lead; following the lead comes first.
- CLEAR THE WAY for an old lead; ArduPilot's avoidance 10 m / 8 m.
- ArduPilot Drone setup: a beeper (Lost Copter Sound), RESTORE BACKUP, CANCEL on calibration, restart after a compass calibration.
- GO after LOI goes on; GUIDED POINT HERE on the ground autolaunches first; OUT OF ACTION in the air sends it home.
- The OSD copy's encoder in its own process: a crash there never stops the app.
- Map: cut-off drones' landing spots marked; a click rings a drone. DEMO: reserves twice as fast.

### Known
- Not flown, not tried on a real ArduPilot board. Self-driving never tried on a real rover.
- The long test runs were last complete before the newest rover changes; this release's own build ran the whole test suite.
- Rover: reverse starts slowly on the first rover (the Pixhawk's output ramp and the ESC); TRACK lets go on a light touch of the camera stick; in MANUAL the throttle limit is a few percent off; a rover that GO HERE armed stays armed on arrival.
- Open from 1 Dec: CLEAR THE WAY for an old lead (built, off), an avoidance margin in ArduPilot, F-080 (as in 1.0.73).

The whole list: [CHANGELOG](https://github.com/MelonNO/draupne-link/blob/beta/docs/CHANGELOG.md).
