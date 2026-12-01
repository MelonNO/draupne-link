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

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.FleetCmd;
import de.droiddrone.common.FleetCommandGate;
import de.droiddrone.common.FleetStatus;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.group.ExitPlan;
import de.droiddrone.common.group.FleetIntent;
import de.droiddrone.common.group.FollowerBrain;
import de.droiddrone.common.group.GroupOrder;

import java.net.InetSocketAddress;

/**
 * DRAUPNE Flight (fleet PRD FD-1, FL-2, FL-7, AC-25, AC-37): this phone's part in a fleet when its PC is not piloting
 * it. Fleet commands (FleetCmd) are taken from the commander only (FleetCommandGate); every one keeps the reports
 * (FleetStatus) going to it twice a second for {@link #REPORT_FOR_MS}. With a group order the drone is a follower:
 * the follower's rules (FollowerBrain: its cell, the floor, its 2 min hold and exit plan without the PC) decide each
 * tenth of a second, and the FC is fed centred sticks with the pilot's last switches - a follower never takes stick
 * input (FL-7), and the pilot's last sticks must not stay on it as overrides. Ticked by the phone's 10 Hz ArduPilot
 * thread; commands come on the receive thread.
 */
final class FleetRole {
    static final long REPORT_EVERY_MS = 500, REPORT_FOR_MS = 15_000;
    /** The follower's hold before its exit plan (AC-37) counts from 1 s of silence, as the solo rule's brake. */
    static final long SILENT_MS = de.droiddrone.common.ArduLinkLossRule.BRAKE_AFTER_MS;

    private volatile InetSocketAddress commander;
    /** The commander's order, plan and traffic sequences: an older datagram is dropped (receive thread). */
    private volatile de.droiddrone.common.group.OrderGates gates = new de.droiddrone.common.group.OrderGates();
    private volatile long commanderHeardAt, reportUntil, reportedAt;
    private volatile FollowerBrain brain;
    private FleetIntent lastIntent = FleetIntent.NOTHING;
    private long lastGuidedAt;
    private volatile double[] clearTo;
    private boolean refusedSaid;

    /** The pilot's PC of the last session is the commander until another takes over by the gate's rule. */
    void pilotWas(InetSocketAddress pc, long now) {
        if (pc == null) return;
        InetSocketAddress c = commander;
        // the address is who; the port stays the one fleet commands came from (the PC's fleet socket), once known
        if (c == null || !c.getAddress().equals(pc.getAddress())) commander = pc;
        commanderHeardAt = now;
    }

    boolean isFollower() {
        return brain != null;
    }

    /** The commander was heard within 3 s, or a follower's own rules run: the FC hears a ground station. */
    boolean keepsGcsAlive(long now) {
        // a launch: from the call to the group, also with the commander silent (LaunchSequence.keepsGcsAlive, AL-14)
        return brain != null || now - commanderHeardAt <= 3000 && commander != null
                || de.droiddrone.common.launch.LaunchSequence.keepsGcsAlive(launch.state());
    }

