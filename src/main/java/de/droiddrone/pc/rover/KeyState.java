package de.droiddrone.pc.rover;

import java.awt.event.KeyEvent;
import java.util.function.Consumer;

/**
 * The keyboard's REAL state as the operating system has it, for the keys KEYS drives with: a release Java never saw
 * (whatever lost it) is caught at the next poll. Only ever asked "is this key still down?" for a key KeyDrive holds as
 * down - a key is never set down from here (presses come only from key events, with the window focused).
 */
public interface KeyState {
    /**
     * This key (an AWT key code) is down now. Quick and never blocking (it runs on the stick path's thread).
     * @throws RuntimeException when the query fails (the caller falls back)
     */
    boolean down(int awtKeyCode);

    /** Windows' GetAsyncKeyState through JNA; null where there is none (not Windows, or JNA did not load) - said once. */
    static KeyState system(Consumer<String> log) {
        return Win.get(log);
    }

    /** Windows: user32's GetAsyncKeyState (the high bit: down now). */
    final class Win implements KeyState {
        interface User32 extends com.sun.jna.Library {
            short GetAsyncKeyState(int vKey);
        }

        private static volatile Win instance;
        private static volatile boolean said;
        private final User32 user32;

        private Win(User32 user32) {
            this.user32 = user32;
        }

        static KeyState get(Consumer<String> log) {
            Win w = instance;
            if (w != null) return w;
            String why;
            if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows")) {
                why = "not Windows";
            } else {
                try {
                    w = new Win(com.sun.jna.Native.load("user32", User32.class));
                    w.down(KeyEvent.VK_W); // one call: it works here
                    instance = w;
                    return w;
                } catch (Throwable t) {
                    why = "the key query did not load (" + t.getClass().getSimpleName() + ")";
                }
            }
            if (!said && log != null) {
                said = true;
                log.accept("Keys: " + why + " - a held key is kept by the keyboard's repeats (let go after 1.5 s without).");
            }
            return null;
        }

        @Override
        public boolean down(int awtKeyCode) {
            return (user32.GetAsyncKeyState(vk(awtKeyCode)) & 0x8000) != 0;
        }

        /** AWT's key codes are Windows' for the letters, arrows, Space, Page Up / Down and Home; Enter is VK_RETURN. */
        static int vk(int awt) {
            return awt == KeyEvent.VK_ENTER ? 0x0D : awt;
        }
    }
}
