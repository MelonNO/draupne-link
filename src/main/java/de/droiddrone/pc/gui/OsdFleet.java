package de.droiddrone.pc.gui;

import java.awt.image.BufferedImage;
import java.util.List;

/**
 * Fleet PRD GU-5: what the OSD shows of the fleet, made once a refresh by FleetOps (never on the stick or video path) and
 * handed to the renderer with the rest of the OSD's data. Every field may be null / NaN: then its element draws nothing.
 *
 * @param reserves   AL-5: "+2 RESERVES: R1 1:20  R2 2:05" (ReserveQueue.osdLine), null none
 * @param group      the follower group: "GROUP 6", null none
 * @param edgeM      the lead's distance to the group's edge (negative: inside the keep-out zone), NaN none
 * @param floorM     the group's floor above the ground, NaN none
 * @param gnss       the flown drone's GNSS word: GNSS, NO FIX, GNSS LOST; null not ArduPilot / not known
 * @param traffic    AC-8: "TRAFFIC 14 M NE  -3 M"; 2026-11-24 also the group giving way to the lead and drones the group
 *                   saw near the lead; null none
 * @param homeNow    FD-5: "LEFT 6:20" or "HOME NOW", null not known
 * @param homeAlarm  HOME NOW: the trip home needs the rest of the battery
 * @param leadDown   FL-4: the lead landed or disarmed with the group up
 * @param minis      AL-20: the launch mini-views, oldest first (the recording leaves them out)
 * @param notice     2026-11-24: why CALL RESERVE / DISCARD LEAD did nothing, for a few seconds (null: none)
 * @param landing    2026-11-24, the pilot ("If any of the group flight drones need to land a OSD warning should pop up"):
 *                   "MOBILEMIKE LANDING - BATT 18 %", one line each while it lasts; empty none
 * @param formation  2026-11-24, the pilot ("a reserve status on the top above the compass"): the formation and the drones
 *                   on their way to it; null none (no group, no call)
 * @param groupBearingDeg 2026-11-24, the pilot (an "AR" arrow to the formation): the formation's centre from the flown
 *                   drone, degrees true; NaN none
 * @param groupDistM how far that is, m; NaN none
 * @param safety     D12 (review 2026-11-25): the arm and safety line (ARM HELD, STUCK IN GUIDED ...) while it holds - a
 *                   line of its own beside the fleet's notice and LEAD DOWN (before, one line: the last writer won); null none
 */
