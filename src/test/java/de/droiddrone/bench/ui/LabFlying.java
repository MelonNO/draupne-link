package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.sitl.LabForBench;
import de.droiddrone.pc.sitl.WedgeLab;

import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * P2 (2026-11-25, SITL flights pressing the buttons): the pilot's hands on the radio and the scene's eyes on ArduPilot
 * in a SITL lab scene - arming by hand, the climb, home by GPS RESCUE, where a drone is and how fast - lifted out of
 * LabMoreScenario, LabLinkScenario and LabWedgeScenario, each of which had a copy of its own. Over a lab the scene
 * starts in its plan's before: asked for anew at each call ({@link #of}, {@link #ofWedge}).
 */
final class LabFlying {
    /** What ArduPilot says of the lab's drones (LabForBench's and WedgeLab's own readers). */
    interface Lab {
        int size();

        boolean armed(int i);

        int mode(int i);

        /** {lat, lon, height above sea level, height above home, climb, east m/s, north m/s}, or null. */
        double[] position(int i);

        double heightAboveHome(int i);

        double groundAmsl(double lat, double lon);

        /** 2026-12-01 (lab): what the lab knows is wrong with itself (two phones on one FC port ...); empty: nothing. */
        default List<String> faults() {
            return List.of();
        }
    }

    private final Supplier<Lab> lab;

    private LabFlying(Supplier<Lab> lab) {
        this.lab = lab;
    }

    /** Over the scene's LabForBench (null until its plan's before has started it). */
    static LabFlying of(Supplier<LabForBench> lab) {
        return new LabFlying(() -> {
            LabForBench l = lab.get();
            return l == null ? null : new Lab() {
                public int size() {
                    return l.size();
                }

                public boolean armed(int i) {
                    return l.armed(i);
                }

                public int mode(int i) {
                    return l.mode(i);
                }

                public double[] position(int i) {
                    return l.position(i);
                }

                public double heightAboveHome(int i) {
                    return l.heightAboveHome(i);
                }

                public double groundAmsl(double lat, double lon) {
                    return l.groundAmsl(lat, lon);
                }

                public List<String> faults() { // 2026-12-01 (lab): said where a scene stops for want of its FC
                    return l.faults();
                }
            };
        });
    }

    /** Over the scene's WedgeLab. */
    static LabFlying ofWedge(Supplier<WedgeLab> lab) {
        return new LabFlying(() -> {
            WedgeLab l = lab.get();
            return l == null ? null : new Lab() {
                public int size() {
                    return l.size();
                }

                public boolean armed(int i) {
                    return l.armed(i);
                }

                public int mode(int i) {
                    return l.mode(i);
                }

                public double[] position(int i) {
                    return l.position(i);
                }

                public double heightAboveHome(int i) {
                    return l.heightAboveHome(i);
                }

                public double groundAmsl(double lat, double lon) {
                    return l.groundAmsl(lat, lon);
                }

                public List<String> faults() { // 2026-12-01 (lab): as LabForBench's
                    return l.faults();
                }
            };
        });
    }

    private Lab lab() {
        Lab l = lab.get();
        if (l == null) throw new IllegalStateException("No lab: it is started in the plan's before");
        return l;
    }

    // ------------------------------------------------------------------ the pilot's hands

    /** Index of a drone ArduPilot says is armed and wasn't in before; -1: none. */
    private int armedSince(boolean[] before) {
        Lab l = lab();
        for (int i = 0; i < l.size(); i++) if (l.armed(i) && !before[i]) return i;
        return -1;
    }

