package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Sandbox;
import de.droiddrone.bench.Ui;
import de.droiddrone.common.ArduLinkLossRule;
import de.droiddrone.common.UnattendedHold;
import de.droiddrone.pc.ArduModes;
import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.PossiblyFlying;
import de.droiddrone.pc.RcSession;
import de.droiddrone.pc.SendHome;
import de.droiddrone.pc.air.AirParams;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import java.awt.Component;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * T5 (2026-11-25, the test plan): link loss with the REAL phone app - until now tried only against made-up phones. The
 * lab's phones (the real phone app in emulators, ArduPilot SITL their flight controllers) behind the sealed app; the
 * link cut where a phone's 4G would go (LabForBench.cut / restore / pcGone / pcBack: the lab's relay drops every
 * datagram both ways, nothing closed), or ended by the pilot (STANDBY MODE, OUT OF ACTION, the app's X). Every step
 * checked where it happens - in ArduPilot (armed, mode, height) - and in the window (its header, its log, its map).
 * The style and the helpers of {@link LabFleetScenario} and {@link LabMoreScenario}. Needs the emulator and SITL; under
 * ~6 min a scene once the lab is up. {@code gradlew benchLab --tests "*LabLinkScenario.<name>*"}, BENCH_MODE quiet.
 */
@Tag("lab")
class LabLinkScenario {
    private LabForBench lab;
    /** P2 (2026-11-25): the pilot's hands and the eyes on ArduPilot, shared with the other lab scenes. */
    private final LabFlying fly = LabFlying.of(() -> lab);

    private AppRig.Plan withLab(String name, int phones, int fleetOnly) {
        // F-101: DISCARD LEAD and CALL RESERVE on the radio, as the pilot's TX16S has them
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(phones, fleetOnly, user.root().resolve("lab"));
                });
    }

    /**
     * The app started again as the same user (F-120), the lab still up from the first start - no second lab: its SITL
     * drones fly on through the restart. The fence the same as the first start's.
     */
    private static AppRig.Plan restartOf(String name, Sandbox user) {
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).sameUserAs(user);
    }

    // ------------------------------------------------------------------ what the rules say (the numbers checked)

    /** AP-5 (A3): LOITER as ArduPilot shows it - the phone's 1 s of silence, one heartbeat of ArduPilot's (1 s), a margin. */
    static final long BRAKE_SEEN_MS = ArduLinkLossRule.BRAKE_AFTER_MS + 2000;
    /** AP-5: the first cut ends this long after it began - well before the phone's 20 s to home (A4, HOME_AFTER_MS). */
    static final long SHORT_CUT_MS = 12_000;
    /** Q-2: watched this long after the pilot left - past the link-loss rule's 20 s: the hold of a drone left on purpose has none. */
    static final long HELD_MS = ArduLinkLossRule.HOME_AFTER_MS + 10_000;
    /**
     * AC-36 - AC-41: how long the PC is gone. The plan said 20 s - but 20 s of silence is the lead's own limit (AP-5,
     * AC-41: home by plain RTL), to the tenth of a second: a race the scene would lose now and then. 23 s is past it -
     * the lead goes home, as AC-41 says, and is seen to - and under the PC's 30 s before it moves the group off a lost
     * follower (AC-37, AirParams.lostWaitMs) or hands the lead on (FL-5, leadSilentMs), and far under the followers' own
     * 2 min hold (AC-37, FollowerBrain.holdMs): back, they carry on where they were.
     */
    static final long PC_GONE_MS = 23_000;

    /** Q-2's RTL 10 min after the pilot left is waited for only in a long run: BENCH_HOURS 0.2 (12 min) or more. */
    static boolean longRun() {
        try {
            return Double.parseDouble(System.getProperty("bench.hours", "0.1")) >= 0.2;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ the pilot's hands (the ones every lab scene has: LabFlying, P2)

    /** The radio before a flight: sticks at rest, ARM off, the mode switch up (POSHOLD), PREARM and GPS RESCUE off. */
    static void atRest(AppRig rig) {
        rig.radio.sticksAtRest();
        rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1);
    }

    /**
     * The pilot flies on with the mode switch (AP-5: the mode the phone set stays until then). F-215 (2026-11-26): a flick
     * - down to the middle a moment and up again - and POS HOLD by command; never the middle's STABILIZE on the way, which
     * this waited for before (MobileLima's flick went through ACRO into the ground). LabFlying.flickToPosHold.
     */
    private void modeSwitchBack(AppRig rig, Pilot pilot, int d) {
        LabFlying.flickToPosHold(rig, lab, pilot, d, () -> says(d));
        rig.film.remark("The mode switch flicked: POS HOLD, never the middle's STABILIZE on the way: " + says(d) + ".");
    }

    // ------------------------------------------------------------------ what ArduPilot says, for the film and the checks

    static String modeName(int m) {
        return m < 0 ? "no mode yet" : ArduModes.name(m, 2); // 2 = MAV_TYPE_QUADROTOR
    }

    /** One drone as ArduPilot says it: armed, its mode, its height over home, its speed. */
    private String says(int d) {
        return String.format(Locale.ROOT, "%s, %s, %.1f m over home, %.1f m/s", lab.armed(d) ? "armed" : "DISARMED", modeName(lab.mode(d)),
                lab.heightAboveHome(d), fly.speed(d));
    }

    /** Waits until the wall clock reaches at (ms). */
    private static void pauseUntil(long at) {
        for (long left = at - System.currentTimeMillis(); left > 0; left = at - System.currentTimeMillis()) Ui.pause(Math.min(500, left));
    }

    /** Waits for one line more with these words than there were (before: their count then). */
    private static void waitForMore(AppRig rig, Pilot pilot, String part, int before, long ms) {
        long[] lookedAt = {0};
        boolean[] seen = {false};
        pilot.until("the log line \"" + part + "\"", ms, () -> {
            long now = System.currentTimeMillis();
            if (now - lookedAt[0] >= 300) { // the log is read from its file: not every 50 ms
                lookedAt[0] = now;
                seen[0] = LabMoreScenario.logLines(rig, part).size() > before;
            }
            return seen[0];
        });
    }

    /** The last log line with these words ("-": none). */
    private static String last(AppRig rig, String part) {
        List<String> l = LabMoreScenario.logLines(rig, part);
        return l.isEmpty() ? "-" : l.get(l.size() - 1);
    }

    /** A log line with these words from line from on (a restarted app's own: its log goes on in the same file). */
    private static boolean loggedSince(AppRig rig, int from, String part) {
        List<String> l = rig.log();
        for (int i = Math.max(0, from); i < l.size(); i++) if (l.get(i).contains(part)) return true;
        return false;
    }

    /** Where in the log the first line with these words is (-1: none). */
    /** A log line's own time ("yyyy-MM-dd HH:mm:ss.SSS", its first 23 characters); "" when no line has the part. */
    private static String stampOf(List<String> log, String part) {
        for (String l : log) if (l.contains(part)) return l.length() >= 23 ? l.substring(0, 23) : "";
        return "";
    }

    private static int lineOf(List<String> log, String part) {
        for (int i = 0; i < log.size(); i++) if (log.get(i).contains(part)) return i;
        return -1;
    }

    /** A drone's line on the map window's map (BenchAccess.mapLine), "" when it draws none. */
    private static String mapLine(Component map, String name) {
        String s = Ui.edt(() -> BenchAccess.mapLine(map, name));
        return s == null ? "" : s;
    }

    /**
     * T5: ArduPilot's word on one drone, read twice a second on a thread of its own while the scene waits on the window
     * (or, over F-120's restart, while there is no window): every mode seen, whether it was ever disarmed, its height's
     * range over home and how far it drifted from where the watch began.
     */
    private final class Held implements AutoCloseable {
        private final int d;
        private final long from = System.currentTimeMillis();
        private final double[] at;
        private final Set<Integer> modes = java.util.Collections.synchronizedSet(new LinkedHashSet<>());
        private volatile boolean everDisarmed, on = true;
        private volatile double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY, drift;
        private long to;

        Held(int d) {
            this.d = d;
            at = lab.position(d);
            Thread t = new Thread(() -> {
                while (on) {
                    look();
                    Ui.pause(500);
                }
            }, "labLinkHeld");
            t.setDaemon(true);
            t.start();
        }

        private void look() {
            try {
                int m = lab.mode(d);
                if (m >= 0) modes.add(m);
                if (!lab.armed(d)) everDisarmed = true;
                double[] p = lab.position(d);
                if (p == null) return;
                low = Math.min(low, p[3]);
                high = Math.max(high, p[3]);
                if (at != null) drift = Math.max(drift, LabFleetScenario.dist(at[0], at[1], p[0], p[1]));
            } catch (RuntimeException e) {
                // the lab closing under the watch: the scene has ended
            }
        }

        /** Every mode seen is one of these. */
        boolean onlyIn(int... allowed) {
            synchronized (modes) {
                for (int m : modes) {
                    boolean ok = false;
                    for (int a : allowed) ok |= m == a;
                    if (!ok) return false;
                }
                return !modes.isEmpty();
            }
        }

        /** It was in a mode that brings it home or down (RTL, Smart RTL, Auto RTL, LAND). */
        boolean wentHome() {
            synchronized (modes) {
                for (int m : modes) if (ArduModes.isReturnOrLand(m)) return true;
                return false;
            }
        }

        double rangeM() {
            return high - low;
        }

        boolean armedThroughout() {
            return !everDisarmed;
        }

        double driftM() {
            return drift;
        }

        String says() {
            List<String> names = new ArrayList<>();
            synchronized (modes) {
                for (int m : modes) names.add(modeName(m));
            }
            long end = to > 0 ? to : System.currentTimeMillis();
            return String.format(Locale.ROOT, "%.0f s: modes %s, %s, %.1f - %.1f m over home, drifted %.1f m", (end - from) / 1000.0, names,
                    everDisarmed ? "DISARMED on the way" : "armed throughout", low, high, drift);
        }

        @Override
        public void close() {
            if (!on) return;
            on = false;
            look();
            to = System.currentTimeMillis();
        }
    }

    // ------------------------------------------------------------------ 1. AP-5: the pilot's drone, its link cut

    /**
     * AP-5 (A3, A4; FL-15), the pilot's own drone losing its link, with the real phone app's rule (ArduLinkLossRule,
     * carried out by ArduLinkLoss): flown by hand in POS HOLD, 40 m up, its link cut (LabForBench.cut). The phone brakes
     * it into LOITER after 1 s of the PC's silence (BRAKE_AFTER_MS; seen in ArduPilot within BRAKE_SEEN_MS, its heartbeat
     * once a second), the header says LINK LOST, the log "Link lost"; held where it braked. Back after 12 s (before the
     * 20 s to home): LINK READY, "Link back after ...", it stays in LOITER (the rule lets go, its mode stays), the sticks
     * were never given up - and the mode switch is obeyed at once (STABILIZE, POSHOLD). Cut again, past 20 s: LOITER at
     * 1 s, home at 20 s (HOME_AFTER_MS) by Smart RTL - a drone on its own (a lead with a group: plain RTL, AC-41, the
     * PC-gone scene's); back on its way home it keeps going until the pilot moves the mode switch. Home by GPS RESCUE.
     * One phone.
     */
    @Test
    void aCutLinkBrakesIntoLoiterBackTheSticksAreLiveCutPastTwentySecondsHome() throws Exception {
        try {
            withLab("lab-link-cut", 1, 0).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                int d = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, d, 40); // high enough for the Smart RTL's descent before the pilot takes it back
                rig.film.remark(name + " in the air: " + says(d) + ".");
                ui.shot(name + " in the air, POS HOLD");

                // 1. the link cut: braked into LOITER after 1 s of silence; the window says LINK LOST
                long cutAt = System.currentTimeMillis();
                lab.cut(d);
                LabFlying.untilSaying(rig, pilot, "LOITER: the phone's brake (AP-5)", 10_000, () -> lab.mode(d) == LabForBench.LOITER, () -> says(d));
                long braked = System.currentTimeMillis() - cutAt;
                rig.check(braked <= BRAKE_SEEN_MS, String.format(Locale.ROOT, "braked into LOITER %.1f s after the cut (the phone's %d s, one"
                        + " heartbeat of ArduPilot's)", braked / 1000.0, ArduLinkLossRule.BRAKE_AFTER_MS / 1000));
                Held held = new Held(d);
                ui.until("LINK LOST in the header", 15_000, () -> ui.has("LINK LOST"));
                ui.shot("the link cut: LINK LOST, " + name + " in LOITER");
                rig.check(rig.logged("Link lost"), "the window's log says the link is lost: " + LabMoreScenario.logLines(rig, "Link lost"));
                pauseUntil(cutAt + SHORT_CUT_MS);
                held.close();
                rig.film.remark("Through the cut: " + held.says() + ".");
                rig.check(held.onlyIn(LabForBench.LOITER) && held.armedThroughout() && held.rangeM() < 3 && held.driftM() < 5,
                        "held in LOITER where it braked, armed, until the link came back: " + held.says());

                // 2. back before 20 s: the window says so, the rule lets go (its LOITER stays), the mode switch is obeyed
                int backs = LabMoreScenario.logLines(rig, "Link back after").size();
                lab.restore(d);
                ui.until("LINK READY in the header again", 20_000, pilot::linkUp);
                waitForMore(rig, pilot, "Link back after", backs, 15_000);
                rig.film.remark("The window: \"" + last(rig, "Link back after") + "\" ArduPilot: " + says(d) + ".");
                ui.shot("the link back: LINK READY");
                rig.check(lab.armed(d) && lab.mode(d) == LabForBench.LOITER, "back, it stays in the rule's LOITER until the pilot moves the"
                        + " mode switch (AP-5): " + says(d));
                rig.check(!rig.logged("Link given up"), "the sticks were never given up (the PC sent them through the cut)");
                modeSwitchBack(rig, pilot, d);

                // 3. cut again, past 20 s: LOITER, then home by Smart RTL (on its own: not a lead)
                long cut2 = System.currentTimeMillis();
                lab.cut(d);
                LabFlying.untilSaying(rig, pilot, "LOITER again: the phone's brake", 10_000, () -> lab.mode(d) == LabForBench.LOITER, () -> says(d));
                long braked2 = System.currentTimeMillis() - cut2;
                rig.check(braked2 <= BRAKE_SEEN_MS, String.format(Locale.ROOT, "braked again %.1f s after the second cut", braked2 / 1000.0));
                LabFlying.untilSaying(rig, pilot, "home after 20 s without the PC (AP-5, A4)", ArduLinkLossRule.HOME_AFTER_MS + 20_000,
                        () -> ArduModes.isReturnOrLand(lab.mode(d)), () -> says(d));
                long home = System.currentTimeMillis() - cut2;
                int how = lab.mode(d);
                rig.film.remark(String.format(Locale.ROOT, "Home %.1f s after the cut: %s.", home / 1000.0, says(d)));
                rig.check(how == ArduModes.SMART_RTL, "a drone on its own goes home by Smart RTL (AP-5; plain RTL is a lead's): " + modeName(how));
                rig.check(home >= ArduLinkLossRule.HOME_AFTER_MS - 500 && home <= ArduLinkLossRule.HOME_AFTER_MS + 3000,
                        String.format(Locale.ROOT, "home %.1f s after the cut: the phone's %d s (HOME_AFTER_MS), one heartbeat", home / 1000.0,
                                ArduLinkLossRule.HOME_AFTER_MS / 1000));
                ui.shot("the link cut past 20 s: " + modeName(how));
                // back at once: Smart RTL retraces its climb at 2.5 m/s (WPNAV_SPEED_DN) - down to where it took off
                backs = LabMoreScenario.logLines(rig, "Link back after").size();
                lab.restore(d);
                ui.until("LINK READY in the header again", 20_000, pilot::linkUp);
                waitForMore(rig, pilot, "Link back after", backs, 15_000);
                rig.check(lab.armed(d) && ArduModes.isReturnOrLand(lab.mode(d)), "back on its way home, it keeps going until the pilot"
                        + " moves the mode switch (AP-5): " + says(d));
                ui.shot("the link back: still on its way home");
                modeSwitchBack(rig, pilot, d);
                rig.check(lab.heightAboveHome(d) > 5, "taken back in the air: " + says(d));
                fly.bringHome(rig, ui, pilot, d, () -> says(d));
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ 2. Q-2: left on purpose in the air

    /**
     * Q-2 (2026-11-25, the pilot: "LOITER until taken, home after 10 min or at low battery"; UnattendedHold), with the
     * real phone app: the pilot flies by hand in STABILIZE (the mode switch in the middle, a hands-on mode) and presses
     * STANDBY MODE; asked first (armed), answered Standby mode: the PC's clean Disconnect. The phone asks LOITER at once
     * (seen within 3 s), and holds it there - armed, its height, its place - past the link-loss rule's 20 s
     * (HELD_MS: this hold has no 20 s home); the map says UNATTENDED, not SENT HOME. The 10 min to its RTL
     * (UnattendedHold.HOME_AFTER_MS) has no test switch in the phone app: a long run (BENCH_HOURS 0.25) waits for it and
     * sees UNATTENDED - SENT HOME (RTL) and the landing; a short one takes it back instead: PILOT UAV, the ARM switch
     * off (the arm latch keeps it armed) - "taken over in the air", its LOITER kept though the switch says STABILIZE
     * (Q-4), until the mode switch moves (POSHOLD). Home by GPS RESCUE. One phone. (Another drone is picked only after
     * STANDBY MODE - the PHONE list is locked while connected, FLEET and the map say "STANDBY MODE first" - so this is
     * that way too.)
     */
    @Test
    void standbyInTheAirHoldsItUnattendedAndThePilotTakesItBack() throws Exception {
        try {
            withLab("lab-unattended", 1, 0).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                int d = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, d, 25);
                // hands on: STABILIZE, the throttle in the middle
                rig.radio.aux(2, 0);
                pilot.until("STABILIZE (the pilot's hands on the sticks)", 10_000, () -> lab.mode(d) == LabForBench.STABILIZE);
                rig.film.remark(name + " flown by hand: " + says(d) + ".");
                ui.shot(name + " in the air, STABILIZE");

                // STANDBY MODE in the air: asked first, answered Standby mode
                ui.front(rig.main());
                ui.click("STANDBY MODE");
                ui.until("STANDBY MODE asks first (the drone is armed)", 5000, () -> ui.window("Standby mode") != null);
                Window question = ui.window("Standby mode");
                rig.film.remark("The question: " + LabMoreScenario.saysIn(ui, question));
                ui.shot("STANDBY MODE in the air asks first");
                long leftAt = System.currentTimeMillis();
                ui.click(LabFleetScenario.inWindow(ui, question, "Standby mode"));
                ui.waitForControl("PILOT UAV", 20_000);
                rig.waitForLog("Disconnected. Its phone holds it", 10_000);
                rig.check(rig.logged("Standby mode while armed: confirmed."), "the log says STANDBY MODE was confirmed while armed");

                // its phone: LOITER at once, held there past the link-loss rule's 20 s
                LabFlying.untilSaying(rig, pilot, "LOITER: the phone's hold of a drone left in a hands-on mode (Q-2)", 10_000,
                        () -> lab.mode(d) == LabForBench.LOITER, () -> says(d));
                long loiter = System.currentTimeMillis() - leftAt;
                rig.check(loiter <= 3000, String.format(Locale.ROOT, "LOITER %.1f s after the pilot left (asked at once, one heartbeat)", loiter / 1000.0));
                Held held = new Held(d);
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                Component map = LabMoreScenario.bigMap(ui, mapWindow);
                ui.until("UNATTENDED on the map", 45_000, () -> mapLine(map, name).contains("UNATTENDED"));
                String line = mapLine(map, name);
                rig.film.remark("The map: " + name + " - " + line);
                rig.check(!line.contains("SENT HOME"), "UNATTENDED, not sent home yet: " + line);
                ui.shot(name + " UNATTENDED on the map");
                pauseUntil(leftAt + HELD_MS);
                held.close();
                rig.film.remark("Since the pilot left: " + held.says() + ".");
                rig.check(held.onlyIn(LabForBench.STABILIZE, LabForBench.LOITER) && held.armedThroughout() && held.rangeM() < 3 && held.driftM() < 5,
                        "held in LOITER, armed, where it was left, " + HELD_MS / 1000 + " s - past the link-loss rule's 20 s home: " + held.says());

                if (longRun()) {
                    // a long run: Q-2's RTL 10 min after the pilot left
                    Held stay = new Held(d);
                    long due = leftAt + UnattendedHold.HOME_AFTER_MS - System.currentTimeMillis();
                    LabFlying.untilSaying(rig, pilot, "RTL: sent home 10 min after the pilot left (Q-2)", due + 30_000,
                            () -> lab.mode(d) == LabForBench.RTL, () -> says(d));
                    stay.close();
                    long after = System.currentTimeMillis() - leftAt;
                    rig.film.remark(String.format(Locale.ROOT, "Sent home %.0f s after the pilot left; the hold till then: %s.", after / 1000.0, stay.says()));
                    rig.check(after >= UnattendedHold.HOME_AFTER_MS - 1000 && after <= UnattendedHold.HOME_AFTER_MS + 15_000,
                            String.format(Locale.ROOT, "RTL %.0f s after the pilot left (UnattendedHold.HOME_AFTER_MS: %d s)", after / 1000.0,
                                    UnattendedHold.HOME_AFTER_MS / 1000));
                    rig.check(stay.onlyIn(LabForBench.LOITER, LabForBench.RTL) && stay.armedThroughout(), "in LOITER all the 10 min: " + stay.says());
                    ui.front(mapWindow);
                    ui.until("UNATTENDED - SENT HOME (RTL) on the map", 45_000, () -> mapLine(map, name).contains("SENT HOME"));
                    rig.film.remark("The map: " + name + " - " + mapLine(map, name));
                    ui.shot(name + " sent home: the map says so");
                    LabFlying.untilSaying(rig, pilot, name + " home, landed, disarmed (RTL lands it)", 300_000, () -> !lab.armed(d), () -> says(d));
                    atRest(rig);
                    return;
                }
                // 2026-11-25 (T5): Q-2's RTL 10 min after the pilot left (UnattendedHold.HOME_AFTER_MS, no test switch in the
                // phone app) is left to a long run - BENCH_HOURS=0.25 waits for it above
                rig.film.remark("Q-2's RTL after " + UnattendedHold.HOME_AFTER_MS / 60_000 + " min is left to a long run (BENCH_HOURS=0.25).");

                // the pilot takes it back: PILOT UAV, the ARM switch off (the arm latch keeps it armed)
                rig.radio.aux(1, -1);
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                for (int i = 0; i < 10 && lab.armed(d); i++) Ui.pause(1000);
                rig.check(lab.armed(d), "PILOT UAV on the unattended drone, the ARM switch off: still armed");
                rig.check(rig.logged(RcSession.MODE_KEPT_LOG), "the window: taken over in the air,"
                        + " its mode kept");
                rig.check(lab.mode(d) == LabForBench.LOITER, "its LOITER kept, though the mode switch says STABILIZE (Q-4): " + says(d));
                ui.shot(name + " taken back: LOITER kept");
                LabFlying.sticksReachWhileModeKept(rig, lab, d, 0);
                rig.radio.aux(2, 1); // F-215: up, and stood there RcSession.MODE_SETTLE_MS - POS HOLD ends the kept mode
                pilot.until("POSHOLD: the mode switch moved up, its mode is the switch's again", 10_000, () -> lab.mode(d) == LabForBench.POSHOLD);
                rig.check(!mapLine(map, name).contains("UNATTENDED"), "flown again, the map no longer says UNATTENDED: " + mapLine(map, name));
                fly.bringHome(rig, ui, pilot, d, () -> says(d));
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ 3. Q-3: OUT OF ACTION in the air

    /**
     * Q-3 (2026-11-25, the pilot; SendHome): Mark OUT OF ACTION from the FLEET row of the drone the pilot flies, in the
     * air. Asked first, the question saying it is sent home (RTL); confirmed: RTL goes out and shows in ArduPilot within
     * SendHome.WAIT_MS (3 s) and a heartbeat; the log says sent home, then the link ended, then marked - within those
     * 3 s, on the RTL shown (not on the timeout). Still flying, it still counts as possibly flying (before Q-3 the mark
     * let go of that). The link ended (a clean Disconnect), its phone leaves a drone going home alone: RTL on, it lands
     * where it took off. The map says OUT OF ACTION; FLEET offers to clear it. One phone. (LOST DRONE's RTL-first goes
     * through the same SendHome; LOST DRONE itself is LabLostScenario's - 2026-11-26, Q-73: its copy of the drone's MGRS
     * goes through the app's clipboard door to the bench now, no longer to the PC's real clipboard.)
     */
    @Test
    void outOfActionFromFleetInTheAirSendsItHomeFirstThenMarksIt() throws Exception {
        try {
            withLab("lab-out-of-action", 1, 0).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                double[] home = lab.home(0);
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                int d = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, d, 25);
                rig.film.remark(name + " in the air: " + says(d) + ".");

                // the FLEET row's right-click: Mark OUT OF ACTION; asked first
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                ui.rightClickAt(LabMoreScenario.rowOf(ui, name), 100, 15);
                LabMoreScenario.pickFromMenu(ui, "Mark OUT OF ACTION");
                ui.until("the question (the drone is armed)", 5000, () -> ui.window("OUT OF ACTION while armed") != null);
                Window question = ui.window("OUT OF ACTION while armed");
                String asked = LabMoreScenario.saysIn(ui, question);
                rig.film.remark("The question: " + asked);
                rig.check(asked.contains("sent home (RTL)"), "the question says it is sent home first (Q-3): " + asked);
                ui.shot("Mark OUT OF ACTION in the air asks first");
                long confirmedAt = System.currentTimeMillis();
                ui.click(LabFleetScenario.inWindow(ui, question, "Mark " + name + " OUT OF ACTION"));

                // RTL first, within 3 s; then the link ended and the mark
                LabFlying.untilSaying(rig, pilot, "RTL in ArduPilot: sent home first (Q-3)", SendHome.WAIT_MS + 5000,
                        () -> lab.mode(d) == LabForBench.RTL, () -> says(d));
                long rtl = System.currentTimeMillis() - confirmedAt;
                rig.check(rtl <= SendHome.WAIT_MS + 1500, String.format(Locale.ROOT, "RTL in ArduPilot %.1f s after the confirm (SendHome.WAIT_MS"
                        + " %d s, one heartbeat)", rtl / 1000.0, SendHome.WAIT_MS / 1000));
                rig.waitForLog(name + ": OUT OF ACTION - marked by the pilot.", SendHome.WAIT_MS + 8000);
                long markedAfter = System.currentTimeMillis() - confirmedAt;
                rig.check(markedAfter <= SendHome.WAIT_MS + 2500, String.format(Locale.ROOT, "marked %.1f s after the confirm: once RTL showed,"
                        + " at most SendHome.WAIT_MS (%d s)", markedAfter / 1000.0, SendHome.WAIT_MS / 1000));
                List<String> log = rig.log();
                // 2026-11-25 (the lab): by each line's own time, not its place in the window's log - lines from two threads
                // reach it out of order (marked .591 came in before sent home .444 and the link's end .547)
                String sent = stampOf(log, "OUT OF ACTION: " + name + " sent home (RTL)."), ended = stampOf(log, "OUT OF ACTION: link to " + name + " ended."),
                        marked = stampOf(log, name + ": OUT OF ACTION - marked by the pilot.");
                rig.film.remark("The log: " + LabMoreScenario.logLines(rig, "OUT OF ACTION"));
                rig.check(!sent.isEmpty() && !ended.isEmpty() && !marked.isEmpty() && sent.compareTo(ended) <= 0 && ended.compareTo(marked) <= 0,
                        "the log in its order (by its times): sent home (RTL) " + sent + ", the link ended " + ended + ", marked " + marked);
                rig.check(!rig.logged("RTL not shown in"), "RTL showed in time: the link ended on it, not on the " + SendHome.WAIT_MS / 1000 + " s timeout");
                rig.check(PossiblyFlying.now(), "sent home and still flying, it still counts as possibly flying (Q-3): " + PossiblyFlying.reasonNow());
                ui.shot(name + " sent home and marked OUT OF ACTION");

                // the link ended: its phone leaves it going home
                Held held = new Held(d);
                Ui.pause(5000);
                held.close();
                rig.check(held.onlyIn(LabForBench.RTL) && held.armedThroughout(), "with the link ended, its phone lets it fly home (RTL): " + held.says());
                Component map = LabMoreScenario.bigMap(ui, mapWindow);
                ui.until("OUT OF ACTION on the map", 30_000, () -> mapLine(map, name).contains("OUT OF ACTION"));
                rig.film.remark("The map: " + name + " - " + mapLine(map, name));
                ui.front(mapWindow);
                List<String> menu = LabFleetScenario.menuOf(ui, LabMoreScenario.rowOf(ui, name));
                rig.check(menu.stream().anyMatch(m -> m.startsWith("Clear OUT OF ACTION")), "FLEET offers to clear the mark: " + menu);
                ui.shot(name + " OUT OF ACTION on the map, going home");

                LabFlying.untilSaying(rig, pilot, name + " home, landed, disarmed (RTL lands it)", 300_000, () -> !lab.armed(d), () -> says(d));
                double[] q = lab.position(d);
                double off = q == null ? Double.NaN : LabFleetScenario.dist(q[0], q[1], home[0], home[1]);
                rig.check(off < 20, String.format(Locale.ROOT, "landed where it took off: %.1f m off", off));
                atRest(rig);
                ui.shot(name + " home, OUT OF ACTION");
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ 4. F-120: the app closed in flight, started again

    /**
     * F-120 (2026-11-25): DRAUPNE Link closed while the pilot's drone flies - the window's X, "Close DRAUPNE Link while
     * armed?" answered Close DRAUPNE Link (AppRig.closeApp) - and started again as the same user (AppRig's sameUserAs, as
     * FleetScenario does it). The close ends the link cleanly (its Disconnect): the phone holds the drone as one its
     * pilot left (Q-2's UnattendedHold) - POS HOLD holds by itself and is left as it is - not the link-loss rule (AP-5:
     * Smart RTL at 20 s). Watched from the close until the pilot has it again, past 20 s: armed, never home or down,
     * its height kept. The restarted app sees it in the air: UNATTENDED on its map (its phone's word). PILOT UAV with the
     * ARM switch off: still armed, "taken over in the air", the mode switch obeyed. Home by GPS RESCUE. One phone.
     * <p>
     * The restart is in the same JVM: the app's statics outlive it. PossiblyFlying (the "may be flying" flag, memory
     * only) is cleared between the two, as a new process starts without it; what the restarted app knows of the drone
     * comes from its disk and its phone. Its "possibly flying" word after the restart is said in the film, not checked.
     */
    @Test
    void closedWhileFlyingTheDroneIsHeldAndAfterTheRestartThePilotTakesItBack() throws Exception {
        Sandbox[] user = {null};
        String[] flown = {null};
        int[] drone = {-1};
        long[] closedAt = {0};
        Held[] held = {null};
        try {
            AssertionError firstHalf = null;
            try {
                withLab("lab-closed-flying", 1, 0).run(rig -> {
                    Ui ui = rig.ui;
                    Pilot pilot = new Pilot(rig);
                    atRest(rig);
                    FleetScenario.openFleet(ui);
                    ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                    String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                    pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                    LabFleetScenario.choosePhone(ui, rig, name);
                    pilot.connect();
                    int d = fly.armByHand(rig, pilot);
                    fly.climb(rig, pilot, d, 25);
                    rig.film.remark(name + " in the air before the close: " + says(d) + ".");
                    ui.shot(name + " in the air, POS HOLD: the app is closed now");
                    user[0] = rig.sandbox;
                    flown[0] = name;
                    drone[0] = d;

                    // the window's X, the question answered: the app gone with the drone in the air
                    held[0] = new Held(d);
                    closedAt[0] = System.currentTimeMillis();
                    boolean gone = rig.closeApp();
                    rig.check(gone, "DRAUPNE Link closed with the drone in the air (Close DRAUPNE Link while armed? answered)");
                    rig.check(rig.logged("Close DRAUPNE Link while armed: confirmed."), "the log says the close was confirmed while armed");
                    rig.check(rig.logged("Disconnected. Its phone holds it"), "the log says its phone holds it");
                    rig.film.remark(String.format(Locale.ROOT, "Closed in %.1f s: %s. The app starts again now.",
                            (System.currentTimeMillis() - closedAt[0]) / 1000.0, says(d)));
                });
            } catch (AssertionError e) {
                firstHalf = e; // a check of the first half: the restart is still worth its run while the drone flies
            }
            if (user[0] == null) {
                if (firstHalf != null) throw firstHalf;
                return;
            }
            // a new process would start without the first one's "may be flying" word (memory only): the restart in this
            // JVM begins without it too
            PossiblyFlying.pc().resume();
            try {
                restartOf("lab-closed-flying-restart", user[0]).run(rig -> {
                    Ui ui = rig.ui;
                    Pilot pilot = new Pilot(rig);
                    int d = drone[0];
                    String name = flown[0];
                    int from = rig.log().size(); // the restarted app's own lines come after these (one log file a day)
                    rig.film.remark(String.format(Locale.ROOT, "Started again %.0f s after the close. %s: %s.",
                            (System.currentTimeMillis() - closedAt[0]) / 1000.0, name, says(d)));
                    // the radio as the pilot has it now: the throttle in the middle (a hold under the pilot's hands), ARM off,
                    // the mode switch up (POSHOLD)
                    rig.radio.sticks(0, 0, 0, 0);
                    rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1);
                    FleetScenario.openFleet(ui);
                    ui.until("the lab phone in FLEET after the restart", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                    Window mapWindow = LabMoreScenario.mapWindow(ui);
                    Component map = LabMoreScenario.bigMap(ui, mapWindow);
                    ui.until(name + " on the restarted app's map: in the air, UNATTENDED", 60_000, () -> mapLine(map, name).contains("UNATTENDED"));
                    rig.film.remark("The restarted app's map: " + name + " - " + mapLine(map, name) + ". Possibly flying: "
                            + (PossiblyFlying.now() ? PossiblyFlying.reasonNow() : "no") + ".");
                    ui.shot("after the restart: " + name + " UNATTENDED on the map");
                    Held h = held[0];
                    rig.film.remark("Since the close: " + h.says() + ".");
                    rig.check(h.armedThroughout() && !h.wentHome() && h.rangeM() < 5, "held through the close and the restart ("
                            + Math.round((System.currentTimeMillis() - closedAt[0]) / 1000.0) + " s, past AP-5's 20 s home): " + h.says());
                    rig.check(h.onlyIn(LabForBench.POSHOLD, LabForBench.LOITER, LabForBench.ALT_HOLD, ArduModes.BRAKE),
                            "only in modes that hold (POS HOLD left as it was, Q-2): " + h.says());

                    // the pilot takes it back
                    LabFleetScenario.choosePhone(ui, rig, name);
                    pilot.connect();
                    for (int i = 0; i < 10 && lab.armed(d); i++) Ui.pause(1000);
                    h.close();
                    rig.check(lab.armed(d), "PILOT UAV after the restart, the ARM switch off: still armed");
                    rig.check(loggedSince(rig, from, "Taken over in the air"), "the window: taken over in the air, its mode kept");
                    ui.shot(name + " taken back after the restart");
                    LabFlying.sticksReachWhileModeKept(rig, lab, d, 0);
                    modeSwitchBack(rig, pilot, d);
                    fly.bringHome(rig, ui, pilot, d, () -> says(d));
                });
            } catch (AssertionError e) {
                if (firstHalf != null) e.addSuppressed(firstHalf);
                throw e;
            }
            if (firstHalf != null) throw firstHalf;
        } finally {
            if (held[0] != null) held[0].close();
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ 5. AC-36 - AC-41: the PC gone, a group of two

    /** Where the group is as ArduPilot says it: the lead, each follower and its distance from the lead. */
    private String group(String a, int ia, String b, int ib, String c, int ic) {
        return String.format(Locale.ROOT, "%s (lead) %s. %s %s, %.0f m from the lead. %s %s, %.0f m from the lead.", a, says(ia), b, says(ib),
                fly.apart(ia, ib), c, says(ic), fly.apart(ia, ic));
    }

    /** A follower in the group as ArduPilot says it: armed, GUIDED (its target the PC's), standing within reach of the lead. */
    private boolean following(int lead, int f, double reach) {
        return lab.armed(f) && lab.mode(f) == LabForBench.GUIDED && fly.apart(lead, f) < reach && fly.speed(f) < 2;
    }

    /**
     * AC-36 - AC-41 (the PC gone; with AP-5 for the lead): the pilot flies the phone drone (the real phone app) and calls
     * two fleet-only drones up as reserves (marked SAFE TO AUTOLAUNCH, CALL RESERVE twice on the radio): a group of two
     * followers, GUIDED, standing round the lead. Then DRAUPNE Link gone for every drone at once (LabForBench.pcGone) for
     * PC_GONE_MS (23 s). Each brakes into LOITER within BRAKE_SEEN_MS - the lead by its phone's rule (AP-5), the
     * followers by theirs (AC-37: they can't tell a lost link from a lost PC); the header says LINK LOST, the log LINK
     * LOST for both followers. At 20 s the lead goes home by plain RTL, not Smart RTL (AC-41: the group trails on its
     * path); the followers hold their LOITER - 2 min before they would leave (AC-37). The PC back (pcBack): LINK BACK
     * for both, GUIDED again (back within their hold, they carry on where they were); the lead keeps going home until
     * the pilot moves the mode switch; then the group carries on: both standing round the lead again, 2 FOLLOWERS.
     * END - ALL HOLD, the lead home. One phone and two fleet-only drones (the followers' rule is the phone's FollowerBrain,
     * run by the lab's stand-in).
     */
    @Test
    void thePcGoneTheGroupHoldsTheLeadGoesHomeBackTheGroupCarriesOn() throws Exception {
        try {
            withLab("lab-pc-gone", 1, 2).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab's three drones in FLEET", 150_000, () -> LabMoreScenario.fleetRows(ui).size() >= 3);
                String r1 = lab.fleetOnlyName(0), r2 = lab.fleetOnlyName(1);
                int i1 = lab.fleetOnlyIndex(0), i2 = lab.fleetOnlyIndex(1);
                String lead = null;
                for (Component row : LabMoreScenario.fleetRows(ui)) {
                    String n = LabFleetScenario.nameOfRow(ui, row);
                    if (!n.equalsIgnoreCase(r1) && !n.equalsIgnoreCase(r2)) lead = n;
                }
                if (lead == null) throw new AssertionError("No phone drone among FLEET's rows (fleet-only: " + r1 + ", " + r2 + ")");
                String a = lead;
                pilot.until("ArduPilot's positions", 120_000, () -> lab.position(0) != null && lab.position(i1) != null && lab.position(i2) != null);
                rig.film.remark("The pilot flies " + a + " (the real phone app); " + r1 + " and " + r2 + " (fleet-only) are called up as its followers.");

                LabFleetScenario.choosePhone(ui, rig, a);
                pilot.connect();
                int ia = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, ia, 20);
                Supplier<String> where = () -> group(a, ia, r1, i1, r2, i2);

                // the group: both marked, CALL RESERVE twice on the radio, both up and in their places
                LabMoreScenario.markSafe(rig, ui, r1, false); // a fleet-only drone's stand-in doesn't answer the mark: the PC's own line
                LabMoreScenario.markSafe(rig, ui, r2, false);
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                LabMoreScenario.openGroupFlight(ui, mapWindow);
                ui.until("CALL RESERVE offered", 30_000, () -> {
                    AbstractButton b = LabMoreScenario.callButton(ui, mapWindow);
                    return b != null && b.isEnabled();
                });
                rig.radio.press(FleetSwitches.DEFAULT_CALL_RESERVE_AUX, 2);
                rig.waitForLog("CALL RESERVE x2", 10_000);
                LabFlying.untilSaying(rig, pilot, "both reserves armed in ArduPilot", 180_000, () -> lab.armed(i1) && lab.armed(i2), where);
                AirParams rules = AirParams.defaults();
                double reach = LabFlying.groupReach(rules, 2); // 2026-11-25 WEDGE: the hull across, not the cube's diagonal
                LabFlying.untilSaying(rig, pilot, "both in the group: GUIDED, standing within " + Math.round(reach) + " m of " + a, 240_000,
                        () -> following(ia, i1, reach) && following(ia, i2, reach), where);
                ui.until("GROUP FLIGHT: " + a + " leads two followers", 60_000, () -> ui.sees("2 FOLLOWER"));
                rig.film.remark("The group: " + where.get());
                ui.shot("the group of two, round the lead");

                // the PC gone: each brakes into LOITER
                int[] ids = {ia, i1, i2};
                long[] loiterAt = {-1, -1, -1};
                int gone = lab.pcGone();
                long goneAt = System.currentTimeMillis();
                rig.check(gone == 3, "the PC gone for all three drones: " + gone);
                LabFlying.untilSaying(rig, pilot, "all three in LOITER: the lead's brake (AP-5), the followers' hold (AC-37)", 10_000, () -> {
                    int in = 0;
                    for (int k = 0; k < ids.length; k++) {
                        if (loiterAt[k] < 0 && lab.mode(ids[k]) == LabForBench.LOITER) loiterAt[k] = System.currentTimeMillis();
                        if (loiterAt[k] >= 0) in++;
                    }
                    return in == ids.length;
                }, where);
                String[] names = {a + " (lead)", r1, r2};
                for (int k = 0; k < ids.length; k++) {
                    rig.check(loiterAt[k] - goneAt <= BRAKE_SEEN_MS, String.format(Locale.ROOT, "%s in LOITER %.1f s after the PC went", names[k],
                            (loiterAt[k] - goneAt) / 1000.0));
                }
                Held f1 = new Held(i1), f2 = new Held(i2);
                ui.until("LINK LOST in the header", 15_000, () -> ui.has("LINK LOST"));
                rig.waitForLog("LINK LOST " + r1, 15_000);
                rig.waitForLog("LINK LOST " + r2, 15_000);
                ui.shot("the PC gone: LINK LOST, all three in LOITER");

                // at 20 s the lead goes home by plain RTL (AC-41); the followers hold
                LabFlying.untilSaying(rig, pilot, "the lead home after 20 s without the PC (AP-5, AC-41)", ArduLinkLossRule.HOME_AFTER_MS + 10_000,
                        () -> ArduModes.isReturnOrLand(lab.mode(ia)), where);
                long leadHome = System.currentTimeMillis() - goneAt;
                int how = lab.mode(ia);
                rig.check(how == LabForBench.RTL, "the lead of a group goes home by plain RTL, not Smart RTL (AC-41): " + modeName(how));
                rig.check(leadHome >= ArduLinkLossRule.HOME_AFTER_MS - 500 && leadHome <= ArduLinkLossRule.HOME_AFTER_MS + 3000,
                        String.format(Locale.ROOT, "the lead home %.1f s after the PC went (HOME_AFTER_MS %d s)", leadHome / 1000.0,
                                ArduLinkLossRule.HOME_AFTER_MS / 1000));
                ui.shot("the PC gone 20 s: the lead on its way home, the followers holding");
                pauseUntil(goneAt + PC_GONE_MS);
                f1.close();
                f2.close();
                rig.film.remark("While the PC was gone: " + r1 + " " + f1.says() + "; " + r2 + " " + f2.says() + ".");
                for (Held f : new Held[]{f1, f2}) {
                    String who = f == f1 ? r1 : r2;
                    rig.check(f.onlyIn(LabForBench.GUIDED, LabForBench.LOITER) && f.armedThroughout() && f.rangeM() < 4 && f.driftM() < 8,
                            who + " held its LOITER the whole time (2 min before it would leave, AC-37): " + f.says());
                }

                // the PC back: LINK BACK, the followers GUIDED again; the lead keeps going home until the pilot takes it
                int backs = LabMoreScenario.logLines(rig, "Link back after").size();
                lab.pcBack();
                long backAt = System.currentTimeMillis();
                LabFlying.untilSaying(rig, pilot, "both followers GUIDED again (back within their hold: they carry on)", 20_000,
                        () -> lab.mode(i1) == LabForBench.GUIDED && lab.mode(i2) == LabForBench.GUIDED, where);
                rig.film.remark(String.format(Locale.ROOT, "Following again %.1f s after the PC came back.", (System.currentTimeMillis() - backAt) / 1000.0));
                rig.waitForLog("LINK BACK " + r1, 20_000);
                rig.waitForLog("LINK BACK " + r2, 20_000);
                rig.check(LabMoreScenario.logLines(rig, "ON ITS WAY HOME").isEmpty(), "no follower left for home: "
                        + LabMoreScenario.logLines(rig, "ON ITS WAY HOME"));
                ui.until("LINK READY in the header again", 20_000, pilot::linkUp);
                waitForMore(rig, pilot, "Link back after", backs, 15_000);
                rig.check(lab.armed(ia) && ArduModes.isReturnOrLand(lab.mode(ia)), "the lead, back on its way home, keeps going until the pilot"
                        + " moves the mode switch (AP-5): " + says(ia));
                ui.shot("the PC back: the followers follow, the lead on its way home");
                modeSwitchBack(rig, pilot, ia);

                // the group carries on round the lead
                LabFlying.untilSaying(rig, pilot, "both standing round the lead again", 120_000, () -> following(ia, i1, reach) && following(ia, i2, reach), where);
                rig.check(ui.sees("2 FOLLOWER"), "GROUP FLIGHT: still two followers");
                rig.check(lab.armedCount() == 3, "all three in the air: " + lab.armedCount());
                ui.shot("the group carries on");

                // END - ALL HOLD; the lead home
                if (ui.has("END - ALL HOLD")) ui.click(LabFleetScenario.inWindow(ui, mapWindow, "END - ALL HOLD"));
                Ui.pause(5000);
                rig.check(lab.armed(i1) && lab.armed(i2), "both followers hold in the air after END - ALL HOLD");
                fly.bringHome(rig, ui, pilot, ia, () -> says(ia));
            });
        } finally {
            if (lab != null) lab.close();
        }
    }
}
