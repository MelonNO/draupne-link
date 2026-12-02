package de.droiddrone.pc.gui;

import de.droiddrone.pc.setup.ardu.MavSession;

/**
 * GUIDED POINT from the map (2026-11-24, the pilot: "It must be possible to right click on the map and set a guided
 * point. if its the first time make the guided point height pop up. also add the possibility to change the guided point
 * height when flying to [it]"): the ArduPilot drone this PC flies goes to a point in GUIDED at a height above its home
 * - DO_REPOSITION (MAV_CMD 192) through its phone's tunnel, "change to GUIDED" set, frame 6 (height over home), as
 * DISCARD LEAD's hold does. The height is asked the first time in an app run, then kept; GUIDED HEIGHT asks again and
 * sends the same point with the new one. Pure parts here; the window keeps the point and runs the command off Swing.
 */
final class GuidedPoint {
    /** DO_REPOSITION; its "change to GUIDED" flag; MAV_FRAME_GLOBAL_RELATIVE_ALT_INT (height over home). */
    static final int MAV_CMD_DO_REPOSITION = 192, CHANGE_TO_GUIDED = 1, FRAME_RELATIVE_ALT = 6;
    /** The lowest height taken, m above home. */
    static final double MIN_HEIGHT_M = 10;
    /** The highest (ArduPilot's own fence and the pilot's floor/ceiling still apply). */
    static final double MAX_HEIGHT_M = 500;
    /** After the command, this long before a mode other than GUIDED counts as "left the point". */
    static final long SETTLE_MS = 3000;

    static final String ITEM = "GUIDED POINT HERE";
    /** Rover round 2: a rover's GUIDED POINT is click-to-go - the approval box first (RoverAutoStrip.goHere). */
    static final String ROVER_ITEM = "GO HERE";

    /** Rover round 2: a rover's name (Rover..., Names.Kind.ROVER): its point is GO HERE, no height. */
    static boolean isRover(String name) {
        return name != null && de.droiddrone.pc.Names.kindOf(name) == de.droiddrone.pc.Names.Kind.ROVER;
    }

    /** The point sent: where, how high over home, when (MonoClock ms). */
    record Point(double lat, double lon, double heightM, long sentAt) {
        Point withHeight(double h, long now) {
            return new Point(lat, lon, h, now);
        }
    }

    private GuidedPoint() {
    }

    static final String HEIGHT_ITEM = "GUIDED HEIGHT";

    /** The right-click's word for a guided height: "GUIDED HEIGHT: 60 M..."; NaN (none kept yet): "GUIDED HEIGHT...". */
    static String heightItem(double heightM) {
        if (Double.isNaN(heightM)) return HEIGHT_ITEM + "...";
        return HEIGHT_ITEM + ": " + Math.round(heightM) + " M...";
    }

    /** The question's first value: the drone's height now (m over home), rounded, at least MIN_HEIGHT_M. */
    static double suggested(double nowRelM) {
        if (Double.isNaN(nowRelM)) return 40;
        return Math.max(MIN_HEIGHT_M, Math.round(nowRelM));
    }

    /**
     * A typed height in metres: digits with at most one decimal mark (a comma too), "m" after it allowed, MIN..MAX; null
     * when it is anything else. G5 (review 2026-11-25): it was read by Double.parseDouble and held to the limits -
     * "1,000" went to 10 m, "-20" to 10 m, "600" to 500 m, "40f" and "0x1p6" were taken: never a height not typed.
     */
    static Double parseHeight(String typed) {
        if (typed == null) return null;
        String t = typed.trim().replaceAll("(?i)\\s*m$", "");
        if (!t.matches("\\d+([.,]\\d+)?")) return null;
        double v = Double.parseDouble(t.replace(',', '.'));
        return v < MIN_HEIGHT_M || v > MAX_HEIGHT_M ? null : v;
    }

    /** Q-6 (2026-11-25, the pilot): a point less than this over the map's ground there is asked about first. */
    static final double MIN_OVER_GROUND_M = 15;