    /**
     * A FleetCmd on the receive thread (keyed: checked by Udp).
     * @return true if taken
     */
    boolean onCommand(Udp udp, InetSocketAddress from, FleetCmd c, boolean inSession, boolean fromPilot, boolean fcDisarmed, long now) {
        InetSocketAddress cmd = commander;
        boolean fromCommander = cmd != null && cmd.getAddress().equals(from.getAddress());
        int v = FleetCommandGate.decide(inSession, fromPilot, cmd != null, fromCommander,
                cmd == null ? Long.MAX_VALUE : now - commanderHeardAt, fcDisarmed);
        if (v == FleetCommandGate.REFUSE) {
            if (!refusedSaid) log("Fleet command from " + from.getAddress().getHostAddress() + " refused (not this drone's commander)");
            refusedSaid = true;
            return false;
        }
        refusedSaid = false;
        if (v == FleetCommandGate.NEW_COMMANDER) {
            log("Fleet commander now " + from.getAddress().getHostAddress());
            gates = new de.droiddrone.common.group.OrderGates(); // another sender: its own sequences
        }
        commander = from; // its port too: the reports go where the commands come from
        commanderHeardAt = now;
        reportUntil = now + REPORT_FOR_MS;
        Mavlink m = udp.mavlinkOfRule();
        switch (c.inner()) {
            case FcCommand.PACKET: {
                FcCommand k = FcCommand.read(java.util.Arrays.copyOfRange(c.data, c.at, c.at + c.length), c.length);
                if (k != null) m.command(k);
                break;
            }
            case MissionBlock.PACKET:
                m.missionPart(c.data, c.at + 1, c.length - 1); // one part of a block (MissionBlock.Assembler)
                break;
            case FleetCmd.GROUP: {
                GroupOrder o = GroupOrder.decode(c.data, c.at + 1, c.length - 1); // 2026-11-25 AG-PHONE: within the datagram
                if (o == null || inSession) break; // the piloted drone is never a follower (FL-7)
                // 2026-11-25 (test day, AG-PHONE, round 2): one sent before a DISBAND, come after it (UDP may reorder):
                // the group has ended - before, it made the drone a follower again (its old cell, hold and exit plan)
                if (FleetCommandGate.lateGroup(disbandAt != 0, now - disbandAt)) break;
                if (!gates.group.take(o.seq, now)) break; // older than the newest (a late one; also after DISBAND)
                FollowerBrain b = brain;
                if (b == null) {
                    b = new FollowerBrain(SILENT_MS);
                    brain = b;
                    log("A follower now (group order from the PC)");
                }
                b.order(o, now);
                if (m != null) launch.followerOrder(udp, m, o); // a reserve: the group has it - at the group, in transit, IN GROUP in its cell
                break;
            }
            case FleetCmd.EXIT: {
                ExitPlan p = ExitPlan.decode(c.data, c.at + 1, c.length - 1); // 2026-11-25 AG-PHONE: within the datagram
                FollowerBrain b = brain;
                if (p != null && b != null && gates.exit.take(p.seq, now)) {
                    b.plan(p);
                    m.setRtlAltM(p.returnAltRelM); // its own way home's height, set now (AC-41) - the FC's RTL goes up there
                    m.rallyPoint(p.rallyLat, p.rallyLon, p.returnAltRelM); // AC-10: its RTL to its own rally point (only when it changed)
                }
                break;
            }
            case FleetCmd.LEAD:
                if (c.length >= 4) {
                    boolean lead = c.data[c.at + 1] != 0;
                    // FL-6: a follower told to lead - its commander's pilot session is let in (mayLead). 2026-12-01
                    // (F-192): a reserve on its way too - Q-72 makes it the lead at once, and it never was a follower
                    long left = Math.max(leftGroupAt, reserveLetGoAt);
                    boolean follower = FleetCommandGate.leadOrderOpens(brain != null, left == 0 ? -1 : now - left, launch.underWay());
                    if (!lead) leadOrderedAt = 0;
                    else if (!inSession && follower && (leadOrderedAt == 0 || now - leadOrderedAt > FleetCommandGate.LEAD_CONNECT_MS)) leadOrderedAt = now;
                    Udp.setLead(lead);
                    // 0: RTL_ALT left as it is - the hand-over names the lead before its return height is known, and RTL_ALT 0
                    // is ArduPilot's "home at the height it has", under the followers' return layers (AC-41)
                    double rtl = FleetCmd.readLeadHeight(c);
                    if (lead && rtl > 0) m.setRtlAltM(rtl);
                }
                break;
            case FleetCmd.CLEAR:
                if (!inSession && m.gnssOk()) { // AC-12: never sideways without GNSS
                    double[] to = FleetCmd.readClear(c); // null: cut short, 0 / 0 or off the globe - never a GUIDED target there
                    if (to != null) clearTo = to;
                }
                break;
            case FleetCmd.DISBAND:
                disbandAt = now;
                // Q-63 (2026-11-25): a reserve on its way to the group is let go too - held as a follower let go
                // (LaunchSequence.letGo; taken with the follower's below, takeLetGo)
                if (launch.underWay()) reserveLetGoAt = now; // 2026-12-01 (F-192): its LEAD may come with it (Q-72)
                launch.letGo();
                if (brain != null) {
                    log("No longer a follower");
                    leftGroupAt = now;
                    letGo.set(true); // Q-29: held (UnattendedHold) - ArduLinkLoss takes it at its next tick
                }
                brain = null;
                lastIntent = FleetIntent.NOTHING;
                break;
            case FleetCmd.MARK: // fleet AL-1: SAFE TO AUTOLAUNCH (only on the ground: LaunchRunner checks)
                launch.mark(udp, m, c.data, c.at, c.length);
                break;
            case FleetCmd.LAUNCH: // fleet AL-5 - AL-8: the pilot's call
                if (!inSession) launch.order(udp, m, c.data, c.at, c.length);
                break;
            case FleetCmd.TRAFFIC: // FD-8 / AC-11: the other drones to the FC as ADS-B targets (the lead's too)
                {
                    de.droiddrone.common.group.Traffic t = de.droiddrone.common.group.Traffic.decode(c.data, c.at + 1, c.length - 1);
                    if (t != null && gates.traffic.take(t.seq, now)) m.adsbTraffic(t); // never the other drones where they were
                }
                break;
            case FleetCmd.RETURN: { // RT-9 / FD-6: its RTL_ALT; the reports say what ArduPilot answered
                double h = FleetCmd.readReturnHeight(c);
                if (h > 0) m.setRtlAltM(h);
                break;
            }
            case FleetCmd.TRACK:
                if (c.length >= 2) reportUntil = now + (c.data[c.at + 1] & 0xff) * 1000L;
                break;
            case FleetCmd.ROLE: { // fleet I-015: the role the PC gives it - kept, and in every report
                int r = FleetCmd.readRole(c);
                if (r >= 0) pcRole = r;
                break;
            }
            default:
                break;
        }
        return true;
    }

