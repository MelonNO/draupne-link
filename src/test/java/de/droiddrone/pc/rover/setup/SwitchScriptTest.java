package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The switch script onto a made-up ArduRover's card by MAVLink FTP: the app's copy is tools/rover's, a script that also
 * drives the diff outputs is saved here and taken off the card, ours is written and read back byte for byte
 * (also with answers lost on the way), the scripts restart and it says it is ready; a second plan has nothing to do.
 */
class SwitchScriptTest {
    @TempDir
    Path saved;
    private FakeRoverBoard board;
    private MavSession fc;

    /** A stand-in for an older switch script on the card (not anybody's real one). */
    static final String OLD = "local f = 94\nfunction update()\n  SRV_Channels:set_output_pwm(f, 1500)\n  return update, 20\nend\nreturn update()\n";

    private void open() throws Exception {
        board = new FakeRoverBoard();
        fc = new MavSession(board);
        assertTrue(fc.awaitHeartbeat(3000));
    }

    @AfterEach
    void close() {
        if (fc != null) fc.close();
        if (board != null) board.close();
    }

    @Test
    void theAppShipsTheScriptInToolsRover() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        assertNotNull(root);
        String tools = Files.readString(root.resolve("tools/rover/draupne_switches.lua")).replace("\r\n", "\n");
        assertEquals(tools, new String(SwitchScript.content(), StandardCharsets.UTF_8), "src/main/resources' copy is tools/rover's");
        String s = new String(SwitchScript.content(), StandardCharsets.UTF_8);
        assertFalse(s.contains("func = 96"), "no gear (round 4)");
        for (String must : new String[]{"rc = 3, func = 94", "rc = 4, func = 95", "PRESS_US   = 1800",
                "RELEASE_US = 1600", "HOLD_MS    = 60", "\"" + SwitchScript.READY + "\""}) {
            assertTrue(s.contains(must), must);
        }
    }

    @Test
    void whichScriptsFightForTheSwitchOutputs() {
        assertTrue(SwitchScript.drivesSwitches(OLD));
        assertTrue(SwitchScript.drivesSwitches(new String(SwitchScript.content(), StandardCharsets.UTF_8)));
        assertFalse(SwitchScript.drivesSwitches("gcs:send_text(6, 'hello')"));
        assertFalse(SwitchScript.drivesSwitches("SRV_Channels:set_output_pwm(33, 1500)"), "another function: not ours");
    }

    @Test
    void installedOverAnOlderSwitchScript() throws Exception {
        open();
        board.folders.add(SwitchScript.CARD_DIR);
        board.files.put(SwitchScript.CARD_DIR + "/toggle_old.lua", OLD.getBytes(StandardCharsets.US_ASCII));
        board.files.put(SwitchScript.CARD_DIR + "/other.lua", "gcs:send_text(6, 'x')".getBytes(StandardCharsets.US_ASCII));
        board.params.put("SCR_ENABLE", 1f);
        board.restart();
        MavFtp ftp = new MavFtp(fc);
        SwitchScript.Plan p = SwitchScript.plan(ftp);
        assertEquals(SwitchScript.CARD_DIR, p.dir());
        assertEquals(List.of("toggle_old.lua"), p.setAside());
        assertFalse(p.present());
        assertTrue(p.lines().get(0).startsWith("SET ASIDE: /APM/scripts/toggle_old.lua"), p.lines().toString());
        List<String> log = new ArrayList<>();
        SwitchScript.Result r = SwitchScript.install(fc, ftp, p, saved, log::add, 3000);
        assertTrue(r.ok(), r.failure());
        assertTrue(r.ready(), "the script said it is ready: " + log);
        assertArrayEquals(SwitchScript.content(), board.files.get(SwitchScript.CARD_DIR + "/" + SwitchScript.NAME));
        assertFalse(board.files.containsKey(SwitchScript.CARD_DIR + "/toggle_old.lua"), "the old one off the card");
        assertTrue(board.files.containsKey(SwitchScript.CARD_DIR + "/other.lua"), "an unrelated script stays");
        assertEquals(1, r.saved().size());
        assertEquals(OLD, Files.readString(r.saved().get(0)), "saved on this PC first");
        assertEquals(List.of(SwitchScript.NAME, "other.lua"), board.running.stream().sorted().toList());
        assertTrue(SwitchScript.plan(ftp).done(), "a second plan has nothing to do");
    }

    @Test
    void aCardWithoutItsScriptsFolderAndAnswersLostOnTheWay() throws Exception {
        open();
        board.dropFtpEvery = 3;
        board.params.put("SCR_ENABLE", 1f);
        board.restart();
        MavFtp ftp = new MavFtp(fc, 300);
        SwitchScript.Plan p = SwitchScript.plan(ftp);
        assertEquals(SwitchScript.CARD_DIR, p.dir());
        assertFalse(p.dirExists());
        SwitchScript.Result r = SwitchScript.install(fc, ftp, p, saved, s -> { }, 3000);
        assertTrue(r.ok(), r.failure());
        assertTrue(board.folders.contains(SwitchScript.CARD_DIR));
        assertArrayEquals(SwitchScript.content(), board.files.get(SwitchScript.CARD_DIR + "/" + SwitchScript.NAME),
                "whole, though every third answer was lost");
        assertTrue(SwitchScript.content().length > 2 * MavFtp.DATA_MAX, "more than two messages' worth");
    }

    @Test
    void scriptingOffSaysSoAndArmedWritesNothing() throws Exception {
        open();
        board.folders.add(SwitchScript.CARD_DIR);
        board.restart(); // SCR_ENABLE 0: nothing starts
        MavFtp ftp = new MavFtp(fc);
        SwitchScript.Plan p = SwitchScript.plan(ftp);
        SwitchScript.Result r = SwitchScript.install(fc, ftp, p, saved, s -> { }, 500);
        assertTrue(r.ok());
        assertFalse(r.ready(), "scripting off: no ready line");
        board.files.clear();
        board.armed = true;
        Thread.sleep(300);
        SwitchScript.Result armed = SwitchScript.install(fc, ftp, p, saved, s -> { }, 500);
        assertEquals(RoverSetupWriter.ARMED, armed.failure());
        assertTrue(board.files.isEmpty(), "nothing written while armed");
    }
}
