# Camera tracking (round 5)

The pilot (2 Dec 22:00): *"add a function for image tracking for where pressing a makes the gimble lock onto the spot
and a square is formed around, if this object is moving it follows the moving object. or if the vehicle is moving the
gimble follows the object. Try to use already proven and suitable projects as a base for the tracking."*

What the driver sees: **A** locks onto what is under the crosshair; a square appears round it and the gimbal keeps it in
the picture's centre, whether the thing moves or the rover does. **A** again, a clear move of the camera stick, or LOOK
FORWARD / BACK lets go. Target lost: the square turns grey with LOST, the gimbal stops where it is, and the tracker keeps
looking for 3 s before it lets go by itself. Tracking moves the camera only (ROVER_AIM rates, as the stick); it never
touches steering, throttle or modes, and works disarmed.

## The tracker: BoofCV's circulant tracker

Chosen: **BoofCV 1.6.0** (Peter Abeles, Apache-2.0, pure Java), its `CirculantTracker` - Henriques et al. 2012,
*Exploiting the circulant structure of tracking-by-detection with kernels* (CSK, the tracker KCF grew from) - with
**MOSSE's failure check** (Bolme et al. 2010, the peak-to-sidelobe ratio, PSR) added round it, on a grey copy of the
picture scaled to 640 x 360.

### What was weighed (measured 2 Dec 2026 on this PC: i7-14700KF, Java 21, one thread each)

Four made-up sequences of 150 pictures (5 s at 30 fps), a textured target over a textured, moving background with
sensor noise (sigma 8 grey levels): **move** (the rover drives and turns: background panning, target moving on its own),
**zoom** (1x to 2.5x in 4 s), **cover** (a grey bar over the target for 10 pictures, 0.33 s), **pan** (the gimbal
swinging, up to 21 px a picture at 1280 wide). "On target": the box's centre within 30 % of the target's size.
The bench is a scratch program (not in the repository); the same kind of sequences are the unit tests
(`pc/rover/track/CirculantTargetTest`).

| Tracker | Licence | Added download (Windows) | ms a picture, 1280x720 | ms a picture, 640x360 | move / zoom / pan on target | after the cover | says LOST while covered | box follows the zoom |
|---|---|---|---|---|---|---|---|---|
| BoofCV circulant, as BoofCV runs it | Apache-2.0 | 7.5 MB (jars) | 0.5 - 1.3 | 0.4 - 0.6 | 100 / 100 / 100 % | 0 % (learns the cover) | 0 of 10 | no (0.40 of true size at 2.5x) |
| **BoofCV circulant + PSR check (chosen)** | Apache-2.0 | 7.5 MB (jars) | 0.4 - 0.9 | 0.37 - 0.38 | 100 / 100 / 100 % | **100 %** | **10 of 10** | from the camera's zoom (below) |
| BoofCV sparse flow (KLT points) | Apache-2.0 | 7.5 MB | 0.1 - 12 | 0.0 - 6.9 | 8 / 100 / 34 % | 3 % | 10 of 10 | yes (0.90) |
| BoofCV TLD | Apache-2.0 | 7.5 MB | - (too slow to try) | 6.4 - 9.0 | 100 / 100 / 100 % | 100 % | 10 of 10 | yes (0.86) |
| OpenCV 4.10 KCF (bytedeco) | Apache-2.0 (OpenCV, contrib `tracking`), BSD-3 (OpenBLAS), Apache-2.0 / GPL-2.0+CPE (JavaCPP) | **63.8 MB** (opencv 34.6 MB + openblas 29.2 MB; JavaCPP is shipped already) | 1.7 - 7.1 | 1.4 - 1.9 | 100 / 100 / 100 % | 100 % | 10 of 10 | no (0.40) |
| OpenCV 4.10 CSRT (bytedeco) | as KCF | 63.8 MB | 27 - 31 | 14 - 16 | 100 / 100 / 100 % | 0 % | 1 - 5 of 10 | yes (0.83 - 0.92) |