    /** Fleet area F: this phone's own safe autolaunch. */
    final LaunchRunner launch = new LaunchRunner();

    /** Fleet I-015: the role its PC gave it (FleetStatus.ROLE_NONE ...), kept for as long as the app runs. */
    private volatile int pcRole = de.droiddrone.common.FleetStatus.ROLE_NONE;

    /**
     * Fleet AL-20 / C3: this PC commands the drone now (a command within {@link #REPORT_FOR_MS}, a launch or a follower's
     * group under way) - its camera may go to that PC as an observation, armed or not.
     */
    boolean commandedBy(java.net.InetAddress from, long now) {
        InetSocketAddress c = commander;
        return c != null && c.getAddress().equals(from) && (now < reportUntil || brain != null || launch.underWay());
    }

    /** Commanded now by its commander (see commandedBy). */
    boolean commanded(long now) {
        return commander != null && (now < reportUntil || brain != null || launch.underWay());
    }

    /** When the commander was last heard (elapsedRealtime). */
    long commanderHeardAt() {
        return commanderHeardAt;
    }

    InetSocketAddress commander() {
        return commander;
    }

    /** FL-6: when the commander's order to lead came to this follower (0: none standing), and when it left the group. */
    private volatile long leadOrderedAt, leftGroupAt;
    /** 2026-12-01 (F-192): when a DISBAND let this reserve go on its way (0: never) - a LEAD with it opens the hand-over. */
    private volatile long reserveLetGoAt;
    /** When the last DISBAND came (0: none): a GROUP just after it is a late one (FleetCommandGate.lateGroup). */
    private volatile long disbandAt;

    /**
     * Fleet FL-5 / FL-6, the hand-over (receive thread): a keyed Connect the session rules refused may start the pilot
     * session all the same - from this drone's commander, a follower it ordered to lead moments ago
     * (FleetCommandGate.leadConnect). Taken once: the order is used up.
     */
    boolean mayLead(java.net.InetAddress from, long now) {
        InetSocketAddress c = commander;
        long at = leadOrderedAt;
        if (!FleetCommandGate.leadConnect(at != 0, c != null && c.getAddress().equals(from), now - at)) return false;
        leadOrderedAt = 0;
        // 2026-11-25 (test day, AG-PHONE): the hand-over taken - a lead is no follower. The PC's DISBAND says so first,
        // but it is one datagram (and a late GROUP may come after it): lost, the brain stayed under the pilot's session,
        // flew the drone back to its old cell when that session ended, and the lead's own link-loss rule never ran
        if (brain != null) {
            log("No longer a follower (the hand-over)");
            brain = null;
            lastIntent = FleetIntent.NOTHING;
            leftGroupAt = now;
        }
        return true;
    }

