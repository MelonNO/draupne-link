package de.droiddrone.pc.gui;

import de.droiddrone.common.FcInfo;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.RcSession;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-177 (2026-11-26): RC CHECK per flight controller. For an ArduPilot drone it said "WHAT BETAFLIGHT SEES" and
 * "Sticks reach Betaflight", sent the pilot to Betaflight's Modes tab, and checked Betaflight's flags (RXLOSS, THROTTLE,
 * ARMSWITCH), which ArduPilot never sends: its sticks always "reached", its arm switch never "reacted". Made-up drones:
 * the statuses as FcTelemetry makes them from Betaflight's MSP_STATUS and from ArduPilot's heartbeat and texts.
 */
class RcCheckPerFcTest {
    static final FcInfo ARDU = new FcInfo(FcInfo.FC_VARIANT_ARDUPILOT, 4, 6, 0, 0, 0, 3, 2);
    static final FcInfo BETAFLIGHT = new FcInfo(FcInfo.FC_VARIANT_BETAFLIGHT, 4, 5, 1, 0, 1, 46, 0);
    static final long T = 1_000_000;
    /** AUX1 in the frame: ARM, as Drone setup puts it. */
    static final int ARM = 4;
    /** Betaflight's arming flags (FcTelemetry.blockersFor's bits). */
    static final int RXLOSS = 1 << 2, THROTTLE = 1 << 7, ARMSWITCH = 1 << 25;
    static final FcTelemetry.Blocker NO_STICKS = new FcTelemetry.Blocker("THROTTLE BELOW FAILSAFE", FcTelemetry.arduHint("Throttle below failsafe"));
    static final List<FcTelemetry.StatusText> NO_STICKS_SAID = List.of(new FcTelemetry.StatusText(3, "PreArm: Throttle below failsafe", T + 5000));

    /** ArduPilot's status as its heartbeat makes it: its mode, ARM with it while armed, its PreArm / Arm reasons. */
    static FcTelemetry.Status ardu(boolean armed, FcTelemetry.Blocker... reasons) {
        return new FcTelemetry.Status(armed, armed ? List.of("ARM", "LOITER") : List.of("LOITER"), List.of(reasons), 0, 0, T, true, "LOITER");
    }

    /** Betaflight's: its mode boxes and its arming flags. */
    static FcTelemetry.Status betaflight(boolean armed, int flags) {
        return new FcTelemetry.Status(armed, armed ? List.of("ARM", "ANGLE") : List.of("ANGLE"), FcTelemetry.blockersFor(flags), 0, 0, T);
    }

    /** Roll, pitch, yaw centred, the throttle, AUX1 (ARM), the other AUX low. */
    static short[] frame(int throttle, int aux1) {
        return new short[]{1500, 1500, 1500, (short) throttle, (short) aux1, 1000, 1000, 1000};
    }

    static RcCheckDialog.Sent sent(short[] frame, boolean live, long liveSince) {
        return new RcCheckDialog.Sent(frame, live, liveSince, null, false);
    }

    static RcCheckDialog.Rows rows(FcTelemetry.Status s, List<FcTelemetry.StatusText> texts, RcCheckDialog.Sent sent) {
        return RcCheckDialog.arduRows(s, texts, sent, ARM);
    }

    @Test
    void theWordsNameTheDronesFlightController() {
        assertEquals(Boolean.TRUE, RcCheckDialog.arduPilot(ARDU, null), "the phone's FcInfo says ArduPilot");
        assertEquals(Boolean.FALSE, RcCheckDialog.arduPilot(BETAFLIGHT, ardu(false)), "the FcInfo first");
        assertEquals(Boolean.TRUE, RcCheckDialog.arduPilot(null, ardu(false)), "before the FcInfo: ArduPilot's heartbeat");
        assertNull(RcCheckDialog.arduPilot(null, betaflight(false, 0)), "neither says: the words stay as they are");
        assertNull(RcCheckDialog.arduPilot(null, null));

        String aux = "AUX1 = ARM, AUX2 = flight modes, AUX3 = PREARM, AUX4 = GPS rescue";
        RcCheckDialog.Words a = RcCheckDialog.Words.of(true);
        assertEquals("WHAT ARDUPILOT SEES", a.heading());
        assertEquals("Sticks reach ArduPilot", a.received());
        String arduLine = RcCheckDialog.sentLine(aux, true);
        for (String s : List.of(a.heading(), a.received(), arduLine)) assertFalse(s.contains("Betaflight"), s);
        assertTrue(arduLine.contains("ArduPilot's RCMAP"), "the phone orders the sticks by ArduPilot's own map: " + arduLine);
        // Betaflight's, word for word as before
        RcCheckDialog.Words b = RcCheckDialog.Words.of(false);
        assertEquals("WHAT BETAFLIGHT SEES", b.heading());
        assertEquals("Sticks reach Betaflight", b.received());
        assertEquals("Sent as Roll, Pitch, Yaw, Throttle, then " + aux + ". The drone app reorders them to Betaflight's channel map.",
                RcCheckDialog.sentLine(aux, false));
        // MENU's line under RC CHECK: true for both
        assertFalse(RcCheckDialog.MENU_LINE.contains("Betaflight") || RcCheckDialog.MENU_LINE.contains("ArduPilot"), RcCheckDialog.MENU_LINE);
    }