Size: the BoofCV jars the tracker needs - boofcv-recognition, -feature, -ip, -types (4.4 MB), ddogleg, georegression and
EJML (3.1 MB), all Apache-2.0. BoofCV's geometry part and Trove (LGPL-2.1, which boofcv-recognition names) are left out
in `build.gradle`: the circulant tracker reaches neither (the tests run without them). OpenCV through bytedeco needs
`opencv-4.10.0-1.5.11` (+ its `windows-x86_64` natives, 32.8 MB) and `openblas-0.3.28-1.5.11` (+ natives, 29.0 MB) -
the version pair that matches the project's JavaCPP 1.5.11; a newer OpenCV preset would need a newer JavaCPP and FFmpeg.

### Why this one

- **No new native code**, a fraction of the size, Apache-2.0: fits the public repository and the installer.
- **Fast enough to cost nothing noticeable**: about 0.5 ms a picture on one core, at any picture size (the search works
  on a fixed 64 x 64 model); OpenCV's CSRT, the most accurate of the classic trackers, takes 15 - 30 ms a picture.
- **Tracks as well as KCF** on every sequence here once the PSR check is added - KCF behaves the same way because
  OpenCV's KCF already refuses to learn below its detection threshold; BoofCV's circulant learns every picture, so a
  cover becomes the target (0 % after the cover). The PSR check is MOSSE's, the standard failure test for correlation
  trackers: clear peak (PSR 7 or more) - the box moves and the model learns; no peak (under 5) - the box stays where the
  target was last seen and nothing is learnt; two pictures running without one - LOST, and every new picture is
  searched there until the peak is clear again. Measured: the lowest PSR of a visible target 15.6, the highest of a
  covered one 1.8.
- **Scale**: the circulant tracker keeps its box size. It still held the centre through a 2.5x zoom; the box is fitted
  from what the rover says its zoom is (ROVER_STATE): a zoom by k moves what is d from the picture's centre to k * d and
  makes it k times bigger, so the box is moved and resized by that (the model is drawn to its own 64 x 64 from whatever
  box it is given, so it fits again). A target that grows by itself (the rover drives up to it) keeps its square size; the
  centre is still followed. CSRT and TLD fit the size themselves but cost 15 - 30x the time (CSRT also lost the target
  after the cover); BoofCV's three-scale search (SAMF's way) was tried in a first bench run and shrank the box: not
  used (that run still had BoofCV's learning in the search; not tried again since).
- **Camera motion**: BoofCV's own search window, twice the box across (padding 1): the target may move half a box
  between two pictures - at 640 wide and a 54 px box, 27 px, about 2.6 degrees at 1x zoom, more than the gimbal turns in
  one picture at its full 30 deg/s. A wider window (padding 2) was tried and is worse: on DEMO's virtual camera a cart on
  a gravel track was left behind - the window took in so much of the track's pattern that the box slid away with the
  ground while the camera turned to follow the cart (TrackOnVirtualRoverTest; with padding 1 the gimbal stays within
  1.5 deg of the cart). (A first bench run of padding 1 lost the target after the cover only because BoofCV's own
  learning was still running in the search; with it taken out, padding 1 holds every sequence.)

Nothing invented here: the search and the learning are BoofCV's own code (`CirculantTracker.updateTrackLocation`,
`performLearning`); the PSR is MOSSE's formula. Only BoofCV's `performTracking` is overridden, to take its learning out
of the search (`CirculantTarget.Tracker`).

## The pictures it works on

