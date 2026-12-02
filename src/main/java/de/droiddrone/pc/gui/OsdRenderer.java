package de.droiddrone.pc.gui;

import de.droiddrone.common.CellVolts;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.video.VideoPipeline;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Military-style HUD drawn over the video: fixed aircraft reticle, horizon + pitch ladder, heading tape with home
 * marker, battery / link / GPS / arming elements round the edges and big centre warnings. All text is outlined so it
 * stays readable on any picture. Which elements show and where comes from the {@link OsdLayout} (SETTINGS > OSD).
 * Everything is optional: missing telemetry simply isn't drawn. When the sticks can't reach the drone (link or flight
 * controller lost) a red frame goes round the whole picture, whatever the layout.
 */
final class OsdRenderer {
    /**
     * Everything the HUD shows; built fresh for every paint.
     * @param linkHint why the link is down, when known (e.g. the phone is off Tailscale); null otherwise
     * @param channels the sticks this PC sends (PcConfig.CHANNEL_NAMES order), null when none
     * @param preview  the OSD editor's sample: warnings show a sample line, nothing blinks
     * @param linkStalled nothing from the phone for a moment while the link is up (see ControlLink.isLinkStalled)
     * @param videoFrozen the stream had pictures but none came for a moment
     * @param radioFrozen armed, and the radio's input hasn't changed at all for seconds (its USB may have hung)
     * @param rcWaiting   what the sticks wait for while RC is off ("THROTTLE DOWN", "ARM SWITCH OFF"); null = throttle
     * @param recording   the video is being recorded to a file
     * @param sticksAgeMs the phone's reported age of its last RC write to the flight controller, ms; -1 = unknown
     * @param armSwitchUnknown the arm switch was never read from Betaflight: a warning line to run Drone setup
     * @param banner      a short line about what just happened ("LINK BACK - ARMED - STICKS LIVE"), shown while non-null
     * @param spectatorPaused a spectator's playback is paused because the pilot's link is slow
     * @param relayed     Tailscale's way to the phone is a relay now (more delay, the sticks on TCP)
     * @param sticksLost  the phone's own report says its last stick write to the flight controller is older than
     *                    STICKS_LOST_ALARM_MS (judged on the report's figure, not the extrapolated age: an app before
     *                    pc.26 reports once a second)
     * @param waking      1.0.64: a sleeping phone is waited for ("WAKING - 4:12", "WAKING"): said steady in place of
     *                    LINK LOST, no red frame; null otherwise
     * @param tierTag     1.0.64: the video tier while it is under the normal picture ("ROBUST", "SURVIVAL"); null otherwise
     * @param pins        1.0.70: the pins on the video ({@link VideoPins}), or null
     * @param linkHistory I-011: the link's last 30 s for the LINK HISTORY strip (the same ring every paint), or null
     */
    record Data(boolean connected, boolean linkReady, int pingMs, boolean rcLive, boolean fcLost, FcTelemetry telemetry,
                VideoPipeline.Stats video, boolean invertPitch, String linkHint, short[] channels, boolean preview,
                boolean linkStalled, boolean videoFrozen, boolean radioFrozen, String rcWaiting, boolean recording,
                String roleBanner, boolean roleAlarm, int sticksAgeMs, boolean armSwitchUnknown, String banner, boolean spectatorPaused,
                boolean relayed, boolean sticksLost, String lostText, String waking, String tierTag, List<VideoPins.Mark> pins,
                LinkHistory linkHistory, OsdFleet fleet) {
        /** Up to the fleet branch: no fleet on the OSD. */
        Data(boolean connected, boolean linkReady, int pingMs, boolean rcLive, boolean fcLost, FcTelemetry telemetry,
             VideoPipeline.Stats video, boolean invertPitch, String linkHint, short[] channels, boolean preview,
             boolean linkStalled, boolean videoFrozen, boolean radioFrozen, String rcWaiting, boolean recording,
             String roleBanner, boolean roleAlarm, int sticksAgeMs, boolean armSwitchUnknown, String banner, boolean spectatorPaused,
             boolean relayed, boolean sticksLost, String lostText, String waking, String tierTag, List<VideoPins.Mark> pins,
             LinkHistory linkHistory) {
            this(connected, linkReady, pingMs, rcLive, fcLost, telemetry, video, invertPitch, linkHint, channels, preview, linkStalled,
                    videoFrozen, radioFrozen, rcWaiting, recording, roleBanner, roleAlarm, sticksAgeMs, armSwitchUnknown, banner,
                    spectatorPaused, relayed, sticksLost, lostText, waking, tierTag, pins, linkHistory, null);
        }

        /** Up to 1.0.71: no link history. */
        Data(boolean connected, boolean linkReady, int pingMs, boolean rcLive, boolean fcLost, FcTelemetry telemetry,
             VideoPipeline.Stats video, boolean invertPitch, String linkHint, short[] channels, boolean preview,
             boolean linkStalled, boolean videoFrozen, boolean radioFrozen, String rcWaiting, boolean recording,
             String roleBanner, boolean roleAlarm, int sticksAgeMs, boolean armSwitchUnknown, String banner, boolean spectatorPaused,
             boolean relayed, boolean sticksLost, String lostText, String waking, String tierTag, List<VideoPins.Mark> pins) {
            this(connected, linkReady, pingMs, rcLive, fcLost, telemetry, video, invertPitch, linkHint, channels, preview, linkStalled,
                    videoFrozen, radioFrozen, rcWaiting, recording, roleBanner, roleAlarm, sticksAgeMs, armSwitchUnknown, banner,
                    spectatorPaused, relayed, sticksLost, lostText, waking, tierTag, pins, null);
        }

        /** Up to 1.0.66: no pins on the video. */
        Data(boolean connected, boolean linkReady, int pingMs, boolean rcLive, boolean fcLost, FcTelemetry telemetry,
             VideoPipeline.Stats video, boolean invertPitch, String linkHint, short[] channels, boolean preview,
             boolean linkStalled, boolean videoFrozen, boolean radioFrozen, String rcWaiting, boolean recording,
             String roleBanner, boolean roleAlarm, int sticksAgeMs, boolean armSwitchUnknown, String banner, boolean spectatorPaused,
             boolean relayed, boolean sticksLost, String lostText, String waking, String tierTag) {
            this(connected, linkReady, pingMs, rcLive, fcLost, telemetry, video, invertPitch, linkHint, channels, preview, linkStalled,
                    videoFrozen, radioFrozen, rcWaiting, recording, roleBanner, roleAlarm, sticksAgeMs, armSwitchUnknown, banner,
                    spectatorPaused, relayed, sticksLost, lostText, waking, tierTag, null, null);
        }

        /** The same with the pins on the video. */
        Data withPins(List<VideoPins.Mark> marks) {
            return new Data(connected, linkReady, pingMs, rcLive, fcLost, telemetry, video, invertPitch, linkHint, channels, preview,
                    linkStalled, videoFrozen, radioFrozen, rcWaiting, recording, roleBanner, roleAlarm, sticksAgeMs, armSwitchUnknown,
                    banner, spectatorPaused, relayed, sticksLost, lostText, waking, tierTag, marks, linkHistory, fleet);
        }

        /** Fleet GU-5: the same with the fleet's figures (null: none). */
        Data withFleet(OsdFleet f) {
            return new Data(connected, linkReady, pingMs, rcLive, fcLost, telemetry, video, invertPitch, linkHint, channels, preview,
                    linkStalled, videoFrozen, radioFrozen, rcWaiting, recording, roleBanner, roleAlarm, sticksAgeMs, armSwitchUnknown,
                    banner, spectatorPaused, relayed, sticksLost, lostText, waking, tierTag, pins, linkHistory, f);
        }

        /** The same with the link's last 30 s (the OSD editor's sample). */
        Data withLinkHistory(LinkHistory history) {
            return new Data(connected, linkReady, pingMs, rcLive, fcLost, telemetry, video, invertPitch, linkHint, channels, preview,
                    linkStalled, videoFrozen, radioFrozen, rcWaiting, recording, roleBanner, roleAlarm, sticksAgeMs, armSwitchUnknown,
                    banner, spectatorPaused, relayed, sticksLost, lostText, waking, tierTag, pins, history, fleet);
        }

        /** Up to 1.0.63: no waking line, no tier tag. */
        Data(boolean connected, boolean linkReady, int pingMs, boolean rcLive, boolean fcLost, FcTelemetry telemetry,
             VideoPipeline.Stats video, boolean invertPitch, String linkHint, short[] channels, boolean preview,
             boolean linkStalled, boolean videoFrozen, boolean radioFrozen, String rcWaiting, boolean recording,
             String roleBanner, boolean roleAlarm, int sticksAgeMs, boolean armSwitchUnknown, String banner, boolean spectatorPaused,
             boolean relayed, boolean sticksLost, String lostText) {
            this(connected, linkReady, pingMs, rcLive, fcLost, telemetry, video, invertPitch, linkHint, channels, preview, linkStalled,
                    videoFrozen, radioFrozen, rcWaiting, recording, roleBanner, roleAlarm, sticksAgeMs, armSwitchUnknown, banner,
                    spectatorPaused, relayed, sticksLost, lostText, null, null);
        }

        /** Waiting for a sleeping phone, the link not up yet: no LINK LOST, no red frame. */
        boolean wakingNow() {
            return waking != null && !linkReady;
        }

        /** F-019: the connection's first link not up yet - CONNECTING in LINK LOST's place, its reason kept under it. */
        boolean connectingNow() {
            return OsdDataBuilder.CONNECTING.equals(waking) && !linkReady;
        }

        /** Up to 1.0.40: LINK LOST says only that. */
        Data(boolean connected, boolean linkReady, int pingMs, boolean rcLive, boolean fcLost, FcTelemetry telemetry,
             VideoPipeline.Stats video, boolean invertPitch, String linkHint, short[] channels, boolean preview,
             boolean linkStalled, boolean videoFrozen, boolean radioFrozen, String rcWaiting, boolean recording,
             String roleBanner, boolean roleAlarm, int sticksAgeMs, boolean armSwitchUnknown, String banner, boolean spectatorPaused,
             boolean relayed, boolean sticksLost) {
            this(connected, linkReady, pingMs, rcLive, fcLost, telemetry, video, invertPitch, linkHint, channels, preview, linkStalled,
                    videoFrozen, radioFrozen, rcWaiting, recording, roleBanner, roleAlarm, sticksAgeMs, armSwitchUnknown, banner,
                    spectatorPaused, relayed, sticksLost, null);
        }

        /** The fields up to 1.0.26: the new ones unknown / off. */
        Data(boolean connected, boolean linkReady, int pingMs, boolean rcLive, boolean fcLost, FcTelemetry telemetry,
             VideoPipeline.Stats video, boolean invertPitch, String linkHint, short[] channels, boolean preview,
             boolean linkStalled, boolean videoFrozen, boolean radioFrozen, String rcWaiting, boolean recording,
             String roleBanner, boolean roleAlarm) {
            this(connected, linkReady, pingMs, rcLive, fcLost, telemetry, video, invertPitch, linkHint, channels, preview,
                    linkStalled, videoFrozen, radioFrozen, rcWaiting, recording, roleBanner, roleAlarm, -1, false, null, false);
        }

        /** The fields up to 1.0.32. */
        Data(boolean connected, boolean linkReady, int pingMs, boolean rcLive, boolean fcLost, FcTelemetry telemetry,
             VideoPipeline.Stats video, boolean invertPitch, String linkHint, short[] channels, boolean preview,
             boolean linkStalled, boolean videoFrozen, boolean radioFrozen, String rcWaiting, boolean recording,
             String roleBanner, boolean roleAlarm, int sticksAgeMs, boolean armSwitchUnknown, String banner, boolean spectatorPaused) {
            this(connected, linkReady, pingMs, rcLive, fcLost, telemetry, video, invertPitch, linkHint, channels, preview,
                    linkStalled, videoFrozen, radioFrozen, rcWaiting, recording, roleBanner, roleAlarm, sticksAgeMs, armSwitchUnknown,
                    banner, spectatorPaused, false, false);
        }
    }

    /** Sticks older than this (the phone's RC write age) are drawn as an alarm. */
    static final int STICKS_AGE_ALARM_MS = 100;