    /**
     * Q-6: "35 m over home is 5 m over the ground there - go higher?" when the height asked is less than
     * MIN_OVER_GROUND_M over the map's ground at the point; null: high enough, or home or ground not known (offline).
     */
    static String lowQuestion(double heightM, double homeAmsl, double groundAmsl) {
        double over = homeAmsl + heightM - groundAmsl;
        if (Double.isNaN(over) || over >= MIN_OVER_GROUND_M) return null;
        return Math.round(heightM) + " m over home is " + Math.abs(Math.round(over)) + " m " + (over < 0 ? "under" : "over")
                + " the ground there - go higher?";
    }

    /** Q-6: the height over home that is MIN_OVER_GROUND_M over the ground there (in the limits). */
    static double higher(double homeAmsl, double groundAmsl) {
        return Math.min(MAX_HEIGHT_M, Math.max(MIN_HEIGHT_M, Math.ceil(groundAmsl + MIN_OVER_GROUND_M - homeAmsl)));
    }

    /** Q-6: the height to send - asked about when low (yes: {@link #higher}; no: as asked). */
    static double groundChecked(double heightM, double homeAmsl, double groundAmsl, java.util.function.Predicate<String> yes) {
        String q = lowQuestion(heightM, homeAmsl, groundAmsl);
        return q == null || !yes.test(q) ? heightM : higher(homeAmsl, groundAmsl);
    }

    /** The height question with its limits; after a height not taken (G5), that one first. */
    static String question(String notTaken) {
        String q = "Guided point height, m above home (" + Math.round(MIN_HEIGHT_M) + "-" + Math.round(MAX_HEIGHT_M) + "):";
        return notTaken == null ? q : "\"" + notTaken.trim() + "\" not taken. " + q;
    }

    /**
     * The command through a wire (the phone's tunnel): the drone's own id first - its first heartbeat through the tunnel
     * (MavSession.openTunnel; before it every frame went to system 1 and a drone of another id ignored it) - then
     * DO_REPOSITION. Never on Swing's thread.
     * @return null: accepted; else why not, in a few words
     */
    static String send(MavSession.Wire wire, double lat, double lon, double heightM) {
        try (MavSession s = new MavSession(wire, false)) {
            if (!s.openTunnel(3000)) return "no heartbeat through the drone app";
            int r = s.commandInt(MAV_CMD_DO_REPOSITION, -1, CHANGE_TO_GUIDED, (int) Math.round(lat * 1e7), (int) Math.round(lon * 1e7),
                    (float) heightM, FRAME_RELATIVE_ALT, 3000);
            return r == 0 ? null : r < 0 ? "ArduPilot didn't answer" : "ArduPilot refused (" + r + ")";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "stopped";
        } catch (Exception e) {
            return e.getMessage() == null ? e.toString() : e.getMessage();
        }
    }

    /** MAV_FRAME_GLOBAL: heights above sea level (the group's own frame); DO_CHANGE_SPEED, its "ground speed" kind. */
    static final int FRAME_AMSL = 0, MAV_CMD_DO_CHANGE_SPEED = 178, SPEED_GROUND = 1, SPEED_CLIMB = 2, SPEED_DESCENT = 3;

    /**
     * F-114 (2026-11-25): DISCARD LEAD's new lead flown out of the group from the PC - its phone, in the pilot's session,
     * drops the group's orders. DO_REPOSITION to the point the group's exit has for it (height above sea level, as the
     * group's), WITHOUT "change to GUIDED": ArduPilot DENIES it once the drone is in any other mode - the pilot's switch
     * (or a failsafe) always wins, this never puts it back. Then GUIDED's speed (DO_CHANGE_SPEED): a reposition flies at
     * WPNAV_SPEED, Drone setup's 25 m/s, not the exit's. Never on Swing's thread.
     * @return null: accepted; else why not, in a few words
     */
    static String flyOut(MavSession.Wire wire, double lat, double lon, double altAmsl, double speedMs) {
        return flyOut(wire, lat, lon, altAmsl, speedMs, false);
    }

    /**
     * As above; takeGuided: with "change to GUIDED" - only when {@link #takeGuidedBack} says the switch's mode came with
     * the hand-over, not from the pilot (F-114, the lab retest).
     */
    static String flyOut(MavSession.Wire wire, double lat, double lon, double altAmsl, double speedMs, boolean takeGuided) {
        return flyOut(wire, lat, lon, altAmsl, speedMs, takeGuided ? () -> true : () -> false);
    }