The PC's own decoded pictures, never the screen's buffer: the video pipeline's `PictureTap` hands the tracker a second
reference to the picture just shown (`VideoDecoder.keep`, av_frame_clone: 0.4 us measured), between frames, only while
tracking and only when the tracker's thread is idle - the newest picture; pictures that come while it works are skipped.
On its own thread (`roverTracking`, below normal priority) the tracker scales the picture's brightness to 640 x 360
(`VideoDecoder.GreyScaler`, FFmpeg's scaler, 0.12 ms for 1280 x 720) and runs the search (0.4 - 0.6 ms). At 30 pictures a
second that is about 2 % of one core. **Delay added to the video: none** (nothing is copied or converted on the decode
thread; the screen's picture is untouched). A drone's video never gets the tap.

## The loop (`TrackSteer`)

The square's offset from the picture's centre becomes ROVER_AIM's yaw and pitch rates, the same -100..100 the camera
stick gives (full stick = the Pi's 30 deg/s), sent by DriveInput at most 20 a second exactly as the stick's: nothing new
reaches the Pi or the Pixhawk, and only the camera moves. The picture is 150 - 300 ms old when it reaches the tracker
(the video's own glass-to-glass figure, 250 ms when it has none), so the loop knows the delay instead of steering on an
old error (which swings):

- **Smith predictor**: it keeps a model of where its own rates have turned the gimbal; a picture says where the target
  was when it was taken (the model's angle then plus the picture's error, in degrees through the field of view at the
  zoom - `RoverCamView`), so the motion made since does not count as error again.
- **Alpha-beta filter** (alpha 0.5, beta 0.08) on that bearing: where the target is and how fast it moves - a walker,
  a car, or the rover turning under it. The rate is that speed plus 1.5/s times the error foreseen for when the rate
  reaches the gimbal (0.1 s).
- A dead band of 1 % of the picture (0.6 deg at 1x, finer zoomed in), the rate limited to the full stick and, zoomed
  in, to 1.5 picture widths a second; its changes limited to 90 deg/s per second. LOST: zero at once, the gimbal
  stands.

Simulated (`TrackSteerSimTest`) with pictures 150 and 300 ms old, a gimbal turning 0.7 to 1.4 times as fast as the
loop assumes, 20 ROVER_AIM a second: a target 10 deg off is back within 1.5 deg in at most 2.3 s without swinging past
(10x zoom: 2 deg off, within 0.25 deg in 2.2 s); a target crossing at 5 deg/s is followed within 0.9 deg after 3 s;
to and fro +/-15 deg (up to 7.9 deg/s) within 4.1 deg; the rover turning at 10 deg/s for 3 s leaves the target at most
6 deg off and, after a sudden stop, one swing of up to 6 deg past, back within 1.5 deg 2.3 s later.
On DEMO's virtual rover end to end (`TrackOnVirtualRoverTest`) the gimbal follows the cart to 23 deg and stays within
1.5 deg of it.

## Joined how

- The pad's A: builder G's table calls `RoverDriving.trackAction`; MainWindow gives it (one line) the connection's video
  for the tracker, then `RoverTracking.of(drive).toggle()`.
- The aim: three lines in `DriveInput.aim()` - `RoverTracking.merge(...)`: the stick's rates when nothing is tracked or
  a clear stick move (10 %) or a LOOK lets go, the tracker's while it holds a target, zero while LOST. It reads fields
  only: nothing is added to the stick frames.
- On the picture: `pc/gui/RoverTrackUi` (a RoverUiPart, one line in the services file): the square, and TRACK as a
  movable OSD element (osd.roverTrack).
- DEMO: `VirtualTrackTargets`, an orange cart with a black and white board 15 m in front of the virtual rover's start,
  driving 6 m to each side and back in 25 s; one line in `VirtualRoverCamera.draw`.

## To try on the real camera (not done: the rover was off)

1. A on something with texture 20 - 50 m away at 1x, then at 5x and 10x: the square on it, the gimbal turning the right
   way (if it turns away, the picture's flip setting or GimbalControl's yawSign is wrong for tracking too).
2. The same while the rover drives slowly and turns: the target held, no swinging. If it swings, the gimbal's real rate
   differs much from the commanded one (30 deg/s full stick): note how far past the centre it goes.
3. Zoom with LB / RB while locked: the square follows the zoom the camera reports (the ZR10 reports its zoom about once
   a second while zooming; between reports the square keeps its size).
4. Walk through the picture in front of the target: LOST, the gimbal stands, found again when it shows again; covered
   longer than 3 s: let go.
5. A clear move of the camera stick and LOOK FORWARD let go at once; LOOK BACK (D-pad down) too once builder G's line
   is in (until then: LOST, then let go after 3 s).