    /** Before: "Yes - Betaflight gets the RC frames" for an ArduPilot drone whatever happened (it never sends RXLOSS). */
    @Test
    void sticksReachArduPilotOnlyWhenSentLiveAndItSaysNothingAgainst() {
        short[] down = frame(1000, 1000);
        RcCheckDialog.Line off = rows(ardu(false), List.of(), sent(down, false, 0)).received();
        assertEquals(CheckRow.State.WARN, off.state(), "nothing sent: not a yes");
        assertEquals("No sticks sent - RC output is OFF.", off.text());
        RcCheckDialog.Line yes = rows(ardu(false), List.of(), sent(down, true, T)).received();
        assertEquals(CheckRow.State.OK, yes.state());
        assertEquals("Yes - ArduPilot gets the RC frames.", yes.text());
        // ArduPilot says no sticks reach it after they went live: no, and the rows after it wait for RC
        RcCheckDialog.Rows no = rows(ardu(false, NO_STICKS), NO_STICKS_SAID, sent(down, true, T));
        assertEquals(CheckRow.State.BAD, no.received().state());
        assertEquals("<b>No.</b> " + NO_STICKS.explanation(), no.received().text());
        assertEquals("Needs RC first.", no.throttle().text());
        assertEquals("Needs RC first.", no.arm().text());
        // said before they went live: checked (until ArduPilot says it again, or it ages out), not a "No" for 40 s
        RcCheckDialog.Line before = rows(ardu(false, NO_STICKS), NO_STICKS_SAID, sent(down, true, T + 6000)).received();
        assertEquals(CheckRow.State.PENDING, before.state());
        assertEquals("Sent now. ArduPilot said no sticks before - checking.", before.text());
        assertEquals(CheckRow.State.BAD, rows(ardu(false, NO_STICKS), NO_STICKS_SAID, sent(down, false, 0)).received().state(),
                "nothing sent and ArduPilot says so: no");
        // ArduPilot's other words for it; its newest counts. Its other reasons say nothing of the sticks
        FcTelemetry.Blocker notFound = new FcTelemetry.Blocker("RC NOT FOUND", FcTelemetry.arduHint("RC not found"));
        List<FcTelemetry.StatusText> texts = List.of(new FcTelemetry.StatusText(3, "PreArm: Throttle below failsafe", T + 1000),
                new FcTelemetry.StatusText(3, "PreArm: RC not found", T + 7000), new FcTelemetry.StatusText(6, "EKF3 IMU0 is using GPS", T + 9000));
        assertEquals(CheckRow.State.BAD, rows(ardu(false, notFound), texts, sent(down, true, T + 6000)).received().state());
        for (String r : List.of("Throttle below failsafe", "RC not found", "Radio failsafe on")) assertTrue(RcCheckDialog.noSticks(r), r);
        for (String r : List.of("Throttle too high", "Yaw (RC4) is not neutral", "GCS failsafe on", "Need Position Estimate")) {
            assertFalse(RcCheckDialog.noSticks(r), r);
        }
        FcTelemetry.Blocker yaw = new FcTelemetry.Blocker("YAW (RC4) IS NOT NEUTRAL", FcTelemetry.arduHint("Yaw (RC4) is not neutral"));
        assertEquals(CheckRow.State.OK, rows(ardu(false, yaw), List.of(), sent(down, true, T)).received().state());
        // Betaflight's stays its RXLOSS flag
        assertEquals("Yes - Betaflight gets the RC frames.", RcCheckDialog.betaflightRows(betaflight(false, 0), down, ARM, null).received().text());
        assertEquals(CheckRow.State.BAD, RcCheckDialog.betaflightRows(betaflight(false, RXLOSS), down, ARM, null).received().state());
    }

