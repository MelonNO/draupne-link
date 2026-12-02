# Rover camera: aim, zoom and picture

The SIYI ZR10 hangs under the rover. Its picture goes over RTSP to the Pi (`rover.pi.video`). Aim and zoom go from the
pilot's ROVER_AIM through the Pi (`rover.pi.cam.GimbalControl`) to the Pixhawk as MAVLink. ArduRover's mount driver
(AP_Mount, SIYI) and camera driver (AP_Camera) then talk to the camera over a serial port.

Each fact is marked:
- **READ FROM THE ROVER**: a parameter read off the rover's Pixhawk.
- **MEASURED**: tried on the rover (ArduRover 4.7.3, Pixhawk 6X, SIYI ZR10).
- **UNVERIFIED**: written from memory. Check it on the rover.

## Pixhawk parameters

| Parameter | Value | Status |
|---|---|---|
| MNT1_TYPE | 8 (SIYI) | READ FROM THE ROVER |
| SERIAL1_PROTOCOL | 8 (Gimbal), the SIYI port | READ FROM THE ROVER |
| SERIAL1_BAUD | 115 (115200) | UNVERIFIED |
| MNT1_DEFLT_MODE | 3 (RC targeting) | READ FROM THE ROVER |
| MNT1_YAW_MIN / MNT1_YAW_MAX | -80 / +80 deg | READ FROM THE ROVER |
| MNT1_PITCH_MIN / MNT1_PITCH_MAX | -90 / +25 deg | READ FROM THE ROVER |
| MNT1_RC_RATE | 90 deg/s (RC stick rate only) | READ FROM THE ROVER |
| CAM1_TYPE | 4 (Mount). It was 0, which refuses zoom with ack 3, and is now set to 4 (Pixhawk restarted after the change) | MEASURED |

The yaw limits go into `GimbalControl.setLimits(...)` (or `Options.yawMinDeg` and the others), and every angle target is
clamped to them. "Look back" (yaw 180) cannot be reached with yaw limited to +/-80. On this rover it does nothing and
is counted in `lookBackRefused()`.

**RC channels fight the Pi.** RC6..RC9 carry RC mount options: 213 mount pitch, 214 mount yaw, 163 mount lock,
167 camera zoom. The mount also starts in RC targeting. Another part of the Pi pulses RC6 for the gear servo. These RC
options may pull the mount back into RC targeting, or move it, while the Pi aims it. Remove them on the rover, or
change them (set RCx_OPTION = 0 for the mount ones). UNVERIFIED: whether ArduRover 4.7 switches back to RC targeting on
RC input alone.

## What GimbalControl sends (MEASURED on the rover)

**Rate stream: GIMBAL_MANAGER_SET_PITCHYAW (287).** The fields are: angles NaN, rates in rad/s, flags 0 (yaw follows
the nose), target 1/1, gimbal_device_id 0 (primary). MAVLink 2 is required. The message moves the head and gets no ack,
so it is sent up to 20 times a second. A rate of 0 stops the head, and it stays there.

**One-shot angles: MAV_CMD_DO_GIMBAL_MANAGER_PITCHYAW (1000) as COMMAND_LONG.** The parameters are: p1 pitch deg,
p2 yaw deg, p3/p4 NaN, p5 flags 0, p7 gimbal device 0. It is acked with 0. It serves "look forward" (0/0) and the start
command. The ack is in `lastLookResult()`. The same command with rates (p1/p2 NaN, p3 pitch deg/s, p4 yaw deg/s) is
acked with 0 too, but it is not used for the stream.

**Directions.** Yaw +15 deg panned the picture RIGHT. Pitch -12 deg tilted it DOWN. 0/0 went back exactly to the start.
So MAVLink yaw + = right and pitch + = up, the same sense as RoverWire.Aim, and `yawSign` stays +1. MEASURED.

**Start and link-up.** After a Pixhawk restart the mount is in RC targeting, and the head was not level. At start and
every time the Pixhawk link comes back, the coordinator calls `fcLinkUp()`. It sends the look-forward command (0/0),
which puts AP_Mount into MAVLink targeting. The head moves to level and ahead.

