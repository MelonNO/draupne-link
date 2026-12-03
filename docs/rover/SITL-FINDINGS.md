# ArduRover in the simulator: what the rover's Pixhawk really does (2026-12-01)

Every answer below was measured on ArduPilot's own ArduRover running as a program on this PC (SITL), loaded with
the real rover's Pixhawk values (read from it on 2026-12-01), and driven over MAVLink the way the Pi drives it:
a ground-station heartbeat once a second and RC_CHANNELS_OVERRIDE at 20 Hz from system id 255. Times are wall-clock
milliseconds from the moment the simulated Pi stopped (or did something), taken from the rover's own messages
(HEARTBEAT and SERVO_OUTPUT_RAW requested at 10 / 20 Hz). The raw logs are in
`%LOCALAPPDATA%\DraupneRover\sitl\results\<experiment>.log` on the PC that ran them; the code is
`src/test/java/de/droiddrone/pc/sitl/RoverSitlExperiments.java` (one test method per experiment).

## The simulator

- **Firmware:** ArduRover **V4.7.3** (git 7881f752), ArduPilot's Windows SITL build from
  `firmware.ardupilot.org/Tools/MissionPlanner/sitl/RoverStable` (ArduRover.elf + Cygwin DLLs, the same way the
  Copter lab got ArduCopter). The same version as the real Pixhawk 6X, so every parameter name below is the 4.7 name:
  `MAV_GCS_SYSID` (was SYSID_MYGCS), `MAV_SYSID` (was SYSID_THISMAV), `ARMING_SKIPCHK` (replaces ARMING_CHECK, a
  mask of checks to SKIP, 0 = all checks on), and the stream rates are `MAV1_*` .. `MAV3_*` (were SR0_* .. SR2_*).
- **Installed in** `%LOCALAPPDATA%\DraupneRover\sitl\rover` (or `DRAUPNE_ROVER_SITL`).
- **Model** `rover`: Ackermann steering. SITL's rover model reads its steering from output 1 and its throttle from
  **output 3 only** (`SIM_Rover.cpp`: `input.servos[0]`, `input.servos[2]`); this cannot be remapped. So the
  simulated rover has the real wiring on outputs 1 and 2 (`SERVO1_FUNCTION 26` GroundSteering,
  `SERVO2_FUNCTION 70` Throttle) and **output 3 is Throttle too** (`SERVO3_FUNCTION 70`) so the model moves; on the
  real rover output 3 is the front diff (function 94, a Lua script output). Every other output is as on the real one
  (4 = 95, 5 = 55 RCIN5 lights, 6 = 96, 7/8 = 56).
- **Other stand-ins:** `BATT_MONITOR 4` (SITL's simulated battery; real: 21), `SIM_RC_FAIL 1` (no RC receiver, no
  pulses - as the real rover), `MNT1_TYPE 0` in most runs (real: 8 = Siyi; SITL has no Siyi unless one is put on a
  serial port, see a. and i.).
- **Start one by hand:** `powershell -File tools\rover\rover-sitl.ps1 start` (instance 40), then the Pi or a ground
  station connects to **TCP 127.0.0.1:6162** (SERIAL1) or **6163** (SERIAL2); 6160 (SERIAL0) is held by the starter
  (SITL ends when that connection closes). `rover-sitl.ps1 stop` / `status`. Instance n = ports 5760+10n,
  5762+10n, 5763+10n; 40 - 47 are the rover's, away from the Copter lab's 0 - 33. Parameters are wiped every start.
- **The gate:** `gradlew roverSitl --tests '*RoverSitlGateTest*'` (tag `roversitl`, never in the normal suite).
  **The experiments:** `gradlew roverSitl --tests '*RoverSitlExperiments.c1*'` etc.; `-ProverParallel=4` runs several
  side by side (each on its own instance).

The real Pixhawk's values used (experiments a-j, unless a variant says otherwise): `MAV_GCS_SYSID 255`,
`FS_GCS_TIMEOUT 2`, `ARMING_SKIPCHK 0`, `ARMING_REQUIRE 1`, `ARMING_RUDDER 0`, `ARMING_OPTIONS 0`, `ARMING_NEED_LOC 0`,
`FS_ACTION 2`, `FS_GCS_ENABLE 1`, `FS_THR_ENABLE 1`, `FS_THR_VALUE 910`, `FS_TIMEOUT 1.5`, `FS_OPTIONS 0`,
`FS_CRASH_CHECK 0`, `RC_OVERRIDE_TIME 1.0`, `RC_OPTIONS 32`, `RC_PROTOCOLS 1`, `RCMAP_ROLL 1`, `RCMAP_THROTTLE 2`,
`RCMAP_PITCH 7`, `RCMAP_YAW 4`, `RC1..RC4_MIN/MAX/TRIM 1101/1901/1500`, `MODE_CH 8`, `MODE1..MODE6 0`,
`INITIAL_MODE 0`, `SERVO_RC_FS_MSK 0`, `FRAME_CLASS 1`, `MOT_PWM_TYPE 0`, `CAM1_TYPE 0`, `SCR_ENABLE 1`, the outputs
above. `RC_FS_TIMEOUT` was left at its default **1.0** (it was not in the list read from the Pixhawk - check it there).

**Throttle is on RC channel 2** (`RCMAP_THROTTLE 2`): the Pi sends steering on channel 1 and throttle on channel 2.

## a. No RC receiver: arming and driving on overrides alone

What I did: booted with no receiver and no Pi, asked for the pre-arm checks (MAV_CMD_RUN_PREARM_CHECKS), tried to arm,
asked for MANUAL; then started the Pi (heartbeat + overrides 1500/1500) and did the same; once with no GPS at all
(`SIM_GPS1_ENABLE 0`), once with ArduRover's own defaults (`a3`).

What it showed:
- **The RC failsafe fires at boot.** "Radio Failsafe" 1.5 s after "ArduPilot Ready" (+2.7 s from start) with
  `FS_THR_ENABLE 1` and no receiver: the rover goes from MANUAL (`INITIAL_MODE 0`) to **HOLD** by itself. That is why
  the real rover sits in HOLD. The same with ArduRover's defaults.
- **It does not block mode changes:** DO_SET_MODE MANUAL was accepted with no Pi and no receiver, and the rover stayed
  in MANUAL (the failsafe acts once per event, it does not re-fire while it lasts).
- **It blocks arming until overrides come:** "Arm: Radio failsafe on". The first override from system 255 clears it
  within 60 ms ("Radio Failsafe Cleared"); then the RC check passes.
