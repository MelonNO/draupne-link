package de.droiddrone.pc.gui;

import java.util.Locale;

/**
 * FLEET MANAGEMENT (1.0.52): what one phone's card in the map window shows, worked out once a second by the main
 * window; and the pure rules behind it (its badge, the texts), for the tests. Unknown is unknown: NaN, -1, null.
 */
final class FleetCards {
    private FleetCards() {
    }

    /** "Not known" for temperatures (tenths of a degree, or whole degrees). */
    static final int NO_TEMP = Integer.MIN_VALUE;
    /** nextCheckMs: always listening (no countdown). */
    static final long LISTENING = Long.MAX_VALUE;

    /**
     * One card.
     * @param kind          the map's sign for it
     * @param badge         ACTIVE / CONNECTED / STANDBY / ASLEEP / OVERWATCH / LOST / UNKNOWN
     * @param cellVolts     the drone's battery per cell, NaN unknown
     * @param cellAgeMs     how old that is (0 live, -1 unknown)
     * @param phonePercent  the phone's battery, -1 unknown
     * @param nextCheckMs   time to its next check-in, -1 none, {@link #LISTENING}
     * @param intervalMin   its CHECK EVERY (SleepCheck; 255 always listening), 0 unknown
     * @param heardAgoMs    since it was last heard, -1 never
     * @param signal        mobile bars 0-4, -1 unknown
     * @param gpsFix        1 fix, 0 none, -1 unknown
     * @param events        overwatch events this PC has of it
     * @param lastEventWall the last one's time, 0 none
     * @param phoneTempDeci the phone's battery temperature, tenths of a degree, {@link #NO_TEMP}
     * @param fcTempC       the flight controller's core temperature, {@link #NO_TEMP}
     * @param queued        "DEEP SLEEP" and so on while a mode waits for the phone, else null
     * @param note          why its buttons can't be used now (short), else null
     * @param queuedAgoMs   since that mode was queued (2026-11-10, the pilot: "inform the user for how long since that
     *                      command was cued"), -1 none or unknown
     * @param blind         1.0.64: it overwatches, but its camera gives the motion detection no pictures - it sees
     *                      nothing (this PC's own word; the spectators' mirror doesn't carry it)
     */
    record Card(String name, boolean virtual, MapView.Kind kind, String badge, double cellVolts, long cellAgeMs, int phonePercent,
                boolean charging, long nextCheckMs, int intervalMin, long heardAgoMs, int signal, int gpsFix, int sats,
                int events, long lastEventWall, int phoneTempDeci, int fcTempC, String queued, String note, long queuedAgoMs,
                boolean blind, String was, String fc, boolean reserve, double heightM, String state, boolean overdue,
                boolean follower, int autopilot) {
        /** Before 2026-11-24's AUTOPILOT signs (autopilot: DroneIcons.AP_* - TAKEOFF while launching, an armed drone's mode). */
        Card(String name, boolean virtual, MapView.Kind kind, String badge, double cellVolts, long cellAgeMs, int phonePercent,
             boolean charging, long nextCheckMs, int intervalMin, long heardAgoMs, int signal, int gpsFix, int sats,
             int events, long lastEventWall, int phoneTempDeci, int fcTempC, String queued, String note, long queuedAgoMs,
             boolean blind, String was, String fc, boolean reserve, double heightM, String state, boolean overdue, boolean follower) {
            this(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs, signal,
                    gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, fc, reserve,
                    heightM, state, overdue, follower, DroneIcons.AP_NONE);
        }

        /** Rover work (2026-12-01): a ground vehicle's card - its name is a rover's (RoverAlpha ...): the name is the kind. */
        boolean ground() {
            return de.droiddrone.pc.Names.kindOf(name) == de.droiddrone.pc.Names.Kind.ROVER;
        }

        /** This card with its AUTOPILOT sign's code (DroneIcons.AP_*; AP_NONE: none). */
        Card withAutopilot(int code) {
            if (code == autopilot) return this;
            return new Card(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs,
                    signal, gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, fc, reserve,
                    heightM, state, overdue, follower, code);
        }

        /** Before 2026-11-24's follower sign on FLEET's rows. */
        Card(String name, boolean virtual, MapView.Kind kind, String badge, double cellVolts, long cellAgeMs, int phonePercent,
             boolean charging, long nextCheckMs, int intervalMin, long heardAgoMs, int signal, int gpsFix, int sats,
             int events, long lastEventWall, int phoneTempDeci, int fcTempC, String queued, String note, long queuedAgoMs,
             boolean blind, String was, String fc, boolean reserve, double heightM, String state, boolean overdue) {
            this(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs, signal,
                    gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, fc, reserve,
                    heightM, state, overdue, false);
        }

        /** This card in a lead's group or not (the follower sign, coloured by its state word when out of its place). */
        Card withFollower(boolean on) {
            if (on == follower) return this;
            return new Card(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs,
                    signal, gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, fc, reserve,
                    heightM, state, overdue, on, autopilot);
        }

        /** Before the SIGNAL icons (2026-11-24): no CHECK-IN OVERDUE badge. */
        Card(String name, boolean virtual, MapView.Kind kind, String badge, double cellVolts, long cellAgeMs, int phonePercent,
             boolean charging, long nextCheckMs, int intervalMin, long heardAgoMs, int signal, int gpsFix, int sats,
             int events, long lastEventWall, int phoneTempDeci, int fcTempC, String queued, String note, long queuedAgoMs,
             boolean blind, String was, String fc, boolean reserve, double heightM, String state) {
            this(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs, signal,
                    gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, fc, reserve,
                    heightM, state, false);
        }

        /** 2026-11-24 (the pilot's SIGNAL icons): this card with its check-in overdue (a resting phone not heard on time) or not. */
        Card withOverdue(boolean on) {
            if (on == overdue) return this;
            return new Card(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs,
                    signal, gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, fc, reserve,
                    heightM, state, on, follower, autopilot);
        }

        /**
         * Before 2026-11-24 (the pilot: "Make the height and state appear in the fleet management"): no height (m above its
         * home, NaN: not known) nor fleet state word (IN GROUP, HOLDING AT 40 M ...; null: none) on its row.
         */
        Card(String name, boolean virtual, MapView.Kind kind, String badge, double cellVolts, long cellAgeMs, int phonePercent,
             boolean charging, long nextCheckMs, int intervalMin, long heardAgoMs, int signal, int gpsFix, int sats,
             int events, long lastEventWall, int phoneTempDeci, int fcTempC, String queued, String note, long queuedAgoMs,
             boolean blind, String was, String fc, boolean reserve) {
            this(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs, signal,
                    gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, fc, reserve,
                    Double.NaN, null);
        }

        /** Before 2026-11-24: no SAFE TO AUTOLAUNCH badge (fleet AL-1). */
        Card(String name, boolean virtual, MapView.Kind kind, String badge, double cellVolts, long cellAgeMs, int phonePercent,
             boolean charging, long nextCheckMs, int intervalMin, long heardAgoMs, int signal, int gpsFix, int sats,
             int events, long lastEventWall, int phoneTempDeci, int fcTempC, String queued, String note, long queuedAgoMs,
             boolean blind, String was, String fc) {
            this(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs, signal,
                    gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, fc, false);
        }

        /** Up to 1.0.71: no flight controller type said (fleet PRD AP-1). */
        Card(String name, boolean virtual, MapView.Kind kind, String badge, double cellVolts, long cellAgeMs, int phonePercent,
             boolean charging, long nextCheckMs, int intervalMin, long heardAgoMs, int signal, int gpsFix, int sats,
             int events, long lastEventWall, int phoneTempDeci, int fcTempC, String queued, String note, long queuedAgoMs,
             boolean blind, String was) {
            this(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs, signal,
                    gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, null);
        }

        /** Up to 1.0.70: an UNKNOWN phone's last mode is not said. */
        Card(String name, boolean virtual, MapView.Kind kind, String badge, double cellVolts, long cellAgeMs, int phonePercent,
             boolean charging, long nextCheckMs, int intervalMin, long heardAgoMs, int signal, int gpsFix, int sats,
             int events, long lastEventWall, int phoneTempDeci, int fcTempC, String queued, String note, long queuedAgoMs,
             boolean blind) {
            this(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs, signal,
                    gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, null);
        }

        Card(String name, boolean virtual, MapView.Kind kind, String badge, double cellVolts, long cellAgeMs, int phonePercent,
             boolean charging, long nextCheckMs, int intervalMin, long heardAgoMs, int signal, int gpsFix, int sats,
             int events, long lastEventWall, int phoneTempDeci, int fcTempC, String queued, String note) {
            this(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs, signal,
                    gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, -1);
        }

        /** Up to 1.0.63: no word on what its camera sees. */
        Card(String name, boolean virtual, MapView.Kind kind, String badge, double cellVolts, long cellAgeMs, int phonePercent,
             boolean charging, long nextCheckMs, int intervalMin, long heardAgoMs, int signal, int gpsFix, int sats,
             int events, long lastEventWall, int phoneTempDeci, int fcTempC, String queued, String note, long queuedAgoMs) {
            this(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs, signal,
                    gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, false);
        }

        /** This card, blind or not: only a card whose badge is OVERWATCH can be. */
        Card withBlind(boolean on) {
            boolean b = on && "OVERWATCH".equals(badge);
            if (b == blind) return this;
            return new Card(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs,
                    signal, gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, b, was, fc, reserve, heightM, state, overdue, follower, autopilot);
        }

        /**
         * 1.0.71 (the pilot: "show last mode when unknown"): this card with what an UNKNOWN phone was last confirmed
         * as, "WAS OVERWATCH 12 MIN" (the mode, and how long since the phone was heard) - null: nothing to say.
         */
        Card withWas(String text) {
            String w = kind == MapView.Kind.UNKNOWN ? text : null;
            if (java.util.Objects.equals(w, was)) return this;
            return new Card(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs,
                    signal, gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, w, fc, reserve, heightM, state, overdue, follower, autopilot);
        }

        /** Fleet PRD AP-1 / GU-1: this card with its drone's flight controller type as last connected (ARDU, BTFL ...), or null. */
        Card withFc(String type) {
            String t = type == null || type.isBlank() ? null : type;
            if (java.util.Objects.equals(t, fc)) return this;
            return new Card(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs,
                    signal, gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, t, reserve, heightM, state, overdue, follower, autopilot);
        }

        /** Fleet AL-1 (2026-11-24, the pilot): this card marked SAFE TO AUTOLAUNCH or not - the map's launch badge on the row. */
        Card withReserve(boolean on) {
            if (on == reserve) return this;
            return new Card(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs,
                    signal, gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, fc, on,
                    heightM, state, overdue, follower, autopilot);
        }

        /** 2026-11-24 (the pilot): its height (m above its home, NaN: not known) and fleet state word (null: none) on its row. */
        Card withFlight(double height, String word) {
            String w = word == null || word.isBlank() ? null : word;
            if (java.util.Objects.equals(w, state) && (Double.compare(height, heightM) == 0)) return this;
            return new Card(name, virtual, kind, badge, cellVolts, cellAgeMs, phonePercent, charging, nextCheckMs, intervalMin, heardAgoMs,
                    signal, gpsFix, sats, events, lastEventWall, phoneTempDeci, fcTempC, queued, note, queuedAgoMs, blind, was, fc, reserve,
                    height, w, overdue, follower, autopilot);
        }

        /** The row's second line: "62 M  IN GROUP", "62 M", "IN GROUP"; null when there is neither. */
        String flightLine() {
            String h = Double.isNaN(heightM) ? null : Math.round(heightM) + " M";
            if (h == null && state == null) return null;
            return h == null ? state : state == null ? h : h + "  " + state;
        }

        /**
         * The badge as the card writes it: "OVERWATCH - BLIND" while it sees nothing, "WAS OVERWATCH 12 MIN" for an
         * UNKNOWN phone whose last mode is known (badge() stays the mode's word).
         */
        String badgeText() {
            return was != null ? was : blind ? badge + " - BLIND" : badge;
        }

        /** The queued mode's sign, or null. */
        MapView.Kind queuedKind() {
            if (queued == null) return null;
            return switch (queued) {
                case "STANDBY" -> MapView.Kind.STANDBY;
                case "DEEP SLEEP" -> MapView.Kind.ASLEEP;
                case "OVERWATCH" -> MapView.Kind.OVERWATCH;
                default -> null;
            };
        }
    }