**Zoom: MAV_CMD_SET_CAMERA_ZOOM (531).** p1 = 1 (continuous), p2 = +1 to zoom in, -1 to zoom out, 0 to stop. All are
acked with 0. p1 = 2 (range) with p2 = 0..100 percent is also acked with 0 but not used. A zoom command goes only when
the direction changes. A refused zoom (ack 3, CAM1_TYPE 0) is counted in `zoomRefused()` and `lastZoomResult()`. After a
refusal, no new zoom start is sent for 5 s. A stop is always sent.

**Safety.** When the pilot lets go, a zero rate is sent once. The watchdog stops the head and the zoom once if no
ROVER_AIM came for 300 ms while either was moving. So the PC must repeat ROVER_AIM while a stick is held.

## What GimbalControl reads back

**GIMBAL_DEVICE_ATTITUDE_STATUS (285)** is streamed by default (MEASURED). It comes with flags 44 (roll lock, pitch
lock, yaw in vehicle frame), gimbal_device_id 1 and delta_yaw NaN. The camera hangs UPSIDE DOWN. At rest (ahead, level)
q = (w 0.0009, x 0.011, y 0.9999, z 0.0), which the usual ZYX decode reads as roll 180, pitch 0, yaw 179. Measured
pairs (commanded, then decoded):

| Commanded | Decoded (roll / pitch / yaw) | Yaw against the nose |
|---|---|---|
| at rest | 180 / 0 / 179 | +1 |
| pitch -20, yaw +30 | 180 / -17.7 / 151.3 | +28.7 |
| back to 0/0 | 180 / -2.2 / 178.3 | +1.7 |
| yaw rate +20 deg/s for about 2 s | yaw 178 down to 122.8 | +57.2 |
| pitch rate -15 deg/s for about 1.6 s | pitch -24.8 | |

The rule is in `GimbalControl.mountYawPitch`. When the roll is beyond +/-90, yaw = wrap180(180 - yaw). Otherwise yaw is
read as it comes. Pitch is read as it comes either way. Frames follow current MAVLink: flag 32 means vehicle frame and
flag 64 means earth frame. With neither, YAW_LOCK (16) means earth frame. Earth-frame yaw is turned to "against the
nose" with delta_yaw, or with the rover's heading if one is given. Otherwise it counts as unknown. Looking straight
down, yaw is undefined and the last value stands. GIMBAL_MANAGER_STATUS is not in the default streams and is not used.
MOUNT_ORIENTATION (265) is used only when no 285 came for 2 s (UNVERIFIED that ArduRover sends it at all).

**Zoom level: CAMERA_SETTINGS (260).** It has to be asked for with MAV_CMD_REQUEST_MESSAGE (512, p1 = 260). zoomLevel
is a PERCENT of the range: 0.0 at wide, 2.76 after 1 s of zooming in. focusLevel is NaN. CAMERA_INFORMATION reports
vendor Siyi, model ZR10, focal length 5.15 (all MEASURED). GimbalControl asks once a second while zooming, once 300 ms
after the zoom stops, and once at `fcLinkUp()`. The ZR10 has 10x optical zoom, so it reports
zoomX10 = 10 + round(zoomLevel / 100 * 90), that is 1.0x to 10.0x. (Round 2: that scale is wrong, ArduRover reports 100 % as 30x for the ZR10; see "Zoom and field of view" below.) 0 means unknown, before the first answer.

## Still to check on the rover

- That no RC mount option takes the mount back while the Pi aims it (see above).
- That the watchdog stop (zero rate) arrives within about 300 ms of pulling the PC's link.
- How the zoom readback behaves at the ZR10's digital zoom, beyond 10x (UNVERIFIED: whether zoomLevel stays in the
  optical range).

## The picture: RTSP to the PC (`rover.pi.video`)

