package de.droiddrone.pc.gui;

import de.droiddrone.bench.BenchDoors;
import de.droiddrone.pc.Outside;
import de.droiddrone.pc.map.Coordinates;
import de.droiddrone.pc.map.Pins;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Q-73 (2026-11-26, the pilot: "the door"): the app puts text on the PC's clipboard through {@link Outside#copy} alone -
 * the clipboard itself in the app, as before; in the sealed bench the bench's record ({@link BenchDoors#copied}), so a
 * SITL scene can press LOST DRONE's End link - lost and FIND DRONE's copies (LabLostScenario) without touching the
 * clipboard of the PC it runs on. The app's sources are read as text (as ProgramsByFullPathTest reads them): this finds
 * the usual ways of writing the clipboard, not every way (Swing's own Ctrl+C in a text field is Swing's).
 */
class ClipboardDoorTest {
    /** A write to the clipboard past the door: its contents set, a text made for it, a transfer handler's export to it. */
    private static final Pattern CLIPBOARD_WRITE = Pattern.compile(
            "\\.\\s*setContents\\s*\\(|\\bnew\\s+(?:java\\.awt\\.datatransfer\\.)?StringSelection\\s*\\(|\\bexportToClipboard\\s*\\(");

    @AfterEach
    void realWorld() {
        Outside.use(null);
    }

    @Test
    void noCopyOfTheAppGoesPastTheDoor() throws Exception {
        Path root = Path.of("").toAbsolutePath(); // the tests run in build/test-work
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        assertNotNull(root, "the project's root");
        Path door = root.resolve("src/main/java/de/droiddrone/pc/Outside.java");
        assertTrue(Files.isRegularFile(door), "the door is where it was: " + door);
        List<String> found = new ArrayList<>();
        int read = 0;
        // everything the app is compiled from (build.gradle's source folders)
        for (String sources : new String[]{"src/main/java", "flight-app/overlay/Common/src/main/java", "upstream/Common/src/main/java",
                "upstream/Server/src", "upstream/mavlink/src/main/java"}) {
            Path dir = root.resolve(sources);
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> files = Files.walk(dir)) {
                for (Path f : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                    if (f.equals(door)) continue; // the one way through
                    read++;
                    List<String> lines = Files.readAllLines(f);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i), code = line.strip();
                        if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) continue;
                        if (CLIPBOARD_WRITE.matcher(line).find()) {
                            found.add(root.relativize(f).toString().replace('\\', '/') + ":" + (i + 1) + ": " + code + "  <- Outside.copy");
                        }
                    }
                }
            }
        }
        assertTrue(read > 300, "the app's sources were found: " + read + " files under " + root);
        assertEquals(List.of(), found, "the clipboard written past the door");
    }

    @Test
    void thePatternFindsWhatItIsFor() {
        // the app's copies as they were before the door (CopyableText, FindDroneDialog, LastKnownDialog, MainWindow, MapView)
        for (String past : List.of("        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);",
                "            if (text != null) Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);",
                "                    .setContents(new StringSelection(log.getText()), null);",
                "        java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(text), null);",
                "                .setContents(new java.awt.datatransfer.StringSelection(grid), null));",
                "        Clipboard cb = Toolkit.getDefaultToolkit().getSystemClipboard(); cb.setContents(t, this);",
                "        Transferable t = new StringSelection(s);",
                "        field.getTransferHandler().exportToClipboard(field, clipboard, TransferHandler.COPY);")) {
            assertTrue(CLIPBOARD_WRITE.matcher(past).find(), past);
        }
        for (String fine : List.of("        de.droiddrone.pc.Outside.copy(text); // Q-73 (2026-11-26): through the door",
                "        copyGrid.addActionListener(e -> de.droiddrone.pc.Outside.copy(grid));",
                "        Route copy = r.copy();",
                "        String text = copyText(selected(), format.get());",
                "        copy.setToolTipText(\"Name, grid and time to the clipboard\");",
                "        Transferable t = Toolkit.getDefaultToolkit().getSystemClipboard().getContents(null);")) {
            assertFalse(CLIPBOARD_WRITE.matcher(fine).find(), fine);
        }
    }

    /** The bench's door: each copy written down whole, in order; the PC's clipboard not asked. */
    @Test
    void inTheBenchTheCopyIsWrittenDownNotPutOnTheClipboard() throws Exception {
        BenchDoors doors = new BenchDoors(null);
        Outside.use(doors);
        Outside.copy("32V NM 97254 42617");
        Outside.copy("59.913900, 10.752200");
        // a copy of the app's own through it: the map's pin (its right-click Copy) - the text it returns is the one copied
        String pin = MapView.copyPosition(Coordinates.Format.MGRS, new Pins.Pin("A", 59.9139, 10.7522), null, null, null);
        assertEquals(List.of("32V NM 97254 42617", "59.913900, 10.752200", pin), doors.copied());
        assertEquals(pin, doors.lastCopied());
        assertEquals(3, doors.asked("copy").size(), doors.asked().toString());
        assertTrue(doors.asked("browse").isEmpty() && doors.asked("open").isEmpty(), "a copy is nothing else: " + doors.asked());
        doors.forget();
        assertNull(doors.lastCopied(), "forgotten");
        assertEquals(List.of(), doors.copied());
    }

    /**
     * The app's door: on the PC's clipboard, as before Q-73. Not on a PC without a screen, nor over a clipboard that holds
     * something other than text (it could not be put back); a text there is put back afterwards. Only when asked
     * (DRAUPNE_REAL_CLIPBOARD=1, 2026-11-26): the suite runs on the pilot's own PC and never touches its clipboard.
     */
    @Test
    void inTheAppTheCopyIsOnTheClipboard() throws Exception {
        assumeTrue("1".equals(System.getenv("DRAUPNE_REAL_CLIPBOARD")), "the real clipboard only when asked");
        assumeFalse(GraphicsEnvironment.isHeadless(), "no screen: no clipboard");
        Outside.use(null);
        Clipboard cb = Toolkit.getDefaultToolkit().getSystemClipboard();
        Transferable before = busy(() -> cb.getContents(null));
        boolean hadText = before != null && before.isDataFlavorSupported(DataFlavor.stringFlavor);
        assumeFalse(before != null && !hadText && before.getTransferDataFlavors().length > 0,
                "the clipboard holds something other than text: left as it is");
        String old = hadText ? busy(() -> (String) before.getTransferData(DataFlavor.stringFlavor)) : null;
        String text = "DRAUPNE Link door test " + System.nanoTime();
        try {
            busy(() -> {
                Outside.copy(text);
                return null;
            });
            assertEquals(text, busy(() -> (String) cb.getContents(null).getTransferData(DataFlavor.stringFlavor)), "the copy is on the clipboard");
        } finally {
            if (old != null) {
                busy(() -> {
                    cb.setContents(new StringSelection(old), null);
                    return null;
                });
            }
        }
    }

    /** Windows' clipboard held a moment by another program ("cannot open system clipboard"): tried again, a second at most. */
    private static <T> T busy(Callable<T> call) throws Exception {
        for (int i = 0; ; i++) {
            try {
                return call.call();
            } catch (IllegalStateException e) {
                if (i >= 20) throw e;
                Thread.sleep(50);
            }
        }
    }
}