    /**
     * As above; takeGuided is asked again right before the reposition goes (F-118, the lab: decided before the pilot's
     * GPS RESCUE, sent after it, the way out took GUIDED back over the RTL - its tunnel takes up to 3 s to open).
     */
    static String flyOut(MavSession.Wire wire, double lat, double lon, double altAmsl, double speedMs,
                         java.util.function.BooleanSupplier takeGuided) {
        if (!(Math.abs(lat) <= 90 && Math.abs(lon) <= 180) || Double.isNaN(altAmsl)) return "no place"; // NaN too
        try (MavSession s = new MavSession(wire, false)) {
            if (!s.openTunnel(3000)) return "no heartbeat through the drone app";
            int r = s.commandInt(MAV_CMD_DO_REPOSITION, -1, takeGuided.getAsBoolean() ? CHANGE_TO_GUIDED : 0, (int) Math.round(lat * 1e7), (int) Math.round(lon * 1e7),
                    (float) altAmsl, FRAME_AMSL, 3000);
            if (r != 0) return r < 0 ? "ArduPilot didn't answer" : r == 2 ? "not in GUIDED" : "ArduPilot refused (" + r + ")";
            if (speedMs > 0) s.command(MAV_CMD_DO_CHANGE_SPEED, SPEED_GROUND, (float) speedMs, -1, 0, 0, 0, 0, 2000);
            // F-116 (2026-11-25, the lab on real ArduPilot): the descent to the exit's layer went at ArduPilot's own speed
            // (WPNAV_SPEED_DN 1.5 m/s unless Drone setup wrote the fleet's) - 15 m in 16 s. The fleet's, as its moves fly.
            s.command(MAV_CMD_DO_CHANGE_SPEED, SPEED_CLIMB, (float) de.droiddrone.common.group.FleetSpeeds.CLIMB_MS, -1, 0, 0, 0, 0, 2000);
            s.command(MAV_CMD_DO_CHANGE_SPEED, SPEED_DESCENT, (float) de.droiddrone.common.group.FleetSpeeds.DESCENT_MS, -1, 0, 0, 0, 0, 2000);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "stopped";
        } catch (Exception e) {
            return e.getMessage() == null ? e.toString() : e.getMessage();
        }
    }

    /**
     * F-114 (2026-11-25, the lab retest on real ArduPilot): DISCARD LEAD's new lead left GUIDED 1.2 s after the hand-over -
     * ArduPilot took the radio's mode switch (POS HOLD) as the pilot's sticks reached it - and its way out of the group
     * was refused ("not in GUIDED") until the safety net's 30 s. Its way out may take GUIDED back.
     * <p>
     * F-118 (2026-11-25, the lab and its model): not only for the switch's mode - a follower holding in its cell sits in
     * LOITER (its phone's follower rule), and such a new lead was never flown out (11 ways out denied). Now: unless the
     * pilot asked a mode since DISCARD LEAD (the mode switch, GPS RESCUE), and never over a failsafe's or a mission's
     * mode (RTL, SMART RTL, AUTO RTL, LAND, BRAKE, AUTO) or a mode not known yet.
     * @param pilotAsked the pilot asked a mode of the radio since DISCARD LEAD (RcSession.pilotAskedModeSince)
     * @param modeNow    the drone's mode, fresh telemetry (ArduModes; -1: not known)
     */
    static boolean takeGuidedBack(boolean pilotAsked, int modeNow) {
        if (pilotAsked || modeNow < 0) return false;
        return switch (modeNow) {
            case de.droiddrone.pc.ArduModes.GUIDED, de.droiddrone.pc.ArduModes.RTL, de.droiddrone.pc.ArduModes.SMART_RTL,
                 de.droiddrone.pc.ArduModes.AUTO_RTL, de.droiddrone.pc.ArduModes.LAND, de.droiddrone.pc.ArduModes.BRAKE,
                 de.droiddrone.pc.ArduModes.AUTO -> false;
            default -> true;
        };
    }