    /** Before: Betaflight's THROTTLE flag - never sent by ArduPilot, so "Throttle down here and on the FC" whatever it read. */
    @Test
    void theThrottleRowIsWhatThePcSendsWhereArduPilotsRcmapSays() {
        RcCheckDialog.Line down = rows(ardu(false), List.of(), sent(frame(1000, 1000), true, T)).throttle();
        assertEquals(CheckRow.State.OK, down.state());
        assertEquals("Down. The drone app puts it where ArduPilot's RCMAP says.", down.text());
        RcCheckDialog.Line up = rows(ardu(false), List.of(), sent(frame(1500, 1000), true, T)).throttle();
        assertEquals(CheckRow.State.INFO, up.state());
        assertEquals("Up. It arms only with the throttle down.", up.text());
        assertEquals("Needs RC first.", rows(ardu(false), List.of(), sent(frame(1000, 1000), false, 0)).throttle().text());
        // Betaflight's stays its own: its THROTTLE flag with the throttle sent down is a wrong channel order
        RcCheckDialog.Line wrong = RcCheckDialog.betaflightRows(betaflight(false, THROTTLE), frame(1000, 1000), ARM, null).throttle();
        assertEquals(CheckRow.State.BAD, wrong.state());
        assertTrue(wrong.text().contains("but Betaflight sees it up"), wrong.text());
        assertEquals("Throttle down here and on the FC.",
                RcCheckDialog.betaflightRows(betaflight(false, 0), frame(1000, 1000), ARM, null).throttle().text());
    }

    /** Before: "AUX1 is 2000 but Betaflight doesn't react. Modes tab: ..." - ArduPilot never sends ARMSWITCH. */
    @Test
    void theArmRowIsArduPilotsArmedAndThisPcsGate() {
        short[] armOn = frame(1000, 2000);
        RcCheckDialog.Line armed = rows(ardu(true), List.of(), sent(armOn, true, T)).arm();
        assertEquals(CheckRow.State.WARN, armed.state());
        assertEquals("<b>ARMED</b> - ArduPilot follows your arm switch. Motors can spin!", armed.text());
        // this PC's gate holds ARM off (the frame carries it off): its words, not "off - flip the arm switch"
        RcCheckDialog.Line held = rows(ardu(false), List.of(),
                new RcCheckDialog.Sent(frame(1000, 1000), true, T, RcSession.ARM_HELD_PREARM, true)).arm();
        assertEquals(CheckRow.State.WARN, held.state());
        assertEquals("Held off by this PC: " + RcSession.ARM_HELD_PREARM + ".", held.text());
        // ARM on, ArduPilot not armed: its own reasons below
        RcCheckDialog.Line refused = rows(ardu(false), List.of(), new RcCheckDialog.Sent(armOn, true, T, null, true)).arm();
        assertEquals(CheckRow.State.WARN, refused.state());
        assertEquals("AUX1 on, but ArduPilot didn't arm - reasons below.", refused.text());
        assertEquals("AUX1 is 1000 (off). Flip the arm switch to test - props off!",
                rows(ardu(false), List.of(), sent(frame(1000, 1000), true, T)).arm().text());
        // Betaflight's stays: ARM on without its ARMSWITCH flag - its Modes tab; with it - seen
        assertTrue(RcCheckDialog.betaflightRows(betaflight(false, 0), armOn, ARM, null).arm().text().contains("Betaflight doesn't react. Modes tab"));
        assertEquals("Arm switch seen ON, but arming blocked - reasons below.",
                RcCheckDialog.betaflightRows(betaflight(false, ARMSWITCH), armOn, ARM, null).arm().text());
    }