- Pre-arm failures seen with the real values: `Radio failsafe on` (until overrides), `Mount: not healthy`
  (**`MNT1_TYPE 8` with no Siyi answering blocks arming**; changing MNT1_TYPE needs a reboot to take effect - in a run
  with SITL's simulated Siyi ZT30 on SERIAL5 the mount check passed), and in SITL only `Gyros/Accels inconsistent` for
  the first ~23 s after boot (the simulator's IMUs settling).
- **No change is needed to arm on overrides alone.** With the real values and the Pi sending, the rover armed by
  command in MANUAL and drove (1650 -> 4.3 m/s). `RC1..RC4 1101/1901/1500` pass the RC calibration checks (min must
  be below 1300, max above 1700). `ARMING_SKIPCHK 0` (all checks) is fine; nothing needs skipping.
- **No GPS:** with no GPS at all (fix 1), pre-arm passed, it armed in MANUAL (`ARMING_NEED_LOC 0`) and drove
  (4.3 m/s), **HOLD worked without a position** (mode 4, outputs 1500, speed falling to 0.37 m/s in 1.5 s), and the
  Pi-dies failsafe still put it in HOLD (+2.53 s).
- Smallest set of changes for a receiver-less rover: **none** for arming and driving. ArduRover's defaults behave the
  same (`a3`: `FS_THR_ENABLE 1`, `RC_OPTIONS 32`, `RC_FS_TIMEOUT 1.0`, `RC_OVERRIDE_TIME 3.0`, `ARMING_RUDDER 2`,
  `FS_GCS_ENABLE 0`, `MAV_GCS_SYSID 255` are the defaults). Keep `FS_THR_ENABLE 1`: it IS the Pi-dies stop (c.).

## b. Which system id may send overrides

What I did: armed in MANUAL with the Pi as system 255, then switched the Pi (heartbeats and overrides) to system 200
with throttle 1650; after 7 s back to 255.

What it showed: overrides from system 200 are **ignored silently** - RC_CHANNELS kept the old 1500, the throttle output
stayed 1500, the rover did not move - and they do not count as RC input or as the ground station: the RC failsafe
fired at +2.55 s (HOLD), and the GCS failsafe too ("GCS Failsafe Cleared" when 255 came back). Back as 255: throttle
1650 at once, 4.2 m/s. **The Pi must send as system id = `MAV_GCS_SYSID` (255)** (or within `MAV_GCS_SYSID` ..
`MAV_GCS_SYSID_HI` when HI is set above it; HI is 0 = off). ArduRover does not check the override's target system.

## c. THE PI DIES

What I did: armed in MANUAL, throttle override 1650 (steering 1500 or 1700), drove 1 s at speed (3.7 - 4.7 m/s), then
stopped sending. Times from the Pi's last frame to: steering output back to 1500, throttle output back to 1500, mode
HOLD. Each line is one run (c1 and c12 are the same values twice).

| Values (the rest as the real Pixhawk) | steering + throttle input dropped | throttle output at 1500 | HOLD |
|---|---|---|---|
| **real Pixhawk now** (`RC_FS_TIMEOUT 1.0`, `FS_TIMEOUT 1.5`, `RC_OVERRIDE_TIME 1.0`, `FS_GCS_TIMEOUT 2`) | 1.00 / 1.04 s | 1.29 / 1.33 s | **2.52 / 2.54 s** |
| firmware defaults `RC_OVERRIDE_TIME 3`, `FS_GCS_ENABLE 0` | 1.03 s | 1.30 s | 2.54 s |
| `RC_OVERRIDE_TIME 0.5` | 1.00 s | 1.28 s | 2.51 s |
| `FS_TIMEOUT 1.0` | ~1.0 s | 1.34 s | 2.03 s |
| `FS_TIMEOUT 0.5` | 1.00 s | 1.31 s | 1.53 s |
| `RC_FS_TIMEOUT 0.3` | 0.34 s | 0.63 s | 1.84 s |
| `RC_FS_TIMEOUT 0.5` | 0.56 s | 0.91 s | 2.08 s |
| **`RC_FS_TIMEOUT 0.5` + `FS_TIMEOUT 1.0`** | 0.53 s | 0.84 s | **1.52 s** |
| `RC_FS_TIMEOUT 0.5` + `FS_TIMEOUT 0.5` | 0.59 s | 0.89 s | 1.05 s |

How it works (seen in every run, and in the source of this version):
- With no receiver, **`RC_FS_TIMEOUT` is what stops the rover**: that long after the last override the RC failsafe
  condition is on and ArduRover **drops the pilot's steering and throttle to neutral** (output 1 to 1500 at once,
  output 2 ramps to 1500 in ~0.3 s - the throttle slew limit `MOT_SLEWRATE 100` %/s). `RC_OVERRIDE_TIME` does not
  matter here (0.5, 1.0 and 3.0 all gave the same times).
- `FS_TIMEOUT` later the failsafe ACTION runs: "Radio Failsafe", overrides cleared, **mode HOLD** (`FS_ACTION 2`).
  HOLD is the latch: the rover stays in HOLD when the Pi comes back (mode 4 after the Pi resumed, every run) - the Pi
  or the pilot must ask for MANUAL again.
- The GCS failsafe (`FS_GCS_TIMEOUT 2` + `FS_TIMEOUT`) would come at 3.5 s; the RC failsafe always came first, so the
  GCS failsafe is only a back-up here.
- The speed numbers are the simulator's coasting (no brakes in its model): it took ~3 s from 4.7 m/s to under 1 m/s
  in every variant. In HOLD ArduRover sends the same neutral throttle as MANUAL at 1500: **HOLD does not brake
  harder than neutral** - what the real rover does at neutral is up to its ESC (drag brake).
- **Overrides stop, heartbeats continue (c2):** exactly as the Pi dying - input neutral at 1.07 s, output 1500 at
  1.37 s, HOLD at 2.58 s ("Radio Failsafe"). Heartbeats do not keep it driving.
- **Heartbeats stop, overrides continue (c3):** **nothing happens** - 8 s watched, still MANUAL, still driving. An
  RC_CHANNELS_OVERRIDE from system 255 counts as "the ground station seen" (as a heartbeat does), so the GCS failsafe
  never fires while overrides flow. The Pi's own rule (stop when the PC is silent, `RoverRules.LINK_LOST_MS`) is the
  only thing that stops the rover when the PC dies but the Pi lives.

**Fastest safe stop:** the motor is let go at `RC_FS_TIMEOUT` (+0.3 s ramp), and it is latched in HOLD
`FS_TIMEOUT` later. Today: let go at 1.0 - 1.3 s, HOLD at 2.5 s.
- **One change:** `RC_FS_TIMEOUT 0.5` - steering and throttle neutral at 0.53 - 0.56 s, throttle output fully neutral
  at 0.84 - 0.91 s (HOLD at 2.08 s). The Pi sends 20 frames a second, so 0.5 s is 10 missed frames.
- **Two changes for HOLD at about 1.5 s:** add `FS_TIMEOUT 1.0` -> HOLD at 1.52 s (1.54 s in `j2`) (both within the documented ranges:
  RC_FS_TIMEOUT 0.1 - 10 s, FS_TIMEOUT 1 - 100 s). `FS_TIMEOUT 0.5` gives HOLD at 1.05 s; it works in 4.7.3 but is
  below the documented minimum of 1. No single change brings HOLD itself under 1.5 s (`FS_TIMEOUT 0.5` alone: 1.53 s).

## d. HOLD while overrides keep coming

What I did: armed, HOLD, throttle override 1650 for 4 s; then MANUAL with 1650 still sent; then HOLD with steering
1900.

What it showed: in HOLD the 1650 did nothing (throttle output 1500, 0.08 m/s after 4 s); steering 1900 in HOLD did
nothing either (output 1 at 1500). **Switching to MANUAL with 1650 held moved the throttle output 89 ms later and the
rover passed 0.5 m/s 374 ms later.** The Pi must send neutral (1500 on channels 1 and 2) before it asks for MANUAL.

## e. Stick-gesture arming

What I did: disarmed in MANUAL with the Pi sending, steering held full right (1901) at throttle 1500 for 5 s, then
full left (1101).

What it showed: with `ARMING_RUDDER 2` (ArduRover's default) full right **armed it after 3.1 s** and full left
**disarmed it after 3.1 s**, through overrides alone (the arming channel on a rover is the steering channel). With
`ARMING_RUDDER 0` (the real Pixhawk's value) nothing happened in 5 s either way. Keep `ARMING_RUDDER 0`.

## f. Arm and disarm by MAV_CMD_COMPONENT_ARM_DISARM

What I did: with the Pi sending 1500/1500, asked each mode then arm (and disarm); then arming with throttle or
steering off centre.

What it showed:
- **Accepted:** MANUAL, HOLD. **Refused** "Need Position Estimate": ACRO (Rover's SPEED), STEERING, LOITER, GUIDED
  (here 24 s after boot, before the EKF had a position; they need one). RTL and SMART_RTL: "Mode not armable".
  AUTO could not even be entered ("No Mission. Can't set AUTO."). Disarm by command was accepted each time.
- **Throttle off centre is refused by ArduRover itself** while `RC_OPTIONS` has bit 5 (32, "arming check throttle",
  the default and the real value): "Arm: Throttle (RC2) is not neutral". With `RC_OPTIONS 0` it armed with 1650 and
  drove away at once (3.8 m/s 2 s later). Steering off centre (1800) is refused too: "Arm: Roll (RC1) is not
  neutral" (the roll/pitch/yaw neutral check, on unless `RC_OPTIONS` bit 6). The check looks at RC1, RC2 (throttle),
  RC4 (yaw) and RC7 (pitch) as mapped by RCMAP.
- **A forced arm (param2 = 21196) skips all of it:** armed with 1650 held. The Pi must never send it.

## g. Switched outputs

What I did: outputs 9 and 10 disabled (`SERVOn_FUNCTION 0`), output 11 a Lua script output (94), output 12
RCPassThru (1), output 5 RCIN5 pass-through (55) as on the real rover; overrides on channels 3 and 5; DO_SET_SERVO on
each; then arm, HOLD, disarm and a silent Pi; and a stand-in Lua script (`g2`) that toggles output 11 on each rise of
RC3 above 1800 (the real rover's script is not reproduced, only its idea).

What it showed:
- **RCIN5 pass-through (55):** output 5 follows RC5. Before anything is sent RC5 reads 0 and **output 5 sends no
  pulses (0)**. With an override of 1900 output 5 = 1900. **When the overrides stop, output 5 holds its last value**
  (1900 for 4 s and more, RC5 too) - also after the RC failsafe (`SERVO_RC_FS_MSK 0`) and with the Pi silent 5 s.
  The lights stay as they were when the Pi dies.
- **A short override pulse reaches a script:** 1900 on channel 3 for 150 ms - and even 60 ms - was seen in
  RC_CHANNELS (1900) and by the Lua script (`rc:get_pwm(3)`, toggled 50 - 80 ms after the pulse began), and RC3 read
  1500 again after the Pi sent 1500. Four pulses, four toggles.
- **"Release" (0) with no receiver does not release:** a channel sent as 0 after a value keeps reading the **last
  value** (RC3 stayed 1900 after a 1900 pulse ended with 0 - the next pulse would make no rise, no toggle; RC4 left at
  1900 that way blocked arming: "Arm: Yaw (RC4) is not neutral"). A channel never sent reads 0. **The Pi must end
  every pulse with its resting value (1500), never 0.**
- **MAV_CMD_DO_SET_SERVO** on a disabled output (function 0): accepted, the PWM is set and **latched** - it stayed
  through arming, MANUAL -> HOLD, disarming and 6 s of a silent Pi (GCS failsafe), and SERVO_OUTPUT_RAW reports it.
  On a **Lua script output (94): refused** (result 4, "ServoRelayEvent: Channel 11 is already in use"). On an RCIN
  pass-through (55) and RCPassThru (1): accepted, but only until the RC channel's value changes - then the
  pass-through takes the output back (DO_SET_SERVO 5 1300, then RC5 1100: output 5 = 1100).
- The script's output keeps its value when the Pi dies (output 11 stayed 1900, 5 s silent).
- RC6 high while armed in MANUAL changed nothing (no RC option on it).

So for the real rover (diffs and gear on script outputs 94-96): **drive them by pulsing the RC channel the script
watches (1900 for ~150 ms, then 1500)**, as the pilot's transmitter did; DO_SET_SERVO cannot reach them. The lights
(RCIN5 pass-through) follow RC5 directly and hold their last value.

## h. Telemetry

What I did: on the Pi's link (SERIAL0 here) read the stream-rate parameters, then asked SET_MESSAGE_INTERVAL for each
message at 10 Hz and counted what came in 5 s.

What it showed: the stream-rate defaults on that link are 1 Hz each (`MAV1_POSITION 1`, `MAV1_EXTRA1 1`,
`MAV1_EXTRA2 1`, `MAV1_EXTRA3 1`, `MAV1_EXT_STAT 1`, `MAV1_RC_CHAN 1`, `MAV1_RAW_CTRL 1`, `MAV1_RAW_SENS 1`;
4.7 names - SR0_* no longer exist). **MAV_CMD_SET_MESSAGE_INTERVAL (511) worked for every one** and gave exactly
10.0 / s: HEARTBEAT (0), SYS_STATUS (1, battery voltage), GPS_RAW_INT (24, 9.8 / s), ATTITUDE (30, heading),
GLOBAL_POSITION_INT (33: position, heading `hdg`, velocity), SERVO_OUTPUT_RAW (36), RC_CHANNELS (65), VFR_HUD (74,
ground speed, heading), BATTERY_STATUS (147). 20 Hz worked too (VFR_HUD, SERVO_OUTPUT_RAW). A requested interval
is per link and is lost when the Pixhawk restarts: the Pi asks again after every (re)connect / new heartbeat
sequence. Asking for HEARTBEAT at 10 Hz makes mode and armed changes visible within 0.1 s.

## i. Mount / camera

What I did: (1) a servo mount (`MNT1_TYPE 1`, outputs 9 = Mount1Pitch 7, 10 = Mount1Yaw 6); (2) the real rover's type,
`MNT1_TYPE 8` (Siyi), with SITL's simulated Siyi ZT30 on SERIAL5 (`--serial5=sim:siyi_zt30`, `SERIAL5_PROTOCOL 8`).

What it showed:
- With the simulated Siyi: "Mount: Siyi ZT30" found 1.4 s after boot (firmware versions reported), pre-arm passed.
- **Accepted (COMMAND_ACK 0) on Rover 4.7.3:** COMMAND_LONG **MAV_CMD_DO_GIMBAL_MANAGER_PITCHYAW (1000)** with angles
  (p1 pitch, p2 yaw, deg) and with **rates** (p3 pitch rate, p4 yaw rate, deg/s; angles NaN); the message
  **GIMBAL_MANAGER_SET_PITCHYAW (287)** with angles and with rates (radians, radians/s; the other pair NaN);
  MAV_CMD_DO_GIMBAL_MANAGER_CONFIGURE (1001); MAV_CMD_DO_MOUNT_CONTROL (205). Every angle and rate command changed
  the simulated Siyi's reported attitude (and the servo mount's outputs; there the pitch output did not move for the
  first -30 deg command - not chased). A rate keeps the gimbal turning after the command (the servo mount's outputs
  kept moving 1.5 s later): the sender stops it with a new command.
- **GIMBAL_DEVICE_ATTITUDE_STATUS (285) streams** when asked with SET_MESSAGE_INTERVAL (5.0 / s asked, 4.9 - 5.0 / s
  came), sent by the autopilot itself (system id of the rover, component 1), flags 44 (roll lock, pitch lock, yaw in
  vehicle frame). **GIMBAL_MANAGER_STATUS (281)** streams too (5 / s). **MOUNT_ORIENTATION (265) is gone** in 4.7
  ("No ap_message for mavlink id (265)").
- Angles read back from the simulated ZT30's quaternion were right for SET_PITCHYAW -10 / -40 deg (read -10.5 / -41.2)
  but odd for other targets (a roll of +-90 appeared); I did not chase whether that is the simulator's gimbal model or
  the decoding - check the real Siyi's readings before trusting the decoded angles.
- IMAGE_START_CAPTURE (2000) was refused (result 4) with `CAM1_TYPE 0`: photos through ArduPilot need a camera
  backend (for a Siyi, `CAM1_TYPE 4` "Mount") - not tried.

## j. The mode channel (found on the way)

`MODE_CH 8` with `MODE1..MODE6 0` (all MANUAL): **an override on channel 8 takes the rover out of HOLD into MANUAL**
- the first ch8 value ever sent (1500) switched HOLD -> MANUAL 0.43 s later, and a later change (1500 -> 1900) did it
again. A HOLD asked while ch8 stays still holds. So: **the Pi never sends channel 8** (UINT16_MAX = "ignore"), and
`MODE1..MODE6 4` (HOLD) makes any stray ch8 value select HOLD instead of MANUAL.

**The recommended values together (`j2`: the real values + `RC_FS_TIMEOUT 0.5`, `FS_TIMEOUT 1.0`, `MODE1..MODE6 4`):**
armed and drove as before; a ch8 override sent while driving put it in HOLD 0.33 s later; MANUAL asked afterwards
(ch8 unchanged) was accepted and it drove again; then the Pi died: **throttle output at 1500 after 0.86 s, HOLD after
1.54 s**; when the Pi came back it stayed in HOLD.

## k. What the Pi must never send (found on the way)

What I did: driving in MANUAL at 1650 with the real values, the Pi changed what it sent (overrides kept flowing at
20 Hz): (k1) throttle channel 2 as 0 with steering still 1500; (k2) every channel 1-8 as 0; (k3) throttle 900.

What it showed:
- **k1 - throttle "released" (0) while other channels are still sent: THE ROVER KEEPS DRIVING.** RC2 kept reading
  1650, the throttle output stayed 1660, no failsafe, no HOLD - 10 s watched. With no receiver, "release" leaves the
  last value in place (as in g.), and the steering override keeps the RC input "fresh", so the RC failsafe never
  comes. **The Pi must never send 0 on channel 1 or 2**; "no input" is 1500.
- k2 - every channel 0: the same as the Pi dying (no override counts as RC input any more): input neutral ~1.1 s,
  throttle output 1500 at 1.38 s, HOLD at 2.57 s.
- k3 - throttle 900 (below `FS_THR_VALUE 910`): the RC failsafe condition at once - steering and throttle input
  dropped immediately (throttle output 1500 at 0.40 s, the slew ramp), HOLD at 1.59 s (`FS_TIMEOUT`). Any throttle
  value below 910 is a stop, never full reverse.

## Compass (round 2, 2026-12-02): "PreArm: Compass not calibrated" on the real rover

The real rover: COMPASS_OFS_X/Y/Z all 0, COMPASS_DEV_ID set, COMPASS_USE 1, COMPASS_EXTERNAL 1, indoors, no GPS fix,
a disturbed field. Read in the source at the **Rover-4.7.3** tag (libraries/AP_Arming/AP_Arming.cpp and .h,
Rover/AP_Arming_Rover.cpp, Rover/ekf_check.cpp, libraries/AP_Compass/AP_Compass.cpp and AP_Compass_Calibration.cpp,
libraries/GCS_MAVLink/GCS_Common.cpp) and tried in the 4.7.3 simulator (`RoverCompassExperiments`, logs `m*.log`).

**How it was reproduced:** SITL's three compasses cut to one (`COMPASS_USE2 0`, `COMPASS_USE3 0`) and
`COMPASS_OFS_X/Y/Z 0` written as stored values right after boot (SITL sets its own COMPASS_OFS defaults to its simulated
sensor error after the defaults file, so a defaults-file 0 does not stick). "Disturbed" = the simulated sensor given an
error of its own of `SIM_MAG1_OFS_X/Y/Z 300 / -400 / 1500` mGauss (field ~1.6 G instead of ~0.5 G).

### 1. ARMING_SKIPCHK: each bit, and the value that skips only the compass

`AP_Arming.h`, `enum class Check`; a check runs only when `(ARMING_SKIPCHK & bit) == 0`. Bit 0 (value 1) was "ALL"
and is unused; -1 skips every non-mandatory check.

| bit | value | check | bit | value | check |
|---|---|---|---|---|---|
| 1 | 2 | Barometer | 11 | 2048 | Hardware safety switch |
| **2** | **4** | **Compass** | 12 | 4096 | GPS configuration |
| 3 | 8 | GPS lock | 13 | 8192 | System |
| 4 | 16 | INS (accels, gyros) | 14 | 16384 | Mission |
| 5 | 32 | Parameters | 15 | 32768 | Rangefinder |
| 6 | 64 | RC channels | 16 | 65536 | Camera (also the mount) |
| 7 | 128 | Board voltage | 17 | 131072 | AuxAuth |
| 8 | 256 | Battery level | 18 | 262144 | Visual odometry |
| 9 | 512 | Airspeed (Plane only) | 19 | 524288 | FFT |
| 10 | 1024 | Logging | 20 | 1048576 | OSD (in the enum, not in the bitmask text) |

**`ARMING_SKIPCHK 4` skips only the compass checks**: "Compass not calibrated", "Compass N not healthy", "Compass offsets
too high", "Check mag field", "Compasses inconsistent", and the field-vs-earth-model check. It does not skip
"Compass calibration running" and "Compass calibrated requires reboot". "Compass not calibrated" itself is
`Compass::configured()`, checked on a rover only while `COMPASS_LEARN 0`: it fails when the offsets are all zero, or
when the stored COMPASS_DEV_ID differs from the detected one.

**Proof (m1, no GPS):** "PreArm: Compass not calibrated" and "Arm: Compass not calibrated" (ARM refused, result 4) ->
`ARMING_SKIPCHK 4` set -> pre-arm passed, ARM in MANUAL accepted (Pi at 1500/1500), drove (outputs 1661/1660), HOLD
stopped it. The other checks still worked: throttle 1650 -> "Arm: Throttle (RC2) is not neutral"; steering 1800 ->
"Arm: Roll (RC1) is not neutral"; Pi silent -> "Arm: Radio failsafe on".

### 2. Compass check skipped, COMPASS_USE 1, a bad compass

- **No GPS (m2, disturbed + uncalibrated, `ARMING_SKIPCHK 4`):** pre-arm passed, armed in MANUAL, drove, HOLD worked.
  Nothing else blocked: the EKF aligned its yaw to the bad compass ("EKF3 IMU0 MAG0 initial yaw alignment complete")
  and no "not using configured AHRS type" / "EKF3 waiting" appeared - those AHRS checks run on a rover only for modes
  that need a position (`AP_Arming_Rover::gps_checks` returns early in MANUAL/HOLD with `ARMING_NEED_LOC 0`). The heading
  was wrong: **250 deg shown, true 0**.
- **Outdoors with GPS (m3, m3h: disturbed, uncalibrated, `ARMING_SKIPCHK 4`):** **no new refusal when the fix comes**
  - pre-arm passed with a 3D fix, armed in MANUAL, drove, HOLD. But the heading stayed wrong: facing 120 deg true it
  showed **221.6 deg** at rest and ~90 deg off after a 4 s drive; the EKF went into its EKF failsafe during the drive
  and out again ("EKF failsafe cleared") with no message and no action - Rover acts on the EKF failsafe only in modes
  that need a position (`Rover/ekf_check.cpp`). With `ARMING_SKIPCHK 0` the only refusal was "Compass not calibrated".
- Uncalibrated but NOT disturbed (m3b, GPS): armed, drove; heading 6 deg off.

### 3. The compass off instead (COMPASS_USE 0)

With `COMPASS_USE 0` the compass checks pass by themselves (`compass_checks` returns at "compass use is disabled"),
so **ARMING_SKIPCHK stays 0 - every check stays on**.

| run | GPS | EK3_SRC1_YAW | pre-arm, ARM in MANUAL, drive, HOLD | heading before moving (true) | heading when driving |
|---|---|---|---|---|---|
| m4, m4h | no | 1 | all pass | **0.0 (0 / 120)** | gyro only: stays wrong by the start error |
| m5, m5h | yes | 1 | all pass | **0.0 (0 / 120)** | "EKF3 yaw aligned to GPS velocity" **1.2 s after it starts driving**, then right (ATTITUDE 31.9 / GLOBAL_POSITION_INT 50.5 shown, true about 30) |
| m6 | no | 8 (GSF) | all pass | 0.0 (0) | gyro only |
| m7 | yes | 8 (GSF) | all pass | 0.0 (0) | no alignment text within 4 s |

`COMPASS_ENABLE 0` was not tried: it switches the sensor off altogether (reboot needed) and nothing is gained over
`COMPASS_USE 0`. EK3_SRC1_YAW 8 brought nothing over 1 here: with the compass unused the EKF aligned to the GPS
velocity by itself.

**Recommendation for tonight and the first drive: `COMPASS_USE 0`** (one value; ARMING_SKIPCHK stays 0,
EK3_SRC1_YAW stays 1). It arms in MANUAL and HOLD with or without GPS, every other check stays on, and outdoors the
heading becomes right about a second after the rover starts moving with a fix. **The map arrow points north (0 deg)
until then, whatever the rover's real heading** - say so to the owner. The alternative (`ARMING_SKIPCHK 4`) also arms,
but keeps a wrong heading on the map (~100 deg off in the simulator) indoors and outdoors and silences every compass
check. **Undo after calibration:** `COMPASS_USE 1`, then the calibration (5.), then check that the pre-arm list is clean
and the heading is right.

**Round 8 (2026-12-03): `COMPASS_USE 0` alone is not "the compass off" on a Pixhawk 6X.** The runs above cut SITL to
one compass. The first rover has two (`COMPASS_DEV_ID` the GPS's, `COMPASS_DEV_ID2` the Pixhawk's own, offsets 0) and
has `COMPASS_USE 0`, `COMPASS_USE2 1`, `COMPASS_USE3 1`: ArduRover skips the compass checks (they look at the first
compass only) but its EKF takes the heading from the next compass in use. The factory ArduRover in the simulator showed
it ("EKF3 IMU0 MAG1 initial yaw alignment complete" with `COMPASS_USE 0`), and its speed estimate went wrong after a
drive (VFR_HUD 1.1 m/s rising while the GPS said 0.22 m/s falling, the outputs at rest). With `COMPASS_USE`,
`COMPASS_USE2` and `COMPASS_USE3` all 0 no "MAGn ... yaw alignment" came and the two speeds agreed. CALIBRATE's
COMPASS OFF FOR NOW writes all three (`RoverPlan.compassOff`).

### 4. "PreArm: Gyros inconsistent" after the simple accelerometer calibration

Source (`AP_Arming::ins_gyros_consistent`): with more than one gyro, any gyro more than **5 deg/s** off the primary
fails, and after they agree again the check needs **10 s of continuous agreement** before it passes. So any disturbance
- a re-initialisation, the vehicle being touched or shaken, IMUs warming up - shows "Gyros inconsistent" for at least
10 s and it **clears by itself** when the gyros agree. In the simulator (m8) MAV_CMD_PREFLIGHT_CALIBRATION param5 = 4
was accepted after 2.6 s ("Initialising ArduPilot") and the pre-arm passed 1 s later - the simulator did not show
"Gyros inconsistent" after the calibration; it shows it for the first ~20-23 s after every boot, then never again.
If the real board still says it after a minute on a still stand, a gyro really disagrees (or the IMU heater is still
warming the board): not something to skip.

### 5. Compass calibration without turning the rover: MAV_CMD_FIXED_MAG_CAL_YAW (42006)

Source (`GCS_MAVLINK::handle_command_fixed_mag_cal_yaw`, `Compass::mag_cal_fixed_yaw`), COMMAND_LONG or COMMAND_INT:
**param1 = the rover's true heading in degrees** (0 = north, 90 = east), **param2 = compass mask (0 = all)**,
**param3 / param4 = latitude / longitude in degrees, 0 / 0 = take the position from the AHRS or a 3D GPS fix**. It
takes the earth's field for that place from the built-in model, turns it by the given heading and the current
roll/pitch, and saves `COMPASS_OFS = expected - measured` (diagonals 1, off-diagonals 0). Accepted on Rover 4.7.3. No
reboot needed.

| run | what | ack | COMPASS_OFS_X/Y/Z after | then |
|---|---|---|---|---|
| m9 | GPS fix, facing 0, heading 0 given | **0 ACCEPTED** | 0/0/0 -> **4.8 / 13.3 / -18.0** (the simulated sensor's true error 5 / 13 / -18) | "Compass not calibrated" gone, armed, heading 2.4 (true 0) |
| m9 | the same, heading **90 given (wrong by 90)** | 0 ACCEPTED | -134.7 / -149.5 / -17.9 | **"PreArm: Check mag field (xy diff:162>100)" blocks arming**, heading wrong |
| m9 | heading 0 again, lat/lon given | 0 ACCEPTED | 4.8 / 13.7 / -17.9 | right again |
| m10 | no GPS, lat/lon 0 | **4 FAILED**, "Mag: no position available" | - | |
| m10 | no GPS, lat/lon given, disturbed sensor | 0 ACCEPTED | 299.8 / -399.7 / 1500.1 (the exact simulated error) | pre-arm passed, armed |
| m11 | facing 120, **COMPASS_USE 0**, heading 120 given | **0 ACCEPTED but nothing changed** (offsets stayed 0) | 0 / 0 / 0 | the compass not in use is skipped |
| m11 | `COMPASS_USE 1` first, then heading 120 | 0 ACCEPTED | 4.7 / 13.4 / -17.9 | pre-arm passed, heading 120.0 (true 120), armed |

**The morning's one step:** outdoors, away from steel and cars, the rover standing level and still: (1) `COMPASS_USE 1`
(if it was set to 0 tonight); (2) the owner says the heading the rover's nose points at, true north based (a phone
compass shows magnetic north: add the local declination - `COMPASS_DEC`, in radians, once the Pixhawk has had a fix -
or take the heading from the map); (3) send `MAV_CMD_FIXED_MAG_CAL_YAW`
param1 = that heading, param2 = 0, param3 = 0, param4 = 0 with a 3D fix - or param3/4 = the place's latitude /
longitude without one; (4) read COMPASS_OFS_X/Y/Z back (non-zero) and run the pre-arm checks: a clean list and the map
arrow pointing where the nose points. Limits: an offset longer than `COMPASS_OFFS_MAX` (1800) gives "Compass offsets too
high", so a field of ~20000 measured indoors cannot be calibrated away - do it outdoors; a heading given more than
roughly 40-60 deg wrong is caught by "Check mag field (xy diff ...)" (`ARMING_MAGTHRESH 100`) once there is a position;
smaller errors are not caught and leave the heading off by about that much.

## What the Pi must do (from the above)

1. Speak as system id 255 (`MAV_GCS_SYSID`); heartbeat 1 Hz; overrides 20 Hz: ch1 steering, **ch2 throttle**, every
   unused channel 1-8 as 65535 (ignore) - never 0 - and **never channel 8**. **Never 0 on ch1 or ch2: a throttle
   "released" with 0 keeps the rover driving at its last value (k1).** Clamp sticks to 1101..1901.
2. Send 1500/1500 before arming (ArduRover refuses otherwise) and before every switch to MANUAL (it drives within
   0.1 s otherwise). Never the forced arm (21196).
3. Arm by MAV_CMD_COMPONENT_ARM_DISARM in MANUAL or HOLD; the rover boots into HOLD by its RC failsafe and needs
   MANUAL asked after the first overrides.
4. Toggle diffs / gear by a 1900 pulse of ~150 ms on the script's channel (RC3, RC4, RC6), always back to 1500.
5. Ask its telemetry with SET_MESSAGE_INTERVAL after every connect.
6. If the PC goes silent, the Pi itself sends neutral and HOLD - ArduRover will not notice while overrides flow.

## What could NOT be determined here

- The real rover's Lua script was not run (only a stand-in with the same idea): its exact thresholds, timing and what
  it does on a script restart are untested.
- The ESC's behaviour at neutral (coast or brake) and so the real stopping distance; SITL's model only coasts.
- The real Siyi's angle readings and whether `CAM1_TYPE 4` gives photos / video control through ArduPilot.
- `BATT_MONITOR 21` (the real battery monitor) and the Pixhawk 6X safety switch (`BRD_SAFETY_DEFLT`,
  `BRD_SAFETYOPTION`; SITL has none) - check on the real board.
- `RC_FS_TIMEOUT` on the real Pixhawk (assumed the default 1.0).
- Timings come from SITL at real time on a loaded PC (several simulators side by side): the same values gave
  2.52 and 2.54 s for HOLD, so they repeat to a few tens of ms; the real Pixhawk's USB link adds its own delay.

## Self-driving speed (round 3, 2026-12-02): what ArduRover 4.7.3 honours

What I did (`RoverSpeedExperiments` s1/s2, logs `s1-*.log`, `s2-*.log`): WP_SPEED 4 m/s, then GUIDED to a target,
AUTO on a route, RTL and SMART_RTL, each with and without MAV_CMD_DO_CHANGE_SPEED (178) before / after the mode
change, RTL_SPEED, DO_REPOSITION's speed. Then the Pi program itself (`RoverDriveSitlTest`), WP_SPEED 4 and
RTL_SPEED 3 set on the simulator at the start.

What it showed:
- **GUIDED, AUTO and SMART_RTL drive at WP_SPEED from the moment they are entered; RTL at RTL_SPEED (0 = WP_SPEED).**
  RTL_SPEED 1.5 with WP_SPEED 4: RTL at 1.5. WP_SPEED 1.0: GUIDED 0.98, AUTO 0.97 m/s at most.
- **DO_CHANGE_SPEED lasts only until the next mode change:** 1.0 m/s in AUTO slowed it to 1.0, but AUTO entered again
  after HOLD drove at WP_SPEED (4.26 m/s). In HOLD it is refused (result 4), so it cannot be sent "before".
- **GUIDED refuses DO_CHANGE_SPEED and DO_REPOSITION with a speed (result 4) before its first target** (and GUIDED
  itself is refused until the EKF uses the GPS, ~40 s after a SITL boot, though a 3D fix and a position came earlier).
- A route's own DO_CHANGE_SPEED item sets the speed while the route runs (3.0 m/s asked, then a command 1.0 won).
- **ArduRover's speed controller overshoots while it speeds up**: asked 1.67 m/s, GUIDED peaked at 1.81 and AUTO at
  1.86 m/s for 1-3 s, then held 1.64-1.66 (+9 to +12 %).

So the Pi (`RoverPi.keepSelfDrivingSpeed`): keeps **WP_SPEED = 80 % of the pilot's self-driving limit** (85 % before the reverse finding below) and RTL_SPEED
at 0 when it is above that (written while unlocked, read back before any self-driving is allowed), sends a
DO_CHANGE_SPEED to the same on every change into a self-driving mode and every change of the limit, caps every speed
from the PC (route items, DO_CHANGE_SPEED, DO_REPOSITION) and refuses a route whose speed item is above a lowered limit.
Because the limit lives in WP_SPEED, it also holds when the Pi is dead.

**Proof** (`RoverDriveSitlTest`, limit 6 km/h = 1.67 m/s, cruise 1.42): GUIDED peak 1.54, AUTO with a 5 m/s route
item 1.54, RTL 1.64, SMART_RTL 1.54 m/s; steady 1.37-1.43; the limit lowered to 3 km/h on the way: 0.71 m/s 4 s later.
The real rover's controller may overshoot differently: check the peak on its first self-driving run.

## The Pi dead: stop, wait, drive back by the Pixhawk alone (round 3, 2026-12-02)

ArduRover has no "wait, then drive back" of its own: `FS_ACTION` 1 (RTL), 3 (SmartRTL or RTL) and 4 (SmartRTL or
Hold) act at once, with no wait, and they cannot be switched on and off by the pilot per rover. So the stop stays
ArduRover's (`FS_ACTION 2`, HOLD; c.), and a small Lua script does the rest: `tools/rover/draupne-driveback.lua`.

- **What it does:** armed, in HOLD, the Pi gone (no RC input - its overrides stopped - and no ground station heard
  for `DRV_GONE_MS` 3 s): it waits `DRV_WAIT` seconds, then SMART_RTL, else RTL - only with a 3D fix and a position,
  and only when every output in `DRV_OUTS` (default 12 = outputs 3, 4: the two diffs; 44 with the gear before round 4) is at an end
  (within 25 us of `DRV_OUT_LO` 1100 / `DRV_OUT_HI` 1900). Once per stop. It never arms, never moves an output, and
  changes no mode but HOLD. `DRV_WAIT 0` (its default) = off; the Pi writes the pilot's wait there (WAIT_NEVER = 0).
- **Its speed** is the Pixhawk's own WP_SPEED, which the Pi keeps at 80 % of the self-driving limit (see above).
- **The Pi alive but the PC gone:** the Pi still sends overrides, so the script does nothing; the Pi's own rule
  drives back (RoverLinkLoss).

Proof (`RoverPiDeadSitlTest`, the recommended failsafe values, WP_SPEED 1.42, the stand-in Pi driving at ~9 m/s):

| case | what happened |
|---|---|
| `DRV_WAIT 0` (off) | throttle output neutral 1.01 s, HOLD 1.53 s after the Pi died; still HOLD 12 s later |
| `DRV_WAIT 8` | HOLD 1.58 s; "Pi gone: holding" 1.6 s later (the 3 s without a ground station); SMART_RTL **9.7 s after HOLD**; peak 1.52 m/s (limit 1.67) |
| the Pi back 4 s into the wait | stays in HOLD (the Pi's own rule from there) |
| `DRV_OUTS 8`, output 4 at 0 (not at an end) | "Pi gone: output 4 not at an end, staying in HOLD" |

**What it costs:** `SCR_ENABLE 1` (already on: the pilot's toggle script); one more script at 5 Hz (the real board
has `SCR_HEAP_SIZE` 204800); a parameter table (key 72, prefix `DRV_`) - not used by `toggle_servos.lua`; the script
must be copied to the SD card's `APM/scripts` and the board restarted. The wait counts from about 1.6 s after HOLD.
A route ticked "continue without link" does NOT go on when the Pi dies: the RC failsafe stops AUTO
(`FS_THR_ENABLE 2` would let every AUTO route go on - not per route, not set). Not tried on the real Pixhawk.

## Mode requests refused, and internal errors (round 3, 2026-12-02)

Builder K measured twice: RTL asked of a DISARMED rover is refused and raises "Internal Errors 0x100000" (flow of
control), after which every ARM is refused until the Pixhawk restarts. The Pi now refuses GUIDED, AUTO, RTL,
SMART_RTL, a route's START / CONTINUE, a guided target and DO_REPOSITION unless the heartbeat says ARMED ("arm
first"), and its link-loss drive back never asks them of a disarmed rover.

What I did (`RoverModeRefusalExperiments`, logs `mr1-disarmed.log`, `mr2-armed.log`): on a fresh SITL boot with the
recommended values, a 3D fix and a position, the stand-in Pi sending neutral overrides, each of GUIDED, AUTO (no route),
SPEED (ACRO), LOITER, STEERING, SMART_RTL, RTL asked in turn (HOLD after each), disarmed and armed, before and after
the EKF used the GPS; ARM tried after each round.

| | EKF not on GPS yet | EKF on GPS |
|---|---|---|
| disarmed | GUIDED, SPEED, LOITER, STEERING, **RTL accepted**; AUTO refused (no route), SMART_RTL refused | all accepted but AUTO (no route) |
| armed | SPEED, STEERING accepted; GUIDED, AUTO, LOITER, SMART_RTL, RTL refused ("Flight mode change failed") | all accepted but AUTO (no route) |

**No internal error appeared in any of these 28 requests, and ARM worked after every round.** K's internal error did not
reproduce in this order on this boot (RTL disarmed was even accepted here); the difference is not found (K's run may
differ in home or timing). The Pi's "arm first" rule stands either way. Note: SPEED (ACRO) armed was accepted before
the EKF used the GPS (once it had its origin) - the Pi's own rule (SPEED needs a 3D fix and a position) is stricter.

## Backwards and the Pi's own drive back (round 3, later the same day)

- **Backwards overshoots more.** A route driven in reverse (DO_SET_REVERSE 1) at WP_SPEED 1.42 m/s (85 % of 6 km/h)
  peaked at 1.66 - 1.67 m/s, +17 % (forwards +9 to +12 %); builder I saw 6.1 km/h with a 6 km/h limit. The cause is the
  speed controller (ATC_SPEED_P 0.1, I 0.2, no FF on this simulated rover) reaching the speed harder in reverse; no
  separate reverse setting exists. So the Pi's share is now **80 %**: backwards then peaked at 1.57 - 1.58 m/s (5.7 km/h),
  steady 1.33 (`RoverSpeedExperiments.s3`, asserts the peak). Forwards the rover now drives at 4.8 km/h with a 6 km/h
  limit. Check the real rover's peaks on its first self-driving run; the share is one constant (`RoverDrive.CRUISE_SHARE`).
- **The Pi's own link-loss drive back** (`RoverDriveSitlTest.theOwnDriveBack*`, the Pi program on SITL, limit 6 km/h,
  share 85 % at the time): WP_SPEED 4 and RTL_SPEED 3 set by another ground station while disarmed were written back
  in 0.2 s (the Pi also reads them again every 5 s, for a change nobody announces); link cut: HOLD after 1.0 s,
  SMART_RTL after 6.1 s (wait 5 s), peak 1.51 m/s; with SmartRTL off (`SRTL_POINTS 0`) SMART_RTL is refused and RTL
  follows after 7.6 s, peak 1.54 m/s.
- **Where driving back ends:** where ArduRover's SMART_RTL or RTL ends - the start of the recorded track, or the home
  ArduRover set when it was armed. A home point the pilot sets on the map is kept on the PC only and is NOT used by
  the drive back (neither the Pi's nor the Pixhawk's own when the Pi is dead). It can follow later (RTL to a rally
  point, or the point sent to the Pi); until then the drive back goes to the armed spot.

## From factory settings to drives (round 8, 2026-12-03)

What I did (`RoverFactoryToDrivesSitlTest`, `FactoryRoverSitl`): ArduRover 4.7.3 wiped, its OWN defaults (no
`rover-settings.param`, none of RoverSitl's SIM_BASE or wiring; only `SIM_RC_FAIL 1` and a charged 4S pack,
`SIM_BATT_VOLTAGE 16.4`, SITL's simulated SIYI ZT30 on SERIAL5), then the setup's own classes: `RoverPlan` (the
simulator's wiring, the gimbal on SERIAL5, the analog power module, fleet id 2) written by `RoverSetupWriter`, real
restarts (MAV_CMD_PREFLIGHT_REBOOT_SHUTDOWN; SITL waits for its console again), the switch script by MAVLink FTP, LEVEL,
COMPASS OFF FOR NOW, one more restart; then the real Pi program on SERIAL1, driven by the PC's ControlLink, DriveInput
and the pad. Logs: `%LOCALAPPDATA%\DraupneRover\round8\p2-factory-run*.log`.

- **The factory board refuses arming** with "PreArm: 3D Accel calibration needed" and "PreArm: Radio failsafe on"
  (25 s after its start). LEVEL clears the first, the Pi's sticks the second. Its failsafe values: `RC_FS_TIMEOUT 1`,
  `FS_TIMEOUT 1.5`, `FS_GCS_ENABLE 0`, `ARMING_RUDDER 2` (steering arms), `RCMAP_THROTTLE 3`, `MODE_CH 8`.
- **One CONFIRM and one restart** write the whole plan (38 values here) and nothing is asked again - once two things
  were fixed: (1) a factory ArduRover shows `RC1_DZ 30`, a start value it gives the steering channel without storing
  it; after the sticks moved (RCMAP) and a restart it read 0 and the plan asked again - the plan now writes the stick
  channels' dead zones whenever it moves the sticks; (2) the Pi keeps `WP_SPEED` at 80 % of the limit, and the plan
  wanted 100 % - the Pi's value now counts as already so. The fleet id (`MAV_SYSID` 1 -> 2) took at once.
- **A low pack refuses arming:** SITL's own battery (12.6 V) is below the plan's 4S low warning (12.8 V): "PreArm:
  Battery 1 low voltage failsafe" refused every arm although `BATT_FS_LOW_ACT 0` (no action). The failsafe's state is
  an arming check of its own; `BATT_ARM_VOLT 0` does not lift it. The plan's words say so now.
- **The network's settings are never written to the simulator** (its network is the PC's: `NET_P2` would send UDP to
  192.168.144.26:14550 from this PC). They are the only difference left, by name.
- **The Pi drives it:** armed in MANUAL by Menu (1.3 s held); steering outputs 1900 / 1100 / 1500; driving 1604;
  stopped: throttle output at rest 0.3 s after the triggers' release. The PC's link cut while driving: throttle at
  rest and HOLD 1.31 s later (the Pi's rule); no frames: HOLD stays; frames back centred: MANUAL by the Pi, the wheels
  still. **The Pi dead while driving: throttle output at rest 0.78 s, HOLD 1.56 s** (the plan's `RC_FS_TIMEOUT 0.5`,
  `FS_TIMEOUT 1`; the factory values give about 2.5 s, section c.). After the drive the plan still has nothing to
  change.

## A guided target with only a yaw rate (review 3, 8)

What I did (`RoverSpeedExperiments.s4`): armed, GUIDED with the EKF on the GPS, SET_POSITION_TARGET_GLOBAL_INT five
times a second for 6 s with the position, velocity, acceleration and yaw ignored and a yaw RATE of 1.5 rad/s.
What it showed: ArduRover 4.7.3 SITL did **not** turn (heading 1.8 -> 1.7 deg, 0.04 m/s, still GUIDED). The Pi lets
a guided target through only as a position (latitude and longitude, nothing else) all the same: another version may
take the rate.
