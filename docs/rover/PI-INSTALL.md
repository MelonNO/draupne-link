# The rover's Pi: install, update, roll back, logs

The rover's Raspberry Pi runs `de.droiddrone.rover.pi.RoverPi` from this repo's jar as the systemd service
`draupne-rover`. Everything is done from the PC with the scripts in `tools/rover` (Windows PowerShell 5.1, Windows'
own `ssh`/`scp`). `<user>@<pi>` is the Pi's login and its Tailscale name or address; the service runs as that user.

Needs: key login to the Pi without a password, and `sudo` on the Pi (without a password, or add `-AskSudo` and type it).

## Commands (on the PC, in the repo)

| What | Command |
|---|---|
| Build and install / update | `powershell -ExecutionPolicy Bypass -File tools\rover\deploy.ps1 -Pi <user>@<pi>` |
| The link key, once (from this PC's settings) | `... tools\rover\pi-linkkey.ps1 -Pi <user>@<pi>` |
| ... only try it (nothing changes on the Pi) | `... deploy.ps1 -Pi <user>@<pi> -DryRun` |
| ... with the bundled Java (Pi without apt) | `... deploy.ps1 -Pi <user>@<pi> -WithJre` |
| Log (last 200 lines / live) | `... tools\rover\pi-logs.ps1 -Pi <user>@<pi> [-Follow] [-Lines 500] [-Boot]` |
| Start / stop / restart / status | `... tools\rover\pi-service.ps1 -Pi <user>@<pi> -Action restart` |
| Back to the release before | `... tools\rover\pi-service.ps1 -Pi <user>@<pi> -Action rollback` |
| The PC app as a separate ROVER TEST copy | `gradlew runRover`, or double-click `tools\rover\run-rover.cmd` |

`deploy.ps1` exits non-zero on any failure, also when the program installed but is not running a few seconds later.

## What is sent

`gradlew roverBundle` makes `build/rover/draupne-rover-<version>.tar.gz` (about 5 MB): the app's classes without the
desktop's 3D models, fonts and sounds, jSerialComm (its Linux aarch64 part is inside), `bin/rover-pi`, the
scripts, the service file, the default settings and `VERSION` (build id, commit, pinned Java). No LWJGL, no Windows or
ffmpeg natives: the Pi uses the system's `ffmpeg` program. `roverBundle` also runs `roverCheck`, which lists any class
the Pi program reaches that the bundle lacks (`gradlew roverCheck -ProverStrict=true` fails on one).

Java comes from Debian (`openjdk-21-jre-headless`, installed by install.sh when there is no Java 21). Only with
`-WithJre` the pinned Eclipse Temurin JRE (`gradlew roverJre`: 21.0.13.1+2, linux aarch64, SHA-256 checked when
downloaded and again on the Pi) is sent as its own archive, once.

## What install.sh changes on the Pi

Every change is listed in `/opt/draupne-rover/install.manifest`; running it again changes only what differs.

- `/opt/draupne-rover/releases/<build>` - the program; `current` and `previous` point at releases. `current` is
  switched only after the new release is unpacked whole; older releases than `previous` are removed.
- `/opt/draupne-rover/jre` - only with `-WithJre`.
- `/var/lib/draupne-rover` - the program's own folder (`--state`), owned by the service user. In it
  `rover.properties` (made once, readable by that user only): the rover program's own settings, among them `key=`,
  the pilot's link key - required, never in the conf (all can read it) nor on a command line. `pi-linkkey.ps1` copies
  it from the PC's `%APPDATA%\DraupneLink\draupne-link.properties` over ssh's standard input and restarts the service.
- `/etc/draupne-rover.conf` - settings, made once with the defaults, never overwritten. Keys: `FC` (default
  `serial:/dev/serial/by-id/usb-ArduPilot_*-if00`: a pattern - its first match, else `/dev/ttyACM0`), `CAMERA_URL`,
  `NAME`, `ARGS`, `WAIT_TAILSCALE` (60 s), `JAVA`, `JAVA_OPTS`. Edit it, then restart the service.
- `/etc/systemd/system/draupne-rover.service` - enabled; `Restart=always` every 2 s; after the network and tailscaled.
  The launcher waits up to `WAIT_TAILSCALE` seconds for an address on `tailscale0` (the link binds to it), then ends
  and systemd starts it again.
- Packages `ffmpeg` and `openjdk-21-jre-headless` - only when missing (offline: ffmpeg is skipped with a warning).
- The user joins the group `dialout` - only when not in it.
- `/etc/udev/rules.d/70-draupne-rover-modemmanager.rules` - only when ModemManager is installed: it is told to leave
  flight controllers' USB ports alone (ArduPilot, 3DR, Holybro, CubePilot, CUAV ids). Chosen over disabling
  ModemManager, which would also take a real 4G USB modem's connection away.

## Roll back, remove

- Back one release: `pi-service.ps1 -Action rollback`, or on the Pi `sudo /opt/draupne-rover/current/install.sh --rollback`.
  Twice goes forward again.
- Remove everything install.sh added, listing each thing: on the Pi
  `sudo /opt/draupne-rover/current/uninstall.sh [--keep-conf] [--keep-state] [--keep-packages] [--dry-run]`.
  What was there before (a conf someone wrote, packages, the dialout membership) stays.

## The ROVER TEST copy on the PC

`gradlew runRover` (or `tools\rover\run-rover.cmd`) starts the PC app from this source tree like `gradlew run`, with its
settings, logs, tile cache and SITL-lab lock in `%LOCALAPPDATA%\DraupneRoverTest\DraupneLink` and its Documents /
Videos (pins, drawings, tracks, clips, recordings) under `%LOCALAPPDATA%\DraupneRoverTest\home`; the JVMs it starts
itself (virtual fleet, Reset setup's restart, STANAG encoders) get the same through `JAVA_TOOL_OPTIONS`. Its title still
says `DRAUPNE Link dev` (no update check, no shortcuts). What the two copies still share:

- The link port (UDP 6286 on the Tailscale address): whichever copy starts first has it, the other cannot take phones
  or the rover. Run one at a time, or give the test copy another `port=` in its settings file and the rover the same.
- The radio: both read the same joystick. Two copies connected to vehicles move both with the same sticks.
- TCP 8765 (phone guide's app download) and the Mission Planner bridge's UDP 14550/14551, while those are on.
- Windows may ask once whether java.exe may use the network: allow it (a "cancel" adds a block rule for java.exe).

## Logs

`pi-logs.ps1` (`journalctl -u draupne-rover`), or on the Pi `journalctl -u draupne-rover -f`. The first line of each
start says the build and the Java used; the Tailscale wait and the flight controller port found are logged too.

## Tried on the PC only

`bash tools/rover/test/install-test.sh [--with-jre]` runs install.sh, uninstall.sh and the launcher under a test root
in `build/rover/test` (system commands only printed). `tools\rover\test\deploy-test.ps1` runs deploy.ps1,
pi-service.ps1 and pi-logs.ps1 with stand-ins for ssh and scp. Neither connects anywhere.