    @Test
    void arduPilotsOwnReasonsAreTheBlockersAsText() {
        FcTelemetry.Blocker odd = new FcTelemetry.Blocker("<B>GPS</B> & CO", FcTelemetry.arduHint("<b>gps</b>"));
        String html = rows(ardu(false, odd), List.of(), sent(frame(1000, 1000), true, T)).blockers();
        assertTrue(html.contains("&lt;B&gt;GPS&lt;/B&gt; &amp; CO"), "ArduPilot's own words, as text: " + html);
        assertEquals("Nothing from ArduPilot - it arms when you flip the arm switch.",
                rows(ardu(false), List.of(), sent(frame(1000, 1000), true, T)).blockers());
        assertEquals("Armed.", rows(ardu(true), List.of(), sent(frame(1000, 2000), true, T)).blockers());
        assertTrue(rows(ardu(false), List.of(), sent(frame(1000, 1000), true, T)).modes().text().contains("LOITER"), "ArduPilot's mode");
        assertEquals("Nothing - it arms when you flip the arm switch.",
                RcCheckDialog.betaflightRows(betaflight(false, 0), frame(1000, 1000), ARM, null).blockers(), "Betaflight's as before");
    }

    /** No row of an ArduPilot drone names Betaflight, its Modes tab or its channel map, whatever the drone and the sticks do. */
    @Test
    void noArduPilotRowSpeaksBetaflight() {
        int checked = 0;
        for (boolean armed : new boolean[]{false, true}) {
            for (boolean live : new boolean[]{false, true}) {
                for (FcTelemetry.Blocker[] reasons : List.of(new FcTelemetry.Blocker[0], new FcTelemetry.Blocker[]{NO_STICKS})) {
                    for (String held : Arrays.asList(null, RcSession.ARM_HELD, RcSession.ARM_HELD_SWITCH)) {
                        for (int aux : new int[]{1000, 2000}) {
                            for (int thr : new int[]{1000, 1500}) {
                                RcCheckDialog.Rows r = rows(ardu(armed, reasons), NO_STICKS_SAID,
                                        new RcCheckDialog.Sent(frame(thr, aux), live, live ? T : 0, held, aux > 1500));
                                for (String s : List.of(r.received().text(), r.throttle().text(), r.arm().text(), r.modes().text(), r.blockers())) {
                                    assertFalse(s.contains("Betaflight") || s.contains("Modes tab") || s.contains("AETR"), s);
                                    checked++;
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals(2 * 2 * 2 * 3 * 2 * 2 * 5, checked);
    }

    /**
     * 2026-11-26 (lab-0200's L14: "Waiting for FC status..." in every row at its first look): the rows as an ArduPilot
     * link really fills them - the heartbeat's mode and armed word as the phone forwards it (DD_MAVLINK_MODE, through
     * TelemetryRecords as on the drone) read by FcTelemetry. The phone forwards it only once it has read the FC's
     * parameters - about 4 s after a PILOT UAV that restarts its FC link; RC CHECK waits till then, and the lab's first
     * look came 1.5 s after it opened. Its next looks said "Yes" and POS HOLD.
     */
    @Test
    void theRowsFillFromArduPilotsHeartbeatAsThePhoneForwardsIt() throws Exception {
        de.droiddrone.pc.FcTelemetry t = new de.droiddrone.pc.FcTelemetry();
        assertNull(t.getStatus(), "nothing forwarded yet: RC CHECK waits for the FC's status");
        de.droiddrone.common.DataWriter w = new de.droiddrone.common.DataWriter(true);
        w.writeInt(16); // Copter's POS HOLD, from the mode switch up (FLTMODE6)
        w.writeBoolean(false);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        de.droiddrone.common.TelemetryRecords.write(new de.droiddrone.common.TelemetryData(de.droiddrone.common.FcCommon.DD_MAVLINK_MODE,
                w.getData()), ARDU, new java.io.DataOutputStream(bytes));
        t.parse(new de.droiddrone.common.DataReader(bytes.toByteArray(), true), ARDU);
        FcTelemetry.Status s = t.getStatus();
        assertNotNull(s, "ArduPilot's status from its heartbeat");
        assertEquals(Boolean.TRUE, RcCheckDialog.arduPilot(ARDU, s));
        RcCheckDialog.Rows r = rows(s, t.recentStatusTexts(), sent(frame(1000, 1000), true, T));
        assertEquals(CheckRow.State.OK, r.received().state(), r.received().text());
        assertEquals(CheckRow.State.OK, r.throttle().state(), r.throttle().text());
        assertTrue(r.arm().text().startsWith("AUX1 is 1000 (off)"), r.arm().text());
        assertTrue(r.modes().text().contains("POS HOLD"), "ArduPilot's own mode: " + r.modes().text());
    }
}
