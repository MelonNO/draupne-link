/*
 *  This file is part of DRAUPNE Flight, based on DroidDrone.
 *
 *  DroidDrone is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  DroidDrone is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with DroidDrone.  If not, see <https://www.gnu.org/licenses/>.
 */

package de.droiddrone.flight;

import static de.droiddrone.common.Logcat.log;

import de.droiddrone.common.ArduLinkLossRule;

/**
 * DRAUPNE Flight (fleet PRD AP-5): the phone carries out {@link ArduLinkLossRule} for an ArduPilot drone - ten times a
 * second on a thread of its own, never on the stick path. While the rule is in charge the flight controller is fed
 * the pilot's last frame with the four sticks centred (throttle at mid: LOITER and ALT_HOLD hold the height there)
 * and every other channel as the pilot left it - the mode and ARM switches don't move, and ArduPilot's own RC
 * override timeout never runs out into a radio failsafe meanwhile. Betaflight drones are not touched (their own
 * failsafe as before).
 */
final class ArduLinkLoss {
    static final long TICK_MS = 100;
    static final short CENTRE = 1500;

    private final ArduLinkLossRule rule = new ArduLinkLossRule();
    /** 2026-11-24: the pilot left on purpose (the PC's clean Disconnect) - the drone left to what it does, no return. */
    private final de.droiddrone.common.UnattendedHold unattended = new de.droiddrone.common.UnattendedHold();
    /** A clean Disconnect came / a pilot's new session started (the receive thread sets them, the rule's thread takes them). */
    private volatile boolean leftSaid, backSaid;
    /** Q-2: the hold's word for the PCs' map (FleetProtocol.Flight's flags), set by the rule's thread at each tick. */
    private volatile int unattendedFlags;
    private final java.util.function.Supplier<Udp> udp;
    private volatile boolean lead;
    private volatile boolean stop;

    /** @param udp the service's Udp now (it is replaced when the link's settings change; one rule for the app) */
    ArduLinkLoss(java.util.function.Supplier<Udp> udp) {
        this.udp = udp;
    }

    /** This drone leads a follower group (the PC says so): RTL, not Smart RTL, after 20 s (AC-41). */
    void setLead(boolean lead) {
        this.lead = lead;
    }

    /** Q-2: UNATTENDED (and SENT_HOME) while the pilot's drone is left on purpose; 0 otherwise. */
    int unattendedFlags() {
        return unattendedFlags;
    }

    /** The rule runs, or the pilot left on purpose: either way the phone stays the FC's ground station (heartbeats). */
    boolean running() {
        return rule.running() || unattended.on();
    }

    /** The PC's clean Disconnect (the receive thread): its pilot leaves on purpose - taken at the next tick. */
    void pilotLeft() {
        leftSaid = true;
    }

    /** A pilot's new session started (the receive thread): attended again - also within the 4 s the old one counts up. */
    void pilotBack() {
        backSaid = true;
    }

    void start() {
        Thread t = new Thread(this::run, "arduLinkLoss");
        t.setDaemon(true);
        t.start();
    }

    void close() {
        stop = true;
    }

    private void run() {
        while (!stop) {
            try {
                Thread.sleep(TICK_MS);
                tick();
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                log("ArduPilot link-loss rule error: " + e);
            }
        }
    }

