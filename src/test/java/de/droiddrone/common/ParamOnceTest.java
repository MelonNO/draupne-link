package de.droiddrone.common;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 2 (2026-11-25, test day, AG-PHONE): the PC's GroupLink sends the lead LEAD(its return height) every tick, 5 a
 * second, and the lead's phone answered each with two PARAM_SETs (RTL_ALT, RTL_ALT_M) for the whole flight - each one
 * saved and answered by ArduPilot. Now on a change only, and again (every 2 s) only while the FC's read-back doesn't
 * show it: a PARAM_SET lost on the USB still gets there.
 */
class ParamOnceTest {
    static final long T = 1_000_000;

    @Test
    void aSameValueGoesOnceAndAgainOnlyWhileTheFcDoesntShowIt() {
        ParamOnce p = new ParamOnce(ParamOnce.RESEND_MS, 10);
        int sent = 0;
        double readBack = Double.NaN;
        for (long t = T; t < T + 60_000; t += 200) { // LEAD every 200 ms for a minute
            if (p.due(6000, readBack, t)) sent++;
            if (t == T + 100 * 200) readBack = 6000; // the FC's PARAM_VALUE comes only late (the first ones lost)
        }
        assertEquals(1 + 100 * 200 / ParamOnce.RESEND_MS, sent, "once, then every 2 s until the read-back showed it");
        assertFalse(p.due(6000, 6000, T + 70_000), "shown: never again");
        assertTrue(p.due(7000, 6000, T + 70_200), "a new value: at once");
        assertFalse(p.due(7000, 6000, T + 70_400), "within the 2 s: not again");
        assertTrue(p.due(7000, 6000, T + 72_200), "not shown 2 s later: again");
        assertFalse(p.due(7000, 7005, T + 74_400), "shown within the FC's rounding (4.7's RTL_ALT_M in tenths of a metre)");
        assertTrue(p.due(6000, 7000, T + 74_600), "back to the old value: a change, at once");
    }

    /**
     * F-217 (2026-11-26, ArduPilot's log of MobileLima: 216 RALLY_INCL_HOME and 254 RTL_ALT_M writes in one flight): a
     * value the FC's read-back shows already is not written, a change or not; RTL_ALT within half a metre of it neither.
     */
    @Test
    void aValueTheFcShowsAlreadyIsNotWritten() {
        ParamOnce incl = new ParamOnce(ParamOnce.RESEND_MS, 0.5); // RALLY_INCL_HOME 0, as Mavlink.rallyNotHome asks it
        assertTrue(incl.due(0, Double.NaN, T), "not read yet: written");
        assertFalse(incl.due(0, Double.NaN, T + 100), "and not again at the next rally upload");
        assertFalse(incl.due(0, 0, T + 5000), "shown");
        for (long t = T + 5000; t < T + 600_000; t += 1000) assertFalse(incl.due(0, 0, t), "never again while the FC shows it");
        ParamOnce fresh = new ParamOnce(ParamOnce.RESEND_MS, 0.5);
        assertFalse(fresh.due(0, 0, T), "the FC has it already: not written at all");
        assertTrue(fresh.due(0, 1, T + ParamOnce.RESEND_MS), "someone set it back: written again");
        // RTL_ALT (cm) with the phone's half-metre: a return height moving by centimetres
        ParamOnce rtl = new ParamOnce(ParamOnce.RESEND_MS, 50);
        double read = Double.NaN;
        int writes = 0;
        for (int i = 0; i < 250; i++) {
            double want = 6000 + i * 4; // 4 cm a plan: 10 m in 250 plans
            if (rtl.due(want, read, T + i * 1000L)) {
                writes++;
                read = want; // the FC's PARAM_VALUE
            }
        }
        assertTrue(writes <= 20 + 1, "10 m in 4 cm steps: one write every half metre or so, not 250: " + writes);
    }

    @Test
    void thePhoneSetsRallyInclHomeOnlyWhenTheFcDoesntShowIt() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        String mavlink = Files.readString(root.resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight/Mavlink.java"),
                StandardCharsets.UTF_8).replaceAll("\\s+", " ");
        assertEquals(1, count(mavlink, "setParam(\"RALLY_INCL_HOME\", 0)"), "written in one place: rallyNotHome");
        int at = mavlink.indexOf("private void rallyNotHome() {");
        assertTrue(at >= 0);
        String body = mavlink.substring(at, mavlink.indexOf("setParam(\"RALLY_INCL_HOME\"", at));
        assertTrue(body.contains("if (!rallyInclHomeOnce.due(0, rallyInclHomeRead,"), body);
        assertTrue(mavlink.contains("if (\"RALLY_INCL_HOME\".equals(message.getParam_Id())) rallyInclHomeRead = message.param_value;"), "with the FC's read-back");
        assertTrue(count(mavlink, "rallyNotHome();") >= 3, "each rally upload asks it");
    }

    private static int count(String text, String what) {
        int n = 0;
        for (int i = text.indexOf(what); i >= 0; i = text.indexOf(what, i + 1)) n++;
        return n;
    }

    @Test
    void thePhoneSetsRtlAltOnlyWhenDue() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        String mavlink = Files.readString(root.resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight/Mavlink.java"),
                StandardCharsets.UTF_8).replaceAll("\\s+", " ");
        int at = mavlink.indexOf("void setRtlAltM(double relM) {");
        assertTrue(at >= 0);
        String body = mavlink.substring(at, mavlink.indexOf("setParam(\"RTL_ALT_M\"", at));
        assertTrue(body.contains("if (!rtlAltOnce.due("), "Mavlink.setRtlAltM asks ParamOnce first: " + body);
        assertTrue(mavlink.contains("rtlAltCmRead"), "with the FC's read-back");
    }
}
