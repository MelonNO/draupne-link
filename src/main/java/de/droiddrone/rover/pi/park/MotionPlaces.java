package de.droiddrone.rover.pi.park;

import de.droiddrone.rover.RoverParkWire;

/**
 * Round 11 (O1, the pilot's DEMO session: "alert again (new motion)" about once a minute for the same cart): where one
 * overwatch event's motion has been, per camera view (a sweep's zones each have their own picture). OverwatchEvent (the
 * phone's rules, Common) counts any 5 s without a detection as new motion; the detector loses a thing for a few
 * seconds where it stops or turns (its tracks must travel), so something going to and fro rang again every minute.
 * The rover rings "again" only for motion somewhere the event's has not been: a detection whose middle lies outside
 * the boxes seen so far in that view, grown by {@link #MARGIN} of the picture. Pure; under the overwatch's lock.
 */
final class MotionPlaces {
    /** How far round what was seen still counts as the same place, of the picture's width and height. */
    static final float MARGIN = 0.08f;
    /** Per view (0..MAX_VIEWS-1; HOLD's one view is 0): {x0, y0, x1, y1} of all boxes seen, or null. */
    private final float[][] seen = new float[RoverParkWire.MAX_VIEWS][];
    private boolean any, elsewhere;

    /** A new event: nothing seen yet. */
    void clear() {
        java.util.Arrays.fill(seen, null);
        any = false;
        elsewhere = false;
    }

    /**
     * A detection's box (0..1 of the picture) in this view: noted. @return it lies where this event's motion has been;
     * false for the event's very first, and for one somewhere new (remembered until {@link #takeElsewhere}).
     */
    boolean note(int view, float x, float y, float w, float h) {
        int v = Math.max(0, Math.min(seen.length - 1, view));
        float cx = x + w / 2, cy = y + h / 2;
        float[] s = seen[v];
        boolean known = s != null && cx >= s[0] - MARGIN && cx <= s[2] + MARGIN && cy >= s[1] - MARGIN && cy <= s[3] + MARGIN;
        if (!known && any) elsewhere = true;
        if (s == null) {
            seen[v] = new float[]{x, y, x + w, y + h};
        } else {
            s[0] = Math.min(s[0], x);
            s[1] = Math.min(s[1], y);
            s[2] = Math.max(s[2], x + w);
            s[3] = Math.max(s[3], y + h);
        }
        any = true;
        return known;
    }

    /** Motion somewhere new was seen since the last call (or the event's start): an "again" may ring. Cleared. */
    boolean takeElsewhere() {
        boolean e = elsewhere;
        elsewhere = false;
        return e;
    }
}
