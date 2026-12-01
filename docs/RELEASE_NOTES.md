<!-- The release page text: only the version being released. Older versions are in CHANGELOG.md. -->
## New in 1.0.74 (beta)

**A beta pre-release, not Latest:** UPDATE and the phones don't offer it. Install it by hand to try it. With the phone app **DRAUPNE Flight 2.3.0-pc.66-beta** (attached): install it on each drone's phone by hand.

**Not flown.** Tested on the bench: the real app, ArduPilot SITL with the real phone app in Android emulators, virtual fleets. Fly it props off first.

### New: ArduPilot and the fleet
- ArduPilot drones: modes on the OSD, PreArm texts in RC CHECK, the phone's own link-loss rule, SETUP > ArduPilot drone setup.
- MAP TOOLS > ROUTE: terrain routes, uploaded and read back, GO.
- DISPATCH, FOLLOW GROUP (the WEDGE), DISCARD LEAD, SAFE TO AUTOLAUNCH and CALL RESERVE.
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
- Drone setup: no beeping between Betaflight page choices.

### Known
- Not flown, not tried on a real ArduPilot board.
- Open questions: CLEAR THE WAY for an old lead (built, off), an avoidance margin in ArduPilot, the OSD copy's encoder out of the app (one native crash in the lab), F-080 (as in 1.0.73).

The whole list: [CHANGELOG](https://github.com/MelonNO/draupne-link/blob/beta/docs/CHANGELOG.md).