The camera's own H.265 (or H.264) is passed through untouched: no decoding or encoding on the Pi. `PiVideo` wires the
parts: `RtspSource` runs ffmpeg, `AnnexB` cuts its output into pictures, `PiVideoSender` sends them as the phone sends
its encoder's (VideoInitialFrame with VPS/SPS/PPS, then KeyFrame/VideoFrame fragments with the parity the PC's video
profile asks for). The PC decodes it with no change (MEASURED on the camera's recorded stream: 187 of 187 pictures).

The command RtspSource runs (try it by hand on the Pi; the camera's URL is configuration, written here as `<url>`):

    /usr/bin/ffmpeg -hide_banner -nostdin -loglevel info -rtsp_transport tcp -fflags nobuffer -flags low_delay
      -probesize 65536 -analyzeduration 500000 -i <url> -map 0:v:0 -an -sn -dn -c:v copy
      -bsf:v dump_extra=freq=keyframe -flush_packets 1 -f rawvideo pipe:1 > /tmp/cam.raw

`-f rawvideo` takes either codec, so nothing is probed first; `dump_extra` puts the parameter sets in front of every key
frame (an RTSP camera may give them only in its SDP); `-flush_packets 1` writes each picture at once.

The camera's stream (MEASURED from the recorded sample): HEVC Main 1280x720, 30 fps, about 1.5-1.8 Mbit/s, a key frame
(IDR with VPS/SPS/PPS in-band) every 60 pictures = 2.0 s, about 66 kB; other pictures about 6 kB.

Delay each stage adds (this PC; the Pi not measured yet):

| Stage | Delay |
|---|---|
| ffmpeg: RTSP read, copy, pipe | not measured against the camera (RTSP over loopback works) |
| AnnexB: a picture known complete | 3 ms of quiet pipe after its last byte (the guess, checked; 15 ms on this Windows PC because of its 15.6 ms timer). Without the guess: one frame interval, 33 ms |
| PiVideoSender: waiting for the picture before it | avg 0.1 ms, max 8 ms (behind a key frame) |
| PiVideoSender: pacing, first to last packet | plain 6 kB picture about 11 ms (the phone's rule: 4x the bitrate, at least 4 Mbit/s, at most half a frame time); key frame at most one frame time. `setPacing(false, false)` sends each picture as one burst |

FRAME_TIME (the PC's glass-to-glass figure) goes as the phone's when asked; the picture's age in it is only known once
the camera's own delay is measured on the rover and set (`PiVideoSender.setCameraDelayMs`), until then the PC shows no figure.

What a passed-through stream can't do: a key frame can't be forced (KEY_FRAME_REQUEST resends the parameter sets and
the PC waits for the camera's next key frame, up to 2 s), and in the normal tier the PC's bitrate requests are ignored.
In bad coverage mode and the survival tier the Pi re-encodes (next section).

## The weak link: the small stream (round 2, `VideoAsk`, `Transcoder`, `PiVideo`)

The Pi reads the PC's tiers from the packets the PC sends a phone: the Config's size, VIDEO_PROFILE's weak bits (0 and
1, set only in bad coverage mode and the survival tier) and SET_BITRATE. Weak: a small H.264 stream (640x360 up to
1 Mbit/s; survival 480x270, 15 fps, up to 250 kbit/s; the PC's bitrate steps followed, a restart at most every 5 s).
For a rover the PC's AUTO goes weak only on what it measures (stalls, lost or damaged frames), never on Tailscale's
relay alone (TierPolicy, ground vehicles). A switch is made before it is broken: the camera's stream goes on until the
small one's first key frame (it starts at the camera's next key frame: up to 2 s), and back at the camera's next key
frame. MEASURED end to end on this PC (WeakLinkSwitchTest, five runs): longest gap between pictures shown 77-94 ms.

The command (the Pi; `<w>x<h>`, `<k>` from the tier):

    ffmpeg -hide_banner -nostdin -loglevel error -threads 1 -flags low_delay -probesize 32 -analyzeduration 1
      -f hevc -framerate 30 -i pipe:0 -map 0:v:0 -an -sn -dn -vf scale=<w>:<h>:flags=fast_bilinear -fps_mode passthrough
      -pix_fmt yuv420p -c:v libx264 -preset ultrafast -tune zerolatency -profile:v baseline -b:v <k>k -maxrate <k>k
      -bufsize <k/2>k -g 30 -keyint_min 30 -sc_threshold 0 -bf 0 -threads 2 -x264-params repeat-headers=1
      -flush_packets 1 -f h264 pipe:1

Found while measuring: `-fflags nobuffer` loses pictures of a piped raw stream in ffmpeg 7.1 (H.264: half of them) -
not used here; `-analyzeduration 0` means ffmpeg's default (5 s), so 1; each picture is followed by an access unit
delimiter so ffmpeg's parser knows it is whole at once (without it: one frame interval more, measured 49 ms vs 16 ms).

What the re-encode adds, MEASURED on the bench PC (i7-14700KF, the bundled ffmpeg's libopenh264 as the encoder; the Pi
has libx264), the camera's H.265 1280x720 30 fps 1.5 Mbit/s (a synthetic stand-in made on the PC's GPU) to 640x360 H.264
1 Mbit/s, fed at the camera's pace: delay avg 15.6 ms, max 37 ms (picture into the pipe to the small picture closed);
CPU (ffmpeg -benchmark, one thread, 900 pictures): H.265 decode 1.32 ms, scale 0.16 ms, encode 0.95 ms a picture -
about 7 % of one core at 30 fps.

A Pi 5 (Cortex-A76, 2.4 GHz) is about 3.5 to 5 times slower a core at this work: EXPECTED, not measured, about
8-12 ms of CPU a picture, i.e. 25-35 % of one of its four cores, and 25-40 ms added delay. The H.265 decode is most of
it; the Pi 5's hardware H.265 decoder (ffmpeg `-hwaccel drm` on Raspberry Pi OS) could take that part (not tried).
Measure on the Pi: `Transcoder.delayMsAvg()` and `cpuShare()` are in the log line of a switch.

The observer tiles (other PCs' OBSERVE, as a phone gives them) are the same re-encode at the grid's 640x360 15 fps
1 Mbit/s, only while no pilot is connected; delay about 50 ms there (half the pictures kept).

Still to check on the rover: ffmpeg against the real camera on the Pi (the delay it adds, and that `dump_extra` and
`-f rawvideo` behave there as on this PC's ffmpeg 7.1); the idle guess on the Pi (`RtspSource.wrongCuts()` must stay 0).

## Round 2 (2 Dec): what ArduRover 4.7.3's SIYI driver really does

Read in ArduPilot's source at tag `Rover-4.7.3` (https://github.com/ArduPilot/ardupilot/tree/Rover-4.7.3, files under
`libraries/AP_Mount`, `libraries/AP_Camera`, `libraries/GCS_MAVLink`, `libraries/AP_Arming`) and in SIYI's "ZR10
Optical Pod User Manual" v1.7 (2025.6, SDK and web server chapters; pages as printed "n/144"). Marked **SOURCE** (read in
ArduPilot's code), **DOC** (read in SIYI's manual or ArduPilot's wiki), **NOT PROVEN** (needs the real camera).

### A dead gimbal looks like a still one (SOURCE)

When the gimbal loses power the Pixhawk goes on sending GIMBAL_DEVICE_ATTITUDE_STATUS (285, once a second in Rover's
default streams) with the LAST angles and the LAST rates: `AP_Mount_Siyi::get_attitude_quaternion` always returns true
with the stored angles, `get_angular_velocity` the stored rates; `time_boot_ms` is the autopilot's own `millis()`,
`failure_flags` is always 0 (`AP_Mount_Backend::send_gimbal_device_attitude_status`). The driver knows better
(`AP_Mount_Siyi::healthy()`: no attitude reply for 1 s = unhealthy), but that reaches MAVLink only as the pre-arm text
"PreArm: Mount: not healthy" (disarmed only, every 30 s, ARMING_SKIPCHK bit 16 not set, ARMING_REQUIRE not 0). There is
no SYS_STATUS bit, no gimbal heartbeat, no GIMBAL_DEVICE_INFORMATION for a SIYI.

So `GimbalControl` takes the gimbal as dead (FLAG_GIMBAL off, no view on the map, no NOSE mark; the camera entry says
FLAG_GIMBAL_FROZEN, the PC shows CAMERA NOT ANSWERING) when:
- the report's quaternion AND rates stand still bit for bit for `FROZEN_MS` = 5 s (3 messages at least), or
- the Pixhawk said "Mount: not healthy" within 35 s and the report has not moved since.
Any change in the report brings it back. **NOT PROVEN:** that a live gimbal standing still stirs its 0.1-degree angles or
rates within 5 s. If it does not, a parked rover's view disappears after 5 s (only the drawing; aim and zoom still go).

The Pixhawk also accepts a zoom for a dead camera (it only writes its serial port), so an accepted zoom no longer sets
FLAG_CAMERA while the gimbal looks dead.

### The camera follows the nose (SOURCE, and the rover's own report)

Every aim goes without GIMBAL_MANAGER_FLAGS_YAW_LOCK: the rate stream (287) with flags 0, the look commands (1000) with
p5 = 0. ArduPilot then keeps the yaw target in the vehicle's frame (`AP_Mount::handle_command_do_gimbal_manager_pitchyaw`
and `handle_gimbal_manager_set_pitchyaw`: `yaw_is_earth_frame = flags & YAW_LOCK`), and the SIYI driver puts the gimbal in
FOLLOW (`mode = yaw_is_ef ? LOCK : FOLLOW`). The rover's attitude report says the same: flags 44 have no YAW_LOCK bit.
Rate targets run out after 3 s without a new one (`AP_Mount_Backend`), longer than the Pi's 300 ms watchdog.

### LOOK BACK needs the mount's limits opened (DOC)

The ZR10 turns -160..+160 in yaw (spec, p.14), its own angle command takes -135..+135 (SDK 0x0E, p.49), and ArduPilot's
wiki sets MNT1_YAW_MIN / MAX to -135 / 135 for it. The rover has -80 / 80 (READ FROM THE ROVER), so LOOK BACK (by button
or while reversing) does nothing there: the PC shows LOOK BACK greyed with "the mount turns only 80°". With -135 / 135
LOOK BACK aims 135 (as far as the mount turns; `GimbalControl.lookBackYaw`): with the 61.5-degree picture it sees from
104 to 166 degrees round, the rover's right-rear. **Needs the pilot's word:** MNT1_YAW_MIN -135, MNT1_YAW_MAX 135 (a
parameter write). Pitch stays -90 / 25.

### Look back while reversing (built)

The Pi's `CamPart`: the throttle output (the output whose SERVOn_FUNCTION is 70, or the mean of 73 / 74) against its
SERVOn_TRIM, SERVOn_REVERSED undone, beyond 30 us = a direction. Reverse for more than 0.5 s: LOOK BACK; forward for more
than 0.5 s: back to the nose if the camera is still where the rule put it. Neutral changes nothing. A pilot's stick move or
look button wins until the next change of direction; a move while a change is confirmed cancels that change's turn.
Switch: ROVER_SET 100 (on by default, kept in the Pi's state folder, `rover-cam.properties`). If the wheels turn the wrong
way for the output (the open question of SERVO2_REVERSED on the rover), the rule looks back while driving forward: fix
the output direction first.

### Photo and recording (SOURCE)

| Command | What ArduRover 4.7.3 does with CAM1_TYPE 4 and the SIYI |
|---|---|
| MAV_CMD_IMAGE_START_CAPTURE (2000), p1 0, p2 0, p3 1 | one picture: SIYI 0x0C value 0; ACCEPTED when the serial write went, FAILED when too soon after the last (CAM1_INTRVAL_MIN; taken later) |
| MAV_CMD_VIDEO_START_CAPTURE (2500) / STOP (2501), p1 0 | `AP_Mount_Siyi::record_video` sends the camera's one record TOGGLE (0x0C value 2) only when its own copy of the camera's state differs; start with "no card": FAILED and "Siyi: can't start recording: No Card" |
| MAV_CMD_DO_DIGICAM_CONTROL (203) | always ACCEPTED; not used |

The camera's record state comes from its config reply (0x0A, `record_sta`), asked once a second and after every record
command. ArduRover reports it ONLY as CAMERA_SETTINGS.mode_id (VIDEO while recording); CAMERA_CAPTURE_STATUS (262) is
never sent for a SIYI (the request is ACCEPTED, nothing comes) and CAMERA_IMAGE_CAPTURED (263) never at all. The camera's
failures come as STATUSTEXT: "Mount: Siyi failed to take picture", "Mount: Siyi failed to record video", "Siyi: recording
ON / OFF / NO CARD! / DATA LOSS!". A successful photo says nothing (0x0B code 0 is a debug line). CAMERA_FEEDBACK (180)
follows each trigger, but it is an ArduPilot-dialect message the Pi's MAVLink library cannot parse.

So the Pi (`CamPart`) asks CAMERA_SETTINGS once a second (REQUEST_MESSAGE, a read the lock lets by), shows REC only from
it, sends a record command only when the camera's word differs from the wish and never within 3 s of the last one (two
toggles before the camera's next word would undo each other), and records from arming to disarming unless switched off
(ROVER_SET 98). PHOTO / REC are ROVER_SET 96 / 97.

**The lock:** IMAGE_START_CAPTURE, VIDEO_START_CAPTURE and VIDEO_STOP_CAPTURE are not on LockRule's list, so while the Pi
is LOCKED they are refused (CamLockTest). Recording at arming is unaffected (arming needs the lock off); PHOTO and REC on a
locked, parked rover are refused. They cannot move the rover; letting them by is the core's decision (asked, not changed).

### Zoom and field of view (SOURCE, DOC)

CAMERA_SETTINGS.zoomLevel is `(zoom - 1) / (max - 1) * 100` with max 30 for the ZR10, ZR30 and ZT30 ("30x hybrid zoom")
and 6 for the A8, A2 and ZT6 (`AP_Mount_Siyi::get_zoom_mult_max`, `send_camera_settings`). Not 10 as first thought: the
measured 2.76 % after 1 s of zooming in is 1.8x, not 1.25x. The Pi now takes the scale from the camera's model
(CAMERA_INFORMATION, "ZR10"); until that comes, the old 10x scale stands. The ZR10's picture is 61.5 degrees across at
1x and 7 at 10x optical (spec, p.15); ArduPilot has no field-of-view table of its own (CAM1_HFOV / CAM1_VFOV, default 0).
The PC's view on the map uses 61.5 at 1x (`rover.cam.hfovDeg`) narrowed by the zoom, the camera `rover.cam.mastM` (1.0 m)
over the ground.

## The camera's files over the network

**DOC (ZR10 manual v1.7, 3.5.7 "Interface Documentation for SIYI Gimbal Camera's Web Server", p.69-75):** the camera
runs a web server on port 82. All calls are GET:

| Call | Parameters | Answer (`data`) |
|---|---|---|
| `/cgi-bin/media.cgi/api/v1/getdirectories` | `media_type` (0 pictures, 1 videos) | `{"media_type":0,"directories":[{"name":"aa","path":"photo/aa"}]}` |
| `/cgi-bin/media.cgi/api/v1/getmediacount` | `media_type`, `path` (empty: all) | `{"media_type","count","path"}` |
| `/cgi-bin/media.cgi/api/v1/getmedialist` | `media_type`, `path` (empty: all), `start`, `count` | `{"media_type","path","list":[{"name":"aa.jpg","url":"http://xxx/yyy/aa.jpg"}]}` |

Every answer is `{"code":200,"data":{...},"success":true}`, an error `{"code":400,"message":"...","success":false}`. A
file is fetched from its `url`; the manual shows its form only as a placeholder. The manual prints the base with a double
slash (`:82//cgi-bin/...`). No log-in is described. ArduPilot's own tool
(`Tools/cameras_gimbals/siyi-download/siyi-download.py`, linked from the wiki's SIYI page) calls
`http://<ip>:82/cgi-bin/media.cgi/api/v1/getdirectories?media_type=N` and
`.../getmedialist?media_type=N&path=<dir>&start=0&count=9999`, fetches each `url`, and puts the camera's address into the
returned URLs ("correct incorrect ip address in returned url"). Known trouble (ArduPilot forum, 2025-03-20): a ZR10 with
gimbal firmware 0.4.0 answered getmedialist with 400 "invalid parameter" for `path=101SIYI_IMG`; a community SDK says
`media_type` must come first in the query. The SIYI SDK (UDP 37260) has no file list or card space; 0x48 formats the card
(never used here). No FTP, SMB or recorded-file RTSP is described.

**Probed on the real ZR10 (2 Dec, round 3, read only from the rover's Pi; PROVEN):**

| Call | The real camera's answer |
|---|---|
| `getdirectories?media_type=0` | HTTP 200, `[{"name":"101SIYI_IMG","path":"101SIYI_IMG"}]` |
| `getdirectories?media_type=1` | HTTP 200, `[{"name":"100SIYI_VID","path":"100SIYI_VID"}]` |
| `getmediacount?media_type=0&path=` (empty), and without `path` | delivered, but `{"code":401,"success":false,"message":"Invalid parameter"}` |
| `getmedialist?media_type=0&path=&start=0&count=3` | delivered, but `{"code":400,"success":false,"message":"Invalid parameter"}` |
| `getmediacount?media_type=0&path=101SIYI_IMG` | 200, `"count":-1` (no file on the card) |
| `getmedialist?media_type=0&path=101SIYI_IMG&start=0&count=3` | 200, `"list":[]`; the same for videos with `100SIYI_VID` |

So this firmware NEEDS a folder's path: the manual's "empty path = all files" does not hold. An error comes inside a
delivered answer (judge by `success` and the body's `code`, which differs: 401 / 400). A folder without files says count
-1 and an empty list.

**What is built:** FILES (round 3: in the VIDEO menu, "Rover camera files") opens the list (PHOTOS / VIDEOS, 20 a page,
MORE) and DOWNLOAD saves into this PC's downloads folder, `rover-camera`. The Pi asks `getdirectories` first, then each
folder's count by its path (a count below 0 is none), and pages across the folders in the camera's order with
`getmedialist` per folder - never an empty path, `media_type` first. A card with no file is said as "No files on the
camera's card"; NO CARD only when the camera itself says so in its texts. It fetches one file at a time from its `url`
(the camera's address put into it, as ArduPilot's tool does) into memory, at most 64 MB; the PC asks over ROVER_CAM
(0x4B, `RoverCamWire`) and pulls the file in 1000-byte pieces. The tests' made-up camera (`FakeZr10`) answers exactly as
the table above. **NOT PROVEN:** the list's `url` form and the download itself (no file on the card when probed), whether
the server takes HTTP Range, the speed; a card with more than one folder of a kind (built and tested made-up, not seen).
Videos over 64 MB are refused (take the card out, or SIYI's own app); a file goes over the same 4G link as the picture.

### Probe plan for the coordinator (read only, from the Pi, the camera powered)

Each is a plain HTTP GET to the camera at `<camera>`, the host of the Pi's `--camera` RTSP URL (run them on the Pi). None changes anything on
the camera.

1. `curl -s -m 5 "http://<camera>:82/cgi-bin/media.cgi/api/v1/getdirectories?media_type=0"`, then `media_type=1`.
   Expect `"code":200` and the directories; note the `path` values. If 404: the same with `:82//cgi-bin/...`.
2. `curl -s -m 5 "http://<camera>:82/cgi-bin/media.cgi/api/v1/getmediacount?media_type=1&path="` (empty path: all
   videos). Then with `path=<a path from 1>`.
3. `curl -s -m 5 "http://<camera>:82/cgi-bin/media.cgi/api/v1/getmedialist?media_type=0&path=&start=0&count=5"`.
   If 400 "invalid parameter": the same with `path=<a path from 1>`. Note the `url` form (host, port, path).
4. With one photo's `url` from 3: `curl -s -I -m 5 "<url>"` (Content-Length, Content-Type, Accept-Ranges), then
   `curl -s -m 10 -r 0-999 -o /dev/null -w "%{http_code} %{size_download}\n" "<url>"`: 206 1000 = Range works, 200 with
   the whole size = it does not.
5. The time for a whole photo: `curl -s -m 60 -o /tmp/p.jpg -w "%{time_total} %{size_download}\n" "<url>"`, then
   `rm /tmp/p.jpg`.

Send the answers (with the camera's firmware if known) to builder L: the Pi's `SiyiMedia` is written to the manual's
samples and needs them checked.

## Still to check on the real camera (round 2)

| What | The check |
|---|---|
| A live, still gimbal's 285 stirs within 5 s | rover still, camera on, 60 s of GIMBAL_DEVICE_ATTITUDE_STATUS (the Pi's tunnel or Mission Planner's MAVLink inspector): count runs where q and the three rates are identical for 5 s or more. Any: tell L (FROZEN_MS goes up or the rule changes) |
| A dead gimbal is shown as dead | camera's power off (or the pack flat as on 2 Dec): within 5 s the PC's map loses the view and the camera row says CAMERA NOT ANSWERING; power on: back within 2 s |
| The zoom scale | zoom fully in for 15 s, then the Pi's ROVER_STATE zoom: 10.0x at the optical end means CAMERA_SETTINGS stopped at 31 %; 30.0x means digital zoom went on to 100 % |
| CAMERA_SETTINGS' mode follows recording | REC on the PC (unlocked, disarmed is fine): within 2 s the row shows REC 00:01...; the camera's own light / OSD records; REC again: NOT RECORDING |
| A photo lands on the card | PHOTO, then probe 3 (getmedialist) shows one more picture |
| LOOK BACK | after MNT1_YAW_MIN -135 / MAX 135 (the pilot's word): LOOK BACK turns the camera right-rear and the map's view and NOSE arrow follow; LOOK FORWARD returns |
| Look back while reversing | wheels off the ground, the pilot's word: reverse for 1 s - the camera turns back; forward 1 s - it returns; a stick move during reverse - it stays |
| Recording while armed | arm (wheels off the ground): REC within 2 s; disarm: NOT RECORDING |
