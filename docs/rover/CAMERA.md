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
zoomX10 = 10 + round(zoomLevel / 100 * 90), that is 1.0x to 10.0x. 0 means unknown, before the first answer.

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
the PC waits for the camera's next key frame, up to 2 s), the PC's bitrate requests are ignored, and the PC's "H.264
please" in bad coverage mode is ignored. Set the camera's own bitrate for the link.

Still to check on the rover: ffmpeg against the real camera on the Pi (the delay it adds, and that `dump_extra` and
`-f rawvideo` behave there as on this PC's ffmpeg 7.1); the idle guess on the Pi (`RtspSource.wrongCuts()` must stay 0).