    /** Rover work: the armed timer's word - DRIVE on a ground vehicle's layout, FLY otherwise. */
    static String timerWord(OsdLayout layout) {
        return layout != null && layout.ground() ? "DRIVE" : "FLY";
    }
    /**
     * Sticks live, and the phone's last stick write to the flight controller older than this: NO STICKS AT FC - the
     * one direct measure of "are my sticks arriving" (Betaflight holds the last sticks 300 ms, then fails safe).
     */
    static final int STICKS_LOST_ALARM_MS = 300;
    /** The picture's age (arrival to screen): yellow from here, red from twice it; VIDEO FROZEN comes at 700. */
    static final int PICTURE_AGE_WARN_MS = 150;
    /** 1.0.70: the picture's whole delay (camera to screen): yellow from here, red from twice it. */
    static final int G2G_WARN_MS = 250;
    /** LINK colour by how far the ping is over the link's own usual (BitrateControl's 15-30 s minimum). */
    static final int PING_EXCESS_WARN_MS = 60;
    static final int PING_EXCESS_ALARM_MS = 150;

    private static final Color ACCENT = Theme.ACCENT; // symbols and labels
    static final Color YELLOW = Theme.WARN;  // warnings only
    private static final Color GREEN = Theme.OK;
    static final Color RED = Theme.BAD;
    static final Color WHITE = new Color(0xf2f2ea);
    private static final Color STALE = Theme.MUTED; // values frozen since the flight controller went quiet
    private static final Color OUTLINE = new Color(0, 0, 0, 200);
    private static final long STALE_MS = 2000;
    private static final double PITCH_FOV_DEG = 60; // degrees of pitch across the picture height
    private static final int CORE_TEMP_ALARM_C = 70; // Betaflight's default osd_core_temp_alarm
    /** mAh/km: slower than this the figure runs away (hovering is no km), so it says --- (Betaflight's efficiency does too). */
    static final double EFFICIENCY_MIN_KMH = 5;
    /** mAh/km smoothed over about this long: a punch of throttle or a gust moves it over seconds, not in one frame. */
    static final double EFFICIENCY_SMOOTH_MS = 3000;

    /** Warnings that aren't (yet) a loss of control: yellow; the rest red. */
    private static final java.util.Set<String> YELLOW_WARNINGS = java.util.Set.of("RC OFF - THROTTLE DOWN", "RC OFF - NO RADIO", "RC OFF - READING FC",
            "RC OFF - MAPPING INCOMPLETE", "DEVICE BATTERY LOW", "LOW BATTERY", "RADIO FROZEN?", "VIDEO FROZEN", "RELAY - MORE DELAY",
            "PILOT DISCONNECTED");

    private interface Element {
        void paint(float x, float y, OsdLayout.Align align);
    }

    private Graphics2D g;
    private float unit;
    private int w, h;
    private OsdLayout layout;
    /** The view's measured time from a picture handed over to painted (added to the picture age). */
    private volatile double displayMs;
    /** The editor's: where each element was drawn this time. Null while flying. */
    private Map<OsdElement, Rectangle2D> boundsOut;
    private Rectangle2D box; // the element being drawn, while boundsOut is wanted
    /** This paint is the OSD editor's sample: nothing blinks. */
    private boolean previewNow;
    /** The mAh/km shown, NaN for ---; and when it was worked out (MonoClock ms). */
    private double efficiency = Double.NaN;
    private long efficiencyAtMs;

    /**
     * mAh per km: the current over the ground speed (A x 1000 / km/h), smoothed with what was shown {@code dtMs} ago.
     * NaN (---) slower than {@link #EFFICIENCY_MIN_KMH}; starts afresh after a gap of seconds.
     */
    static double efficiency(double before, long dtMs, double amps, double speedKmh) {
        if (Double.isNaN(amps) || amps < 0 || Double.isNaN(speedKmh) || speedKmh < EFFICIENCY_MIN_KMH) return Double.NaN;
        double now = amps * 1000 / speedKmh;
        if (Double.isNaN(before) || dtMs < 0 || dtMs > 2 * EFFICIENCY_SMOOTH_MS) return now;
        return before + (now - before) * (1 - Math.exp(-dtMs / EFFICIENCY_SMOOTH_MS));
    }

    void paint(Graphics2D graphics, int x, int y, int w, int h, Data d, OsdLayout layout) {
        paint(graphics, x, y, w, h, d, layout, null);
    }

    /** The view's display time, ms: the picture age shows arrival to screen, not just arrival to hand-over. */
    void setDisplayMs(double ms) {
        displayMs = ms;
    }

