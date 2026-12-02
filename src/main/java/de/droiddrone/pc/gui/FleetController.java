package de.droiddrone.pc.gui;

import de.droiddrone.common.FleetProtocol;
import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.pc.Connection;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.FleetManager;
import de.droiddrone.pc.NameService;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.PossiblyFlying;
import de.droiddrone.pc.gui.PowerController.Asleep;
import de.droiddrone.pc.map.CameraFootprint;
import de.droiddrone.pc.overwatch.ClipIndex;
import de.droiddrone.pc.overwatch.OverwatchHub;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * FLEET MANAGEMENT (1.0.52) out of MainWindow: modes queued for phones without connecting (FleetManager), sent ahead
 * of a sleeping phone's check-in answer, and the FLEET tab's cards in the map window.
 * <p>
 * 1.0.64: it also ties the books together (it holds them all): each phone's own answer to the name scan goes to the
 * sleep book ({@link PowerController#nameReply}), its check-ins pace the scan, a rename moves what is kept by name, and
 * a queued OVERWATCH's token takes over in the hub only once the phone took it.
 */
final class FleetController {
    /** What the fleet needs from the window. */
    interface Host {
        /** This PC's link, or null. */
        Connection connection();

        /** The drone's motion detection level (0 OFF .. 3 HIGH). */
        int detectionFor(String phone);

        /** The drone's sound is muted on this PC. */
        boolean mutedFor(String phone);

        /** The overwatched drones into the settings. */
        void saveWatched();

        void logLine(String text);

        /** The map window, or null before it was first opened (never opens it). */
        MapWindow mapWindowIfOpened();

        /** 1.0.56: the cards to show - a spectator shows the pilot PC's (the mirror). */
        default List<FleetCards.Card> fleetShown(List<FleetCards.Card> own) {
            return own;
        }

        /** Fleet FD-2 / FL-10: the drone's fleet state - TRANSIT, YOUR TURN, IN GROUP, CLIMBING ... - or null. */
        default String fleetState(String phone) {
            return null;
        }

        /** Fleet AL-1: marked SAFE TO AUTOLAUNCH (its row gets the map's launch badge, 2026-11-24). */
        default boolean safeToLaunch(String phone) {
            return false;
        }

        /** 2026-11-24 (the pilot): the drone's height, m above its home, for its row; NaN: not known. */
        default double heightOf(String phone) {
            return Double.NaN;
        }

        /** In a lead's group (its row gets the follower sign). */
        default boolean isFollower(String phone) {
            return false;
        }

        /** Called or autolaunched and not up yet: the TAKEOFF sign (FleetOps.takingOff). */
        default boolean takingOff(String phone) {
            return false;
        }

        /** The phone's camera pose when this PC was last connected to it, standing (null: none known). */
        default CameraFootprint.Pose lastPose(String phone) {
            return null;
        }
    }

    /** The drone stands this far (m) from where its known pose was: that view is gone, none rather than a wrong one. */
    static final double MOVED_M = 25;

    /**
     * FLEET's OVERWATCH: the camera's view for the map - from this PC's last connection to it, else from its last
     * overwatch - and none when the drone now stands elsewhere (1.0.62: the old view pointed where it no longer looks).
     */
    static CameraFootprint.Pose overwatchPose(CameraFootprint.Pose lastConnected, CameraFootprint.Pose lastWatched, Names.Position now) {
        CameraFootprint.Pose p = lastConnected != null ? lastConnected : lastWatched;
        if (p == null || now == null) return p;
        double dn = (now.lat() - p.lat()) * 111_320.0, de = (now.lon() - p.lon()) * 111_320.0 * Math.cos(Math.toRadians(p.lat()));
        return Math.hypot(dn, de) > MOVED_M ? null : p;
    }

    private final FleetManager fleet;
    private final PcConfig config;
    private final Names names;
    private final NameService nameService;
    private final OverwatchHub overwatch;
    private final PowerController power;
    /** MainWindow's phones left in STANDBY and drones marked OUT OF ACTION (shared, read here). */
    private final Map<String, String> standbyPhones;
    private final Map<String, Long> outOfAction;
    private final Host host;
    /** The drone's battery per cell as this PC last read it while connected: name -> {volts per cell, wall ms}. */
    private final Map<String, double[]> lastCell = new ConcurrentHashMap<>();
    /** Overwatch clips per drone (count, last start), read off the Swing thread every 15 s. */
    private volatile Map<String, long[]> fleetClips = Map.of();
    private long fleetClipsAt;

    FleetController(FleetManager fleet, PcConfig config, Names names, NameService nameService, OverwatchHub overwatch,
                    PowerController power, Map<String, String> standbyPhones, Map<String, Long> outOfAction, Host host) {
        this.fleet = fleet;
        this.config = config;
        this.names = names;
        this.nameService = nameService;
        this.overwatch = overwatch;
        this.power = power;
        this.standbyPhones = standbyPhones;
        this.outOfAction = outOfAction;
        this.host = host;
        // 1.0.64: the books follow each other
        if (nameService != null && power != null) {
            nameService.setPhoneReplies(this::phoneReply);
            power.setCheckIns(nameService::heardCheckIn);
        }
        if (power != null) {
            power.setBuildOf(this::buildOf);
            if (fleet != null) power.setOwnToken(fleet::ownToken);
        }
        if (fleet != null) {
            fleet.setOnDropped(this::dropped);
            fleet.setPilotHere(this::connectedTo);
            fleet.setCheckEvery(phone -> {
                String ip = names.ipOf(phone);
                Asleep a = ip == null || power == null ? null : power.asleep(ip);
                return a == null ? 0 : a.intervalMin();
            });
        }
        if (names != null) names.onRenamed(this::renamed);
    }

    /** The phone app's build by its name: FLEET's word, else the name map's version (-1 unknown). */
    private int buildOf(String phone) {
        int build = fleet == null ? -1 : fleet.pcBuild(phone);
        if (build >= 0) return build;
        Names.Entry e = names.get(phone);
        return e == null ? -1 : FleetProtocol.pcBuild(e.version());
    }

    /**
     * 1.0.64: a phone's own answer to the name scan (the scan's thread), for any phone: the sleep book follows it
     * (asleep elsewhere: a check-in heard; awake: no longer asleep here), and a standby this PC left it in is over once
     * it says another mode - it stayed STANDBY on the map while another PC flew it.
     */
    void phoneReply(String ip, Names.Reply reply, int mode) {
        expectQueued(reply.name());
        power.nameReply(ip, reply.name(), mode, reply.status());
        if (mode == 1 || !standbyPhones.containsKey(ip)) {
            notStandbySaid.remove(ip);
            return;
        }
        if (mode != 0 && mode != 2 && mode != 3) return;
        // said twice, a scan apart: one answer may have left the phone just before it took the standby
        long now = System.currentTimeMillis();
        Long first = notStandbySaid.putIfAbsent(ip, now);
        if (first != null && now - first >= NOT_STANDBY_AFTER_MS) {
            standbyPhones.remove(ip);
            notStandbySaid.remove(ip);
        }
    }

    /** Phones in a standby this PC left them in that said another mode, and when they first did (wall ms). */
    private final Map<String, Long> notStandbySaid = new ConcurrentHashMap<>();
    static final long NOT_STANDBY_AFTER_MS = 3000;

    /**
     * 1.0.64: a queued OVERWATCH's token is expected by the hub before the mode can go out (the scan's and the link's
     * threads come here just ahead of it): one queued before a restart is, the hub keeps no queue of its own.
     */
    private void expectQueued(String phone) {
        FleetManager.Wanted w = fleet == null || phone == null || phone.isEmpty() ? null : fleet.wanted(phone);
        if (w == null || w.mode() != ControlLink.POWER_OVERWATCH || w.owToken() == 0 || overwatch.expected(w.owToken())) return;
        overwatch.expect(phone, w.owToken(), poseFor(phone));
    }

    /**
     * 1.0.64: a phone was renamed (the name map; any thread): what is kept by its name goes with it - its queued mode,
     * its sleep record, its overwatch token and open alert, its last cell reading.
     */
    void renamed(String from, String to) {
        if (fleet != null) fleet.rename(from, to);
        if (power != null) power.renamed(from, to);
        if (overwatch != null) overwatch.rename(from, to);
        double[] cell = lastCell.remove(from.toLowerCase(Locale.ROOT));
        if (cell != null) lastCell.put(to.toLowerCase(Locale.ROOT), cell);
        onSwing(() -> {
            host.saveWatched();
            refresh();
        });
    }

    private static void onSwing(Runnable r) {
        if (SwingUtilities.isEventDispatchThread()) r.run();
        else SwingUtilities.invokeLater(r);
    }

    /** 1.0.64: a queued mode left the queue untaken (any thread): a queued OVERWATCH's token is forgotten - the one in force stays. */
    void dropped(FleetManager.Wanted w) {
        if (w.mode() == ControlLink.POWER_OVERWATCH && w.owToken() != 0 && overwatch != null) overwatch.unexpect(w.owToken());
        onSwing(this::refresh);
    }

    /**
     * 1.0.64, the one question for the lists: what is wrong with this drone's overwatch - BLIND (its camera gives the
     * motion detection no pictures), DROPPED (it left overwatch for deep sleep by itself), or NONE. Of a phone asleep in
     * this PC's book only; the newer of the hub's word (its STATUS, at once) and its check-ins' (PowerController).
     * Any thread.
     */
    OverwatchHub.Trouble overwatchTrouble(String phone) {
        OverwatchHub.Word w = overwatchWord(phone);
        return w == null ? OverwatchHub.Trouble.NONE : w.trouble();
    }

    /** As above with its reason (PowerFloor's for DROPPED, OverwatchProtocol's BLIND_ code or 0 for BLIND) and when; null: nothing said. */
    OverwatchHub.Word overwatchWord(String phone) {
        String ip = phone == null ? null : names.ipOf(phone);
        Asleep a = ip == null ? null : power.asleep(ip);
        if (a == null) return null;
        OverwatchHub.Word hub = overwatch.word(phone), hello = power.watchWord(ip);
        if (hub != null && hub.at() < a.since() - 5000) hub = null; // of a sleep before this one
        OverwatchHub.Word w = hub == null ? hello : hello == null || hub.at() >= hello.at() ? hub : hello;
        if (w != null && w.trouble() == OverwatchHub.Trouble.BLIND && !a.overwatch()) return null; // it overwatches no more
        return w;
    }

    FleetManager manager() {
        return fleet;
    }

    /** A sleeping phone's check-in (any thread): its queued fleet mode to send ahead of the answer, or null. */
    byte[] hello(String ip, byte[] hello) {
        ip = de.droiddrone.pc.NameService.sleeperAddress(ip, hello, config.getKey(), names); // the SITL lab's 127.0.0.1
        String name = names.nameAt(ip);
        FleetManager f = fleet;
        if (name == null || f == null) return null;
        expectQueued(name);
        long now = System.currentTimeMillis();
        byte[] mode = f.onHello(name, ControlLink.SleepHello.read(hello, hello.length, now), now);
        if (mode != null && power != null) power.modeWent(ip); // 1.0.64: no "sleep on" behind it (PowerController.checkIn)
        return mode;
    }

    /** The phone took a queued mode: the lists follow at once, not at its next word. */
    void taken(FleetManager.Wanted w) {
        tookLately.put(w.phone().toLowerCase(Locale.ROOT), new Took(w.mode(), w.intervalMin(), System.currentTimeMillis())); // F-199
        boolean overwatching = w.mode() == ControlLink.POWER_OVERWATCH && w.owToken() != 0;
        if (overwatching && !overwatch.taken(w.owToken())) {
            // 1.0.64: its token is the one in force from now. Not expected: queued before a restart - or in force
            // already, by the phone's own packets
            boolean inForce = false;
            for (OverwatchHub.Watched known : overwatch.watched()) if (known.token() == w.owToken()) inForce = true;
            if (!inForce) overwatch.watch(w.phone(), w.owToken(), poseFor(w.phone()));
        }
        SwingUtilities.invokeLater(() -> {
            if (overwatching) host.saveWatched();
            String ip = names.ipOf(w.phone());
            if (ip == null) return;
            if (w.mode() == ControlLink.POWER_STANDBY) {
                power.clear(ip);
                standbyPhones.put(ip, w.phone());
            } else {
                standbyPhones.remove(ip);
                power.remember(new Asleep(w.phone(), ip, System.currentTimeMillis(), w.intervalMin(), w.mode() == ControlLink.POWER_OVERWATCH));
            }
            host.logLine(w.phone() + " is in " + FleetManager.modeName(w.mode()) + " (fleet).");
            refresh();
        });
    }

    /** True when this PC's pilot link is to that phone. */
    /** This PC's pilot link to the chosen phone ends now: what that phone says in the next seconds is still of it. */
    void pilotLeft() {
        Connection c = host.connection();
        if (c == null || c.getLink().isSpectator()) return;
        fleet.pilotLeft(config.getString(Names.PHONE_NAME_KEY), System.currentTimeMillis());
    }

    boolean connectedTo(String phone) {
        Connection c = host.connection();
        return c != null && !c.getLink().isSpectator() && phone.equalsIgnoreCase(config.getString(Names.PHONE_NAME_KEY));
    }

    /** 1.0.71: what this PC last knew of every phone, on disk (null: not kept - the tests). */
    private volatile de.droiddrone.pc.LastKnown lastKnown;

    /** Fleet PRD AP-1: the drone's flight controller type as last connected (ARDU, BTFL ...), or null: never connected here. */
    static String fcOf(de.droiddrone.pc.LastKnown store, String phone) {
        de.droiddrone.pc.LastKnown.Entry k = store == null ? null : store.get(phone);
        return k == null || k.fc().isEmpty() ? null : k.fc();
    }

    /**
     * The type FLEET shows for this phone: a virtual drone's by what it is - DEMO's ArduPilot ones ARDU, and (2026-11-30,
     * suspected issues 4 and 6) the virtual fleet's own (VirtualDrone, a virtual Betaflight) BTFL: with no type GROUP
     * FLIGHT offered them to follow, the right-click to autolaunch - else as last connected here.
     */
    static String fcOf(Names.Entry e, de.droiddrone.pc.LastKnown store) {
        if (e.isVirtual() && de.droiddrone.pc.fleet.ArduShow.DEVICE.equals(e.device())) return de.droiddrone.common.FcInfo.ARDUPILOT_ID;
        if (e.isVirtual() && de.droiddrone.pc.fleet.VirtualDrone.DEVICE.equals(e.device())) return de.droiddrone.common.FcInfo.BETAFLIGHT_ID;
        return fcOf(store, e.name());
    }

    void setLastKnown(de.droiddrone.pc.LastKnown store) {
        lastKnown = store;
        // an OUT OF ACTION drone's deep sleep stays queued until its phone is heard, however long that takes
        if (fleet != null) fleet.setKeepWaiting(phone -> outOfAction.keySet().stream().anyMatch(phone::equalsIgnoreCase));
    }

    /**
     * 1.0.71, the pilot marked this drone OUT OF ACTION: its phone is to save its battery for being found - DEEP SLEEP
     * checking in every {@link FleetProtocol#OUT_OF_ACTION_CHECK_MIN} min, queued whatever its state (the phone itself
     * refuses a sleep while its flight controller is armed, and is asked again at its next word), and flagged so the
     * phone leaves the drone's lost-signal beeper on. Stays queued until taken ({@link #setLastKnown}).
     */
    void outOfAction(String phone) {
        if (fleet == null || phone == null || phone.isBlank()) return;
        fleet.queue(phone, ControlLink.POWER_DEEP_SLEEP, FleetProtocol.OUT_OF_ACTION_CHECK_MIN, 0, FleetProtocol.FLAG_OUT_OF_ACTION, 0,
                System.currentTimeMillis());
    }

    /** The mark is cleared: a deep sleep still waiting for the phone is not wanted any more. */
    void outOfActionCleared(String phone) {
        if (fleet == null || phone == null) return;
        FleetManager.Wanted w = fleet.wanted(phone);
        if (w != null && w.mode() == ControlLink.POWER_DEEP_SLEEP && (w.flags() & FleetProtocol.FLAG_OUT_OF_ACTION) != 0) fleet.cancel(phone);
    }

    /**
     * A card's button: the mode queued for the phone - or refused, said beside the button: it shakes (F-176, 2026-11-26;
     * MainWindow.fleetRequest says its refusals itself, with requestWhy - kept off the video, and in the log).
     */
    void request(String phone, int mode, int intervalMin, JComponent near) {
        String no = requestWhy(phone, mode, intervalMin);
        if (no != null) NotPossible.say(near, near, refusalTitle(mode, no), no);
    }

    /**
     * Round 5 (N): a rover's power mode goes over its link only - FLEET's queue reaches a drone's phone app (its scan
     * answer, its check-in), and a rover's Pi takes no queued mode (the pilot's OVERWATCH for RoverZulu waited 15 min).
     */
    static final String ROVER_OVER_ITS_LINK = "A rover takes it over its link: connect first.";

    /** The words over a refusal: "ALREADY DEEP SLEEP" for the mode it is in (F-199), else "NOT NOW". */
    static String refusalTitle(int mode, String why) {
        return why != null && why.endsWith(ALREADY) ? "ALREADY " + FleetManager.modeName(mode) : "NOT NOW";
    }

    /**
     * As {@link #request}, the refusal returned instead of shown (the BTR scenario's setup asks again and says why;
     * F-176: MainWindow.fleetRequest says it at the control pressed - with request it went under the whole FLEET panel,
     * and nothing shook).
     */
    String requestWhy(String phone, int mode, int intervalMin) {
        if (fleet == null) return "no fleet";
        // 2026-11-26 (F-218, 16:32: OVERWATCH queued for MobileYankee and MobileZulu, never taken): no phone app to take it
        Names.Entry known = names.get(phone);
        if (known != null && known.fleetOnly()) return FleetCards.FLEET_ONLY;
        if (Names.kindOf(phone) == Names.Kind.ROVER) return ROVER_OVER_ITS_LINK; // round 5 (N): never queued to die
        String in = already(phone, mode, intervalMin); // F-199
        if (in != null) return in;
        NameService.DronePosition pos = positionOf(phone);
        String reason = PossiblyFlying.reasonNow();
        boolean flyingHere = PossiblyFlying.now() && (connectedTo(phone)
                || reason != null && reason.toLowerCase(Locale.ROOT).contains(phone.toLowerCase(Locale.ROOT)));
        // 1.0.64: not for a drone another PC flies - the phone refuses the mode while that pilot's link holds, and took
        // it the moment the link dropped
        long now = System.currentTimeMillis();
        boolean flownElsewhere = !connectedTo(phone) && fleet.flown(phone, now);
        // F-062: with the phone's own fresh "armed: not known" refused too
        String no = FleetManager.refusal(phone, pos == null ? null : pos.position(), pos == null ? -1 : now - pos.at(), flyingHere,
                connectedTo(phone), flownElsewhere, fleet.pcBuild(phone));
        if (no != null) return no;
        int sensitivity = 0, flags = 0, owToken = 0;
        if (mode == ControlLink.POWER_OVERWATCH) {
            // as the LINK card's OVERWATCH: the drone's own detection level (OFF counts as NORMAL), its sound in the clip
            // unless muted here, and a new token - the camera's view on the map is the one it had last time, if any
            sensitivity = host.detectionFor(phone);
            if (sensitivity == 0) sensitivity = 2;
            flags = host.mutedFor(phone) ? 0 : OverwatchProtocol.MODE_FLAG_SOUND;
            do {
                owToken = new SecureRandom().nextInt();
            } while (owToken == 0);
            // 1.0.64: expected, not in force - the phone alerts with the token it has until it takes this one (taken);
            // put in force at once, an alert meanwhile lost the camera's view and both tokens
            overwatch.expect(phone, owToken, poseFor(phone));
        }
        fleet.queue(phone, mode, intervalMin, sensitivity, flags, owToken, System.currentTimeMillis());
        host.logLine("Fleet: " + FleetManager.modeName(mode) + " queued for " + phone + " - sent when it listens.");
        nameService.scanSoon(); // an awake phone gets it now
        refresh();
        return null;
    }

    /** F-199: what each phone (lower case) last took from this PC's queue: the mode, its check-in interval, when (wall ms). */
    private record Took(int mode, int intervalMin, long at) {}

    private final Map<String, Took> tookLately = new ConcurrentHashMap<>();
    /** F-199: the mode a phone took counts as the one it is in this long, whatever the books say yet. */
    static final long JUST_TOOK_MS = 10_000;

    /**
     * F-199 (2026-11-26, the pilot's SITL session: DEEP SLEEP pressed 3 s after MobileOscar took it - its card not updated
     * yet - was queued again, and taken a minute later; a third press said ALREADY and left that one queued): the mode
     * the phone is in - by the sleep book, a standby left here, or the one it took in the last {@link #JUST_TOOK_MS}, the
     * same check-in interval - is not queued again, and the same mode queued meanwhile is dropped.
     * @return "MobileOscar is in DEEP SLEEP already." or null
     */
    String already(String phone, int mode, int intervalMin) {
        if (phone == null || phone.isBlank() || fleet == null) return null;
        String ip = names == null ? null : names.ipOf(phone);
        Asleep a = ip == null || power == null ? null : power.asleep(ip);
        boolean in;
        if (mode == ControlLink.POWER_STANDBY) in = ip != null && a == null && standbyPhones.containsKey(ip);
        else in = a != null && (mode == ControlLink.POWER_OVERWATCH || mode == ControlLink.POWER_DEEP_SLEEP)
                && a.overwatch() == (mode == ControlLink.POWER_OVERWATCH) && a.intervalMin() == intervalMin;
        Took t = tookLately.get(phone.toLowerCase(Locale.ROOT));
        if (!in && t != null && t.mode() == mode && t.intervalMin() == intervalMin && System.currentTimeMillis() - t.at() < JUST_TOOK_MS) in = true;
        if (!in) return null;
        FleetManager.Wanted w = fleet.wanted(phone);
        if (w != null && w.mode() == mode) cancel(phone);
        return phone + " is in " + FleetManager.modeName(mode) + ALREADY;
    }

    /** F-199: how {@link #already}'s words end (MainWindow says them under ALREADY ...). */
    static final String ALREADY = " already.";

    /** A mode is queued for this phone, not taken yet. */
    boolean queued(String phone) {
        return fleet != null && fleet.wanted(phone) != null;
    }

    /** This very mode (and check-in interval) is queued for the phone, not taken yet. */
    boolean queued(String phone, int mode, int intervalMin) {
        FleetManager.Wanted w = fleet == null ? null : fleet.wanted(phone);
        return w != null && w.mode() == mode && w.intervalMin() == intervalMin;
    }

    /**
     * 1.0.64: a phone FLEET put to overwatch that this PC never flew had no camera view on the map; its sleep notice says
     * where it looks - a view from that (a camera level, the usual picture angles) where there was none.
     */
    void noticeHeading(String phone, double lat, double lon, double headingDeg) {
        // 1.0.64: also a token still expected (the notice can come before FLEET hears the mode was taken)
        if (overwatch.poseIfNone(phone, new CameraFootprint.Pose(lat, lon, 1.5, headingDeg, 0, 0, 0, 70, 40))) host.saveWatched();
    }

    /**
     * 1.0.65: a mode for a phone without a card's button behind it - STOP OBSERVING rests a phone again that was in
     * standby before the grid woke it (see MainWindow.wakeForObserving). The same request FLEET's buttons queue
     * (STANDBY, DEEP SLEEP, OVERWATCH: FLEET_MODE knows no "awake" - a phone wakes for a pilot or an observer).
     * @return why it was not asked, or null: the request is on its way
     */
    String ask(String phone, int mode) {
        if (fleet == null) return "no fleet";
        NameService.DronePosition pos = positionOf(phone);
        long now = System.currentTimeMillis();
        boolean here = connectedTo(phone);
        String no = FleetManager.refusal(phone, pos == null ? null : pos.position(), pos == null ? -1 : now - pos.at(),
                here && PossiblyFlying.now(), here, !here && fleet.flown(phone, now), fleet.pcBuild(phone));
        if (no != null) return no;
        fleet.queue(phone, mode, 0, 0, 0, 0, now);
        nameService.scanSoon(); // an awake phone (standby is awake) gets it now
        refresh();
        return null;
    }

    /** This PC left the phone in standby, or the phone's own fresh word says standby. */
    boolean inStandby(String phone) {
        String ip = names.ipOf(phone);
        if (ip == null) return false;
        if (power != null && power.asleep(ip) != null) return false;
        return standbyPhones.containsKey(ip) || nameService.saidMode(ip) == ControlLink.POWER_STANDBY && nameService.saidFresh(ip);
    }

    private NameService.DronePosition positionOf(String phone) {
        NameService.DronePosition pos = null;
        for (NameService.DronePosition d : nameService.dronePositions()) if (d.name().equalsIgnoreCase(phone)) pos = d;
        return pos;
    }

    /** The camera's view for a new overwatch of this phone ({@link #overwatchPose}): from the last connection, else its last overwatch. */
    private CameraFootprint.Pose poseFor(String phone) {
        CameraFootprint.Pose watched = null;
        for (OverwatchHub.Watched w : overwatch.watched()) if (w.drone().equalsIgnoreCase(phone)) watched = w.pose();
        NameService.DronePosition pos = positionOf(phone);
        return overwatchPose(host.lastPose(phone), watched, pos == null ? null : pos.position());
    }

    void cancel(String phone) {
        if (fleet == null) return;
        fleet.cancel(phone);
        host.logLine("Fleet: queued mode for " + phone + " dropped.");
        refresh();
    }

    /** A drone's pack per cell as if this PC had read it at that wall time (the tour's drones). */
    void lastCell(String drone, double cellVolts, long atWall) {
        lastCell.put(drone.toLowerCase(Locale.ROOT), new double[]{cellVolts, atWall});
    }

    void forgetCell(String drone) {
        lastCell.remove(drone.toLowerCase(Locale.ROOT));
    }

    /** Once a second: every phone's card for the map window (only while it is open). */
    void refresh() {
        MapWindow w = host.mapWindowIfOpened();
        if (fleet == null || w == null || !w.isShown()) return;
        w.setFleet(host.fleetShown(cards()));
    }

    /** Every phone's card now (null: no fleet); also for the spectators' mirror (1.0.56), map window open or not. */
    List<FleetCards.Card> cards() {
        if (fleet == null) return null;
        long now = System.currentTimeMillis();
        if (now - fleetClipsAt > 15_000) {
            fleetClipsAt = now;
            CompletableFuture.runAsync(() -> {
                Map<String, long[]> m = new HashMap<>();
                ClipIndex clipIndex = overwatch.index();
                for (String d : clipIndex.drones()) {
                    long last = 0;
                    List<ClipIndex.Clip> list = clipIndex.clips(d);
                    for (ClipIndex.Clip c : list) last = Math.max(last, c.startedAt());
                    m.put(d.toLowerCase(Locale.ROOT), new long[]{list.size(), last});
                }
                fleetClips = m;
            });
        }
        // the flown drone's battery per cell, while this PC reads it
        Connection c = host.connection();
        String flown = config.getString(Names.PHONE_NAME_KEY);
        FcTelemetry live = c != null && !c.getLink().isSpectator() && c.getLink().getState() == ControlLink.State.READY ? c.getLink().getTelemetry() : null;
        if (live != null && live.getBattery() != null && live.getBattery().cellCountKnown() && !flown.isEmpty()) {
            lastCell.put(flown.toLowerCase(Locale.ROOT), new double[]{live.getBattery().cellVolts(), now});
        }
        Map<String, NameService.DronePosition> positions = new HashMap<>();
        for (NameService.DronePosition d : nameService.dronePositions()) positions.put(d.name().toLowerCase(Locale.ROOT), d);
        Map<String, int[]> alerts = new HashMap<>();
        for (OverwatchHub.View v : overwatch.views()) {
            alerts.computeIfAbsent(v.drone().toLowerCase(Locale.ROOT), k -> new int[1])[0]++;
        }
        List<FleetCards.Card> cards = new ArrayList<>();
        // rover work (the pilot: "same map and FLEET list as drones"): the rovers too, after the phones
        List<Names.Entry> listed = new ArrayList<>(names.list(Names.Kind.PHONE));
        listed.addAll(names.list(Names.Kind.ROVER));
        for (Names.Entry e : listed) {
            String id = e.name().toLowerCase(Locale.ROOT);
            boolean here = live != null && connectedTo(e.name());
            Asleep sleeping = e.ip() == null ? null : power.asleep(e.ip());
            ControlLink.SleepHello hello = e.ip() == null ? null : power.hello(e.ip());
            FleetManager.Heard heard = fleet.heard(e.name());
            NameService.DronePosition pos = positions.get(id);
            long heardAt = Math.max(e.lastSeen(), Math.max(hello == null ? 0 : hello.receivedAt(), heard == null ? 0 : heard.at()));
            if (here) heardAt = now;
            FleetProtocol.Status st = heard == null ? null : heard.status();
            int said = st != null && st.mode >= 0 ? st.mode : pos != null ? pos.position().powerMode() : -1;
            long saidAge = st != null ? now - heard.at() : pos != null ? now - pos.at() : -1;
            // 1.0.64: a resting phone is asked once a minute, not every scan, and the badge calls a word older than 30 s
            // old - a phone another PC put to standby read STANDBY and ACTIVE by turns. Fresh for its mode: fresh
            if (said >= 1 && said <= 3 && saidAge > 30_000 && saidAge <= NameService.saidFreshMs(said)) saidAge = 30_000;
            boolean wasFlying = pos != null && (Boolean.TRUE.equals(pos.position().armed()) || pos.position().flown());
            FleetCards.Badge badge = FleetCards.badge(here, sleeping != null, sleeping != null && sleeping.overwatch(),
                    sleeping == null ? 0 : power.checkInOverdue(sleeping, now), e.ip() != null && standbyPhones.containsKey(e.ip()),
                    said, saidAge, e.online() || now - heardAt < 30_000, wasFlying);
            // 1.0.71: what the phone is confirmed as now is remembered (on disk), for when it is UNKNOWN later
            de.droiddrone.pc.LastKnown store = MainWindow.savesNothing(e) ? null : lastKnown;
            String confirmed = de.droiddrone.pc.LastKnown.modeWord(badge.text());
            if (store != null && confirmed != null && badge.kind() != MapView.Kind.UNKNOWN) store.mode(e.name(), confirmed, here || heardAt <= 0 ? now : heardAt);
            String was = null;
            if (store != null && badge.kind() == MapView.Kind.UNKNOWN) {
                de.droiddrone.pc.LastKnown.Entry known = store.get(e.name());
                if (known != null && !known.mode().isEmpty()) {
                    was = de.droiddrone.pc.LastKnown.wasText(known.mode(), now - (heardAt > 0 ? heardAt : known.modeAt()));
                }
            }
            // armed with nobody at its sticks: the map's sign of its own on the row too (2026-11-24, the pilot)
            if ("ACTIVE".equals(badge.text()) && pos != null && Boolean.TRUE.equals(pos.position().armed()) && !pos.position().flown())
                badge = new FleetCards.Badge(MapView.Kind.ACTIVE, FleetCards.ARMED_NO_PILOT);
            boolean marked = outOfAction.containsKey(e.name()) && !here;
            if (marked) badge = new FleetCards.Badge(MapView.Kind.OUT_OF_ACTION, "OUT OF ACTION");
            // the drone's battery per cell: live here, else what this PC last read
            double cell = Double.NaN;
            long cellAge = -1;
            double[] lc = lastCell.get(id);
            if (lc != null) {
                cell = lc[0];
                cellAge = here ? 0 : now - (long) lc[1];
            }
            // the phone's battery: its newest word
            int pct = -1;
            boolean charging = false;
            if (here && live.getPhoneBatteryPercent() >= 0) {
                pct = live.getPhoneBatteryPercent();
            } else if (hello != null && (st == null || hello.receivedAt() >= heard.at()) && hello.batteryPercent() >= 0) {
                pct = hello.batteryPercent();
                charging = hello.charging();
            } else if (st != null && st.batteryPercent >= 0) {
                pct = st.batteryPercent;
                charging = st.charging;
            }
            long next = -1;
            int interval = st != null && st.intervalMin > 0 ? st.intervalMin : 0;
            if (sleeping != null) {
                interval = sleeping.intervalMin();
                next = sleeping.listening() ? FleetCards.LISTENING : power.nextCheck(sleeping, now) - now;
            }
            int signal = st == null ? -1 : st.signal, fix = st == null ? -1 : st.gpsFix, sats = st == null ? -1 : st.sats;
            if (here && live.getGps() != null) {
                fix = live.getGps().fix() >= 2 ? 1 : 0;
                sats = live.getGps().sats();
            }
            int phoneTemp = st != null && st.tempKnown() ? st.batteryTempDeci : FleetCards.NO_TEMP;
            int fcTemp = here && live.getStatus() != null && live.getStatus().coreTempKnown() ? live.getStatus().coreTempC() : FleetCards.NO_TEMP;
            long[] clips = fleetClips.get(id);
            int[] views = alerts.get(id);
            int events = (int) Math.max(clips == null ? 0 : clips[0], views == null ? 0 : views[0]);
            FleetManager.Wanted wanted = fleet.wanted(e.name());
            if (wanted != null && !FleetCards.showsQueued(badge)) wanted = null;
            int build = fleet.pcBuild(e.name());
            if (build < 0) build = FleetProtocol.pcBuild(e.version());
            // the phone this PC flies takes its modes too (2026-11-10, the pilot: "not possible to select standby from the map")
            String note = !here && build >= 0 && build < FleetProtocol.MIN_PC_BUILD ? "Needs drone app pc." + FleetProtocol.MIN_PC_BUILD : null;
            // fleet FD-2: TRANSIT, YOUR TURN, IN GROUP ... say why its modes wait - not RESERVE: a marked drone on the
            // ground takes any mode (2026-11-24, the pilot: "When in reserve it must still be possible to change the mode")
            String flightState = host.fleetState(e.name());
            if (note == null && FleetCards.flightBlocksModes(flightState)) note = flightState;
            if (e.fleetOnly()) note = FleetCards.FLEET_ONLY; // 2026-11-26 (F-218): no phone app - no PILOTED, no mode, ever
            if (store != null) store.battery(e.name(), pct, cellAge >= 0 && cellAge < 60_000 ? cell : Double.NaN, now);
            cards.add(new FleetCards.Card(e.name(), e.isVirtual(), badge.kind(), badge.text(), cell, cellAge, pct, charging, next, interval,
                    heardAt <= 0 ? -1 : now - heardAt, signal, fix, sats, events, clips == null ? 0 : clips[1], phoneTemp, fcTemp,
                    wanted == null ? null : FleetManager.modeName(wanted.mode()), note,
                    wanted == null || wanted.queuedAt() <= 0 ? -1 : Math.max(0, now - wanted.queuedAt())).withWas(marked ? null : was)
                    .withFc(fcOf(e, store)) // 2026-11-30: a virtual Betaflight drone's BTFL too
                    .withReserve(host.safeToLaunch(e.name()))
                    .withOverdue(sleeping != null && power.checkInOverdue(sleeping, now) > 0)
                    .withFollower(host.isFollower(e.name()))
                    .withFlight(host.heightOf(e.name()), host.fleetState(e.name())) // the pilot: height and state on the row
                    .withAutopilot(host.takingOff(e.name()) ? DroneIcons.AP_TAKEOFF // the map's AUTOPILOT sign (2026-11-24)
                            : FleetCards.ARMED_NO_PILOT.equals(badge.text())
                            ? DroneIcons.apCodeOf(pos.position().arduMode(), e.kind() == Names.Kind.ROVER) : DroneIcons.AP_NONE));
        }
        return cards;
    }
}