    /**
     * 1.0.64: the cards with the drones that overwatch blind marked (and the others unmarked): a blind overwatch was a
     * log line only, its badge stayed OVERWATCH. Null stays null.
     */
    static java.util.List<Card> markBlind(java.util.List<Card> cards, java.util.function.Predicate<String> blind) {
        if (cards == null) return null;
        java.util.List<Card> out = new java.util.ArrayList<>(cards.size());
        for (Card c : cards) out.add(c.withBlind(blind.test(c.name())));
        return out;
    }

    /** A card's badge: the map's sign and its word. */
    record Badge(MapView.Kind kind, String text) {}

    /**
     * The badge, in this order: this PC's link to it; asleep here (late: unknown); in standby here; its own word
     * (pc.39 power byte or pc.40 status, while fresh); heard; else lost if it was flying, unknown if not.
     * @param overdueMs  for a sleeping phone: how late its check-in is (0 or less: on time)
     * @param saidMode   the mode it last said (0-3, -1 unknown), saidAgeMs how old that word is
     */
    /** The badge of a drone armed with no pilot's link to it (its own sign, as on the map). */
    static final String ARMED_NO_PILOT = "ARMED - NO PILOT";
    /**
     * 2026-11-26 (F-218): the card's note of a drone with no phone app (Names.Entry.fleetOnly): its PILOTED and power
     * buttons grey, a press shakes with these words; the map's right-click CONNECT greyed with them.
     */
    static final String FLEET_ONLY = "Fleet-only: no drone app to fly";