    /** @param bounds filled with each element's bounds in picture coordinates (the OSD editor), or null */
    void paint(Graphics2D graphics, int x, int y, int w, int h, Data d, OsdLayout layout, Map<OsdElement, Rectangle2D> bounds) {
        if (w < 200 || h < 120 || d == null || !d.connected()) return;
        g = (Graphics2D) graphics.create(x, y, w, h);
        try {
            Theme.smooth(g);
            this.w = w;
            this.h = h;
            this.layout = layout == null ? OsdLayout.defaults() : layout;
            boundsOut = bounds;
            previewNow = d.preview();
            unit = Math.max(h / 720f * scale, minUnit); // everything scales with the picture (a tile: smaller, not below readable)
            long now = de.droiddrone.pc.MonoClock.ms();
            FcTelemetry t = d.telemetry();
            FcTelemetry.Attitude att = t == null ? null : t.getAttitude();
            boolean attFresh = att != null && now - att.receivedAt() < STALE_MS;
            FcTelemetry.Status status = t == null ? null : t.getStatus();
            boolean statusFresh = status != null && now - status.receivedAt() < STALE_MS * 2;
            FcTelemetry.Status s = statusFresh ? status : null;
            boolean fcFresh = !d.fcLost();
            FcTelemetry.Battery battery = t == null ? null : t.getBattery();
            FcTelemetry.Gps gps = t == null ? null : t.getGps();
            FcTelemetry.Altitude alt = t == null ? null : t.getAltitude();

            if (t != null) motion(t.getMotion().shown(now)); // under the HUD: the HUD's figures stay readable
            if (d.pins() != null && !observer && this.layout.isOn(OsdElement.PINS)) pins(d.pins());
            if (attFresh && this.layout.isOn(OsdElement.HORIZON)) horizon(att, d.invertPitch());
            if (this.layout.isOn(OsdElement.CROSSHAIR)) crosshair(g, w / 2f, h / 2f, unit);
            if (d.roleBanner() != null) { // a spectator: always in sight that this PC doesn't fly (red when it wanted to)
                g.setFont(Theme.headingFont((d.roleAlarm() ? 34 : 24) * unit));
                if (!d.roleAlarm() || (now / 500) % 2 == 0) {
                    put(d.roleBanner(), w / 2f, 130 * unit, d.roleAlarm() ? RED : ACCENT, OsdLayout.Align.CENTER);
                }
                if (d.roleAlarm()) {
                    g.setFont(Theme.headingFont(18 * unit));
                    put(de.droiddrone.pc.Words.forVehicle("ANOTHER PC IS PILOT - YOUR STICKS NOT SENT", layout != null && layout.ground()), w / 2f, 162 * unit, YELLOW, OsdLayout.Align.CENTER);
                }
            }
            // 1.0.71: the heading is the link's best one (a compass that agrees with the flight, the way travelled, the
            // phone's compass at rest), never the gyro's drift; an older one kept is shown greyed, none as "---"
            de.droiddrone.pc.LiveHeading.Now best = de.droiddrone.pc.LiveHeading.now(t);
            double hdg = best.known() ? best.deg() : d.preview() && attFresh ? att.headingDeg() : Double.NaN;
            OsdFleet fl = observer ? null : d.fleet();
            // 2026-11-24, the pilot: the formation's status over the compass - the compass (and the arrow under it) move
            // down by the block's height while it shows, where they sit at the top under it
            float shift = formationShift(fl);
            double groupBearing = fl == null ? Double.NaN : fl.groupBearingDeg();
            element(OsdElement.HEADING, (ex, ey, a) -> {
                float hy = ey + shiftFor(OsdElement.HEADING, shift);
                if (!Double.isNaN(hdg)) headingTape(ex, hy, a, (int) Math.round(hdg) % 360, best.stale(), gps, groupBearing);
                else if (attFresh) value("HDG ---", ex, hy, a, STALE);
            });
            element(OsdElement.BATTERY, (ex, ey, a) -> battery(ex, ey, a, t, fcFresh));
            element(OsdElement.PING, (ex, ey, a) -> {
                if (!observer) ping(ex, ey, a, d.pingMs(), d.video() == null ? -1 : d.video().pingBaselineMs());
            });
            element(OsdElement.NETWORK, (ex, ey, a) -> network(ex, ey, a, t == null ? null : t.getNetwork()));
            element(OsdElement.VIDEO, (ex, ey, a) -> video(ex, ey, a, d.video(), d.tierTag()));
            element(OsdElement.PHONE_BATTERY, (ex, ey, a) -> {
                int phone = t == null ? -1 : t.getPhoneBatteryPercent();
                if (phone >= 0) phoneBattery(ex, ey, a, phone, t.isPhoneCharging());
            });
            element(OsdElement.PICTURE_AGE, (ex, ey, a) -> pictureAge(ex, ey, a, d.video()));
            element(OsdElement.STICKS_AGE, (ex, ey, a) -> {
                if (d.sticksAgeMs() < 0) return;
                g.setFont(Theme.monoFont(Font.BOLD, 15 * unit));
                put("STICKS " + d.sticksAgeMs() + " MS", ex, ey, d.sticksAgeMs() > STICKS_AGE_ALARM_MS ? RED : WHITE, a);
            });
            element(OsdElement.BANNER, (ex, ey, a) -> {
                if (d.banner() == null) return;
                g.setFont(Theme.headingFont(20 * unit));
                put(d.banner(), ex, ey, GREEN, a);
            });
            element(OsdElement.ARMED, (ex, ey, a) -> {
                // F-062: not before the mode names are known - until then every status read DISARMED, in the air too
                if (s == null || !s.armedKnown()) return;
                g.setFont(Theme.headingFont(28 * unit));
                put(s.armed() ? "ARMED" : "DISARMED", ex, ey, s.armed() ? GREEN : YELLOW, a);
            });
            element(OsdElement.FLIGHT_MODE, (ex, ey, a) -> {
                // only once Betaflight's mode names are known (without them ACRO could be wrong); ArduPilot names its own
                if (s != null && (t.hasBoxNames() || s.isArduPilot())) flightMode(ex, ey, a, s);
            });
            element(OsdElement.FLY_TIME, (ex, ey, a) -> {
                int fly = t == null ? -1 : t.flySeconds(now);
                // rover work: a ground vehicle drives (its layout is OsdLayout.forGround's)
                if (fly >= 0) value(String.format(Locale.ROOT, "%s %02d:%02d", timerWord(this.layout), fly / 60, fly % 60), ex, ey, a, WHITE);
            });
            element(OsdElement.CORE_TEMP, (ex, ey, a) -> {
                if (s == null || !s.coreTempKnown()) return;
                int c = s.coreTempC();
                value("CORE " + c + "°C", ex, ey, a, c >= CORE_TEMP_ALARM_C ? RED : c >= CORE_TEMP_ALARM_C - 10 ? YELLOW : WHITE);
            });
            element(OsdElement.GPS_SATS, (ex, ey, a) -> {
                if (gps == null) return;
                Color c = !fcFresh ? STALE : gps.fix() >= 2 && gps.sats() >= 6 ? GREEN : gps.fix() >= 1 ? YELLOW : RED;
                value("SAT " + gps.sats() + (gps.fix() >= 2 ? " 3D" : gps.fix() == 1 ? " 2D" : " NO FIX"), ex, ey, a, c);
            });
            element(OsdElement.SPEED, (ex, ey, a) -> {
                if (gps != null) value(String.format(Locale.ROOT, "SPD %3.0fKM/H", gps.speedKmh()), ex, ey, a, fcFresh ? WHITE : STALE);
            });
            element(OsdElement.ALTITUDE, (ex, ey, a) -> {
                if (alt == null) return;
                String vario = alt.varioMetersPerSecond() > 0.3 ? " ↑" : alt.varioMetersPerSecond() < -0.3 ? " ↓" : "";
                value(String.format(Locale.ROOT, "ALT %4.0fM%s", alt.meters(), vario), ex, ey, a, fcFresh ? WHITE : STALE);
            });
            element(OsdElement.HOME, (ex, ey, a) -> {
                if (gps != null && gps.distanceHomeM() >= 0) home(ex, ey, a, gps, hdg, fcFresh);
            });

            // extras
            element(OsdElement.THROTTLE, (ex, ey, a) -> {
                short[] ch = d.channels();
                if (ch == null || ch.length <= PcConfig.THROTTLE_INDEX) return;
                int pct = Math.max(0, Math.min(100, Math.round((ch[PcConfig.THROTTLE_INDEX] - 1000) / 10f)));
                value(String.format(Locale.ROOT, "THR %3d%%", pct), ex, ey, a, WHITE);
            });
            element(OsdElement.CURRENT, (ex, ey, a) -> {
                if (battery != null) value(String.format(Locale.ROOT, "CURR %.1fA", battery.amps()), ex, ey, a, fcFresh ? WHITE : STALE);
            });
            element(OsdElement.MAH_DRAWN, (ex, ey, a) -> {
                if (battery != null) value("USED " + battery.mahDrawn() + "MAH", ex, ey, a, fcFresh ? WHITE : STALE);
            });
            element(OsdElement.PACK_VOLTAGE, (ex, ey, a) -> {
                if (battery != null && battery.volts() > 0) value(String.format(Locale.ROOT, "PACK %.2fV", battery.volts()), ex, ey, a, fcFresh ? WHITE : STALE);
            });
            element(OsdElement.POWER, (ex, ey, a) -> {
                if (battery != null && battery.volts() > 0) value(String.format(Locale.ROOT, "PWR %.0fW", battery.volts() * battery.amps()), ex, ey, a, fcFresh ? WHITE : STALE);
            });
            element(OsdElement.DISTANCE, (ex, ey, a) -> {
                if (gps == null || gps.travelledM() < 0) return;
                int m = gps.travelledM();
                value(m < 1000 ? "DIST " + m + "M" : String.format(Locale.ROOT, "DIST %.2fKM", m / 1000.0), ex, ey, a, fcFresh ? WHITE : STALE);
            });
            element(OsdElement.EFFICIENCY, (ex, ey, a) -> {
                if (battery == null || gps == null) return;
                boolean moving = fcFresh && gps.fix() >= 2;
                efficiency = efficiency(efficiency, now - efficiencyAtMs, battery.amps(), moving ? gps.speedKmh() : 0);
                efficiencyAtMs = now;
                value(Double.isNaN(efficiency) ? "---MAH/KM" : Math.round(efficiency) + "MAH/KM", ex, ey, a, fcFresh ? WHITE : STALE);
            });
            element(OsdElement.RSSI, (ex, ey, a) -> {
                int rssi = t == null ? -1 : t.getRssiPercent();
                if (rssi >= 0) value("RSSI " + rssi + "%", ex, ey, a, !fcFresh ? STALE : rssi < 30 ? RED : rssi < 60 ? YELLOW : WHITE);
            });
            element(OsdElement.CPU_LOAD, (ex, ey, a) -> {
                if (s != null) value("CPU " + s.cpuLoadPercent() + "%", ex, ey, a, s.cpuLoadPercent() >= 80 ? YELLOW : WHITE);
            });
            element(OsdElement.VARIO, (ex, ey, a) -> {
                if (alt != null) value(String.format(Locale.ROOT, "VSPD %+.1fM/S", alt.varioMetersPerSecond()), ex, ey, a, fcFresh ? WHITE : STALE);
            });
            element(OsdElement.PITCH, (ex, ey, a) -> {
                if (attFresh) value(String.format(Locale.ROOT, "PIT %+d°", Math.round(att.pitchDeg() * (d.invertPitch() ? -1 : 1))), ex, ey, a, WHITE);
            });
            element(OsdElement.ROLL, (ex, ey, a) -> {
                if (attFresh) value(String.format(Locale.ROOT, "ROL %+d°", Math.round(att.rollDeg())), ex, ey, a, WHITE);
            });
            element(OsdElement.COORDINATES, (ex, ey, a) -> {
                if (gps == null) return;
                if (gps.latDeg() == 0 && gps.lonDeg() == 0) { // no place yet; readings that are held back are said
                    if (gps.heldBack()) value("GPS ?", ex, ey, a, YELLOW);
                    return;
                }
                // 1.0.71: the place the position filter holds; "GPS ?" while this report's own reading is not taken
                Color c = !fcFresh || !gps.positionOk() ? STALE : WHITE;
                if (gps.heldBack()) value("GPS ?", ex, ey + 44 * unit, a, YELLOW);
                value(String.format(Locale.ROOT, "LAT %.6f", gps.latDeg()), ex, ey, a, c);
                value(String.format(Locale.ROOT, "LON %.6f", gps.lonDeg()), ex, ey + 22 * unit, a, c);
            });
            element(OsdElement.ON_TIME, (ex, ey, a) -> {
                FcTelemetry.Timers timers = t == null ? null : t.getTimers();
                if (timers != null) value(String.format(Locale.ROOT, "ON %02d:%02d", timers.onSeconds() / 60, timers.onSeconds() % 60), ex, ey, a, WHITE);
            });
            element(OsdElement.CLOCK, (ex, ey, a) ->
                    value(java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")), ex, ey, a, WHITE));
            element(OsdElement.STICKS_LEFT, (ex, ey, a) -> sticks(ex, ey, a, d.channels(), 2, PcConfig.THROTTLE_INDEX));
            element(OsdElement.STICKS_RIGHT, (ex, ey, a) -> sticks(ex, ey, a, d.channels(), 0, 1));
            element(OsdElement.G2G, (ex, ey, a) -> {
                if (!observer) pictureDelay(ex, ey, a, d.video());
            });
            element(OsdElement.LINK_HISTORY, (ex, ey, a) -> {
                if (!observer && d.linkHistory() != null) linkHistory(ex, ey, a, d.linkHistory(), now);
            });
            // fleet PRD GU-5: each draws only while it has something to say
            OsdFleet f = d.fleet();
            if (f != null && !observer) {
                element(OsdElement.TRAFFIC, (ex, ey, a) -> {
                    if (f.traffic() != null) blink(f.traffic(), ex, ey, a, RED, now);
                });
                element(OsdElement.HOME_NOW, (ex, ey, a) -> {
                    if (f.homeNow() != null) {
                        if (f.homeAlarm()) blink(f.homeNow(), ex, ey, a, RED, now);
                        else value(f.homeNow(), ex, ey, a, WHITE);
                    }
                });
                // D12 (review 2026-11-25): the safety line, LEAD DOWN and the fleet's notice each on a line of its own -
                // before, one line: the last writer won, and LEAD DOWN hid every reason
                java.util.List<String> notices = noticeLines(f);
                element(OsdElement.LEAD_DOWN, (ex, ey, a) -> {
                    float ny = ey;
                    for (String line : notices) {
                        if (line.equals(LEAD_DOWN_TEXT)) blink(line, ex, ny, a, YELLOW, now);
                        else value(line, ex, ny, a, YELLOW); // ARM HELD ..., CALL RESERVE / DISCARD LEAD: why not
                        ny += NOTICE_LINE * unit;
                    }
                });
                float landingShift = landingShift(notices.size());
                element(OsdElement.RESERVES, (ex, ey, a) -> {
                    if (f.reserves() != null) value(f.reserves(), ex, ey, a, WHITE);
                });
                element(OsdElement.GROUP, (ex, ey, a) -> {
                    if (f.group() == null) return;
                    String edge = Double.isNaN(f.edgeM()) ? "" : "  EDGE " + Math.round(f.edgeM()) + " M";
                    value(f.group() + edge, ex, ey, a, !Double.isNaN(f.edgeM()) && f.edgeM() < 0 ? RED : WHITE);
                });
                element(OsdElement.FLOOR, (ex, ey, a) -> {
                    if (!Double.isNaN(f.floorM())) value("FLOOR " + Math.round(f.floorM()) + " M", ex, ey, a, WHITE);
                });
                element(OsdElement.GNSS, (ex, ey, a) -> {
                    if (f.gnss() != null) value(f.gnss(), ex, ey, a, f.gnss().equals("GNSS") ? GREEN : f.gnss().equals("GNSS LOST") ? RED : YELLOW);
                });
                element(OsdElement.MINI_VIEWS, (ex, ey, a) -> miniViews(ex, ey, a, f.minis(), now));
                element(OsdElement.FORMATION, (ex, ey, a) -> formation(ex, ey, a, f.formation()));
                element(OsdElement.LANDING, (ex, ey, a) -> {
                    float ly = ey + landingShift;
                    for (String line : f.landing()) {
                        blink(line, ex, ly, a, YELLOW, now);
                        ly += 26 * unit;
                    }
                });
                element(OsdElement.GROUP_ARROW, (ex, ey, a) -> groupArrow(ex, ey + shiftFor(OsdElement.GROUP_ARROW, shift), a,
                        f.groupBearingDeg(), f.groupDistM(), hdg));
            }

            if (d.recording()) recordingMark(now);
            if (layout.ground()) groundWarningsNow = groundWarnings(d, s); // round 6: into the rover's warnings box
            element(OsdElement.WARNINGS, (ex, ey, a) -> {
                backed = true; // F-043: on a dark ground, readable over the pitch ladder
                try {
                    warnings(ex, ey, a, d, s, t, now);
                } finally {
                    backed = false;
                }
            });
            // 1.0.64: not while a sleeping phone is waited for - that is no loss
            if ((!d.linkReady() && !d.wakingNow()) || d.linkStalled() || d.fcLost()) lostFrame();
            element(OsdElement.DEBUG, (ex, ey, a) -> debugLine(ex, ey, a, d.video()));
        } finally { // also if an element throws: no Graphics left open, no bounds kept
            boundsOut = null;
            g.dispose();
        }
    }

    /**
     * The picture's way round as it is shown (VideoView, OsdRecorder): mirrored for a front camera, turned for one
     * upside down. The motion boxes come in the camera's own coordinates and are turned with the picture.
     */
    void setPictureFlip(boolean flipX, boolean flipY) {
        this.flipX = flipX;
        this.flipY = flipY;
    }

    private volatile boolean flipX, flipY;

    /**
     * An observation tile's OSD (1.0.55): nothing flies from here, so no LINK ping and only the warnings that matter
     * for a drone watched while idle - the link lost, low battery, the phone's battery. Betaflight's FAILSAFE and
     * arming blocks are normal on a drone nobody flies.
     */
    void setObserver(boolean observer) {
        this.observer = observer;
    }

    /** The smallest unit (picture height / 720) the OSD is drawn at: a small tile keeps its text readable. */
    void setMinUnit(float unit) {
        minUnit = Math.max(0, unit);
    }

    /** The OSD this much the size it is drawn at on a picture this size (an observation tile: smaller). */
    void setScale(float scale) {
        this.scale = scale > 0 ? scale : 1;
    }

    private volatile float scale = 1;

    private volatile boolean observer;
    private volatile float minUnit;

    /**
     * The phone's motion detection (1.0.46): a thin square round each thing that travels through the picture while the
     * drone is disarmed, MOVING over it (LIGHT for one found in the dark), fading out within a second of the phone's
     * last report of it (MotionBoxes). The square is the box's longer side and a little more, at least 28 px at 720.
     */
    private void motion(List<de.droiddrone.pc.MotionBoxes.Shown> boxes) {
        if (boxes.isEmpty()) return;
        java.awt.Composite saved = g.getComposite();
        try {
            g.setFont(Theme.headingFont(14 * unit));
            for (de.droiddrone.pc.MotionBoxes.Shown s : boxes) {
                if (s.alpha() <= 0) continue;
                de.droiddrone.common.MotionRecord.Box b = s.box();
                float bx = flipX ? 1 - b.x - b.w : b.x, by = flipY ? 1 - b.y - b.h : b.y;
                float cx = (bx + b.w / 2) * w, cy = (by + b.h / 2) * h;
                float side = Math.max(Math.max(b.w * w, b.h * h) * 1.2f, 28 * unit);
                Rectangle2D square = new Rectangle2D.Float(cx - side / 2, cy - side / 2, side, side);
                g.setComposite(java.awt.AlphaComposite.SrcOver.derive(s.alpha()));
                g.setColor(OUTLINE);
                g.setStroke(new BasicStroke(3.5f * unit, BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
                g.draw(square);
                g.setColor(YELLOW);
                g.setStroke(new BasicStroke(Math.max(1f, 1.5f * unit), BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
                g.draw(square);
                text(b.light() ? "LIGHT" : "MOVING", (float) square.getX(), (float) square.getY() - 5 * unit, YELLOW);
            }
        } finally {
            g.setComposite(saved);
        }
    }

    /**
     * 1.0.70, the pins on the video ({@link VideoPins}): a pin in the picture as the map's diamond on a short stem that
     * stands on its ground point, its name and distance over it - hollow for a rough pin, grey where the terrain hides
     * it; one outside the picture as an arrow on the edge pointing the way, its label on the inside.
     */
    private void pins(List<VideoPins.Mark> marks) {
        if (marks.isEmpty()) return;
        g.setFont(Theme.headingFont(14 * unit));
        FontMetrics fm = g.getFontMetrics();
        for (VideoPins.Mark m : marks) {
            float x = (float) ((m.u() + 1) / 2 * w), y = (float) ((m.v() + 1) / 2 * h);
            Color c = m.hidden() ? STALE : YELLOW, label = m.hidden() ? STALE : WHITE;
            if (m.arrow()) {
                double a = Math.atan2(m.dv() * h, m.du() * w), cos = Math.cos(a), sin = Math.sin(a);
                float len = 11 * unit, half = 7 * unit;
                Path2D tri = new Path2D.Float();
                tri.moveTo(x + cos * len, y + sin * len);
                tri.lineTo(x - cos * len * 0.4 - sin * half, y - sin * len * 0.4 + cos * half);
                tri.lineTo(x - cos * len * 0.4 + sin * half, y - sin * len * 0.4 - cos * half);
                tri.closePath();
                g.setColor(OUTLINE);
                g.setStroke(new BasicStroke(3.5f * unit, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(tri);
                g.setColor(c);
                if (m.rough()) {
                    g.setStroke(new BasicStroke(1.6f * unit));
                    g.draw(tri);
                } else {
                    g.fill(tri);
                }
                // the label inside the arrow: before it as the arrow points right, after it pointing left, else under or over
                int tw = fm.stringWidth(m.label());
                float lx = (float) (x - cos * 18 * unit), ly = (float) (y - sin * 18 * unit) + fm.getAscent() / 2f;
                if (cos > 0.5) lx -= tw;
                else if (cos >= -0.5) lx -= tw / 2f;
                lx = Math.max(4 * unit, Math.min(w - 4 * unit - tw, lx));
                text(m.label(), lx, ly, label);
            } else {
                float stem = 18 * unit, a = 7 * unit, b = 9 * unit, top = y - stem - 2 * b; // MARK's mark's size
                g.setColor(OUTLINE);
                g.setStroke(new BasicStroke(3.5f * unit, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new java.awt.geom.Line2D.Float(x, y, x, y - stem));
                Path2D d = new Path2D.Float();
                d.moveTo(x, top);
                d.lineTo(x + a, top + b);
                d.lineTo(x, top + 2 * b);
                d.lineTo(x - a, top + b);
                d.closePath();
                g.draw(d);
                g.setColor(c);
                g.setStroke(new BasicStroke(1.6f * unit, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new java.awt.geom.Line2D.Float(x, y, x, y - stem));
                if (!m.rough()) g.fill(d);
                g.setColor(m.rough() ? c : m.hidden() ? STALE.brighter() : Color.WHITE);
                g.draw(d);
                int tw = fm.stringWidth(m.label()); // over the pin, kept inside the picture at its edges
                text(m.label(), Math.max(4 * unit, Math.min(w - 4 * unit - tw, x - tw / 2f)), top - 5 * unit, label);
            }
        }
    }

    /** Draws one element where the layout puts it (nothing if it is off) and notes its bounds for the editor. */
    private void element(OsdElement e, Element painter) {
        OsdLayout.Placement p = layout.get(e);
        if (!p.on()) return;
        box = boundsOut == null ? null : new Rectangle2D.Float(Float.NaN, Float.NaN, 0, 0);
        painter.paint((float) (p.x() * w), (float) (p.y() * h), p.align());
        if (box != null && !Double.isNaN(box.getX())) boundsOut.put(e, box);
        box = null;
    }

    /** Grows the current element's bounds (only while the editor asks for them). */
    private void mark(double x, double y, double width, double height) {
        if (box == null) return;
        if (Double.isNaN(box.getX())) box.setRect(x, y, width, height);
        else box.add(new Rectangle2D.Double(x, y, width, height));
    }

    // ------------------------------------------------------------------ centre

    /**
     * The fixed crosshair in the middle, Betaflight style: two wings with ticks pointing down and a dot. The same one
     * on the live OSD and on the no-video screen. unit = picture height / 720.
     */
    static void crosshair(Graphics2D g, float cx, float cy, float unit) {
        crosshair(g, cx, cy, unit, WHITE, OUTLINE);
    }

    /** The crosshair in any colour (the boot animation's turns from the mark's red into this white one). */
    static void crosshair(Graphics2D g, float cx, float cy, float unit, Color color, Color outline) {
        Path2D p = crosshairPath(cx, cy, unit);
        java.awt.geom.Ellipse2D centre = crosshairDot(cx, cy, unit);
        float width = crosshairWidth(unit);
        if (outline != null) {
            g.setColor(outline);
            g.setStroke(new BasicStroke(width + 2.5f, BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
            g.draw(p);
            g.draw(centre);
        }
        g.setColor(color);
        g.setStroke(new BasicStroke(width, BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
        g.draw(p);
        g.fill(centre);
    }

    /** The two arms with their down-ticks: one polyline each, so the corners are mitred. */
    static Path2D crosshairPath(float cx, float cy, float unit) {
        float in = 14 * unit, out = 44 * unit, tick = 10 * unit;
        Path2D p = new Path2D.Float();
        p.moveTo(cx - out, cy);
        p.lineTo(cx - in, cy);
        p.lineTo(cx - in, cy + tick);
        p.moveTo(cx + out, cy);
        p.lineTo(cx + in, cy);
        p.lineTo(cx + in, cy + tick);
        return p;
    }

    static java.awt.geom.Ellipse2D crosshairDot(float cx, float cy, float unit) {
        float dot = Math.max(3f, 5f * unit);
        return new java.awt.geom.Ellipse2D.Float(cx - dot / 2, cy - dot / 2, dot, dot);
    }

    static float crosshairWidth(float unit) {
        return Math.max(2f, 3f * unit);
    }

    /**
     * Betaflight reports pitch positive nose-DOWN (its own OSD draws the horizon row at y - pitch, rows counting
     * down), so a positive pitch moves the horizon up. osdInvertPitch=true flips it if a setup shows otherwise.
     */
    private void horizon(FcTelemetry.Attitude att, boolean invertPitch) {
        int cx = w / 2, cy = h / 2;
        double pxPerDeg = h / PITCH_FOV_DEG;
        AffineTransform saved = g.getTransform();
        g.rotate(Math.toRadians(-att.rollDeg()), cx, cy);
        g.translate(0, -att.pitchDeg() * pxPerDeg * (invertPitch ? -1 : 1));
        float len = w * 0.22f;
        float gap = 70 * unit;
        stroke(line(cx - gap - len, cy, cx - gap, cy), WHITE, 2.2f);
        stroke(line(cx + gap, cy, cx + gap + len, cy), WHITE, 2.2f);
        g.setFont(Theme.monoFont(Font.BOLD, 15 * unit));
        for (int deg = -30; deg <= 30; deg += 10) {
            if (deg == 0) continue;
            float ly = (float) (cy - deg * pxPerDeg);
            float half = 55 * unit;
            float tick = 9 * unit * (deg > 0 ? 1 : -1);
            Path2D left = new Path2D.Float();
            left.moveTo(cx - gap * 0.6 - half, ly + tick);
            left.lineTo(cx - gap * 0.6 - half, ly);
            left.lineTo(cx - gap * 0.6, ly);
            Path2D right = new Path2D.Float();
            right.moveTo(cx + gap * 0.6, ly);
            right.lineTo(cx + gap * 0.6 + half, ly);
            right.lineTo(cx + gap * 0.6 + half, ly + tick);
            float width = 1.6f;
            if (deg < 0) { // dashed below the horizon, like a real ladder
                strokeDashed(left, width);
                strokeDashed(right, width);
            } else {
                stroke(left, WHITE, width);
                stroke(right, WHITE, width);
            }
            text(Integer.toString(Math.abs(deg)), cx + gap * 0.6f + half + 6 * unit, ly + 5 * unit, WHITE);
        }
        g.setTransform(saved);
    }

    /** The tape, 90 degrees wide; y is its top. */
    private void headingTape(float x, float top, OsdLayout.Align align, int heading, boolean stale, FcTelemetry.Gps gps) {
        headingTape(x, top, align, heading, stale, gps, Double.NaN);
    }

    /** As above; groupBearingDeg: the formation's way (degrees true), an F on the tape there (NaN: none). */
    private void headingTape(float x, float top, OsdLayout.Align align, int heading, boolean stale, FcTelemetry.Gps gps,
                             double groupBearingDeg) {
        float span = 360 * unit;        // pixels for the visible arc
        float cx = startX(x, span, align) + span / 2;
        float pxPerDeg = span / 90f;    // 90 degrees visible
        // round 4, a rover (the pilot: "move the compass number below the compass"): the ticks at the top, the letters
        // under them, the heading's box under those; a drone's strip as it always was
        boolean below = layout.ground();
        float tickTop = top + (below ? 0 : 22) * unit, letterY = top + (below ? 30 : 52) * unit, markY = top + (below ? 48 : 70) * unit;
        float boxTop = top + (below ? 56 : -4) * unit, numberY = top + (below ? 74 : 14) * unit;
        g.setFont(Theme.headingFont(15 * unit));
        for (int deg = heading - 50; deg <= heading + 50; deg++) {
            if (Math.floorMod(deg, 5) != 0) continue;
            float tx = cx + (deg - heading) * pxPerDeg;
            if (Math.abs(tx - cx) > span / 2) continue;
            int norm = Math.floorMod(deg, 360);
            boolean major = norm % 30 == 0;
            stroke(line(tx, tickTop, tx, top + (below ? (major ? 12 : 7) : (major ? 34 : 29)) * unit), WHITE, 1.6f); // a drone's: the same sums as ever
            if (major) {
                String label = switch (norm) {
                    case 0 -> "N";
                    case 90 -> "E";
                    case 180 -> "S";
                    case 270 -> "W";
                    default -> Integer.toString(norm / 10);
                };
                centered(label, tx, letterY, norm % 90 == 0 ? ACCENT : WHITE);
            }
        }
        if (gps != null && gps.distanceHomeM() > 1) {
            float hx = cx + wrap(gps.directionHomeDeg() - heading) * pxPerDeg;
            if (Math.abs(hx - cx) <= span / 2) centered("H", hx, markY, GREEN);
        }
        if (!Double.isNaN(groupBearingDeg)) { // 2026-11-24: the formation's way on the tape, at its edge when off it
            float fx = cx + wrap(groupBearingDeg - heading) * pxPerDeg;
            fx = Math.max(cx - span / 2, Math.min(cx + span / 2, fx));
            centered("F", fx, markY, FORMATION_COLOR);
        }
        // current heading box
        String hdg = String.format(Locale.ROOT, "%03d", heading);
        g.setFont(Theme.monoFont(Font.BOLD, 18 * unit));
        FontMetrics fm = g.getFontMetrics();
        float bw = fm.stringWidth(hdg) + 14 * unit;
        g.setColor(OUTLINE);
        g.fillRect(Math.round(cx - bw / 2), Math.round(boxTop), Math.round(bw), Math.round(24 * unit));
        g.setColor(ACCENT);
        g.setStroke(new BasicStroke(1.5f));
        g.drawRect(Math.round(cx - bw / 2), Math.round(boxTop), Math.round(bw), Math.round(24 * unit));
        mark(cx - bw / 2, boxTop, bw, 24 * unit);
        mark(cx - span / 2, top, span, 1); // the whole tape, also where it has no ticks
        centered(hdg, cx, numberY, stale ? STALE : ACCENT); // an older heading kept: greyed
    }

    // ------------------------------------------------------------------ edges

    /** Per-cell voltage big (what the pilot flies by, whatever the pack), the pack itself on the line below. */
    private void battery(float x, float y, OsdLayout.Align a, FcTelemetry t, boolean fresh) {
        FcTelemetry.Battery b = t == null ? null : t.getBattery();
        if (b == null || b.volts() <= 0) return;
        if (!b.cellCountKnown()) { // no cell count from Betaflight yet: the pack voltage, no guess
            label("BATT" + (fresh ? "" : "  NO DATA"), x, y, a);
            g.setFont(Theme.monoFont(Font.BOLD, 30 * unit));
            put(String.format(Locale.ROOT, "%.2fV", b.volts()), x, y + 32 * unit, fresh ? WHITE : STALE, a);
            g.setFont(Theme.monoFont(Font.PLAIN, 16 * unit));
            put(String.format(Locale.ROOT, "%dmAh  %.1fA", b.mahDrawn(), b.amps()), x, y + 58 * unit, fresh ? WHITE : STALE, a);
            return;
        }
        double cell = b.cellVolts();
        // the pilot's limits (2026-11-18), whatever the flight controller has stored: low at 3.2 V, empty at 2.8 V
        Color c = !fresh ? STALE : CellVolts.empty(cell) ? RED : CellVolts.low(cell) ? YELLOW : GREEN;
        // Betaflight counted wrong (battery plugged in while it ran on USB): say so, its own warnings are off too
        label("BATT " + b.cells() + "S" + (b.fcCountWrong() ? "  (BF SAYS " + b.fcCells() + "S)" : "") + (fresh ? "" : "  NO DATA"), x, y, a);
        String cellText = String.format(Locale.ROOT, "%.2fV", cell);
        Font big = Theme.monoFont(Font.BOLD, 30 * unit), small = Theme.headingFont(14 * unit);
        float cellW = g.getFontMetrics(big).stringWidth(cellText);
        float sx = startX(x, cellW + 6 * unit + g.getFontMetrics(small).stringWidth("/CELL"), a);
        g.setFont(big);
        text(cellText, sx, y + 32 * unit, c);
        g.setFont(small);
        text("/CELL", sx + cellW + 6 * unit, y + 32 * unit, fresh ? WHITE : STALE);
        // charge bar from cell voltage
        float bw = 120 * unit, bh = 8 * unit, by = y + 42 * unit, bx = startX(x, bw, a);
        double frac = CellVolts.fill(cell);
        g.setColor(OUTLINE);
        g.fillRect(Math.round(bx), Math.round(by), Math.round(bw), Math.round(bh));
        g.setColor(c);
        g.fillRect(Math.round(bx), Math.round(by), Math.round((float) (bw * frac)), Math.round(bh));
        g.setColor(WHITE);
        g.setStroke(new BasicStroke(1f));
        g.drawRect(Math.round(bx), Math.round(by), Math.round(bw), Math.round(bh));
        mark(bx, by, bw, bh);
        g.setFont(Theme.monoFont(Font.PLAIN, 16 * unit));
        put(String.format(Locale.ROOT, "%.2fV  %dmAh  %.1fA", b.volts(), b.mahDrawn(), b.amps()), x, by + 26 * unit, fresh ? WHITE : STALE, a);
    }

    /**
     * The ping, coloured by how far it is over the link's own usual (a far 4G link sits at 150 ms and is fine there;
     * what hurts is a queue building on top of it). Without a baseline yet, by the fixed 80 / 150 ms.
     */
    private void ping(float x, float y, OsdLayout.Align a, int pingMs, int baselineMs) {
        label("LINK", x, y, a);
        g.setFont(Theme.monoFont(Font.BOLD, 22 * unit));
        put(pingMs < 0 ? "--- MS" : pingMs + " MS", x, y + 26 * unit, pingColor(pingMs, baselineMs), a);
    }

    static Color pingColor(int pingMs, int baselineMs) {
        if (pingMs < 0) return RED;
        if (baselineMs < 0) return pingMs > 150 ? RED : pingMs > 80 ? YELLOW : GREEN;
        int excess = pingMs - baselineMs;
        return excess > PING_EXCESS_ALARM_MS ? RED : excess > PING_EXCESS_WARN_MS ? YELLOW : GREEN;
    }

    /** "AGE 45MS": the picture's age from the frame's arrival to the screen - a backlog creeping up shows here first. */
    private void pictureAge(float x, float y, OsdLayout.Align a, VideoPipeline.Stats v) {
        if (v == null || v.width() <= 0 || v.pictureAgeMs() < 0) return;
        long age = v.pictureAgeMs() + Math.round(displayMs);
        g.setFont(Theme.monoFont(Font.PLAIN, 15 * unit));
        put("AGE " + age + "MS", x, y, age > 2 * PICTURE_AGE_WARN_MS ? RED : age > PICTURE_AGE_WARN_MS ? YELLOW : WHITE, a);
    }

    /**
     * 1.0.70, "G2G ~185MS": the picture's delay from the camera to this screen, estimated for every picture shown
     * (video.GlassToGlass; the view's display time added, as to the age). Nothing without a figure: a phone app
     * before pc.53, no picture, watching.
     */
    private void pictureDelay(float x, float y, OsdLayout.Align a, VideoPipeline.Stats v) {
        if (v == null || v.width() <= 0 || v.g2gMs() < 0) return;
        long ms = v.g2gMs() + Math.round(displayMs);
        g.setFont(Theme.monoFont(Font.PLAIN, 15 * unit));
        put("G2G ~" + ms + "MS", x, y, ms > 2 * G2G_WARN_MS ? RED : ms > G2G_WARN_MS ? YELLOW : WHITE, a);
    }

    /** I-011: the LINK HISTORY strip's fixed scale: a ping of this or more stands at its top. */
    static final int HISTORY_SCALE_MS = 300;
    /** Two samples further apart than this are not joined (the link log's tick stopped): a gap in the line. */
    private static final long HISTORY_JOIN_MS = 1000;
    private static final BasicStroke HAIRLINE = new BasicStroke(1f);
    /** The ping line's green, yellow and red parts, kept from paint to paint: the strip allocates nothing while flying. */
    private final Path2D.Float[] historyPaths = {new Path2D.Float(Path2D.WIND_NON_ZERO, 2 * LinkHistory.SIZE),
            new Path2D.Float(Path2D.WIND_NON_ZERO, 2 * LinkHistory.SIZE), new Path2D.Float(Path2D.WIND_NON_ZERO, 2 * LinkHistory.SIZE)};
    private BasicStroke historyStroke;
    private float historyStrokeUnit;

    /**
     * I-011, LINK HISTORY: the link's last 30 s, newest at the right, as a thin strip on a dark ground in the battery
     * bar's way - the ping as a line on a fixed scale (0 - {@link #HISTORY_SCALE_MS}) coloured as the LINK figure is
     * ({@link #pingColor}: by how far it is over the link's usual), and under it a small mark for each tick that lost
     * video frames (red), damaged some (yellow) or had no link (red, and the line has a gap). The figures stay where
     * they are (LINK, VID); x is the strip's edge as the layout aligns it, y its label's baseline.
     */
    private void linkHistory(float x, float y, OsdLayout.Align a, LinkHistory history, long now) {
        label("LINK 30 S", x, y, a);
        float sw = 150 * unit, sh = 24 * unit, top = y + 6 * unit, left = startX(x, sw, a), right = left + sw;
        float markH = 4 * unit, markY = top + sh - markH - unit, lineTop = top + 2.5f * unit, lineBottom = markY - 2 * unit;
        g.setColor(OUTLINE);
        g.fillRect(Math.round(left), Math.round(top), Math.round(sw), Math.round(sh));
        g.setColor(WHITE);
        g.setStroke(HAIRLINE);
        g.drawRect(Math.round(left), Math.round(top), Math.round(sw), Math.round(sh));
        mark(left, top, sw, sh);
        int written = history.written(), n = history.within(written, now);
        if (n == 0) return;
        float perMs = sw / LinkHistory.WINDOW_MS;
        // the marks, newest to oldest; marks side by side are one rectangle, red when any of them is
        int markW = Math.max(1, Math.round(2 * unit)), my = Math.round(markY), mh = Math.round(markH);
        int runFrom = 0, runTo = 0;
        byte runKind = LinkHistory.NONE;
        for (int k = 0; k <= n; k++) {
            byte m = k < n ? history.mark(written, k) : LinkHistory.NONE;
            byte kind = m == LinkHistory.DOWN ? LinkHistory.LOST : m; // both red
            int mx = k < n ? Math.round(right - Math.max(0, now - history.at(written, k)) * perMs) - markW / 2 : 0;
            if (kind != LinkHistory.NONE && runKind != LinkHistory.NONE && runFrom - mx <= markW) {
                runFrom = mx;
                if (kind == LinkHistory.LOST) runKind = LinkHistory.LOST;
                continue;
            }
            if (runKind != LinkHistory.NONE) {
                g.setColor(runKind == LinkHistory.DAMAGED ? YELLOW : RED);
                g.fillRect(runFrom, my, runTo - runFrom, mh);
            }
            runKind = kind;
            runFrom = mx;
            runTo = mx + markW;
        }
        // oldest to newest; a segment takes its newer end's colour - one path a colour, so three draws at most
        for (Path2D.Float p : historyPaths) p.reset();
        int lastColour = -1, used = 0;
        long lastAt = 0;
        float lastX = 0, lastY = 0, height = lineBottom - lineTop;
        for (int k = n - 1; k >= 0; k--) {
            int p = history.ping(written, k);
            long at = history.at(written, k);
            if (p < 0) {
                lastColour = -1;
                continue;
            }
            float px = right - Math.max(0, now - at) * perMs, py = lineBottom - Math.min(1f, p / (float) HISTORY_SCALE_MS) * height;
            Color c = pingColor(p, history.baseline(written, k));
            int colour = c == GREEN ? 0 : c == YELLOW ? 1 : 2;
            Path2D.Float path = historyPaths[colour];
            if (lastColour < 0 || at - lastAt > HISTORY_JOIN_MS) {
                path.moveTo(px, py); // a sample alone is a dot
                path.lineTo(px, py);
            } else {
                if (colour != lastColour) path.moveTo(lastX, lastY);
                path.lineTo(px, py);
            }
            lastColour = colour;
            used |= 1 << colour;
            lastAt = at;
            lastX = px;
            lastY = py;
        }
        if (historyStroke == null || historyStrokeUnit != unit) {
            // square ends and bevelled corners: a sample alone still shows, and round ones cost more than the rest of it
            historyStroke = new BasicStroke(Math.max(1f, 1.6f * unit), BasicStroke.CAP_SQUARE, BasicStroke.JOIN_BEVEL);
            historyStrokeUnit = unit;
        }
        g.setStroke(historyStroke);
        for (int i = 0; i < historyPaths.length; i++) {
            if ((used & 1 << i) == 0) continue;
            g.setColor(i == 0 ? GREEN : i == 1 ? YELLOW : RED);
            g.draw(historyPaths[i]);
        }
    }

    /** "LTE 82%" and four signal bars after it. */
    private void network(float x, float y, OsdLayout.Align a, FcTelemetry.Network net) {
        if (net == null) return;
        g.setFont(Theme.monoFont(Font.BOLD, 16 * unit));
        String text = net.name() + " " + net.strengthPercent() + "%";
        float tw = g.getFontMetrics().stringWidth(text);
        float sx = startX(x, tw + 34 * unit, a);
        text(text, sx, y, WHITE);
        signalBars(sx + tw + 8 * unit, y, net.strengthPercent());
    }

    /**
     * @param tier 1.0.64: "ROBUST" / "SURVIVAL" while AUTO (or VIDEO) holds the picture under normal - after the line,
     *             muted and steady (a tier change was a log line only); null: none
     */
    private void video(float x, float y, OsdLayout.Align a, VideoPipeline.Stats v, String tier) {
        boolean stats = v != null && v.width() > 0;
        if (!stats && tier == null) return;
        g.setFont(Theme.monoFont(Font.PLAIN, 15 * unit));
        // the frames arriving (the shown count drops when frames bunch, see the debug line) and the bitrate in Mbit/s
        if (!stats) { // no picture yet: the tier alone
            put(tier, x, y, STALE, a);
            return;
        }
        String line = String.format(Locale.ROOT, "VID %dFPS %.1f MBPS", v.receivedFps(), v.megabitsPerSecond());
        if (tier == null) {
            put(line, x, y, WHITE, a);
            return;
        }
        FontMetrics fm = g.getFontMetrics();
        float lw = fm.stringWidth(line), gap = fm.stringWidth("  ");
        float sx = startX(x, lw + gap + fm.stringWidth(tier), a);
        text(line, sx, y, WHITE);
        text(tier, sx + lw + gap, y, STALE);
    }

    /** The phone's battery: a small battery icon with its charge, and the percentage. */
    private void phoneBattery(float x, float baseline, OsdLayout.Align a, int percent, boolean charging) {
        Color c = percent < 20 ? RED : percent < 40 ? YELLOW : GREEN;
        g.setFont(Theme.monoFont(Font.BOLD, 16 * unit));
        String text = "DEVICE " + percent + "%" + (charging ? " CHG" : "");
        float tw = g.getFontMetrics().stringWidth(text);
        float bw = 24 * unit, bh = 12 * unit;
        float bx = startX(x, bw + 10 * unit + tw, a), by = baseline - bh;
        text(text, bx + bw + 10 * unit, baseline, c);
        g.setColor(OUTLINE);
        g.fillRect(Math.round(bx - 1), Math.round(by - 1), Math.round(bw + 5 * unit), Math.round(bh + 2));
        g.setColor(c);
        g.fillRect(Math.round(bx + 2), Math.round(by + 2), Math.round((bw - 4) * Math.max(0, Math.min(100, percent)) / 100f), Math.round(bh - 4));
        g.setColor(WHITE);
        g.setStroke(new BasicStroke(Math.max(1f, 1.5f * unit)));
        g.drawRect(Math.round(bx), Math.round(by), Math.round(bw), Math.round(bh));
        g.fillRect(Math.round(bx + bw + 1), Math.round(by + bh / 3), Math.round(3 * unit), Math.round(bh / 3));
        mark(bx - 1, by - 1, bw + 5 * unit, bh + 2);
    }

    private void signalBars(float x, float baseline, int percent) {
        int bars = percent <= 0 ? 0 : 1 + Math.min(3, percent / 25);
        for (int i = 0; i < 4; i++) {
            float bh = (5 + i * 4) * unit;
            float bx = x + i * 7 * unit;
            g.setColor(OUTLINE);
            g.fillRect(Math.round(bx - 1), Math.round(baseline - bh - 1), Math.round(5 * unit + 2), Math.round(bh + 2));
            g.setColor(i < bars ? (bars <= 1 ? RED : bars == 2 ? YELLOW : GREEN) : Theme.LINE);
            g.fillRect(Math.round(bx), Math.round(baseline - bh), Math.round(5 * unit), Math.round(bh));
            mark(bx - 1, baseline - bh - 1, 5 * unit + 2, bh + 2);
        }
    }

    /** The flight mode big, the other active switches small after it. */
    private void flightMode(float x, float y, OsdLayout.Align a, FcTelemetry.Status s) {
        String mode = FcTelemetry.flightMode(s);
        String others = String.join("  ", FcTelemetry.otherModes(s));
        Font big = Theme.headingFont(22 * unit), small = Theme.headingFont(15 * unit);
        float mw = g.getFontMetrics(big).stringWidth(mode);
        float total = mw + (others.isEmpty() ? 0 : 12 * unit + g.getFontMetrics(small).stringWidth(others));
        float sx = startX(x, total, a);
        g.setFont(big);
        text(mode, sx, y, FcTelemetry.isEmergencyMode(mode) ? RED : mode.equals("TURTLE") ? YELLOW : WHITE);
        if (!others.isEmpty()) {
            g.setFont(small);
            text(others, sx + mw + 12 * unit, y, Theme.MUTED);
        }
    }

    static final String LEAD_DOWN_TEXT = "LEAD DOWN - DISCARD LEAD";
    /** The notice lines' spacing (the landing lines' too), in units. */
    private static final float NOTICE_LINE = 26;

    /** D12: the LEAD DOWN element's lines, top first: the safety line, LEAD DOWN, the fleet's notice (each only while there). */
    static java.util.List<String> noticeLines(OsdFleet f) {
        java.util.List<String> out = new java.util.ArrayList<>(3);
        if (f.safety() != null) out.add(f.safety());
        if (f.leadDown()) out.add(LEAD_DOWN_TEXT);
        if (f.notice() != null) out.add(f.notice());
        return out;
    }

    /**
     * D12: how far the group's landing lines move down under the notice lines over them (the defaults: 30 units under
     * LEAD DOWN, room for its one line) - 0 with one line, or with the landing lines placed elsewhere.
     */
    private float landingShift(int lines) {
        OsdLayout.Placement np = layout.get(OsdElement.LEAD_DOWN), lp = layout.get(OsdElement.LANDING);
        if (lines <= 1 || !np.on() || !lp.on() || lp.y() < np.y() || lp.y() > np.y() + 0.15 || Math.abs(lp.x() - np.x()) > 0.25) return 0;
        float need = (float) (np.y() * h) + lines * NOTICE_LINE * unit + 3 - (float) (lp.y() * h); // + 3: the outlines
        return Math.max(0, need);
    }

    /** The formation's colour on the OSD: its arrow and its mark on the compass (no other element uses it). */
    static final Color FORMATION_COLOR = new Color(0x56c8ff);
    private static final float FORMATION_LINE = 21;

    /** The formation block's lines, the head first; none without a fleet or a formation. */
    private static java.util.List<String> formationLines(OsdFleet f) {
        return f == null || f.formation() == null ? java.util.List.of() : f.formation().lines();
    }

    /**
     * How far the compass (and the arrow beside it) move down while the formation's line shows over them: one line, never
     * more (2026-11-24, the pilot: the block grew a line per drone) - the tape starts at the top, there is no room over
     * it for a line that can be read. 0 without the line, or with the line placed elsewhere.
     */
    private float formationShift(OsdFleet f) {
        java.util.List<String> lines = formationLines(f);
        OsdLayout.Placement fp = layout.get(OsdElement.FORMATION);
        if (lines.isEmpty() || !fp.on()) return 0;
        return (FORMATION_LINE + 8) * unit;
    }

    /**
     * An element's own move under the formation block: the compass where it sits under the block at the top, and the
     * arrow beside the compass with it.
     */
    private float shiftFor(OsdElement e, float shift) {
        if (shift <= 0) return 0;
        OsdLayout.Placement fp = layout.get(OsdElement.FORMATION), hp = layout.get(OsdElement.HEADING), ep = layout.get(e);
        boolean tapeUnder = hp.on() && hp.y() >= fp.y() - 0.01 && hp.y() < fp.y() + 0.25 && Math.abs(hp.x() - fp.x()) < 0.12;
        if (!tapeUnder) return 0;
        return e == OsdElement.HEADING || Math.abs(ep.y() - hp.y()) < 0.15 ? shift : 0;
    }

    /**
     * The formation's status, one white line on a dark ground (2026-11-24, the pilot: a line at the top, not a block;
     * white, not yellow): "FORMATION 3/4 ALT 62 M · ALPHA BEEPING · BRAVO CLIMBING 23 M" (ALT since 2026-11-27, B13g),
     * shortened to the picture's width.
     */
    private void formation(float x, float y, OsdLayout.Align a, OsdFleet.Formation f) {
        if (f == null) return;
        boolean was = backed;
        backed = true;
        try {
            g.setFont(Theme.headingFont(17 * unit));
            FontMetrics fm = g.getFontMetrics();
            float room = w - 2 * 24 * unit; // the picture's width less its margins
            String line = f.line(s -> fm.stringWidth(s) <= room);
            if (!g.getFont().canDisplay('\u00b7')) line = line.replace('\u00b7', '|');
            float ly = y + 14 * unit;
            put(line, x, ly, WHITE, a);
            float sx = startX(x, fm.stringWidth(line), a);
            mark(sx, ly - fm.getAscent(), fm.stringWidth(line), fm.getHeight());
        } finally {
            backed = was;
        }
    }

    /**
     * 2026-11-24, the pilot ("an AR view of where the drones are - just an arrow pointing to the group formation"): an
     * arrow turned to the formation as seen from the nose (straight up: ahead), and how far; without a heading, the way
     * as a compass word instead.
     */
    private void groupArrow(float x, float y, OsdLayout.Align a, double bearingDeg, double distM, double headingDeg) {
        if (Double.isNaN(bearingDeg) || Double.isNaN(distM)) return;
        g.setFont(Theme.monoFont(Font.BOLD, 17 * unit));
        String text = groupArrowText(distM, bearingDeg, headingDeg);
        FontMetrics fm = g.getFontMetrics();
        float tw = fm.stringWidth(text), size = 30 * unit;
        float sx = startX(x, size + 8 * unit + tw, a);
        boolean was = backed;
        backed = true;
        try {
            put(text, sx + size + 8 * unit, y, FORMATION_COLOR, OsdLayout.Align.LEFT);
        } finally {
            backed = was;
        }
        mark(sx + size + 8 * unit, y - fm.getAscent(), tw, fm.getHeight());
        if (!Double.isNaN(headingDeg)) bigArrow(sx + size / 2, y - 6 * unit, bearingDeg - headingDeg, size, FORMATION_COLOR);
    }

    /**
     * The arrow's words: "FORMATION 75 M AWAY", the way as a compass word after it without a heading ("... AWAY NE").
     * 2026-11-27 B13g (Q-99 demo; the DEMO bench scene): it said "FORMATION 75 M" under the status line's "FORMATION 6/6
     * 65 M" - a distance and a height read alike. AWAY here, ALT there (OsdFleet.Formation.head).
     */
    static String groupArrowText(double distM, double bearingDeg, double headingDeg) {
        return "FORMATION " + distanceWords(distM) + " AWAY" + (Double.isNaN(headingDeg) ? " " + FleetOps.compass(bearingDeg) : "");
    }

    /** "240 M", "1.2 KM". */
    static String distanceWords(double m) {
        return Math.round(m) < 1000 ? Math.round(m) + " M" : String.format(Locale.ROOT, "%.1f KM", m / 1000); // rounded first: 999.7 read "1000 M" (2026-11-25, AG-UI)
    }

    /** An arrow of the given size turned by relativeDeg (0: up, ahead), outlined for the video under it. */
    private void bigArrow(float cx, float cy, double relativeDeg, float size, Color c) {
        float s = size / 2;
        Path2D p = new Path2D.Float();
        p.moveTo(0, -s);
        p.lineTo(s * 0.72, s);
        p.lineTo(0, s * 0.42);
        p.lineTo(-s * 0.72, s);
        p.closePath();
        AffineTransform at = AffineTransform.getTranslateInstance(cx, cy);
        at.rotate(Math.toRadians(relativeDeg));
        Shape arrow = at.createTransformedShape(p);
        g.setColor(OUTLINE);
        g.setStroke(new BasicStroke(3.5f * Math.max(1, unit)));
        g.draw(arrow);
        g.setColor(c);
        g.fill(arrow);
        mark(cx - s, cy - s, 2 * s, 2 * s);
    }

    /** "HOME 230M" and an arrow pointing home after it. */
    private void home(float x, float y, OsdLayout.Align a, FcTelemetry.Gps gps, double headingDeg, boolean fresh) {
        g.setFont(Theme.monoFont(Font.BOLD, 18 * unit));
        String text = String.format(Locale.ROOT, "HOME %dM", gps.distanceHomeM());
        float tw = g.getFontMetrics().stringWidth(text);
        float sx = startX(x, tw + 34 * unit, a);
        text(text, sx, y, fresh ? GREEN : STALE);
        if (!Double.isNaN(headingDeg)) homeArrow(sx + tw + 22 * unit, y - 6 * unit, gps.directionHomeDeg() - headingDeg);
    }

    private void homeArrow(float cx, float cy, double relativeDeg) {
        float s = 11 * unit;
        Path2D p = new Path2D.Float();
        p.moveTo(0, -s);
        p.lineTo(s * 0.7, s);
        p.lineTo(0, s * 0.45);
        p.lineTo(-s * 0.7, s);
        p.closePath();
        AffineTransform at = AffineTransform.getTranslateInstance(cx, cy);
        at.rotate(Math.toRadians(relativeDeg));
        Shape arrow = at.createTransformedShape(p);
        g.setColor(OUTLINE);
        g.setStroke(new BasicStroke(3f));
        g.draw(arrow);
        g.setColor(GREEN);
        g.fill(arrow);
        mark(cx - s, cy - s, 2 * s, 2 * s);
    }

    /** A stick's position in a small box, Betaflight's stick overlay; y is the box's top. */
    private void sticks(float x, float y, OsdLayout.Align a, short[] ch, int xChannel, int yChannel) {
        if (ch == null || ch.length <= Math.max(xChannel, yChannel)) return;
        float size = 64 * unit, bx = startX(x, size, a);
        float px = bx + size * Math.max(0, Math.min(1, (ch[xChannel] - 1000) / 1000f));
        float py = y + size * (1 - Math.max(0, Math.min(1, (ch[yChannel] - 1000) / 1000f)));
        stroke(new Rectangle2D.Float(bx, y, size, size), WHITE, 1.2f);
        g.setColor(Theme.alpha(WHITE, 90));
        g.setStroke(new BasicStroke(1f));
        g.drawLine(Math.round(bx + size / 2), Math.round(y + 4 * unit), Math.round(bx + size / 2), Math.round(y + size - 4 * unit));
        g.drawLine(Math.round(bx + 4 * unit), Math.round(y + size / 2), Math.round(bx + size - 4 * unit), Math.round(y + size / 2));
        float dot = 9 * unit;
        java.awt.geom.Ellipse2D knob = new java.awt.geom.Ellipse2D.Float(px - dot / 2, py - dot / 2, dot, dot);
        g.setColor(OUTLINE);
        g.setStroke(new BasicStroke(3f));
        g.draw(knob);
        g.setColor(ACCENT);
        g.fill(knob);
    }

    // ------------------------------------------------------------------ warnings

    /**
     * The OSD's RC OFF warning: what the sticks wait for, said as what to do (I-003: "RC OFF - ARM SWITCH OFF" read as
     * a state; now "RC OFF - TURN ARM OFF", as "RC OFF - THROTTLE DOWN").
     */
    static String rcOffText(String waiting) {
        if (waiting == null) return "RC OFF - THROTTLE DOWN";
        return "RC OFF - " + ("ARM SWITCH OFF".equals(waiting) ? "TURN ARM OFF" : waiting);
    }

    /**
     * Round 6 (builder G): what the WARNINGS element would say for a GROUND vehicle - the rover's warnings box stacks
     * these (a ground layout hides this element: OsdLayout.FLYING_ONLY). The same conditions as {@link #warnings} for a
     * rover's link: LINK LOST (or the spectator's words), LINK STALL, NO FLIGHT CONTROLLER, FAILSAFE, RC OFF ..., NO
     * STICKS AT FC, RADIO FROZEN?, VIDEO FROZEN, RELAY - MORE DELAY, PAUSED (PILOT LINK SLOW), why the link is down,
     * RC SIGNAL GAP, ARMING BLOCKED: ... The battery is the box's own (RoverWarnings, from the same FcTelemetry); a
     * phone's lines (its battery, its OTG cable, Drone setup's arm switch, the drone's rescue) are no rover's.
     * {text, "red" | "yellow"}.
     */
    static List<String[]> groundWarnings(Data d, FcTelemetry.Status s) {
        List<String[]> out = new ArrayList<>();
        if (d == null) return out;
        if (!d.linkReady()) out.add(new String[]{d.lostText() != null ? d.lostText() : "LINK LOST", "red"});
        else if (d.linkStalled()) out.add(new String[]{"LINK STALL", "red"});
        if (d.fcLost()) out.add(new String[]{"NO FLIGHT CONTROLLER", "red"});
        boolean failsafe = s != null && s.blockers().stream().anyMatch(b -> b.osdName().equals("FAILSAFE"));
        boolean rcGap = !failsafe && s != null && s.armed() && s.blockers().stream().anyMatch(b -> b.osdName().equals("RXLOSS"));
        if (failsafe) out.add(new String[]{"FAILSAFE", "red"});
        if (d.linkReady() && !d.rcLive()) out.add(new String[]{rcOffText(d.rcWaiting()), "yellow"});
        if (d.linkReady() && d.rcLive() && d.sticksLost() && !d.linkStalled()) out.add(new String[]{"NO STICKS AT FC", "red"});
        if (d.radioFrozen()) out.add(new String[]{"RADIO FROZEN?", "yellow"});
        if (d.videoFrozen() && d.linkReady()) out.add(new String[]{"VIDEO FROZEN", "yellow"});
        if (d.relayed() && d.linkReady()) out.add(new String[]{"RELAY - MORE DELAY", "yellow"});
        if (d.spectatorPaused()) out.add(new String[]{"PAUSED (PILOT LINK SLOW)", "yellow"});
        if (!d.linkReady() && d.linkHint() != null) out.add(new String[]{d.linkHint(), "yellow"});
        else if (rcGap) out.add(new String[]{"RC SIGNAL GAP", "yellow"});
        else if (!d.fcLost() && s != null && !s.armed() && !s.blockers().isEmpty())
            out.add(new String[]{"ARMING BLOCKED: " + s.blockers().stream().map(FcTelemetry.Blocker::osdName).reduce((p, c) -> p + " " + c)
                    .orElse(""), "yellow"});
        return out;
    }

    /** Round 6: the ground vehicle's base warnings at the last frame drawn (RoverDriveElements' warnings box reads them). */
    static volatile List<String[]> groundWarningsNow = List.of();

    private void warnings(float x, float y, OsdLayout.Align a, Data d, FcTelemetry.Status s, FcTelemetry t, long now) {
        List<String> big = new ArrayList<>();
        if (observer) {
            observerWarnings(x, y, a, d, t, now);
            return;
        }
        // 1.0.64: waiting for a sleeping phone is no link loss - "WAKING - 4:12" in its place, steady
        boolean waking = d.wakingNow();
        // a spectator says what kind of loss: the pilot's own link, or the pilot gone on purpose (1.0.41)
        if (!d.linkReady()) {
            if (!waking) big.add(d.lostText() != null ? d.lostText() : "LINK LOST");
        } else if (d.linkStalled()) {
            big.add("LINK STALL");
        }
        if (d.fcLost()) big.add("NO FLIGHT CONTROLLER");
        // Betaflight's real failsafe (stage 2: drop / land / disarm). RXLOSS alone is a pause of 100 ms or more in the
        // sticks: Betaflight holds the last sticks for 300 ms, and keeps the flag 0.5 s after they return
        boolean failsafe = s != null && s.blockers().stream().anyMatch(b -> b.osdName().equals("FAILSAFE"));
        boolean rcGap = !failsafe && s != null && s.armed() && s.blockers().stream().anyMatch(b -> b.osdName().equals("RXLOSS"));
        if (failsafe) big.add("FAILSAFE");
        if (d.linkReady() && !d.rcLive()) big.add(rcOffText(d.rcWaiting()));
        // the phone's own word: its last stick write to the FC is old while this PC sends (the way there is broken)
        if (d.linkReady() && d.rcLive() && d.sticksLost() && !d.linkStalled()) big.add("NO STICKS AT FC");
        if (d.radioFrozen()) big.add("RADIO FROZEN?");
        if (d.videoFrozen() && d.linkReady()) big.add("VIDEO FROZEN");
        if (d.relayed() && d.linkReady()) big.add("RELAY - MORE DELAY");
        if (d.spectatorPaused()) big.add("PAUSED (PILOT LINK SLOW)");
        FcTelemetry.Battery b = t == null ? null : t.getBattery();
        if (!d.fcLost() && b != null && b.volts() > 0 && b.cellCountKnown()) {
            String battery = batteryWarning(b.cellVolts());
            if (battery != null) big.add(battery);
        }
        // the phone is the radio: when it dies, the link goes
        if (t != null && t.getPhoneBatteryPercent() >= 0 && t.getPhoneBatteryPercent() <= 15 && !t.isPhoneCharging()) big.add("DEVICE BATTERY LOW");
        if (d.preview() && big.isEmpty()) big.add("LOW BATTERY"); // the editor: something to see and drag
        boolean blink = d.preview() || (now / 400) % 2 == 0;
        // the steady lines under the blinking block: why the link is down, the lost FC (two lines), a sticks gap or
        // what blocks arming - one of those - and the unread arm switch
        boolean hint = (!waking || d.connectingNow()) && !d.linkReady() && d.linkHint() != null;
        boolean blocked = !hint && !d.fcLost() && !rcGap && s != null && !s.armed() && !s.blockers().isEmpty();
        // 1.0.71 (the test bench's F-004): not while armed - it stood there through every flight of a drone that
        // has not been through Drone setup, about a thing nobody can do in the air
        boolean armNote = d.armSwitchUnknown() && (s == null || !s.armed());
        String takeOver = failsafe ? rescueTakeOver(d.linkReady(), d.rcLive(), s) : null;
        int lines = (hint ? 1 : d.fcLost() ? 2 : rcGap || blocked ? 1 : 0) + (armNote ? 1 : 0) + (takeOver != null ? 1 : 0);
        // the whole block stays in the picture, also when placed low: it moves up by what doesn't fit
        int bigLines = big.size() + (waking ? 1 : 0);
        float below = bigLines > 0 ? (bigLines - 1) * 38 * unit : 0;
        float sub = lines == 0 ? 0 : (18 + 24 * lines) * unit;
        y = Math.min(y, h - 14 * unit - below - sub);
        g.setFont(Theme.headingFont(34 * unit));
        if (waking) { // where LINK LOST would blink: steady, white - it is expected
            put(d.waking(), x, y, WHITE, a);
            y += 38 * unit;
        }
        for (String text : big) {
            if (blink) put(text, x, y, YELLOW_WARNINGS.contains(text) || text.startsWith("RC OFF") ? YELLOW : RED, a);
            else mark(x, y, 1, 1);
            y += 38 * unit;
        }
        float ly = y + 4 * unit;
        g.setFont(Theme.headingFont(18 * unit));
        if (takeOver != null) { // under FAILSAFE: how the pilot gets the drone back from the rescue
            put(takeOver, x, ly, YELLOW, a);
            ly += 24 * unit;
        }
        if (hint) { // under LINK LOST: why
            put(d.linkHint(), x, ly, YELLOW, a);
            ly += 24 * unit;
        } else if (d.fcLost()) { // under the blinking title: what it means and where to look
            put("DEVICE LOST USB TO THE FC - STICKS DON'T REACH THE DRONE", x, ly, YELLOW, a);
            put("CHECK THE OTG CABLE. REPEATS? SETUP > DRONE SETUP", x, ly + 24 * unit, YELLOW, a);
            ly += 48 * unit;
        } else if (rcGap) {
            g.setFont(Theme.headingFont(22 * unit));
            put("RC SIGNAL GAP", x, ly, YELLOW, a);
            g.setFont(Theme.headingFont(18 * unit));
            ly += 24 * unit;
        } else if (blocked) {
            String names = s.blockers().stream().map(FcTelemetry.Blocker::osdName).reduce((p, c) -> p + " " + c).orElse("");
            put("ARMING BLOCKED: " + names, x, ly, YELLOW, a);
            ly += 24 * unit;
        }
        if (armNote) { // Drone setup has not read which switch arms
            put("ARM SWITCH NOT READ - RUN DRONE SETUP", x, ly, YELLOW, a);
        }
    }

    /** I-002: under FAILSAFE while a GPS rescue flies on with the link back. */
    static final String RESCUE_TAKE_OVER = "LINK BACK - MOVE ROLL OR PITCH TO FLY";

    /**
     * I-002: the line under FAILSAFE, or null. A failsafe's GPS rescue flies on when the sticks come back, until the pilot
     * moves roll or pitch past failsafe_stick_threshold (30 % by default; Betaflight 4.4 failsafe.c, areSticksActive:
     * roll, pitch and yaw, and yaw reads centred while GPS rescue steers it - throttle never counts). Said only while
     * that is so: the link up and this PC's sticks going out (RC OUTPUT: LIVE), the FC in failsafe with GPS RESCUE on.
     * Landing (it ends as the sticks return) and a drop (disarmed) say nothing.
     */
    static String rescueTakeOver(boolean linkReady, boolean rcLive, FcTelemetry.Status s) {
        if (!linkReady || !rcLive || s == null || !s.armed()) return null;
        boolean failsafe = s.blockers().stream().anyMatch(b -> b.osdName().equals("FAILSAFE"));
        boolean rescue = s.activeModes().stream().anyMatch(m -> m.toUpperCase(Locale.ROOT).replace(" ", "").equals("GPSRESCUE"));
        return failsafe && rescue ? RESCUE_TAKE_OVER : null;
    }

    /**
     * The drone's pack as a warning, by the pilot's limits (2026-11-18: "empty at 2,8 and low at 3,2"; Li-ion packs):
     * LOW BATTERY (yellow) at or under 3.2 V a cell, BATTERY EMPTY (red) at or under 2.8 V; null above. A warning
     * only: nothing in the app stops arming for it.
     */
    static String batteryWarning(double cellVolts) {
        return CellVolts.empty(cellVolts) ? "BATTERY EMPTY" : CellVolts.low(cellVolts) ? "LOW BATTERY" : null;
    }

    /** An observation tile's warnings: the link, the drone's battery, the phone's battery; nothing about flying. */
    private void observerWarnings(float x, float y, OsdLayout.Align a, Data d, FcTelemetry t, long now) {
        List<String> big = new ArrayList<>(3);
        if (!d.linkReady()) big.add("LINK LOST");
        FcTelemetry.Battery b = t == null ? null : t.getBattery();
        if (b != null && b.volts() > 0 && b.cellCountKnown()) {
            String battery = batteryWarning(b.cellVolts());
            if (battery != null) big.add(battery);
        }
        if (t != null && t.getPhoneBatteryPercent() >= 0 && t.getPhoneBatteryPercent() <= 15 && !t.isPhoneCharging()) big.add("DEVICE BATTERY LOW");
        if (big.isEmpty() || (now / 400) % 2 != 0) return;
        y = Math.min(y, h - 14 * unit - (big.size() - 1) * 38 * unit);
        g.setFont(Theme.headingFont(34 * unit));
        for (String text : big) {
            put(text, x, y, YELLOW_WARNINGS.contains(text) ? YELLOW : RED, a);
            y += 38 * unit;
        }
    }

    /** While the video is recorded: a red dot (blinking once a second) and REC, top right of the heading tape. */
    private void recordingMark(long now) {
        float x = w / 2f + 200 * unit, y = 34 * unit, r = 6 * unit;
        if ((now / 500) % 2 == 0) {
            g.setColor(OUTLINE);
            g.fill(new java.awt.geom.Ellipse2D.Float(x - r - 1.5f, y - 6 * unit - r - 1.5f, 2 * r + 3, 2 * r + 3));
            g.setColor(RED);
            g.fill(new java.awt.geom.Ellipse2D.Float(x - r, y - 6 * unit - r, 2 * r, 2 * r));
        }
        g.setFont(Theme.headingFont(15 * unit));
        text("REC", x + 2 * r, y, WHITE);
    }

    /** Steady red border: the sticks aren't reaching the drone. Seen even in the corner of your eye. */
    private void lostFrame() {
        float t = 7 * unit;
        g.setColor(OUTLINE);
        g.setStroke(new BasicStroke(t + 4 * unit));
        g.drawRect(Math.round(t / 2), Math.round(t / 2), Math.round(w - t), Math.round(h - t));
        g.setColor(RED);
        g.setStroke(new BasicStroke(t));
        g.drawRect(Math.round(t / 2), Math.round(t / 2), Math.round(w - t), Math.round(h - t));
    }

    private void debugLine(float x, float y, OsdLayout.Align a, VideoPipeline.Stats v) {
        if (v == null || v.width() == 0) return;
        String line = String.format(Locale.ROOT, "%s%s %dx%d  SHOWN %dFPS  DEC %.1fMS  DRAW %.1fMS  DMG %d  LOST %d",
                v.hevc() ? "H265" : "H264", v.hardware() ? " GPU" : "", v.width(), v.height(), v.shownFps(), v.decodeMs(), v.convertMs(), v.damaged(), v.lost());
        g.setFont(Theme.monoFont(Font.PLAIN, 12 * unit));
        put(line, x, y, Theme.MUTED, a);
    }

    // ------------------------------------------------------------------ drawing helpers

    /** Where something width wide starts, to sit left-aligned at x, centred on x or right-aligned at x. */
    private static float startX(float x, float width, OsdLayout.Align a) {
        return switch (a) {
            case LEFT -> x;
            case CENTER -> x - width / 2;
            case RIGHT -> x - width;
        };
    }

    private static float wrap(double deg) {
        double d = ((deg + 180) % 360 + 360) % 360 - 180;
        return (float) d;
    }

    private static Path2D line(float x1, float y1, float x2, float y2) {
        Path2D p = new Path2D.Float();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        return p;
    }

    private void stroke(Shape s, Color c, float width) {
        g.setColor(OUTLINE);
        g.setStroke(new BasicStroke((width + 2.5f) * Math.max(1f, unit), BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
        g.draw(s);
        g.setColor(c);
        g.setStroke(new BasicStroke(width * Math.max(1f, unit), BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
        g.draw(s);
        if (box != null) mark(s.getBounds2D().getX(), s.getBounds2D().getY(), s.getBounds2D().getWidth(), s.getBounds2D().getHeight());
    }

    private void strokeDashed(Shape s, float width) {
        float dash = 7 * unit;
        g.setColor(OUTLINE);
        g.setStroke(new BasicStroke((width + 2.5f) * Math.max(1f, unit), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{dash, dash}, 0));
        g.draw(s);
        g.setColor(WHITE);
        g.setStroke(new BasicStroke(width * Math.max(1f, unit), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{dash, dash}, 0));
        g.draw(s);
    }

    /** A red element label (BATT, LINK). */
    private void label(String text, float x, float y, OsdLayout.Align a) {
        g.setFont(Theme.headingFont(14 * unit));
        put(text, x, y, ACCENT, a);
    }

    /** A one-line value in the OSD's value font. */
    /** Fleet GU-6: a critical line, on a dark ground, shown 400 ms of each 800 (steady in the editor's sample). */
    private void blink(String text, float x, float y, OsdLayout.Align a, Color c, long now) {
        if (!previewNow && (now / 400) % 2 != 0) {
            g.setFont(Theme.monoFont(Font.BOLD, 18 * unit));
            mark(startX(x, g.getFontMetrics().stringWidth(text), a), y - g.getFontMetrics().getAscent(),
                    g.getFontMetrics().stringWidth(text), g.getFontMetrics().getHeight()); // its place counts while it is dark
            return;
        }
        boolean was = backed;
        backed = true;
        try {
            value(text, x, y, a, c);
        } finally {
            backed = was;
        }
    }

    /**
     * Fleet AL-20 / AL-21: the launching reserves' own cameras, a fifth of the picture's width each, stacked upward from
     * the element's place: the picture (or a dark box until the first), its name and status, a bar of its height to the
     * floor; red with LAUNCH FAILED and its last picture.
     */
    private void miniViews(float x, float y, OsdLayout.Align a, java.util.List<OsdFleet.Mini> minis, long now) {
        if (minis == null || minis.isEmpty()) return;
        float w = 256 * unit, h = 144 * unit, gap = 8 * unit;
        float left = startX(x, w, a);
        float top = y;
        for (int i = minis.size() - 1; i >= 0; i--) { // the newest nearest the element's place
            OsdFleet.Mini m = minis.get(i);
            g.setColor(new Color(0, 0, 0, 170));
            g.fill(new java.awt.geom.Rectangle2D.Float(left, top, w, h));
            if (m.picture() != null) g.drawImage(m.picture(), Math.round(left), Math.round(top), Math.round(w), Math.round(h), null);
            g.setColor(m.failed() ? RED : WHITE);
            g.setStroke(new BasicStroke(Math.max(1f, 2 * unit)));
            g.draw(new java.awt.geom.Rectangle2D.Float(left, top, w, h));
            g.setFont(Theme.monoFont(Font.BOLD, 14 * unit));
            text(m.name() + "  " + (m.failed() ? "LAUNCH FAILED" : m.status()), left + 6 * unit, top + 18 * unit, m.failed() ? RED : WHITE);
            if (!Double.isNaN(m.heightM()) && !Double.isNaN(m.floorM()) && m.floorM() > 0) { // the climb to the floor
                float barH = h - 26 * unit, bx = left + w - 10 * unit, by = top + 22 * unit;
                float fill = (float) Math.max(0, Math.min(1, m.heightM() / m.floorM()));
                g.setColor(new Color(255, 255, 255, 60));
                g.fill(new java.awt.geom.Rectangle2D.Float(bx, by, 5 * unit, barH));
                g.setColor(GREEN);
                g.fill(new java.awt.geom.Rectangle2D.Float(bx, by + barH * (1 - fill), 5 * unit, barH * fill));
            }
            mark(left, top, w, h);
            top -= h + gap;
        }
    }

    private void value(String text, float x, float y, OsdLayout.Align a, Color c) {
        g.setFont(Theme.monoFont(Font.BOLD, 18 * unit));
        put(text, x, y, c, a);
    }

    /** Text aligned at x. */
    private void put(String s, float x, float y, Color c, OsdLayout.Align a) {
        float sx = startX(x, g.getFontMetrics().stringWidth(s), a);
        if (backed) backing(s, sx, y);
        text(s, sx, y, c);
    }

    /**
     * F-043: the warnings' lines on a dark ground - they lay on the pitch ladder's 10 rung (the warnings sit at 66 % of
     * the height, the rung at 67 % with the drone level) and the ladder moves with the pitch: no place is free of it.
     */
    private boolean backed;
    static final Color WARNING_GROUND = new Color(0, 0, 0, 130);

    private void backing(String s, float x, float y) {
        FontMetrics fm = g.getFontMetrics();
        float pad = 5 * unit;
        Color was = g.getColor();
        g.setColor(WARNING_GROUND);
        g.fill(new java.awt.geom.RoundRectangle2D.Float(x - pad, y - fm.getAscent() - pad / 2, fm.stringWidth(s) + 2 * pad,
                fm.getAscent() + fm.getDescent() + pad, 6 * unit, 6 * unit));
        g.setColor(was);
    }

    /**
     * Text with a black outline: the string eight times, shifted, then itself. Looks like a lot, but Java2D keeps
     * rendered glyphs in a cache, so each pass is a few blits - measured 0.027 ms a string on a 1280x720 image, where
     * stroking a glyph outline (TextLayout / GlyphVector.getOutline, even with the stroked shape cached) costs
     * 0.12-0.17 ms: the stroke is rasterised afresh every time. A whole HUD is about 60 strings, under 2 ms.
     */
    private void text(String s, float x, float y, Color c) {
        outlined(g, s, x, y, c);
        if (box != null) {
            FontMetrics fm = g.getFontMetrics();
            mark(x - 1.5, y - fm.getAscent() - 1.5, fm.stringWidth(s) + 3, fm.getAscent() + fm.getDescent() + 3);
        }
    }

    /**
     * The OSD's own text (round 5, builder G: the rover's elements draw their words with it too - the Betaflight OSD
     * style): the string eight times in the outline colour, shifted 1.5 px, then itself in c, in g's font.
     */
    static void outlined(Graphics2D g, String s, float x, float y, Color c) {
        g.setColor(OUTLINE);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                if (dx != 0 || dy != 0) g.drawString(s, x + dx * 1.5f, y + dy * 1.5f);
            }
        }
        g.setColor(c);
        g.drawString(s, x, y);
    }

    /** The OSD's value font at this unit (picture height / 720): what ARMED, SAT, the speed are drawn in. */
    static Font valueFont(float unit) {
        return Theme.monoFont(Font.BOLD, 18 * unit);
    }

    private void centered(String s, float cx, float y, Color c) {
        text(s, cx - g.getFontMetrics().stringWidth(s) / 2f, y, c);
    }
}
