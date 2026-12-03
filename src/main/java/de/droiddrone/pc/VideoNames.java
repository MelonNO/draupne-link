package de.droiddrone.pc;

import de.droiddrone.pc.ControlLink.Tier;
import de.droiddrone.pc.ControlLink.VideoMode;

/**
 * The video modes' names as the user reads them, in one place (rover round 11, the pilot: "Change the mode names, to
 * high medium low and keep survival"): HIGH (the sharp tier, 1080p; was SHARP), MEDIUM (the normal picture, 720p; was
 * NORMAL), LOW (bad coverage mode, 640x360; was ROBUST) and SURVIVAL - in VIDEO > Video, its log lines and tooltip, the
 * tier changes in the log, the OSD's tag and OBSERVE's tile.
 * <p>
 * Only the words: the enums ({@link VideoMode}, {@link Tier}), the saved setting (VIDEO saves "sharp", "normal",
 * "robust" as before, and a saved one still loads) and the wire stay as they were. The power mode NORMAL is another
 * thing and keeps its name.
 */
public final class VideoNames {
    private VideoNames() {
    }

    /** A tier's name: HIGH, MEDIUM, LOW, SURVIVAL. */
    public static String of(Tier tier) {
        return switch (tier) {
            case SHARP -> "HIGH";
            case NORMAL -> "MEDIUM";
            case ROBUST -> "LOW";
            case SURVIVAL -> "SURVIVAL";
        };
    }

    /** A VIDEO choice's name: AUTO, or the name of the tier it holds. */
    public static String of(VideoMode mode) {
        Tier tier = mode.forced();
        return tier == null ? "AUTO" : of(tier);
    }

    /** VIDEO > Video's choices in {@link VideoMode}'s order (the row's index is the mode's ordinal). */
    public static String[] choices() {
        VideoMode[] modes = VideoMode.values();
        String[] names = new String[modes.length];
        for (int i = 0; i < modes.length; i++) names[i] = of(modes[i]);
        return names;
    }

    /**
     * What the log says when VIDEO > Video is chosen.
     * @param high   the sharp tier's size and bitrate from the settings ("1920x1080, up to 8 Mbit/s")
     * @param medium the normal picture's ("1280x720, up to 4 Mbit/s")
     */
    public static String chosen(VideoMode mode, String high, String medium) {
        return switch (mode) {
            case AUTO -> "Video: AUTO - " + of(Tier.SHARP) + " after " + TierPolicy.SHARP_AFTER_MS / 1000 + " s calm at top bitrate; "
                    + of(Tier.ROBUST) + ", then " + of(Tier.SURVIVAL) + ", when the link is weak.";
            case SHARP -> "Video: always " + of(mode) + " - " + high + ".";
            case NORMAL -> "Video: always " + of(mode) + " - " + medium + ".";
            case ROBUST -> "Video: always " + of(mode) + " - 640x360, up to 1 Mbit/s, key frames twice.";
            case SURVIVAL -> "Video: always " + of(mode) + " - 480x270, 15 fps, up to 250 kbit/s.";
        };
    }

    /** VIDEO > Video's tooltip: what each choice is (high, medium as for {@link #chosen}). */
    public static String tip(String high, String medium) {
        return "<html>AUTO picks by the link.<br>" + of(Tier.SHARP) + " " + high + "<br>" + of(Tier.NORMAL) + " " + medium
                + "<br>" + of(Tier.ROBUST) + " 640x360, up to 1 Mbit/s, key frames twice<br>" + of(Tier.SURVIVAL)
                + " 480x270, 15 fps, up to 250 kbit/s<br>Takes effect at once.</html>";
    }
}