    static Badge badge(boolean connectedHere, boolean asleep, boolean overwatch, long overdueMs, boolean standby, int saidMode,
                       long saidAgeMs, boolean heardRecently, boolean wasFlying) {
        if (connectedHere) return new Badge(MapView.Kind.ACTIVE, "CONNECTED");
        if (asleep) {
            if (overdueMs > 0) return new Badge(MapView.Kind.UNKNOWN, "UNKNOWN");
            return overwatch ? new Badge(MapView.Kind.OVERWATCH, "OVERWATCH") : new Badge(MapView.Kind.ASLEEP, "ASLEEP");
        }
        if (standby) return new Badge(heardRecently ? MapView.Kind.STANDBY : MapView.Kind.UNKNOWN, heardRecently ? "STANDBY" : "UNKNOWN");
        if (saidMode >= 1 && saidMode <= 3 && saidAgeMs >= 0 && saidAgeMs <= 30_000) {
            return switch (saidMode) {
                case 1 -> new Badge(MapView.Kind.STANDBY, "STANDBY");
                case 2 -> new Badge(MapView.Kind.ASLEEP, "ASLEEP");
                default -> new Badge(MapView.Kind.OVERWATCH, "OVERWATCH");
            };
        }
        if (heardRecently) return new Badge(MapView.Kind.ACTIVE, "ACTIVE");
        return wasFlying ? new Badge(MapView.Kind.LOST, "LOST") : new Badge(MapView.Kind.UNKNOWN, "UNKNOWN");
    }