    /**
     * The drone this PC flies armed by hand: throttle down, PREARM, ARM - and, as a pilot does when it doesn't arm (ARM on
     * before the sticks were live is held: F-082), ARM off a moment and on again. Its index in the lab.
     */
    int armByHand(AppRig rig, Pilot pilot) {
        untilFcHeard(rig); // 2026-12-01 (lab): a phone that never heard its FC fails as that, not as "not armed"
        Lab l = lab();
        boolean[] before = new boolean[l.size()];
        for (int i = 0; i < before.length; i++) before[i] = l.armed(i);
        rig.radio.sticks(0, 0, 0, -1);
        rig.radio.aux(3, 1); // PREARM
        Ui.pause(1500);
        rig.radio.aux(1, 1); // ARM, the throttle down
        for (int attempt = 0; attempt < 3 && armedSince(before) < 0; attempt++) {
            long end = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < end && armedSince(before) < 0) Ui.pause(100);
            if (armedSince(before) >= 0) break;
            rig.film.remark("Not armed yet: ARM off and on again (" + (attempt + 1) + ")");
            rig.radio.aux(1, -1);
            Ui.pause(1500);
            rig.radio.aux(1, 1);
        }
        pilot.until("ArduPilot armed (PREARM, ARM, throttle down)", 20_000, () -> armedSince(before) >= 0);
        return armedSince(before);
    }

    /**
     * 2026-12-01 (lab): how long armByHand waits for the window to hear the flown drone's flight controller before it
     * arms. Its phone reads the FC's parameters first (about 5 s) before the FC's word reaches the window.
     */
    static final long FC_HEARD_MS = 45_000;

    /**
     * 2026-12-01 (lab): the window has the flown drone's FC's word through its phone - DISARMED, no older than 2 s, as its
     * OSD shows it - before the pilot arms, as a pilot waits for the OSD; else the scene stops with "FC never heard" and
     * the lab's own faults. fin-lab: four scenes sent PREARM and ARM for 36 s to a phone that never got a byte from its FC
     * (two phones on one FC port) and failed as "Timed out ... waiting for ArduPilot armed".
     */
    private void untilFcHeard(AppRig rig) {
        long from = System.currentTimeMillis(), end = from + FC_HEARD_MS;
        while (!Ui.edt(() -> de.droiddrone.pc.gui.BenchAccess.flownSaysDisarmed(rig.main()))) {
            if (System.currentTimeMillis() > end) {
                List<String> faults;
                try {
                    faults = lab().faults();
                } catch (RuntimeException e) {
                    faults = List.of();
                }
                String why = "FC never heard: in " + FC_HEARD_MS / 1000 + " s the window had no word from the flown drone's flight"
                        + " controller through its phone (no DISARMED on its OSD), so it was not armed"
                        + (faults.isEmpty() ? "" : ". The lab: " + String.join("; ", faults));
                rig.ui.shot("FC NEVER HEARD after " + FC_HEARD_MS / 1000 + " s");
                throw new AssertionError(why);
            }
            Ui.pause(100);
        }
        long took = System.currentTimeMillis() - from;
        if (took > 2000) rig.film.remark(String.format(java.util.Locale.ROOT, "The flown drone's FC heard (DISARMED on its OSD) %.1f s after the arming began.", took / 1000.0));
    }

    /** Up in POS HOLD with the throttle over the middle, then the throttle in the middle: it holds there. */
    void climb(AppRig rig, Pilot pilot, int d, double metres) {
        climb(rig, pilot, d, metres, "the drone");
    }

    /** {@link #climb}, the film naming it so ("the lead"). At least a minute; 2 s a metre for a high climb. */
    void climb(AppRig rig, Pilot pilot, int d, double metres, String who) {
        rig.radio.sticks(0, 0, 0, 0.6);
        pilot.until(who + " up past " + Math.round(metres) + " m", Math.max(60_000, (long) (metres * 2000)), () -> lab().heightAboveHome(d) > metres);
        rig.radio.sticks(0, 0, 0, 0);
        Ui.pause(3000);
    }

    /** GPS RESCUE (RTL) until ArduPilot has landed and disarmed it; the switches back; STANDBY MODE. */
    void bringHome(AppRig rig, Ui ui, Pilot pilot, int d) {
        bringHome(rig, ui, pilot, d, null);
    }

    /** {@link #bringHome}, the film saying where (every 10 s and at the end) while it comes home; where null: nothing said. */
    void bringHome(AppRig rig, Ui ui, Pilot pilot, int d, Supplier<String> where) {
        rig.radio.sticks(0, 0, 0, 0);
        rig.radio.aux(4, 1);
        pilot.until("RTL on GPS RESCUE", 15_000, () -> lab().mode(d) == LabForBench.RTL);
        if (where == null) pilot.until("the drone home, landed and disarmed (RTL lands it)", 300_000, () -> !lab().armed(d));
        else untilSaying(rig, pilot, "the drone home, landed and disarmed (RTL lands it)", 300_000, () -> !lab().armed(d), where);
        rig.radio.aux(1, -1);
        Ui.pause(500);
        rig.radio.aux(4, -1).aux(3, -1);
        rig.radio.sticksAtRest();
        ui.shot("home, landed, disarmed");
        // 2026-11-26 (lab-0415b, lab-dispatch-cancel-ok: "Timed out ... waiting for PILOT UAV", STANDBY's question open):
        // ArduPilot had disarmed, but its phone applied its FC port settings (held while armed, since PILOT UAV) just then
        // and its FC link started again - the window heard nothing of the disarm for 6 s, its last word ARMED, and
        // STANDBY MODE asked "while armed" rightly (lab-0300: the word got out first). A pilot presses STANDBY MODE once
        // the OSD says DISARMED: waited for here, 15 s at most
        long from = System.currentTimeMillis(), by = from + 15_000;
        boolean told;
        while (!(told = Ui.edt(() -> de.droiddrone.pc.gui.BenchAccess.flownSaysDisarmed(rig.main()))) && System.currentTimeMillis() < by) Ui.pause(200);
        double took = (System.currentTimeMillis() - from) / 1000.0;
        if (took > 2) rig.film.remark(String.format(java.util.Locale.ROOT, "The window had the disarm %.1f s after ArduPilot (its phone's FC link restarting).", took));
        rig.check(told, String.format(java.util.Locale.ROOT, "the window knows the drone disarmed within 15 s of ArduPilot (%.1f s)", took));
        ui.front(rig.main());
        pilot.standby(true);
    }

    // ------------------------------------------------------------------ what ArduPilot says

    /** Metres (flat) from drone d to a place, NaN without its position. */
    double distTo(int d, double lat, double lon) {
        double[] q = lab().position(d);
        return q == null ? Double.NaN : LabFleetScenario.dist(q[0], q[1], lat, lon);
    }

    /** Its ground speed (m/s), NaN without a position. */
    double speed(int d) {
        double[] q = lab().position(d);
        return q == null ? Double.NaN : Math.hypot(q[5], q[6]);
    }

    /** Its height over the lab's ground right under it (m), NaN without a position. */
    double clearance(int d) {
        double[] q = lab().position(d);
        return q == null ? Double.NaN : q[2] - lab().groundAmsl(q[0], q[1]);
    }

    /** Metres between two drones (flat), NaN without both positions. */
    double apart(int i, int j) {
        double[] p = lab().position(i), q = lab().position(j);
        return p == null || q == null ? Double.NaN : LabFleetScenario.dist(p[0], p[1], q[0], q[1]);
    }

    /** pilot.until - and every 10 s, and at its end however it ends, the film says where the drones are. */
    static void untilSaying(AppRig rig, Pilot pilot, String what, long ms, BooleanSupplier ok, Supplier<String> where) {
        long[] next = {System.currentTimeMillis() + 10_000};
        try {
            pilot.until(what, ms, () -> {
                if (System.currentTimeMillis() >= next[0]) {
                    next[0] += 10_000;
                    rig.film.remark(where.get());
                }
                return ok.getAsBoolean();
            });
        } finally {
            rig.film.remark("At the end of \"" + what + "\": " + where.get());
        }
    }

    /**
     * How far (flat) a follower may stand from its lead once the group has closed on it: the leash from the group's edge,
     * the group across - the wedge's hull round this many places (Wedge.hull, 2026-11-25 WEDGE; before, the cube's
     * diagonal) - and 10 m.
     */
    /**
     * F-191 (2026-11-26): the sticks reach ArduPilot while its mode is kept after a take-over in the air - the roll stick a
     * little right shows on its RC_CHANNELS 1 within 3 s, then centred again (throttle as given). Before the phone's fix no
     * override frame left the phone while the mode channel said "kept" (0xFFFF): RCIN stood still, and the "mode kept"
     * checks passed all the same.
     */
    static void sticksReachWhileModeKept(AppRig rig, LabForBench lab, int i, double throttle) {
        rig.radio.sticks(0.3, 0, 0, throttle);
        int[] in = null;
        boolean moved = false;
        long by = System.currentTimeMillis() + 3000;
        while (!moved && System.currentTimeMillis() < by) {
            in = lab.rcIn(i);
            moved = in != null && in.length > 0 && in[0] > 1580;
            if (!moved) Ui.pause(200);
        }
        rig.radio.sticks(0, 0, 0, throttle);
        rig.check(moved, "the sticks reach ArduPilot while its mode is kept (F-191): roll 30 % right, its RC_CHANNELS "
                + Arrays.toString(in));
    }

    /** F-215: the flick's time down in the middle - well under RcSession.MODE_SETTLE_MS, as a pilot's hand does it. */
    static final long FLICK_MS = 250;

    /**
     * F-215 (2026-11-26, the SITL lab: MobileLima's flick through ACRO, 24.5 m/s into the ground): the pilot takes a drone
     * back with a flick of the mode switch - from up (POS HOLD) to the middle for a moment and up again - after a take-over's
     * kept mode, after its phone's LOITER, on its way home. The PC lets no position the switch passes reach ArduPilot
     * (RcSession.MODE_SETTLE_MS) and sends POS HOLD by command where the channel can't say it. The scene's eyes on
     * ArduPilot all the way and a second on: never STABILIZE or ACRO, and its mode channel (RC_CHANNELS 6, FLTMODE_CH: the
     * lab's AUX2) never below POS HOLD's band - the rule the dataflash check (manual_mode_check.py) applies after the run.
     */
    static void flickToPosHold(AppRig rig, LabForBench lab, Pilot pilot, int d, Supplier<String> says) {
        int[] lowest = {Integer.MAX_VALUE};
        boolean[] manual = {false};
        Runnable look = () -> {
            int m = lab.mode(d);
            if (m == LabForBench.STABILIZE || m == LabForBench.ACRO) manual[0] = true;
            int[] in = lab.rcIn(d);
            if (in != null && in.length >= 6 && in[5] > 0) lowest[0] = Math.min(lowest[0], in[5]);
        };
        rig.radio.sticks(0, 0, 0, 0);
        rig.radio.aux(2, 0);
        for (long up = System.currentTimeMillis() + FLICK_MS; System.currentTimeMillis() < up; ) Ui.pause(10);
        rig.radio.aux(2, 1);
        pilot.until("POSHOLD (the mode switch flicked: by command, never the middle)", 10_000, () -> {
            look.run();
            return lab.mode(d) == LabForBench.POSHOLD;
        });
        for (long end = System.currentTimeMillis() + 1000; System.currentTimeMillis() < end; ) {
            look.run();
            Ui.pause(50);
        }
        rig.check(!manual[0], "never STABILIZE or ACRO on the mode switch's flick (F-215): " + says.get());
        rig.check(lowest[0] >= 1750, "its mode channel never below POS HOLD's band on the flick (F-215): lowest "
                + (lowest[0] == Integer.MAX_VALUE ? "not read" : lowest[0]));
    }

    static double groupReach(de.droiddrone.pc.air.AirParams rules, int followers) {
        List<de.droiddrone.pc.air.V2> hull = new de.droiddrone.pc.air.Wedge(rules).hull(followers);
        double across = 0;
        for (de.droiddrone.pc.air.V2 a : hull) for (de.droiddrone.pc.air.V2 b : hull) across = Math.max(across, a.dist(b));
        return rules.leashM() + across + 10;
    }
}
