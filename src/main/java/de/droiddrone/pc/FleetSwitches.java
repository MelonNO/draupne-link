package de.droiddrone.pc;

/**
 * Fleet PRD E4 / FA4 / GU-7: DISCARD LEAD and CALL RESERVE are switches on the pilot's radio, read here - not functions
 * of the flight controller. Each is an AUX channel of the stick frames (default AUX5 and AUX6); a flip from low to
 * high is one press. A switch must sit low for {@link #ARM_MS} before its flip counts (a channel that starts high, or
 * jitters round the middle, never fires), and a press is followed by {@link #HOLD_OFF_MS} in which it can't fire
 * again. Asked once a stick frame on the stick thread: a few compares, no allocation.
 */
public final class FleetSwitches {
    public static final String DISCARD_LEAD_KEY = "fleet.discardLeadAux", CALL_RESERVE_KEY = "fleet.callReserveAux";
    public static final int DEFAULT_DISCARD_LEAD_AUX = 5, DEFAULT_CALL_RESERVE_AUX = 6;
    /** Above this a switch is up, below LOW_US down; between them it keeps what it was. */
    static final int HIGH_US = 1700, LOW_US = 1300;
    static final long ARM_MS = 300, HOLD_OFF_MS = 1000;

    public static final int NONE = 0, DISCARD_LEAD = 1, CALL_RESERVE = 2;

    private final int discardChannel, reserveChannel;
    private final Edge discard = new Edge();
    private final Presses reserve = new Presses();

    /** @param discardAux AUX number (1 = AUX1, frame channel 4 + aux); 0: not on the radio */
    public FleetSwitches(int discardAux, int reserveAux) {
        discardChannel = discardAux <= 0 ? -1 : 3 + discardAux;
        reserveChannel = reserveAux <= 0 ? -1 : 3 + reserveAux;
    }

    /** The radio's switches as set; none unless the pilot put them on the radio (AUX5 / AUX6 may be other things). */
    public static FleetSwitches from(PcConfig config) {
        if (!onRadio(config)) return new FleetSwitches(0, 0);
        return new FleetSwitches(aux(config.getString(DISCARD_LEAD_KEY), DEFAULT_DISCARD_LEAD_AUX),
                aux(config.getString(CALL_RESERVE_KEY), DEFAULT_CALL_RESERVE_AUX));
    }

    /** GU-7: the pilot has put the fleet's switches on the radio (calibration asks for them). */
    public static final String ON_RADIO_KEY = "fleet.switchesOnRadio";

    public static boolean onRadio(PcConfig config) {
        return "true".equalsIgnoreCase(config.getString(ON_RADIO_KEY));
    }

    /** The settings that put them on the radio (AUX5, AUX6) or take them off. */
    public static java.util.Map<String, String> settings(boolean on) {
        return java.util.Map.of(ON_RADIO_KEY, on ? "true" : "false", DISCARD_LEAD_KEY, String.valueOf(DEFAULT_DISCARD_LEAD_AUX),
                CALL_RESERVE_KEY, String.valueOf(DEFAULT_CALL_RESERVE_AUX));
    }

    public static int aux(String saved, int fallback) {
        if (saved == null || saved.isBlank()) return fallback;
        try {
            int a = Integer.parseInt(saved.trim());
            return a >= 0 && a <= 12 ? a : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * One stick frame (the frame's channel values in microseconds, AETR then AUX1...). Returns DISCARD_LEAD when that
     * switch was flipped up just now; CALL_RESERVE with the number of presses in its row ({@link #calls}, {@link #kind})
     * {@link #PRESS_WINDOW_MS} after the row's last press (DISCARD LEAD first should both come in one frame - the next
     * frame gives the other), else NONE.
     */
    public int onFrame(short[] channels, int count, long nowMs) {
        int out = NONE;
        if (discardChannel >= 0 && discardChannel < count && discard.flip(channels[discardChannel], nowMs)) out = DISCARD_LEAD;
        int calls = reserveChannel >= 0 && reserveChannel < count ? reserve.onFrame(channels[reserveChannel], nowMs) : 0;
        if (calls > 0) {
            if (out == NONE) return CALL_RESERVE | calls << 8; // pressed calls times: that many reserves
            reserve.again(calls); // DISCARD LEAD this frame: the calls go out with the next one
        }
        return out;
    }

    /** CALL RESERVE's presses in a row: each within this long of the last counts; this long after the last, they go out. */
    static final long PRESS_WINDOW_MS = 600;
    /** Between two presses of a row the button need only be back down this long (a quick double press). */
    static final long DEBOUNCE_MS = 60;
    /** At most this many reserves called by one row of presses. */
    static final int MAX_PRESSES = 9;

    /** The number of reserves a CALL_RESERVE event asks for (1 for a plain CALL_RESERVE). */
    public static int calls(int event) {
        return Math.max(1, event >>> 8);
    }

    /** What an event is (NONE, DISCARD_LEAD, CALL_RESERVE), without its count. */
    public static int kind(int event) {
        return event & 0xff;
    }

    /**
     * CALL RESERVE's button (2026-11-24, the pilot: "pressed two times the two closest are called ... three times the
     * three closest"): presses in a row are counted - the first as any switch's (down {@link #ARM_MS} before it, not
     * within {@link #HOLD_OFF_MS} of the last row), the next ones after only {@link #DEBOUNCE_MS} down, each within
     * {@link #PRESS_WINDOW_MS} of the one before - and {@link #PRESS_WINDOW_MS} after the last the row goes out as its
     * count. A switch left up after its press is one press, as before.
     */
    private static final class Presses {
        private boolean up = true; // not known at first: taken as up, so a switch that starts up never fires
        private long lowSince = -1, lastPressAt, firedAt = Long.MIN_VALUE / 2;
        private int count, pending;

        int onFrame(int us, long now) {
            if (pending > 0) { // held back a frame for DISCARD LEAD
                int n = pending;
                pending = 0;
                return n;
            }
            if (us <= LOW_US) {
                if (up || lowSince < 0) lowSince = now;
                up = false;
            } else if (us >= HIGH_US) {
                boolean wasLow = !up;
                up = true;
                if (wasLow && lowSince >= 0) {
                    long low = now - lowSince;
                    lowSince = -1;
                    boolean counts = count == 0 ? low >= ARM_MS && now - firedAt >= HOLD_OFF_MS : low >= DEBOUNCE_MS;
                    if (counts && count < MAX_PRESSES) {
                        count++;
                        lastPressAt = now;
                    }
                }
            }
            if (count > 0 && now - lastPressAt >= PRESS_WINDOW_MS) {
                int n = count;
                count = 0;
                firedAt = now;
                return n;
            }
            return 0;
        }

        void again(int n) {
            pending = n;
        }
    }

    /** One switch: low long enough, then up = one flip. */
    private static final class Edge {
        private boolean up = true; // not known at first: taken as up, so a switch that starts up never fires
        private long lowSince = -1, firedAt = Long.MIN_VALUE / 2;
        boolean flip(int us, long now) {
            if (us <= LOW_US) {
                if (up || lowSince < 0) lowSince = now;
                up = false;
                return false;
            }
            if (us < HIGH_US) return false; // between: as it was
            boolean wasLow = !up;
            up = true;
            if (!wasLow) return false;
            boolean armed = lowSince >= 0 && now - lowSince >= ARM_MS;
            lowSince = -1;
            if (!armed || now - firedAt < HOLD_OFF_MS) return false;
            firedAt = now;
            return true;
        }
    }
}