    /**
     * A queued mode never changes the sign (2026-11-10, the pilot: "The modes should only be as follows when confirmed
     * changed"; 1.0.56 showed it at once): it goes beside it, an arrow to its own sign ({@link MapView#paintQueued}).
     * Shown for a phone that can still take it: not over this PC's link, nor for a lost or crashed drone.
     */
    static boolean showsQueued(Badge b) {
        return b.kind() != MapView.Kind.LOST && b.kind() != MapView.Kind.OUT_OF_ACTION && !"CONNECTED".equals(b.text());
    }

    /** "now", "40s", "12m", "3h": since a mode was queued; "" unknown. */
    static String queuedAgo(long ms) {
        if (ms < 0) return "";
        long s = ms / 1000;
        if (s < 5) return "now";
        if (s < 60) return s + "s";
        if (s < 3600) return s / 60 + "m";
        return s / 3600 + "h";
    }

    /** "0:20 ago", "12 min ago", "3 h ago", or "-". */
    static String ago(long ms) {
        if (ms < 0) return "-";
        long s = ms / 1000;
        if (s < 600) return String.format(Locale.ROOT, "%d:%02d ago", s / 60, s % 60);
        if (s < 3 * 3600) return s / 60 + " min ago";
        if (s < 3 * 86_400) return s / 3600 + " h ago";
        return s / 86_400 + " d ago";
    }

