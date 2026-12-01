package de.droiddrone.pc.gui;

import de.droiddrone.pc.Outside;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.Popup;
import javax.swing.PopupFactory;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.Component;
import java.awt.Point;
import java.awt.datatransfer.Clipboard;
import java.util.function.Consumer;

/**
 * Text to the system clipboard, for every COPY of the app (F-114). Windows lets one program at a time open its
 * clipboard; while another holds it (a clipboard manager, a remote desktop, a program copying at that moment) Java's
 * {@code setContents} throws IllegalStateException ("cannot open system clipboard"). Each COPY let that out on the
 * Swing thread: nothing copied, nothing said - the lost drone's position among them. Now a busy clipboard is tried
 * again, {@link #TRIES} times {@link #PAUSE_MS} apart (half a second, on a Swing timer: the window goes on), and if it
 * stays busy the place that was pressed says so for a moment: {@link #BUSY}. Each try goes through the app's clipboard
 * door, {@link Outside#copy(Clipboard, String)} (Q-73, the pilot: "the door"): the clipboard in the app, the test
 * bench's record in a sealed run (a stand-in's copy is never busy, so it is taken at the first try).
 */
final class ClipboardCopy {
    /** What a COPY says when the clipboard stayed busy. */
    static final String BUSY = "The clipboard is busy - press again.";
    static final int TRIES = 10;
    static final int PAUSE_MS = 50;
    /** How long the note stays. */
    static final int NOTE_MS = 1800;

    private ClipboardCopy() {
    }

    /**
     * Puts the text on the clipboard. On the Swing thread; {@code copied} runs there once it is on it. When the clipboard
     * stays busy, a note says so next to {@code where} (at {@code at} in it; null: its middle), or nothing is shown when
     * {@code where} is null or not on the screen - then {@code busy} is the caller's way to say it.
     */
    static void copy(String text, Component where, Point at, Runnable copied, Runnable busy) {
        copy(null, text, TRIES, PAUSE_MS, ok -> {
            if (ok) {
                if (copied != null) copied.run();
                return;
            }
            if (busy != null) busy.run();
            note(where, at);
        });
    }

    /** As {@link #copy(String, Component, Point, Runnable, Runnable)}, with nothing more to do either way. */
    static void copy(String text, Component where, Point at) {
        copy(text, where, at, null, null);
    }

    /**
     * The tries: the first now, the next ones on a Swing timer, {@code pauseMs} apart; {@code done} gets whether the text
     * went on the clipboard (on the Swing thread when called there). {@code clipboard} null: the PC's, through the door.
     */
    static void copy(Clipboard clipboard, String text, int tries, int pauseMs, Consumer<Boolean> done) {
        if (put(clipboard, text)) {
            done.accept(true);
            return;
        }
        if (tries <= 1) {
            done.accept(false);
            return;
        }
        int[] left = {tries - 1};
        Timer retry = new Timer(pauseMs, null);
        retry.addActionListener(e -> {
            left[0]--;
            boolean ok = put(clipboard, text);
            if (ok || left[0] <= 0) {
                retry.stop();
                done.accept(ok);
            }
        });
        retry.start();
    }

    /** One try, through the door (Q-73); false when another program holds the clipboard. */
    static boolean put(Clipboard clipboard, String text) {
        try {
            Outside.copy(clipboard, text);
            return true;
        } catch (IllegalStateException busy) {
            return false;
        }
    }

    /** The busy note beside the place that was pressed, for a moment. */
    private static void note(Component where, Point at) {
        if (where == null || !where.isShowing()) return;
        try {
            JLabel label = new JLabel(BUSY);
            label.setOpaque(true);
            label.setBackground(Theme.PANEL_2);
            label.setForeground(Theme.WARN);
            label.setFont(Theme.font(java.awt.Font.PLAIN, 13f));
            label.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.WARN), BorderFactory.createEmptyBorder(4, 8, 4, 8)));
            Point p = at != null ? new Point(at) : new Point(where.getWidth() / 2, where.getHeight() / 2);
            SwingUtilities.convertPointToScreen(p, where);
            Popup popup = PopupFactory.getSharedInstance().getPopup(where, label, p.x, p.y);
            popup.show();
            Timer hide = new Timer(NOTE_MS, e -> popup.hide());
            hide.setRepeats(false);
            hide.start();
        } catch (RuntimeException e) {
            // a note that can't be shown: the copy is still not made, and the caller's busy line says it where it has one
        }
    }
}