record OsdFleet(String reserves, String group, double edgeM, double floorM, String gnss, String traffic, String homeNow,
                boolean homeAlarm, boolean leadDown, List<Mini> minis, String notice, List<String> landing, Formation formation,
                double groupBearingDeg, double groupDistM, String safety) {
    OsdFleet {
        minis = minis == null ? List.of() : minis;
        landing = landing == null ? List.of() : shortNames(landing);
        // 2026-11-24, the pilot: "Remove mobile from all names in the OSD" - every text here as the OSD shows it
        reserves = shortNames(reserves);
        group = shortNames(group);
        traffic = shortNames(traffic);
        homeNow = shortNames(homeNow);
        notice = shortNames(notice);
    }

    OsdFleet(String reserves, String group, double edgeM, double floorM, String gnss, String traffic, String homeNow,
             boolean homeAlarm, boolean leadDown, List<Mini> minis, String notice, List<String> landing, Formation formation,
             double groupBearingDeg, double groupDistM) {
        this(reserves, group, edgeM, floorM, gnss, traffic, homeNow, homeAlarm, leadDown, minis, notice, landing, formation,
                groupBearingDeg, groupDistM, null);
    }

    /** A phone's name as the OSD shows it: without a leading "Mobile" (MobileOscar: Oscar; MOBILEOSCAR: OSCAR). */
    static String shortName(String name) {
        return shortNames(name);
    }

    private static final java.util.regex.Pattern MOBILE = java.util.regex.Pattern.compile("(?i)\\bmobile(?=[a-z0-9])");

    /** Every name in a text as the OSD shows it ({@link #shortName}); null stays null. */
    static String shortNames(String text) {
        return text == null || text.isEmpty() ? text : MOBILE.matcher(text).replaceAll("");
    }

    private static List<String> shortNames(List<String> lines) {
        List<String> out = new java.util.ArrayList<>(lines.size());
        for (String l : lines) out.add(shortNames(l));
        return List.copyOf(out);
    }

    OsdFleet(String reserves, String group, double edgeM, double floorM, String gnss, String traffic, String homeNow,
             boolean homeAlarm, boolean leadDown, List<Mini> minis, String notice) {
        this(reserves, group, edgeM, floorM, gnss, traffic, homeNow, homeAlarm, leadDown, minis, notice, List.of(), null, Double.NaN, Double.NaN);
    }

    OsdFleet(String reserves, String group, double edgeM, double floorM, String gnss, String traffic, String homeNow,
             boolean homeAlarm, boolean leadDown, List<Mini> minis) {
        this(reserves, group, edgeM, floorM, gnss, traffic, homeNow, homeAlarm, leadDown, minis, null);
    }

    /**
     * One launching reserve's corner view: its picture (null: none yet), name, status word, height above take-off and
     * the floor it climbs to, and whether the launch failed (its last picture held, red).
     */
    record Mini(String name, BufferedImage picture, String status, double heightM, double floorM, boolean failed) {
        Mini {
            name = shortNames(name);
        }
    }

    /**
     * The formation's status block over the compass.
     *
     * @param inFormation drones in their cells now
     * @param members     drones in the group (in their cells or on their way in)
     * @param heightM     the formation's height above its drones' homes (median), NaN not known
     * @param coming      the drones called or joining and not in place yet, one each: "ALPHA BEEPING"
     */
    record Formation(int inFormation, int members, double heightM, List<String> coming) {
        Formation {
            coming = coming == null ? List.of() : shortNames(coming);
        }

        /**
         * The line's start: "FORMATION 3/4 ALT 62 M", or "NO FORMATION YET" with calls only. 2026-11-27 B13g (Q-99 demo;
         * the DEMO bench scene: "FORMATION 6/6 65 M" over "FORMATION 75 M" by the arrow - a height and a distance read
         * alike): its height says ALT, as the OSD's own ALT; the arrow's distance says AWAY (OsdRenderer.groupArrowText).
         */
        String head() {
            if (members <= 0) return "NO FORMATION YET";
            return "FORMATION " + inFormation + "/" + members + (Double.isNaN(heightM) ? "" : " ALT " + Math.round(heightM) + " M");
        }

        /** Its parts, the head first: one line on the OSD, the drones after the head. */
        List<String> lines() {
            List<String> out = new java.util.ArrayList<>(1 + coming.size());
            out.add(head());
            out.addAll(coming);
            return out;
        }

        /** Between the line's parts. */
        static final String GAP = "  \u00b7  ";

        /**
         * 2026-11-24, the pilot ("it should be a line at the top instead of each element being on top of each other"):
         * the one line that fits fits(text) - all of it; else each drone's first word only ("ALPHA CLIMBING"); else as
         * many drones as fit and "+2 MORE". Never wrapped.
         */
        String line(java.util.function.Predicate<String> fits) {
            String all = join(head(), coming, coming.size());
            if (fits.test(all)) return all;
            List<String> brief = new java.util.ArrayList<>(coming.size());
            for (String c : coming) {
                String[] w = c.trim().split("\\s+");
                brief.add(w.length >= 2 ? w[0] + " " + w[1] : c);
            }
            for (int n = brief.size(); n >= 0; n--) {
                String s = join(head(), brief, n);
                if (n < brief.size()) s += GAP + "+" + (brief.size() - n) + " MORE";
                if (fits.test(s) || n == 0) return s;
            }
            return head();
        }

        private static String join(String head, List<String> parts, int n) {
            StringBuilder sb = new StringBuilder(head);
            for (int i = 0; i < n; i++) sb.append(GAP).append(parts.get(i));
            return sb.toString();
        }
    }

    static final OsdFleet NONE = new OsdFleet(null, null, Double.NaN, Double.NaN, null, null, null, false, false, List.of());

    /** The same without the mini-views: what the lead's OSD recording keeps (AL-21). */
    OsdFleet withoutMinis() {
        return minis.isEmpty() ? this : new OsdFleet(reserves, group, edgeM, floorM, gnss, traffic, homeNow, homeAlarm, leadDown, List.of(),
                notice, landing, formation, groupBearingDeg, groupDistM, safety);
    }

    /** The OSD editor's sample: every element with something to draw. */
    static OsdFleet sample() {
        return new OsdFleet("+2 RESERVES: R1 1:20  R2 2:05", "GROUP 6", 42, 40, "GNSS", "TRAFFIC 14 M NE  -3 M", "LEFT 6:20", false,
                true, List.of(new Mini("R1", null, "CLIMBING", 12, 40, false)), null, List.of("F3 LANDING - BATT 18 %"),
                new Formation(4, 5, 62, List.of("R1 CLIMBING 12 M", "R2 BEEPING")), 40, 240);
    }
}