    private void tick() {
        Udp u = udp.get();
        if (u == null) return;
        Mavlink mavlink = u.mavlinkOfRule();
        if (mavlink == null || !mavlink.isArduPilot()) {
            unattendedFlags = 0;
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        mavlink.tick100(now); // fleet RT-8: a route's upload under way (this is the phone's 10 Hz ArduPilot thread)
        // fleet FD-1: the fleet role (reports to the commander, a follower's own rules); a follower's link loss is its own
        boolean inSession = u.inSession();
        // Q-29 (2026-11-25): a DISBAND let the follower go - taken once here. Q-63 (2026-11-25): a reserve on its way let
        // go too (DISBAND, its call given up): its launch's rules stand aside from this tick. Not while still a follower
        // (the DISBAND half done on the receive thread): taken at the next tick, not lost to the follower's return below
        boolean letGo = !Udp.fleet.isFollower() && Udp.fleet.takeLetGo();
        if (unattended.on() && (Udp.fleet.isFollower() || Udp.fleet.launch.underWay())) { // the fleet's own rules now
            unattended.clear();
            unattendedFlags = 0;
        }
        if (inSession) Udp.fleet.pilotWas(u.pilotAddress(), now);
        Udp.fleet.tick(u, mavlink, now, inSession);
        if (!inSession && Udp.fleet.isFollower()) return; // its own rules: also a reserve the group has taken (AC-37)
        if (!inSession && Udp.fleet.launch.underWay()) {
            // a reserve's launch: the climb is the phone's own (AL-14); on its way to the group the commander's silence is a
            // follower's link loss (AC-37): LOITER, home by RTL after 2 min (LaunchSequence.linkLossApplies; LOITER after 12 s: TRACK comes every 5 s).
            // Let go on its way (Q-63): no longer under way - the hold below
            boolean applies = de.droiddrone.common.launch.LaunchSequence.launchRuleApplies(Udp.fleet.launch.state(), Udp.fleet.isFollower());
            act(launchRule.tick(now, applies ? Udp.fleet.commanderHeardAt() : now, mavlink.armedNow(now), mavlink.customModeNow(),
                    mavlink.gnssOk(), true), launchRule, mavlink, u, " (reserve on its way)");
            return;
        }
        if (Udp.fleet.isFollower() && !inSession) return; // its own rules
        // 2026-11-24: the pilot left on purpose (DISCONNECT, STANDBY while armed): no brake - an AUTO route flies on, a
        // hold holds; hands-on modes are asked LOITER until taken (Q-2, 2026-11-25), home by RTL after 10 min or at the
        // low battery warning. A link lost without a word keeps the rule below.
        boolean armed = mavlink.armedNow(now);
        if (leftSaid) {
            leftSaid = false;
            unattended.pilotLeft(armed, now);
            if (unattended.on()) log("The pilot left on purpose: the drone keeps on, home by RTL in 10 min or at low battery");
        }
        // Q-29 (2026-11-25, the pilot: "Q-2's hold: LOITER until taken, home after 10 min or at low battery"): a follower
        // let go by the group is held as one its pilot left - before, the rule below: LOITER, then Smart RTL at 20 s.
        // Q-63 (2026-11-25, the pilot: "Q-29's hold for them too"): so is a reserve let go on its way - before, the
        // launch's rule above. A pilot's session takes it over as before (its own, or the hand-over's)
        if (letGo && !inSession) {
            unattended.groupLetGo(armed, now);
            if (unattended.on()) log("Let go by the group: LOITER until taken, home by RTL in 10 min or at low battery");
        }
        if (backSaid) {
            backSaid = false;
            if (unattended.on()) log("A pilot is back: the drone is attended again");
            unattended.pilotBack();
        }
        if (unattended.on()) {
            int mode = unattended.tick(now, armed, mavlink.customModeNow(), mavlink.gnssOk(), inSession, mavlink.batteryLowNow());
            if (mode != de.droiddrone.common.UnattendedHold.NONE) {
                log((unattended.fromGroup() ? "Let go by the group: " : "The pilot left on purpose: ")
                        + (mode == ArduLinkLossRule.MODE_RTL ? "RTL - sent home"
                        : (mode == ArduLinkLossRule.MODE_LOITER ? "LOITER" : "ALT_HOLD") + " where it is"));
                mavlink.setMode(mode);
            }
            unattendedFlags = unattended.on() ? de.droiddrone.common.FleetProtocol.Flight.UNATTENDED
                    | (unattended.home() ? de.droiddrone.common.FleetProtocol.Flight.SENT_HOME : 0) : 0;
            if (unattended.on()) {
                holdSticks(mavlink, u);
                return;
            }
            log("The pilot's drone is attended again (" + (inSession ? "a session" : "disarmed") + ")");
        }
        unattendedFlags = 0;
        // 2026-11-25 (test day, AG-PHONE): silent since the session's last packet or the group's letting go (heardAt)
        act(rule.tick(now, ArduLinkLossRule.heardAt(u.pcHeardAt(), Udp.fleet.leftGroupAt()), armed, mavlink.customModeNow(), mavlink.gnssOk(), lead), rule, mavlink, u,
                lead ? " (lead)" : "");
    }

    /** A reserve on its way to the group: its commander's silence (AC-37), home after 2 min. */
    private final ArduLinkLossRule launchRule = new ArduLinkLossRule(
            de.droiddrone.common.launch.LaunchSequence.LOST_BRAKE_AFTER_MS, de.droiddrone.common.launch.LaunchSequence.LOST_HOME_AFTER_MS);

    private void act(int action, ArduLinkLossRule rule, Mavlink mavlink, Udp u, String who) {
        if (action != ArduLinkLossRule.NONE) {
            log("The PC is silent: " + ArduLinkLossRule.name(action) + who);
            mavlink.setMode(ArduLinkLossRule.modeFor(action));
        }
        if (rule.running()) holdSticks(mavlink, u);
    }

    /** The pilot's last frame with the four sticks centred (switches as left): LOITER / ALT_HOLD hold their height. */
    private static void holdSticks(Mavlink mavlink, Udp u) {
        // F-202 (2026-11-26): the pilot's frame only of this flight (a ground session's ARM off disarmed reserves in the
        // air); with none, the four sticks centred and the switches left alone - before, nothing at all: LOITER with no
        // sticks reads a low throttle and sinks (as FleetRole's hold)
        mavlink.setRcChannelsOverride(de.droiddrone.common.PilotFrame.hold(u.lastPilotFrame()));
    }
}