    /** When this drone last stopped being a follower (elapsedRealtime), 0: never - the solo rule's silence counts from it. */
    long leftGroupAt() {
        return leftGroupAt;
    }

    /**
     * Q-29 (2026-11-25, the pilot: "Q-2's hold: LOITER until taken, home after 10 min or at low battery"): a DISBAND let
     * this follower go. Before, the solo link-loss rule took it from there - LOITER, then Smart RTL at 20 s unless a pilot
     * took it. Not set by the hand-over's Connect (mayLead): its pilot has it.
     */
    private final java.util.concurrent.atomic.AtomicBoolean letGo = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Q-29: a DISBAND let this follower go since the last call (ArduLinkLoss's 10 Hz thread takes it, once). Q-63
     * (2026-11-25, the pilot: "Q-29's hold for them too"): or a reserve on its way to the group was let go - DISBAND, or
     * its call given up while it flies (CANCEL) - and its launch's rules stand aside from now (LaunchRunner.takeLetGo).
     */
    boolean takeLetGo() {
        boolean follower = letGo.getAndSet(false);
        boolean reserve = launch.takeLetGo();
        return follower || reserve;
    }

    /** The phone's 10 Hz ArduPilot thread. */
    void tick(Udp udp, Mavlink m, long now, boolean inSession) {
        launch.tick(udp, m, now);
        if (now < reportUntil && now - reportedAt >= REPORT_EVERY_MS) {
            reportedAt = now;
            InetSocketAddress to = commander;
            if (to != null) {
                FleetStatus s = new FleetStatus();
                m.fillStatus(s, now);
                if (inSession) s.flags |= FleetStatus.PILOTED;
                if (now - commanderHeardAt <= 3000) s.flags |= FleetStatus.PC_HEARD;
                FollowerBrain b = brain;
                if (b != null) s.phase = b.phase();
                if (b != null && m.avoidingNow(now)) s.flags |= FleetStatus.AVOIDING; // Q-28: ArduPilot's avoidance holds it
                else if (b != null && m.ownWayHomeNow()) s.flags |= FleetStatus.OWN_WAY_HOME; // Q-62: ArduPilot takes it home
                s.markId = launch.markIdNow(udp); // I-015: what it holds of its role, for a PC started again
                s.role = pcRole;
                udp.sendTo(s.encode(), to);
            }
        }
        double[] c = clearTo;
        if (c != null && !inSession) { // an old lead stepped out of the way (the group's order)
            clearTo = null;
            if (m.gnssOk()) m.guidedTarget(c[0], c[1], c[2], Double.NaN, 0, 0); // AC-12: never sideways without GNSS
        }
        FollowerBrain b = brain;
        if (b == null || inSession) return;
        FleetIntent i = b.tick(now, commanderHeardAt, m.latNow(), m.lonNow(), m.batteryNow(), m.gnssOk());
        act(m, i, now, b.bottomRow());
        holdSticks(udp, m);
    }

    /** Q-28: the follower's GUIDED waits for a stop of ArduPilot's own (said once in the log, and when it goes on). */
    private boolean ownStopSaid;
    /** Q-62: ArduPilot's own way home is left to it (said once in the log, and when it ends). */
    private boolean ownHomeSaid;

    private void act(Mavlink m, FleetIntent i, long now, boolean bottomRow) {
        // Q-62 (2026-11-25, the pilot: "Keep ArduPilot's RTL: it goes home; the group lets it go"): an RTL, Smart RTL or
        // Auto RTL ArduPilot chose itself (its fence, a failsafe: the phone asked none), and the LAND it goes on to from
        // there, are left to it - no GUIDED target, no mode, its PC heard or silent. Before, the next target took GUIDED
        // back within 200 ms. The reports say OWN_WAY_HOME. Its exit plan's RTL is the phone's own: flown as before
        if (m.ownWayHomeNow()) {
            if (!ownHomeSaid) log("Follower: ArduPilot's own RTL kept");
            ownHomeSaid = true;
            modeAsk.clear();
            return;
        }
        if (ownHomeSaid) {
            log("Follower: ArduPilot's own RTL over");
            ownHomeSaid = false;
            lastIntent = FleetIntent.NOTHING; // its intent now is acted on anew
        }
        boolean changed = i.kind != lastIntent.kind;
        switch (i.kind) {
            case FleetIntent.GUIDED:
                if (changed || now - lastGuidedAt >= 200) { // five targets a second: the group moves on
                    // Q-28 (2026-11-25, the pilot: "Respect avoidance; keep overriding LAND for drones not in the bottom
                    // row"): a target takes GUIDED back from the mode the FC shows. In the lab ArduPilot's avoidance
                    // hover (LOITER) was undone 75 ms later. Now not from its avoidance (it resumes GUIDED itself), nor
                    // from its own LAND in the bottom row (nothing under it); any other mode as before
                    boolean avoiding = m.avoidingNow(now);
                    if (!de.droiddrone.common.group.FcOwnStop.guidedMayGo(m.customModeNow(), avoiding, bottomRow)) {
                        if (!ownStopSaid) log(avoiding ? "Follower: avoidance holds it, GUIDED waits" : "Follower: FC lands it (bottom row), kept");
                        ownStopSaid = true;
                        break;
                    }
                    if (ownStopSaid) log("Follower: GUIDED again");
                    ownStopSaid = false;
                    lastGuidedAt = now;
                    m.guidedTarget(i.lat, i.lon, i.altAmsl, i.yawDeg, i.velE, i.velN);
                    m.guidedSpeed(i.speedMs, Double.isNaN(i.velE) || Double.isNaN(i.velN)); // at the speed it was planned at
                }
                break;
            case FleetIntent.LOITER:
                if (changed) ask(m, Mavlink.COPTER_LOITER, now);
                break;
            case FleetIntent.ALT_HOLD:
                if (changed) ask(m, de.droiddrone.common.ArduLinkLossRule.MODE_ALT_HOLD, now);
                break;
            case FleetIntent.LAND:
                if (changed) ask(m, de.droiddrone.common.ArduLinkLossRule.MODE_LAND, now);
                break;
            case FleetIntent.RTL:
                if (changed) {
                    m.setRtlAltM(i.rtlAltRelM);
                    ask(m, de.droiddrone.common.ArduLinkLossRule.MODE_RTL, now);
                }
                break;
            default:
                break;
        }
        if (changed && (i.kind == FleetIntent.GUIDED || i.kind == FleetIntent.NONE)) modeAsk.clear();
        // 2026-11-25 (test day, AG-PHONE, round 2): a mode the FC doesn't show 1.5 s after it was asked (lost on the USB,
        // refused) is asked again (ModeAsk) - before, an RTL lost at the end of the exit lane left it hovering there
        if (!changed && modeAsk.again(m.customModeNow(), now)) {
            log("Follower: mode " + modeAsk.wanted() + " asked again (the FC shows " + m.customModeNow() + ")");
            m.setMode(modeAsk.wanted());
        }
        if (changed) log("Follower: " + i);
        lastIntent = i;
    }

    /** The follower's mode change asked now; asked again until the FC shows it (act). */
    private void ask(Mavlink m, int mode, long now) {
        modeAsk.asked(mode, m.customModeNow(), now);
        m.setMode(mode);
    }

    /** The follower's last mode change and its retries (the 10 Hz thread's own). */
    private final de.droiddrone.common.group.ModeAsk modeAsk = new de.droiddrone.common.group.ModeAsk();

    /** Centred sticks, the pilot's last switches (ARM stays on, the mode switch where it was): FL-7. */
    private void holdSticks(Udp udp, Mavlink m) {
        // never flown by the pilot in this flight (a reserve that launched by itself, a drone dispatched and never taken):
        // the four sticks centred, the switches left alone. Before, it got no sticks at all - with no radio receiver
        // ArduPilot's throttle then reads low, and LOITER (the follower's hold when its link is lost) sinks it to the
        // ground. F-202 (2026-11-26): the pilot's frame only of this flight - a ground session's ARM off disarmed three
        // reserves in the air as they became followers
        m.setRcChannelsOverride(de.droiddrone.common.PilotFrame.hold(udp.lastPilotFrame()));
    }
}