    /** The countdown in a ring: "1:40", "LISTEN", or "-". */
    static String countdown(long ms) {
        if (ms == LISTENING) return "LISTEN";
        if (ms < 0) return "-";
        long s = (ms + 999) / 1000;
        return s >= 3600 ? s / 3600 + " h" : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    /** How full the ring is: the part of the interval still to go (0..1); listening full, unknown empty. */
    static double ringFill(long nextCheckMs, int intervalMin) {
        if (nextCheckMs == LISTENING) return 1;
        if (nextCheckMs < 0 || intervalMin <= 0 || de.droiddrone.common.SleepCheck.isAlways(intervalMin)) return 0;
        return Math.max(0, Math.min(1, nextCheckMs / (intervalMin * 60_000.0)));
    }

    /** "31°C", or "-". */
    static String tempDeci(int deci) {
        return deci == NO_TEMP ? "-" : Math.round(deci / 10.0) + "°C";
    }

    static String tempC(int c) {
        return c == NO_TEMP ? "-" : c + "°C";
    }

    /** "3.82 V", or "-". */
    static String cell(double v) {
        return Double.isNaN(v) ? "-" : String.format(Locale.ROOT, "%.2f V", v);
    }

    /**
     * A cell's charge for the gauge (0..1): 2.8 V empty, 4.2 V full, on a Li-ion curve
     * ({@link de.droiddrone.common.CellVolts}, the pilot's limits of 2026-11-18); NaN unknown.
     */
    static double cellFill(double v) {
        return de.droiddrone.common.CellVolts.fill(v);
    }

    /** The drone's pack is low: its cell at or under 3.2 V (yellow figures, LOW BATTERY). */
    static boolean cellLow(double v) {
        return de.droiddrone.common.CellVolts.low(v);
    }

    /** The phone's battery this low (and not charging) counts as low: FLEET's gauge turns red under it. */
    static final int PHONE_LOW_PERCENT = 20;

    /**
     * 2026-11-24 (the pilot's SIGNAL icons): the LOW BATTERY badge - the drone's pack low by the pilot's limit (3.2 V a
     * cell, the gauge's yellow) or its phone under PHONE_LOW_PERCENT and not charging.
     */
    /**
     * A fleet state word that holds the modes back: the drone is out flying (TRANSIT, IN GROUP, HOLDING ...). Not
     * RESERVE: marked SAFE TO AUTOLAUNCH on the ground it may sleep, overwatch or stand by - and still be called.
     */
    static boolean flightBlocksModes(String state) {
        return state != null && !state.isBlank() && !"RESERVE".equals(state);
    }

    static boolean lowBattery(Card c) {
        return c != null && (!Double.isNaN(c.cellVolts()) && cellLow(c.cellVolts())
                || c.phonePercent() >= 0 && c.phonePercent() < PHONE_LOW_PERCENT && !c.charging());
    }

    /** A card's corner badges as DroneIcons.Badge bits: SAFE TO AUTOLAUNCH, LOW BATTERY, CHECK-IN OVERDUE, LISTENING, VIRTUAL. */
    static int badges(Card c) {
        int b = 0;
        if (c.reserve()) b |= DroneIcons.Badge.LAUNCH.bit();
        if (lowBattery(c)) b |= DroneIcons.Badge.BATTERY.bit();
        if (c.overdue()) b |= DroneIcons.Badge.OVERDUE.bit();
        else if (c.nextCheckMs() == LISTENING) b |= DroneIcons.Badge.LISTENING.bit();
        if (c.virtual()) b |= DroneIcons.Badge.VIRTUAL.bit();
        return b;
    }

    /** A card's sign in the SIGNAL set: FOLLOWER in a lead's group, ARMED - NO PILOT by its badge, else its kind's. */
    static DroneIcons.Sign sign(Card c) {
        DroneIcons.Sign s = DroneIcons.of(c.kind(), false, ARMED_NO_PILOT.equals(c.badge()), c.follower());
        // AUTOPILOT (2026-11-24): TAKEOFF while launching; a mode's chip for an armed drone nobody flies - as the map
        DroneIcons.Sign ap = DroneIcons.autopilotSign(DroneIcons.apBits(c.autopilot()));
        if (ap == null || s == DroneIcons.Sign.FOLLOWER || c.kind() == MapView.Kind.LOST || c.kind() == MapView.Kind.OUT_OF_ACTION) return s;
        if (ap != DroneIcons.Sign.AP_TAKEOFF && s != DroneIcons.Sign.ARMED) return s;
        return ap;
    }

    /** A card's sign colour: a follower out of its place yellow, cut off red (2026-11-24, the pilot); null: its own. */
    static java.awt.Color signColor(Card c) {
        if (c.blind()) return Theme.WARN;
        return sign(c) == DroneIcons.Sign.FOLLOWER ? DroneIcons.followerColor(DroneIcons.followerFlags(c.state())) : null;
    }

    /**
     * What a full pack gives (the pilot, 2026-11-13: "assume that a full battery has 14 km range and 23 min flight
     * time"). What is left is that times the pack's charge ({@link #cellFill}, as the gauge and the STANAG page's
     * per cent): an estimate from the voltage - lower while the drone flies (the pack sags under load).
     */
    static final double FULL_RANGE_KM = 14, FULL_FLIGHT_MIN = 23;

    /** Flight time left, whole minutes; -1 unknown. */
    static int flightMinLeft(double cellVolts) {
        double fill = cellFill(cellVolts);
        return Double.isNaN(fill) ? -1 : (int) Math.round(fill * FULL_FLIGHT_MIN);
    }

    /** Range left, km; NaN unknown. */
    static double rangeKmLeft(double cellVolts) {
        return cellFill(cellVolts) * FULL_RANGE_KM;
    }

    /** "12 MIN", or "-". */
    static String flightLeft(double cellVolts) {
        int min = flightMinLeft(cellVolts);
        return min < 0 ? "-" : min + " MIN";
    }

    /** "7.3 KM", or "-". */
    static String rangeLeft(double cellVolts) {
        double km = rangeKmLeft(cellVolts);
        return Double.isNaN(km) ? "-" : String.format(Locale.ROOT, "%.1f KM", km);
    }

    /** GPS as the card writes it: "12 SAT FIX", "6 SAT NO FIX", or "-". */
    static String gps(int fix, int sats) {
        if (fix < 0 && sats < 0) return "-";
        return (sats >= 0 ? sats + " SAT " : "") + (fix > 0 ? "FIX" : fix == 0 ? "NO FIX" : "");
    }
}
