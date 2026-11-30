package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.ClipboardOwner;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-114: every COPY of the app goes through ClipboardCopy, which tries a busy clipboard again and says when it stays
 * busy. Before, each COPY called setContents itself, and a clipboard held by another program threw "cannot open
 * system clipboard" on the Swing thread: nothing copied, nothing said (the bench's random presser, 2026-11-28).
 */
class ClipboardCopyTest {
    /** A clipboard another program holds for its first opens, as Windows' is while held: setContents throws. */
    private static final class Held extends Clipboard {
        private int busyFor;
        int opens;
        final List<String> taken = new ArrayList<>();

        Held(int busyFor) {
            super("held");
            this.busyFor = busyFor;
        }

        @Override
        public synchronized void setContents(Transferable contents, ClipboardOwner owner) {
            opens++;
            if (busyFor-- > 0) throw new IllegalStateException("cannot open system clipboard");
            try {
                taken.add((String) contents.getTransferData(DataFlavor.stringFlavor));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }
    }

    /** Runs the copy on the Swing thread, as a press does, and waits for its answer. */
    private static Boolean copied(Held clipboard, String text, int tries) throws Exception {
        AtomicReference<Boolean> answer = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        SwingUtilities.invokeAndWait(() -> ClipboardCopy.copy(clipboard, text, tries, 5, ok -> {
            assertTrue(SwingUtilities.isEventDispatchThread(), "the answer on the Swing thread");
            answer.set(ok);
            done.countDown();
        }));
        assertTrue(done.await(10, TimeUnit.SECONDS), "an answer");
        return answer.get();
    }

    @Test
    void aFreeClipboardTakesTheTextAtOnce() throws Exception {
        Held free = new Held(0);
        assertTrue(copied(free, "33V UN 12345 67890", ClipboardCopy.TRIES));
        assertEquals(List.of("33V UN 12345 67890"), free.taken);
        assertEquals(1, free.opens);
    }

    @Test
    void aClipboardHeldForAMomentTakesItAtALaterTry() throws Exception {
        Held held = new Held(3);
        assertTrue(copied(held, "59.912345, 10.754321", ClipboardCopy.TRIES), "copied once the other program let go");
        assertEquals(List.of("59.912345, 10.754321"), held.taken);
        assertEquals(4, held.opens);
    }

    @Test
    void aClipboardThatStaysHeldIsSaidNotTakenAndNothingIsThrown() throws Exception {
        Held held = new Held(1000);
        assertFalse(copied(held, "the log", ClipboardCopy.TRIES), "said: not copied");
        assertTrue(held.taken.isEmpty());
        assertEquals(ClipboardCopy.TRIES, held.opens, "tried as often as it says, then let be");
        assertEquals("The clipboard is busy - press again.", ClipboardCopy.BUSY);
    }

    @Test
    void halfASecondAtMost() {
        assertTrue((ClipboardCopy.TRIES - 1) * ClipboardCopy.PAUSE_MS <= 500, "a busy clipboard is not waited for longer than half a second");
    }

    /** The app's sources are read: no COPY of its own puts text on the clipboard but through ClipboardCopy. */
    @Test
    void everyCopyOfTheAppGoesThroughIt() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        Path main = root.resolve("src/main/java");
        List<String> own = new ArrayList<>();
        try (Stream<Path> files = Files.walk(main)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (f.getFileName().toString().equals("ClipboardCopy.java")) continue;
                String text = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                if (text.contains("getSystemClipboard().setContents") || text.contains(".setContents(new StringSelection")
                        || text.contains(".setContents(new java.awt.datatransfer.StringSelection")) {
                    own.add(main.relativize(f).toString());
                }
            }
        }
        assertEquals(List.of(), own, "a COPY that puts text on the clipboard itself");
    }
}