    /**
     * The point still stands: the drone is in GUIDED (mode known), or the command went out within SETTLE_MS (its mode
     * not reported yet). Gone when it left GUIDED - the pilot's switch, RTL, a failsafe.
     */
    static boolean stands(Point p, int arduMode, long now) {
        if (p == null) return false;
        if (now - p.sentAt() < SETTLE_MS) return true;
        return arduMode == de.droiddrone.pc.ArduModes.GUIDED;
    }

    /**
     * 2026-12-01 (Q-79, the pilot: "make it autolaunch if able then move to the guided point, if not marked as safe to
     * autolaunch tell the user that"): GUIDED POINT HERE for the drone flown here while it is on the ground - AUTOLAUNCH
     * first, then the point (FleetOps.launchToPoint). Not marked: these words after its name, nothing launched.
     */
    static final String NOT_MARKED = " not marked SAFE TO AUTOLAUNCH - not launched";
    /** Q-79: its AUTOLAUNCH not up and holding this long after the press: the point is dropped, and said. */
    static final long LAUNCH_WAIT_MS = 180_000;

    /** Q-79: what a GUIDED POINT waiting for its drone's AUTOLAUNCH does now. */
    enum LaunchStep { WAIT, SEND, NOT_LAUNCHED, TOO_LONG }

    /**
     * Q-79: up and holding (its launch says so, its report flying with nobody at its sticks): the point goes; its launch
     * over without it up (refused, cancelled, failed - or never started): not launched; else it waits LAUNCH_WAIT_MS.
     * @param launching its AUTOLAUNCH is on: waiting for its report, ordered, or under way
     * @param up        up and holding where AUTOLAUNCH took it
     * @param ageMs     since the press
     */
    static LaunchStep launchStep(boolean launching, boolean up, long ageMs) {
        if (up) return LaunchStep.SEND;
        if (!launching) return LaunchStep.NOT_LAUNCHED;
        return ageMs > LAUNCH_WAIT_MS ? LaunchStep.TOO_LONG : LaunchStep.WAIT;
    }

    /** The right-click's GUIDED POINT HERE for this drone, with the height kept (NaN: asked at the press): "...: B @ 40 M". */
    static String hereItem(String drone, double heightM) {
        if (isRover(drone)) return ROVER_ITEM + ": " + drone; // rover round 2: click-to-go, no height
        return ITEM + ": " + drone + (Double.isNaN(heightM) ? "" : " @ " + Math.round(heightM) + " M");
    }

    /**
     * G7 (review 2026-11-25): the menu named one drone and the click picked again - the point could go to another one,
     * or nowhere without a word. Now only to the drone named, while it is still the one a point can go to.
     * @param labelled the drone the menu named
     * @param now      the drone a point can go to now (null: none)
     * @param whyNot   why none can (null: not said)
     * @return null: send; else why not, for the log
     */
    static String refused(String labelled, String now, String whyNot) {
        if (labelled != null && labelled.equalsIgnoreCase(now)) return null;
        if (now != null) return labelled + " is no longer the drone it can go to (" + now + " is)";
        return labelled + " can't take it now" + (whyNot == null ? "" : " - " + whyNot);
    }

    /**
     * The point sent and accepted, and the link it went on: it stands while the drone is in GUIDED on that link. G4
     * (review 2026-11-25): GO LOOK and DISCARD LEAD's hold are DO_REPOSITIONs in GUIDED too, and a route's GO goes
     * elsewhere - the old point stood on: its marker stayed, and GUIDED HEIGHT sent the drone back to it. Anything else
     * this PC sends the drone to forgets it ({@link #otherSent}). Any thread.
     */
    static final class Kept {
        private Point point;
        private Object link;

        synchronized void sent(Point p, Object on) {
            point = p;
            link = on;
        }

        /** The point standing now on this link (the one flown here; null: none) - else forgotten. */
        synchronized Point now(Object on, int arduMode, long now) {
            if (point == null) return null;
            if (on == null || on != link || !stands(point, arduMode, now)) {
                point = null;
                link = null;
                return null;
            }
            return point;
        }

        /** G4: another place went to the drone on this link (GO LOOK, a hold, a route's GO): the point is not where it goes. */
        synchronized void otherSent(Object on) {
            if (on == null || on != link) return;
            point = null;
            link = null;
        }
    }
}
