package de.droiddrone.pc.gui;

import de.droiddrone.common.FcInfo;
import de.droiddrone.common.FleetProtocol;
import de.droiddrone.common.Log;
import de.droiddrone.common.Observe;
import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.common.PowerFloor;
import de.droiddrone.common.SettingsCommon;
import de.droiddrone.common.SleepCheck;
import de.droiddrone.pc.AppInfo;
import de.droiddrone.pc.AppLog;
import de.droiddrone.pc.AppPaths;
import de.droiddrone.pc.ArmSwitch;
import de.droiddrone.pc.ArmedCheck;
import de.droiddrone.pc.CameraView;
import de.droiddrone.pc.Connection;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.DetectionMarks;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.FleetManager;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.JoystickService;
import de.droiddrone.pc.LinkLog;
import de.droiddrone.pc.LiveHeading;
import de.droiddrone.pc.Main;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.NameService;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.PossiblyFlying;
import de.droiddrone.pc.RcMapper;
import de.droiddrone.pc.RcSession;
import de.droiddrone.pc.WindowsTuning;
import de.droiddrone.pc.audio.AudioConfig;
import de.droiddrone.pc.audio.LiveAudio;
import de.droiddrone.pc.audio.ObservationAudio;
import de.droiddrone.pc.fleet.VirtualFleet;
import de.droiddrone.pc.map.CameraFootprint;
import de.droiddrone.pc.map.Coordinates;
import de.droiddrone.pc.map.Elevation;
import de.droiddrone.pc.map.FlightTrack;
import de.droiddrone.pc.map.MapGraphics;
import de.droiddrone.pc.map.Pins;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.map.TileSource;
import de.droiddrone.pc.observe.HeadingChoice;
import de.droiddrone.pc.observe.ObservationSession;
import de.droiddrone.pc.observe.ObserveSet;
import de.droiddrone.pc.observe.ObservedCone;
import de.droiddrone.pc.observe.ObserverLink;
import de.droiddrone.pc.observe.TileFeed;
import de.droiddrone.pc.overwatch.AlertCard;
import de.droiddrone.pc.overwatch.ClipIndex;
import de.droiddrone.pc.overwatch.OverwatchHub;
import de.droiddrone.pc.setup.ApkShare;
import de.droiddrone.pc.setup.ModeSwitch;
import de.droiddrone.pc.setup.SelfUpdate;
import de.droiddrone.pc.setup.Tailscale;
import de.droiddrone.pc.setup.UpdateCheck;
import de.droiddrone.pc.video.LatencyMeter;
import de.droiddrone.pc.gui.PowerController.Asleep;
import de.droiddrone.pc.video.VideoPipeline;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonModel;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.FocusManager;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.text.JTextComponent;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsDevice;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** Main window: link settings and status on the left, video area and live controller view on the right. */
public class MainWindow extends JFrame {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final PcConfig config;
    /** Each phone's way up, for every view of its picture (1.0.55). */
    private final CameraTurn cameraTurn;
    private final Path configFile;
    private final JoystickService service;
    private RcMapper mapper;
    private String mapperError;
    private boolean calibrated;
    private Connection connection;
    private RcSession session;
    private final AlertSound alertSound = new AlertSound();
    /** Fleet PRD G1 / FL-1 / FL-6: FOLLOW GROUP from the right-click menus, DISCARD LEAD from the radio. */
    final FleetOps fleetOps = new FleetOps(new FleetOps.Host() {
        @Override
        public String flownPhone() {
            return flownArduPhone(); // 2026-11-26 (Q-99 flyable demo): out of here - DEMO's wedge asks it too
        }

        @Override
        public String flownAny() { // 2026-11-27 Q-99 demo, shared world: the drone flown here whatever its FC (CALL RESERVE's why)
            return flownLink() == null ? null : flownName;
        }

        @Override
        public boolean flownArmed() {
            de.droiddrone.pc.ControlLink l = flownLink();
            return l != null && l.getTelemetry().isArmedNow(MonoClock.ms(), 3000);
        }

        @Override
        public boolean flownNotKnownYet() { // F-197 (2026-11-26): its flight controller not identified yet
            de.droiddrone.pc.ControlLink l = flownLink();
            return l != null && (l.getFcInfo() == null || l.getFcInfo().getFcVariant() == FcInfo.FC_VARIANT_UNKNOWN);
        }

        @Override
        public long[] fcLinkAges(String phone) {
            // 2026-11-30 F-239: the flown drone's link - its phone reopens the FC's port on our Config, and a mark in that
            // gap was refused (FleetOps holds and resends it). Not ArduPilot: its phone's refusal stands at once
            de.droiddrone.pc.ControlLink l = flownLink();
            String name = flownName;
            if (l == null || phone == null || name == null || !phone.equalsIgnoreCase(name)) return null;
            FcInfo fc = l.getFcInfo();
            if (fc != null && fc.getFcVariant() != FcInfo.FC_VARIANT_UNKNOWN && fc.getFcVariant() != FcInfo.FC_VARIANT_ARDUPILOT) return null;
            long now = MonoClock.ms();
            return new long[]{l.msSinceReady(now), l.getTelemetry().msSinceFcData(now)};
        }

        @Override
        public String holdAbove(double heightM) {
            de.droiddrone.pc.ControlLink l = flownLink();
            if (l == null) return "no link";
            if (realFlownInDemo()) return DemoGate.NOT_WHILE_DEMO; // 2026-11-26 (Q-99, safety): no floor of DEMO's for it
            double[] at = flownPosition();
            if (at == null) return "its place isn't known (no GPS)";
            // never lower: a drone already above the floor holds at its height
            double rel = l.getTelemetry().getAltitude() == null ? Double.NaN : l.getTelemetry().getAltitude().meters();
            double h = Double.isNaN(rel) ? heightM : Math.max(heightM, rel);
            de.droiddrone.pc.setup.ardu.TunnelWire wire = new de.droiddrone.pc.setup.ardu.TunnelWire(l);
            try (de.droiddrone.pc.setup.ardu.MavSession s = new de.droiddrone.pc.setup.ardu.MavSession(wire, false)) {
                if (!s.openTunnel(3000)) return "no heartbeat through the drone app";
                // DO_REPOSITION (192): -1 speed as set, 1 = change to GUIDED; frame 6 = height over home
                int r = s.commandInt(192, -1, 1, (int) Math.round(at[0] * 1e7), (int) Math.round(at[1] * 1e7), (float) h, 6, 3000);
                if (r == 0) guidedSuperseded(l); // G4: it holds here now, not at its guided point
                return r == 0 ? null : r < 0 ? "ArduPilot didn't answer" : "ArduPilot refused (" + r + ")";
            } catch (Exception e) {
                return e.getMessage();
            }
        }

        @Override
        public String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs) {
            return flyOutTo(drone, lat, lon, altAmsl, speedMs, false);
        }

        @Override
        public String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs,
                               java.util.function.BooleanSupplier takeGuided) {
            de.droiddrone.pc.ControlLink l = flownLink();
            if (l == null || drone == null || !drone.equalsIgnoreCase(flownPhone())) return "not flown here";
            if (realFlownInDemo()) return DemoGate.NOT_WHILE_DEMO; // 2026-11-26 (Q-99, safety): no point over made-up ground
            String why = GuidedPoint.flyOut(new de.droiddrone.pc.setup.ardu.TunnelWire(l), lat, lon, altAmsl, speedMs, takeGuided);
            if (why == null) guidedSuperseded(l); // G4: it goes there now, not to a guided point
            return why;
        }

        @Override
        public boolean pilotModeAgain() {
            // F-118: as the pilot's radio asks it now - RTL, LOITER while a taken-over mode is kept (Q-36), or the switch's
            RcSession s = session;
            de.droiddrone.pc.ControlLink l = flownLink();
            if (s == null || l == null) return false;
            int mode = s.pilotModeNow();
            return mode >= 0 && l.sendFcCommand(de.droiddrone.common.FcCommand.mode(mode));
        }

        @Override
        public String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs, boolean takeGuided) {
            // F-114 (2026-11-25): DISCARD LEAD's new lead out of the group from here - only the drone named, on its link
            de.droiddrone.pc.ControlLink l = flownLink();
            if (l == null || drone == null || !drone.equalsIgnoreCase(flownPhone())) return "not flown here";
            if (realFlownInDemo()) return DemoGate.NOT_WHILE_DEMO; // 2026-11-26 (Q-99, safety): no point over made-up ground
            String why = GuidedPoint.flyOut(new de.droiddrone.pc.setup.ardu.TunnelWire(l), lat, lon, altAmsl, speedMs, takeGuided);
            if (why == null) guidedSuperseded(l); // G4: it goes there now, not to a guided point
            return why;
        }

        @Override
        public boolean takeGuidedBack(long sinceMonoMs) {
            // F-114 (the lab retest): out of GUIDED only for the switch's mode, the switch not moved since DISCARD LEAD
            RcSession s = session;
            if (s == null) return false;
            return GuidedPoint.takeGuidedBack(s.pilotAskedModeSince(sinceMonoMs), flownArduMode()); // F-118: never over the pilot's mode
        }

        @Override
        public int pilotSwitchMode() {
            RcSession s = session;
            return s == null ? -1 : s.modeSwitchMode();
        }

        @Override
        public boolean pilotAskedMode(long sinceMonoMs) {
            RcSession s = session;
            return s != null && s.pilotAskedModeSince(sinceMonoMs);
        }

        @Override
        public int flownArduMode() {
            de.droiddrone.pc.ControlLink l = flownLink();
            if (l == null) return -1;
            de.droiddrone.pc.FcTelemetry t = l.getTelemetry();
            de.droiddrone.pc.FcTelemetry.Status st = t.getStatus();
            return st != null && MonoClock.ms() - st.receivedAt() < RcSession.FC_ARMED_FRESH_MS ? t.getArduMode() : -1;
        }

        @Override
        public boolean flownMode(int mode) {
            de.droiddrone.pc.ControlLink l = flownLink();
            return l != null && l.sendFcCommand(de.droiddrone.common.FcCommand.mode(mode));
        }

        @Override
        public double[] flownPosition() {
            // its own GPS from the start of the link (it may still be on the ground: CALL RESERVE before take-off), else
            // the phone's, else its flight's track
            de.droiddrone.pc.ControlLink l = flownLink();
            if (l != null) {
                de.droiddrone.pc.FcTelemetry.Gps g = l.getTelemetry().getGps();
                if (g != null && g.positionOk() && g.fix() >= 1) return new double[]{g.latDeg(), g.lonDeg()};
                de.droiddrone.pc.FcTelemetry.PhonePosition ph = l.getTelemetry().getPhonePosition();
                if (ph != null && ph.positionOk()) return new double[]{ph.latDeg(), ph.lonDeg()};
            }
            FlightTrack t = liveTrack;
            FlightTrack.Point p = t == null ? null : t.last();
            return p == null ? null : new double[]{p.lat(), p.lon()};
        }

        @Override
        public java.net.InetSocketAddress addressOf(String phone) {
            String ip = names.ipOf(phone);
            // a virtual fleet's drone listens on its own port (VirtualFleet): before, its fleet commands went to the link port
            java.net.InetSocketAddress a = ip == null ? null : new java.net.InetSocketAddress(ip, de.droiddrone.pc.fleet.VirtualFleet.portOf(ip, config.getPort()));
            return DemoGate.reach(demoWedgeUp(), a); // 2026-11-26 (Q-99, safety): no real phone while DEMO's wedge is up
        }

        @Override
        public boolean virtualOnly() {
            return demoWedgeUp(); // 2026-11-26 (Q-99, safety): the made-up ground's time - its GroupLink sends to loopback only
        }

        @Override
        public String key() {
            return config.getKey();
        }

        @Override
        public void log(String line) {
            logLine(line);
        }

        @Override
        public void alert(String text) {
            logLine("! " + text);
            alertSound.update(text, MonoClock.ms());
        }

        @Override
        public void flyNow(String phone) {
            if (!connectedTo(phone)) connectFromMap(phone, false);
        }

        @Override
        public void handOver(String phone, boolean flying) {
            handOverTo(phone, flying);
        }

        @Override
        public void wake(String phone) {
            // only a phone resting here (standby, deep sleep, overwatch): an awake one never confirms NORMAL - it stayed
            // queued for 15 min (2026-11-24: CALL RESERVE, and the queued NORMAL in FLEET's way meanwhile)
            String ip = names.ipOf(phone);
            if (ip == null || power.asleep(ip) == null) return;
            if (demoWedgeUp() && DemoGate.real(ip)) return; // 2026-11-26 (Q-99, safety): no call of DEMO's wakes a real one
            // 2026-11-24: not as a FLEET_MODE NORMAL (the phone takes none: it slept through its call) - its next
            // check-in is answered "wake", as OBSERVATION's are
            if (launchWake.call(phone, System.currentTimeMillis())) logLine(phone + ": woken at its next check-in, for its launch.");
        }

        @Override
        public long checkInWaitMs(String phone) {
            // a phone resting here: until its next check-in (always listening: it hears the order at once); before,
            // FLEET's card - which read a sleeper heard a moment ago as awake (2026-11-24: "distance is the only factor")
            String ip = names.ipOf(phone);
            Asleep asleep = ip == null ? null : power.asleep(ip);
            if (asleep != null) {
                long now = System.currentTimeMillis();
                return asleep.listening() ? 0 : Math.max(0, power.nextCheck(asleep, now) - now);
            }
            if (fleets == null) return -1;
            for (FleetCards.Card c : fleets.cards()) {
                if (!c.name().equalsIgnoreCase(phone)) continue;
                if (c.nextCheckMs() == FleetCards.LISTENING) return 0;
                return c.nextCheckMs() >= 0 ? c.nextCheckMs() : c.heardAgoMs() >= 0 && c.heardAgoMs() < 30_000 ? 0 : -1;
            }
            return -1;
        }

        @Override
        public boolean confirm(String question) {
            return Dialogs.confirm(MainWindow.this, question, "SAFE TO AUTOLAUNCH",
                    javax.swing.JOptionPane.YES_NO_OPTION) == javax.swing.JOptionPane.YES_OPTION;
        }

        @Override
        public boolean outOfAction(String phone) {
            return isOutOfAction(phone);
        }

        @Override
        public int gpsFix(String phone) { // fleet AL-11
            if (fleets != null) for (FleetCards.Card c : fleets.cards()) if (c.name().equalsIgnoreCase(phone)) return c.gpsFix();
            return -1;
        }

        @Override
        public String fcType(String phone) { // 2026-11-30: SAFE TO AUTOLAUNCH greyed for another FC than ArduPilot (AP-1's type)
            FleetCards.Card c = fleetCard(phone);
            return c == null ? null : c.fc();
        }

        @Override
        public boolean lost(String phone) { // 2026-11-30: ... and for a drone FLEET reads LOST (AL-1: a landed drone only)
            FleetCards.Card c = fleetCard(phone);
            return c != null && c.kind() == MapView.Kind.LOST;
        }

        /** 2026-11-30: the drone's FLEET card now; null: none. */
        private FleetCards.Card fleetCard(String phone) {
            List<FleetCards.Card> cards = fleets == null || phone == null ? null : fleets.cards();
            if (cards != null) for (FleetCards.Card c : cards) if (c.name().equalsIgnoreCase(phone)) return c;
            return null;
        }

        @Override
        public double[] knownPlace(String phone) { // a sleeping reserve's place: its name reply, else its last known place
            double[] said = reportedPlace(phone);
            if (said != null) return said;
            de.droiddrone.pc.LastKnown.Entry k = lastKnown.get(phone);
            return k != null && k.hasPlace() ? new double[]{k.lat(), k.lon()} : null;
        }

        @Override
        public List<FleetOps.Airborne> airborne() { // armed, nobody at its sticks, heard within 30 s (2026-11-24)
            long now = System.currentTimeMillis();
            List<FleetOps.Airborne> out = new ArrayList<>();
            for (NameService.DronePosition d : nameService.dronePositions()) {
                Names.Position p = d.position();
                if (p == null || !Boolean.TRUE.equals(p.armed()) || p.flown()) continue;
                if (now - d.at() + p.ageS() * 1000L > 30_000) continue;
                if (isRoverName(d.name())) continue; // B1: an armed rover is no drone in the air for CALL RESERVE
                out.add(new FleetOps.Airborne(d.name(), p.lat(), p.lon()));
            }
            return out;
        }

        @Override
        public boolean lowBattery(String phone) {
            if (fleets != null) for (FleetCards.Card c : fleets.cards()) if (c.name().equalsIgnoreCase(phone)) return FleetCards.lowBattery(c);
            return false;
        }

        @Override
        public boolean asleep(String phone) { // filed asleep here (deep sleep, overwatch) until heard awake
            String ip = names.ipOf(phone);
            return ip != null && power.asleep(ip) != null;
        }

        @Override
        public boolean resting(String phone) { // the pilot's P1 (14:15): filed asleep, a wake queued, or FLEET's card resting
            if (asleep(phone) || launchWake.wanted(phone, System.currentTimeMillis())) return true;
            if (fleets != null) for (FleetCards.Card c : fleets.cards()) {
                if (c.name().equalsIgnoreCase(phone)) return c.nextCheckMs() >= 0 // a countdown, or LISTENING
                        || c.kind() == MapView.Kind.STANDBY || c.kind() == MapView.Kind.ASLEEP || c.kind() == MapView.Kind.OVERWATCH;
            }
            return false;
        }

        @Override
        public List<String> fleetPhones() { // I-015: FLEET's drones - their roles learned back after a start
            List<String> out = new ArrayList<>();
            if (fleets != null) for (FleetCards.Card c : fleets.cards()) out.add(c.name());
            return out;
        }

        @Override
        public de.droiddrone.pc.map.Elevation elevation() {
            return demoWedgeUp() ? null : elevation; // 2026-11-26 (Q-99 flyable demo): see terrain()
        }

        /**
         * 2026-11-26 (Q-99 flyable demo): while DEMO's wedge drones fly, the ground under them is theirs - level, at
         * WedgeDrones.GROUND - as the tour's show has its own (TourArdu): the map's real heights would stand the group's
         * floor on ground those drones don't have.
         */
        @Override
        public de.droiddrone.pc.route.TerrainSource terrain() {
            return demoWedgeUp() ? (la, lo) -> de.droiddrone.pc.fleet.WedgeDrones.GROUND : de.droiddrone.pc.route.TerrainStore.onDisk();
        }

        private de.droiddrone.pc.route.TerrariumLookup tiles;

        @Override
        public synchronized de.droiddrone.pc.route.TerrainFill.Lookup terrainTiles() {
            if (demoWedgeUp()) return null; // Q-99: see terrain()
            if (tiles == null && tileCache != null) tiles = new de.droiddrone.pc.route.TerrariumLookup(tileCache);
            return tiles;
        }

        @Override
        public boolean watchOnly() {
            return fleetWatchOnly(); // GU-8
        }

        @Override
        public boolean groundVehicle() { // the pilot on the real rover, 3 Dec 00:40: no drone fleet switch from a rover's pad
            Connection c = connection;
            return fleetSwitchesOff(c != null && c.getLink().isGroundVehicle(), roverDriving, config.getString(Names.PHONE_NAME_KEY));
        }

        @Override
        public String ask(String question, String now) {
            return Dialogs.input(MainWindow.this, question, now); // FL-14: the floor typed
        }

        @Override
        public de.droiddrone.pc.air.AirParams design(de.droiddrone.pc.air.AirParams now) {
            return GroupDesignPanel.show(MainWindow.this, now); // FL-9
        }

        @Override
        public void view(String phone) {
            if (DroneViewWindow.open(MainWindow.this, phone, addressOf(phone), config.getKey()) == null) logLine(FleetOps.SMALL_VIEW + phone + " - not reachable now.");
        }
    });

    /** Fleet: the FOLLOW GROUP items of the right-click menus (FLEET rows, the map's drones). */
    List<javax.swing.JMenuItem> fleetItems(String phone) {
        return fleetOps.items(phone);
    }
    /** Settings keys the template names (PcConfig): the phone's address, the controller, OSD and video on/off. */
    static final String IP_KEY = "ip";
    static final String JOYSTICK_KEY = "joystick";
    static final String OSD_KEY = "osd";
    static final String OSD_INVERT_PITCH_KEY = "osdInvertPitch";
    static final String VIDEO_KEY = "video";
    static final String RECORD_OSD_KEY = "recordOsd";
    static final String RECORD_KEY = "recordVideo";
    static final String HW_DECODE_KEY = "hardwareDecode";
    /** SETTINGS > Hardware video decoding (on by default from 1.0.50, the pilot's choice; software if the GPU can't). */
    private boolean hardwareDecode;
    /**
     * TOOLS > Advanced (1.0.50, off by default): shows the settings a pilot rarely needs - PC, phone and drone setup,
     * motion detection, the camera's view on the map, hardware decoding, the OSD and STANAG 4609. Hidden, each keeps
     * what it was set to.
     */
    static final String ADVANCED_KEY = "advanced";
    private boolean advanced;
    /**
     * Round 4 (the pilot: "hidden in a new tab called developer ... only shown when developer tab is enabled, and this
     * can only be enabled once advanced is enabled"): TOOLS > Developer menu, off by default, only while Advanced is on.
     */
    static final String DEVELOPER_KEY = "developerMenu";
    private boolean developer;
    private final JButton developerButton = Theme.secondaryButton("Developer");
    /** SETTINGS > Record video: every connection records its video (Videos\DRAUPNE Link). */
    private boolean recordVideo;
    /** The connection's timeline (10 rows a second) for finding the cause of failsafes; null when not connected. */
    private LinkLog linkLog;
    private final Timer linkLogTimer = new Timer(100, e -> sampleLinkLog());
    /** I-011: the OSD's LINK HISTORY, fed at the link log's tick (sampleLinkLog). */
    private final LinkHistory linkHistory = new LinkHistory();
    private VideoPipeline video;
    private final VideoView videoView = new VideoView();
    /** The map in its own window (MENU > MAP > Map window, F3), for a second screen: where the drone is and has been. */
    private final TileCache tileCache = new TileCache(TileCache.defaultDir());
    private final Elevation elevation = new Elevation();
    /** Where the camera looks (1.0.39): drawn on the maps, and the STANAG 4609 stream's frame centre and corners. */
    private final CameraView cameraView = new CameraView(tileCache);
    private final CameraView.Live cameraLive = new CameraView.Live(cameraView);
    /** The pins on the video (1.0.70): the maps' pins where they stand in the picture. */
    private final VideoPins videoPins = new VideoPins(cameraView);
    private boolean cameraOnMap;
    /** The STANAG 4609 streams, one per drone (1.0.65); set in the constructor. */
    private StanagController stanagStreams;
    /** Each OBSERVATION tile's OSD figures now, by phone: its STANAG stream draws them (read on that stream's thread). */
    private final Map<String, OsdRenderer.Data> tileOsd = new ConcurrentHashMap<>();
    /** While an overwatch alert runs its pictures go to its drone's stream eight times a second. */
    private final Timer stanagPictures = new Timer(125, e -> {
        if (stanagStreams != null) stanagStreams.alertPictures();
    });
    private MapWindow mapWindow;
    static final String MAP_SOURCE_KEY = "mapSource";
    static final String COORDINATES_KEY = "coordinateFormat";
    static final String GPS_SOURCE_KEY = "gpsSource";
    private TileSource mapSource;
    private Coordinates.Format coordinateFormat = Coordinates.Format.MGRS;
    /** MAP > Position from: the phone's own GPS rather than the drone's (the other fills in when it has nothing). */
    private boolean preferPhone;
    /**
     * The track shown on the map and in FIND DRONE: the connection's once it has a position, until then the last
     * one's (a second CONNECT after losing the drone must not wipe its last known position).
     */
    private FlightTrack track;
    /** The connection's own track, written to a GPX file as it comes; becomes {@link #track} with its first point. */
    private FlightTrack liveTrack;
    /**
     * 1.0.71: this connection's flight on disk from the start (the pilot: "always save a log"): who is flown, its
     * files, whether it was armed, how it ended. Null with no connection, and for a made-up drone (DEMO, the tour,
     * the virtual fleet: the pilot wants no flights of those saved).
     */
    private de.droiddrone.pc.flights.FlightRecord flightRecord;
    /** The live flight's recording files as they are made (its record lists them; a never-armed one's are deleted). */
    private final List<Path> liveRecordings = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** The link was lost while armed and has not been back since: how the flight ends if it ends now. */
    private boolean lostWhileArmed;
    /** LOST DRONE ended the link: how this flight ended. */
    private boolean endedByLostDrone;
    /** The connection is to a made-up drone (DEMO, the tour, the virtual fleet): nothing of it goes to disk. */
    private boolean liveVirtual;
    /** Which GPS the shown position last came from, for one log line per switch; null before the first. */
    private Boolean positionFromPhone;
    /** The last time the FC reported armed; LOST DRONE shows when the link drops within a few minutes of it. */
    private long lastArmedAt;
    private final JButton lostDroneButton = Theme.primaryButton("Lost drone");
    /** IT'S DOWN - RESUME (1.0.50) and the reason this PC holds back, while a drone lost armed holds it. */
    private final JButton itsDownButton = Theme.secondaryButton("It's down - resume");
    private final JLabel itsDownLine = Theme.label(" ", Theme.font(Font.PLAIN, 11f), Theme.WARN);
    // ---- STANDBY / DEEP SLEEP: the phone saves power before take-off and this PC wakes it (phone app pc.21 on)
    private final JButton standbyButton = Theme.secondaryButton("Standby");
    private final JButton deepSleepButton = Theme.secondaryButton("Deep sleep");
    // ---- OVERWATCH SLEEP (1.0.47, phone app pc.36 on): deep sleep with the camera and the motion detection on; a
    // detection calls this PC, which shows it in the map window (OverwatchHub, MapWindow's card)
    private final JButton overwatchButton = Theme.secondaryButton("Overwatch");
    private final OverwatchHub overwatch = new OverwatchHub(
            new ClipIndex(ClipIndex.defaultRoot()));
    /** The token of the OVERWATCH request being made (the phone's overwatch packets carry it). */
    private int overwatchToken;
    /** Round 9 (R3): OVERWATCH with a rover connected here asks STATIC or SWEEP first (a drone is never asked). */
    private final RoverWatchSetup roverWatch = RoverWatchSetup.of(() -> this.roverDriving, () -> askPower(ControlLink.POWER_OVERWATCH, overwatchButton), this::wakePhone, this::logLine, (near, title, text) -> refused(near == null ? overwatchButton : near, ControlLink.POWER_OVERWATCH, title, text));
    /** The drones put to overwatch, for the hub after a restart: name|token|pose;... */
    static final String OVERWATCH_KEY = "overwatch.watched";
    /** POP OUT MAP: says OVERWATCH while an alert waits and the map window is closed. */
    private JButton popMapButton;
    private boolean overwatchBadge;
    private final JComboBox<String> checkIntervalCombo = new JComboBox<>(java.util.Arrays.stream(CHECK_INTERVALS).mapToObj(SleepCheck::label).toArray(String[]::new));
    /** CHECK EVERY's choices in order; "Constant" (was "0 min") is SleepCheck.ALWAYS, always listening (1.0.50). */
    static final int[] CHECK_INTERVALS = {SleepCheck.ALWAYS, 1, 2, 5};
    /** What the modes are doing; wraps to the card (a label would cut the line). */
    private final WrappingText powerStatusText = WrappingText.fitting(" ", Theme.font(Font.PLAIN, 12f), Theme.MUTED);
    private final PowerStatus powerStatus = new PowerStatus();
    private boolean powerSilentSaid;
    private JPanel powerRow;
    /** CHECK EVERY and its list, under the sleep buttons (the tour lights it with them). */
    private JPanel checkEveryRow;
    /** DEEP SLEEP / OVERWATCH, and STANDBY before them while the chosen phone sleeps (1.0.56). */
    private JPanel sleepButtonsRow;

    /** Round 4 (N): a rover selected in the list or connected - it has no DEEP SLEEP, CHECK EVERY, microphone or device GPS. */
    private boolean roverChosen() {
        Connection c = connection;
        return roverChosen(c != null && c.getLink().isGroundVehicle(), config.getString(Names.PHONE_NAME_KEY));
    }

    /** As {@link #roverChosen()}: the link's far end drives, or the vehicle chosen in the list is a rover by its name. */
    public static boolean roverChosen(boolean groundLink, String chosen) {
        return groundLink || isRoverName(chosen);
    }

    /**
     * The check-in interval a power mode is sent with (askPower): a drone's as before round 4 - CHECK EVERY as its app
     * can take it (SleepCheck.forPhone); a rover's always the constant kind (round 4: its overwatch watches all the time).
     */
    public static int sentInterval(int wantedMin, int phonePcBuild, boolean rover) {
        return rover ? SleepCheck.ALWAYS : SleepCheck.forPhone(wantedMin, phonePcBuild);
    }

    /**
     * Round 4 (N, the pilot): what a rover does not have, out of sight while one is chosen - DEEP SLEEP (out of the
     * buttons' row, OVERWATCH keeps it), CHECK EVERY, the microphone's MUTE, the Pi's temperature row in the card. A drone:
     * all as before. Each only on a change.
     */
    private void roverLook(boolean rover) {
        JPanel row = sleepButtonsRow;
        if (row != null && (deepSleepButton.getParent() == row) == rover) {
            if (rover) row.remove(deepSleepButton);
            else row.add(deepSleepButton, standbyButton.getParent() == row ? 1 : 0);
            fitSleepButtons();
            row.revalidate();
            row.repaint();
        }
        if (checkEveryRow != null && checkEveryRow.isVisible() == rover) checkEveryRow.setVisible(!rover);
        if (muteButton.isVisible() == rover) muteButton.setVisible(!rover);
        if (linkRowNames[0] != null && linkRowNames[0].isVisible() == rover) {
            linkRowNames[0].setVisible(!rover);
            phoneBatteryValue.setVisible(!rover);
        }
    }

    /** STANDBY in the sleep buttons' row: only for a phone in DEEP SLEEP or OVERWATCH (the pilot's three buttons otherwise). */
    private void showStandbyButton(boolean on) {
        JPanel row = sleepButtonsRow;
        if (row == null || (standbyButton.getParent() == row) == on) return;
        if (on) row.add(standbyButton, 0);
        else row.remove(standbyButton);
        fitSleepButtons();
        row.revalidate();
        row.repaint();
    }
    /** DEEP SLEEP and OVERWATCH, folded away (animated) while the drone is armed: no sleep then. */
    private Fold sleepFold;

    /** setText on the wrapping text, with the html wrapper the old label calls used. */
    private final class PowerStatus {
        void setText(String html) {
            String h = html == null ? "" : html.replace("<html>", "").replace("</html>", "");
            powerStatusText.setHtml(h.isBlank() ? "&nbsp;" : h);
        }
    }
    /** CHECK EVERY, one for DEEP SLEEP and OVERWATCH (F-046; up to then OVERWATCH's own was "phone.overwatchCheckMin"). */
    private static final String CHECK_INTERVAL_KEY = "phone.sleepCheckMin";
    private boolean fillingInterval;

    /** A saved CHECK EVERY, one of the list's; the mode's default when none (or another) is saved. */
    private int savedInterval(String key, int mode) {
        int v;
        try {
            v = Integer.parseInt(config.getString(key));
        } catch (NumberFormatException ignored) {
            v = PowerController.defaultInterval(mode);
        }
        for (int i : CHECK_INTERVALS) if (i == v) return v;
        return PowerController.defaultInterval(mode);
    }

    /**
     * CHECK EVERY shows the one interval (F-046: the same for DEEP SLEEP and OVERWATCH, whichever is pressed next); the
     * list's choice changes nothing here. The mode is no longer looked at - kept for the callers' sake.
     */
    private void showIntervalFor(boolean overwatchMode) {
        int v = power.checkIntervalMin;
        int chosen = CHECK_INTERVALS.length - 1;
        for (int i = 0; i < CHECK_INTERVALS.length; i++) if (CHECK_INTERVALS[i] == v) chosen = i;
        // F-043: the chosen drone OUT OF ACTION checks in every 30 min whatever is chosen - the box shows that (it
        // showed the pilot's own 5 min); the list's own values stay the next sleep's
        boolean outOfAction = isOutOfAction(config.getString(Names.PHONE_NAME_KEY));
        if (outOfAction) chosen = CHECK_INTERVALS.length;
        fillingInterval = true;
        try {
            boolean extra = checkIntervalCombo.getItemCount() > CHECK_INTERVALS.length;
            if (outOfAction && !extra) checkIntervalCombo.addItem(SleepCheck.label(de.droiddrone.common.FleetProtocol.OUT_OF_ACTION_CHECK_MIN));
            if (!outOfAction && extra) checkIntervalCombo.removeItemAt(CHECK_INTERVALS.length);
            if (checkIntervalCombo.getSelectedIndex() != chosen) checkIntervalCombo.setSelectedIndex(chosen);
        } finally {
            fillingInterval = false;
        }
    }

    /** F-043: what CHECK EVERY shows now (for the tests). */
    String checkEveryShown() {
        return String.valueOf(checkIntervalCombo.getSelectedItem());
    }
    /**
     * Drones the pilot marked OUT OF ACTION (OUT_OF_ACTION_KEY; up to 1.0.70: CRASHED): the name as the name map has it
     * -> when it was marked (wall clock).
     */
    private final Map<String, Long> outOfAction = new ConcurrentHashMap<>();
    /** 1.0.71: what this PC last knew of every phone - place, batteries, mode - kept on disk (LastKnown). */
    private final de.droiddrone.pc.LastKnown lastKnown = new de.droiddrone.pc.LastKnown(AppPaths.dataDir().resolve("last-known.txt"));

    /**
     * Earlier flights kept on the map until removed (1.0.41): when this PC connects again, the flight before stays; a
     * spectator's flight ends when the pilot moves to another phone. Saved (name>file|...), read back at the start.
     */
    private record KeptFlight(String name, Path file, List<FlightTrack.Point> points) {}
    private final List<KeptFlight> keptFlights = new ArrayList<>();
    private static final String KEPT_FLIGHTS_KEY = "map.keptFlights";
    /** The live flight's name on the map ("MobileAlpha 22:41"). */
    private String liveTrackName;
    /**
     * F-055: the drone the live track is of (its phone's name; null: not known, watching before the pilot's phone is
     * known). Its LAST KNOWN and its sign on the map go by it - not by the phone chosen in the PHONE list since.
     */
    private volatile String liveTrackDrone;
    /** Watching: the phone the pilot flew at the last look (a new one: a new flight). */
    private String watchedPhone;
    /** The other drones on the network, for the map (1 s). */
    private final Timer networkTimer = new Timer(1000, e -> {
        refreshNetwork();
        refreshFleet(); // FLEET MANAGEMENT's cards (1.0.52)
        if (stanagStreams != null) stanagStreams.refresh(); // 1.0.65: what each drone's stream shows
    });
    private static final String ASLEEP_KEY = "phone.asleep";
    /**
     * "name@wallMs;..." - the drones marked OUT OF ACTION (1.0.71, the pilot: a drone "not able to fly anymore, could be
     * because of low battery or it crashed"; set by hand only, and it stays until cleared by hand). 1.0.52 - 1.0.70
     * called it CRASHED, kept under {@link #CRASHED_KEY_BEFORE}: read once, then written under the new key.
     */
    static final String OUT_OF_ACTION_KEY = "drone.outOfAction";
    static final String CRASHED_KEY_BEFORE = "drone.crashed";
    private long pilotViewSentAt;
    private long mapIdleUpdatedAt;
    /** The way the drone this PC flew looked when last connected (-1: not known), and which drone (1.0.62). */
    private String lastHeadingPhone;
    private int lastHeading = -1;
    /** Its camera's pose then, standing (null: not known). */
    private volatile CameraFootprint.Pose lastPose;
    static final String MAIN_BOUNDS_KEY = "mainWindow";
    private final MapWindow.Bounds mainBounds = new MapWindow.Bounds(this);
    private final Timer saveMainBounds = new Timer(800, e -> saveMainBounds());
    /** The header: MENU (the one filled button) slides out into these, each with a menu of its own. */
    private final JButton menuButton = Theme.primaryButton("Menu");
    private final SlideMenu headerMenu = new SlideMenu(menuButton);
    private final JButton videoButton = Theme.secondaryButton("Video");
    private final JButton linkButton = Theme.secondaryButton("Link");
    private final JButton toolsButton = Theme.secondaryButton("Tools");
    /** The pilot's pins on the map (Documents\DRAUPNE Link\pins.txt). */
    private Pins pins;
    /** The minimap on the LINK card, under the figures (1.0.39: always there; it no longer takes the fields' place). */
    private final MapView miniMap = new MapView(tileCache);
    /** The pilot's drawings on the map (Documents\DRAUPNE Link\graphics.kml), shared by the map window and the minimap. */
    private MapGraphics graphics;
    /** Where videoView normally lives; it moves to fullScreen and back. */
    private JPanel videoHolder;
    private JFrame fullScreen;
    /** The video in its own window (POP OUT VIDEO), or null while it sits in this one. */
    private JFrame popOut;
    /** Two small drawn buttons at the edge of the picture: the video keeps nearly all the room. */
    private final GlyphButton popOutButton = new GlyphButton(GlyphButton.Glyph.POP_OUT, "Pop out video");
    private final GlyphButton fullScreenButton = new GlyphButton(GlyphButton.Glyph.FULL_SCREEN, "Full screen");
    private final GlyphButton beeperButton = new GlyphButton(GlyphButton.Glyph.BEEPER, "Beeper");
    /** BEEPER asked of a resting phone (no stick frames go): what was last sent, so a release is said once too. */
    private boolean beepAsked;
    /** Detection areas on the video (2026-11-10, the pilot: a button with MUTE and BEEPER, no longer in VIDEO's menu). */
    private final GlyphButton areasButton = new GlyphButton(GlyphButton.Glyph.AREAS, "Detection areas");
    /** MARK (P): the next click on the picture drops a pin there. STILL (S): the picture as PNG files. */
    private final GlyphButton markButton = new GlyphButton(GlyphButton.Glyph.MARK, "Mark");
    private final GlyphButton stillButton = new GlyphButton(GlyphButton.Glyph.STILL, "Still");
    /** MUTE (1.0.45): the phone's live sound on this PC, on or off; per phone (AUDIO_MUTED_KEY). */
    private final GlyphButton muteButton = new GlyphButton(GlyphButton.Glyph.SOUND, "Mute");
    /** Fleet PRD AP-6: LOITER / RTL / LAND / GO for an ArduPilot drone, the backup to the radio's mode switch. */
    private final ArduModeBar arduModes = new ArduModeBar(c -> {
        Connection k = connection;
        // rover round 4: a rover has no mode bar (no MAN, no STP) - nothing from it ever goes to a ground vehicle
        if (k != null && k.getLink().isGroundVehicle()) return false;
        boolean sent = k != null && k.getLink().sendFcCommand(c);
        if (!sent) logLine("Mode buttons: no ArduPilot drone of this PC's own connected (drone app pc."
                + ControlLink.FC_COMMAND_MIN_PC_BUILD + " or newer).");
        return sent;
    });
    /** Rover work: what the list offers to connect to - a pilot's phones and rovers, a spectator's pilot PCs. */
    static List<Names.Entry> pilotTargets(Names names, Names.Kind kind) {
        List<Names.Entry> list = new ArrayList<>(names.list(kind));
        if (kind == Names.Kind.PHONE) list.addAll(names.list(Names.Kind.ROVER));
        return list;
    }

    /** Rover work: a device of this kind can be connected to - a phone or a rover to pilot, a PC to watch. */
    static boolean connectable(Names.Kind kind, boolean watch) {
        return watch ? kind == Names.Kind.PC : kind == Names.Kind.PHONE || kind == Names.Kind.ROVER;
    }

    /** Rover work: the big button while connected - a phone's STANDBY MODE is a rover's DISCONNECT (no phone power there). */
    static final String STANDBY_MODE_TEXT = "STANDBY MODE", ROVER_DISCONNECT_TEXT = "DISCONNECT";

    /** Rover work: the LINK card's row names, a phone's and a rover's (b). */
    static final String[] PHONE_ROWS = {"DEVICE BATTERY", "DEVICE ON TAILSCALE", "DEVICE APP"},
            ROVER_ROWS = {"PI", "ROVER ON TAILSCALE", "ROVER PROGRAM"};
    private final JLabel[] linkRowNames = new JLabel[3];

    /** Rover work (c): the video's word while no picture has come - and "No camera stream" once the rover says 5 s none. */
    static final String ROVER_CAMERA_STARTING = "Starting the camera...", ROVER_NO_CAMERA = "No camera stream";
    static final long ROVER_NO_CAMERA_MS = 5000;
    private long roverNoCameraSince;
    /** Rover work (N): the camera flag clear 5 s mid-session - "No camera stream" over a frozen last picture. */
    private final RoverCameraGone roverCameraGone = new RoverCameraGone();

    /** Rover work (c): the idle text for a rover's video from its state now (the camera flag), at now. */
    String roverCameraText(de.droiddrone.rover.RoverWire.State s, long now) {
        if (s == null || s.has(de.droiddrone.rover.RoverWire.FLAG_CAMERA)) {
            roverNoCameraSince = 0;
            return ROVER_CAMERA_STARTING;
        }
        if (roverNoCameraSince == 0) roverNoCameraSince = now;
        return now - roverNoCameraSince > ROVER_NO_CAMERA_MS ? ROVER_NO_CAMERA : ROVER_CAMERA_STARTING;
    }

    /**
     * Rover work (round 2): DEEP SLEEP, OVERWATCH and CHECK EVERY hidden - for a ground vehicle whose rover program does
     * not report the parked part (no RoverParkWire.EXTRA_PARK in its ROVER_STATE: an older program, or none yet). A drone:
     * never hidden, as before.
     */
    static boolean roverParkedHidden(boolean ground, de.droiddrone.rover.RoverWire.State s) {
        return ground && (s == null || s.extra(de.droiddrone.rover.RoverParkWire.EXTRA_PARK) == null);
    }

    /** Round 3: a rover is connected from here (its driving made: not a spectator's or a watcher's link). */
    private boolean roverConnected() {
        de.droiddrone.pc.rover.RoverDriving rd = roverDriving;
        return connection != null && rd != null && rd.port().isGroundVehicle();
    }

    /** Round 3: CALIBRATE opens the ROVER calibration while connected - only on a rover known disarmed. */
    private boolean roverCalibrationOffered() {
        de.droiddrone.pc.rover.RoverDriving rd = roverDriving;
        return roverConnected() && roverCalibrationOffered(rd.drive().freshState());
    }

    /** Round 3: a rover's state that lets CALIBRATE (ROVER) open while connected: fresh and not armed. */
    static boolean roverCalibrationOffered(de.droiddrone.rover.RoverWire.State s) {
        return s != null && !s.has(de.droiddrone.rover.RoverWire.FLAG_ARMED);
    }

    /** Rover work (A1): this mode command is HOLD for a ground vehicle (the mode bar's STP), which goes as STOP. */
    static boolean isRoverHold(byte[] command, boolean ground) {
        de.droiddrone.common.FcCommand k = command == null ? null : de.droiddrone.common.FcCommand.read(command, command.length);
        return ground && k != null && k.kind == de.droiddrone.common.FcCommand.MODE
                && k.mode == de.droiddrone.pc.ArduVehicle.ROVER.stopMode();
    }

    /** Rover work (A6): a link to this name gets the rover's ARM gate at connect, before its first frame (Rover* names). */
    static boolean roverGateAtConnect(String target, int armAux, boolean watch) {
        return !watch && target != null && Names.kindOf(target) == Names.Kind.ROVER && roverArmGateMissing(armAux);
    }

    /**
     * FleetOps' host: the vehicle controlled or chosen is a rover - no drone fleet switch from its pad (3 Dec). Its link
     * says so, a rover's state came on it (roverHeard: a pad driving alone is made for every link, a drone's too - the
     * bench's DEMO of 3 Dec: C and L dead with a drone flown), or its name is a rover's.
     */
    static boolean fleetSwitchesOff(boolean linkSaysGround, de.droiddrone.pc.rover.RoverDriving driving, String chosen) {
        return roverConnection(linkSaysGround, roverHeard(driving), chosen);
    }

    /** Rover work (B1, B3): a name that is a rover's - never a drone in the air (reserves, closest approach). */
    static boolean isRoverName(String name) {
        return name != null && Names.kindOf(name) == Names.Kind.ROVER;
    }

    /** Rover: this mode command is MANUAL for a ground vehicle (the mode bar's MAN), which goes as GO. */
    static boolean isRoverManual(byte[] command, boolean ground) {
        de.droiddrone.common.FcCommand k = command == null ? null : de.droiddrone.common.FcCommand.read(command, command.length);
        return ground && k != null && k.kind == de.droiddrone.common.FcCommand.MODE
                && k.mode == de.droiddrone.pc.ArduVehicle.ROVER.manualMode();
    }

    /** Rover: its ARM channel - AUX1 (frame index 4), the rover's Pi's arm-index - whatever Drone setup saved for drones. */
    static final int ROVER_ARM_INDEX = 4;

    /** Rover: the session's ARM gate is not on the rover's ARM channel (another ARM AUX saved, or "off": none at all). */
    static boolean roverArmGateMissing(int armAux) {
        return armAux <= 0 || 3 + armAux != ROVER_ARM_INDEX;
    }

    /** Rover: the ARM gate goes on the rover's channel once the link turns out to be a rover's (connect sets it). */
    private boolean roverArmGatePending;

    /** A test build's mark on the window's title (-Ddraupne.mark="ROVER TEST"); the version itself is left alone. */
    static final String TITLE_MARK_KEY = "draupne.mark";

    /** " - MARK" for a mark that is set, else nothing. */
    static String titleMark(String mark) {
        return mark == null || mark.isBlank() ? "" : " - " + mark.strip();
    }

    /** Rover: its buttons and OSD line under the video (shown for a ground vehicle only), and the pad's driving (per connection). */
    private final RoverPanel roverPanel = new RoverPanel();
    /** Rover round 2: self-driving (GO HERE, HOME, routes, earlier drives, STOP) beside the video, for a rover flown here. */
    final RoverAutoUi roverAuto = new RoverAutoUi(this, this::flownLink, () -> this.flownName, () -> this.roverDriving, this::logLine);
    RoverMenu roverMenu; // round 6 (I): ROVER in the menu bar
    private volatile de.droiddrone.pc.rover.RoverDriving roverDriving;
    static final String AUDIO_MUTED_KEY = "audio.muted";
    private boolean audioMuted;
    /**
     * 1.0.50: MUTE went on by itself at the arming (the pilot's rule: armed = muted, unless the pilot unmutes in the
     * air); the disarm then gives the sound back. A press of MUTE meanwhile makes it the pilot's own choice again.
     */
    private boolean audioAutoMuted;
    /** The power modes and the phones asleep (started now: a sleeping phone gets one check-in interval from here). */
    private final PowerController power = new PowerController(new PowerHost(), System::currentTimeMillis);
    /** The drone read armed at the last refresh (for the arming's auto-mute). */
    private boolean audioSawArmed;
    /** A virtual drone's arming mute comes this long after it (1.0.52): its motors spinning up are heard. */
    private static final long SPIN_UP_HEARD_MS = 1500;
    /** When this arming was seen (MonoClock ms), and whether its mute has come. */
    private long armedSoundAt;
    private boolean armMuteDone;
    /** The phone's sound while connected, or null. */
    private LiveAudio liveAudio;
    /** What the live audio did at the last refresh, and the states already told in the log this connection. */
    private ControlLink.AudioState lastAudioState;
    private final EnumSet<ControlLink.AudioState> audioStatesTold = EnumSet.noneOf(ControlLink.AudioState.class);
    private final JLabel poppedOutNote = Theme.label("VIDEO IS IN ITS OWN WINDOW", Theme.headingFont(16f), Theme.MUTED);
    private LatencyMeter latencyMeter;
    private JPanel linkColumn;
    private JComponent controllerCard;
    /** The LINK card: the connection fields, in flight the minimap; the tour points at it. */
    private JComponent linkCard;
    /** The minimap and POP OUT MAP in a card of their own, gone while the map window is open. */
    private JComponent mapCard;
    /** The header with MENU and its slide-out: the tour keeps it clear while it walks the menu. */
    private JComponent headerPanel;
    /** DEMO mode while it runs, else null. */
    private DemoMode demo;
    private final JLabel demoBadge = Theme.label("DEMO", Theme.headingFont(13f), Theme.BG);

    boolean demoRunning() {
        return demo != null;
    }

    /** 2026-11-26 (Q-99 flyable demo): DEMO's wedge drones are up (any thread: a read of two fields). */
    private boolean demoWedgeUp() {
        DemoMode d = demo;
        return d != null && d.wedgeUp();
    }

    /** Rover work (K): DEMO's virtual rovers are up - no link to a real vehicle or PC meanwhile (DemoGate). */
    private boolean demoRoversUp() {
        DemoMode d = demo;
        return d != null && d.roversUp();
    }

    /** Rover work (K): the rover's controls under the video, for the tour's rover steps. */
    JComponent tourRoverPanel() {
        return roverPanel;
    }

    /** 2026-11-26 (Q-99, safety): a link to a real (not loopback) drone or PC is open - the wedge doesn't come up then. */
    private boolean realLinked() {
        return connection != null && DemoGate.real(config.getString(IP_KEY));
    }

    /** Q-99 (safety): DEMO's wedge is up and the drone flown here is real - nothing of its fleet logic goes to that one. */
    private boolean realFlownInDemo() {
        return demoWedgeUp() && realLinked();
    }

    /** Q-99: the wedge's keys as a frame while one of its drones is flown here (null: not); the radio's thread. */
    private short[] demoKeySticks() {
        DemoMode d = demo;
        WedgeDemo w = d == null ? null : d.wedge();
        return w == null ? null : w.keySticks(flownName);
    }

    /**
     * Rover: the pad's driving on this link - steering on roll, the triggers on the throttle stick, ARM on the rover's ARM
     * channel (ROVER_ARM_INDEX: AUX1, as the Pi reads it, whatever ARM AUX Drone setup saved for drones). Pad or radio as
     * saved (RoverDriving.PICK_KEY), read at connect.
     */
    private de.droiddrone.pc.rover.RoverDriving roverDriving(ControlLink link) {
        de.droiddrone.pc.rover.RoverLinkPort port = roverPort(link);
        de.droiddrone.pc.rover.DriveInput.Layout layout = new de.droiddrone.pc.rover.DriveInput.Layout(0,
                de.droiddrone.pc.PcConfig.THROTTLE_INDEX, ROVER_ARM_INDEX, -1);
        de.droiddrone.pc.rover.RoverDriving.Pick pick = de.droiddrone.pc.rover.RoverDriving.Pick.parse(
                config.getString(de.droiddrone.pc.rover.RoverDriving.PICK_KEY));
        return new de.droiddrone.pc.rover.RoverDriving(port, new de.droiddrone.pc.rover.DriveInput(port, layout, MonoClock::ms, link::nextRoverSeq),
                de.droiddrone.pc.rover.GamepadInput.glfw(), () -> pick, MonoClock::ms);
    }

    /**
     * Rover: what the pad and the rover's buttons need of this link. STOP and GO are the rover's HOLD and MANUAL as the
     * mode buttons send a mode; the mode is the fresh telemetry's. The rover packets and the vehicle's kind are the link's
     * (ControlLink.sendRover, isGroundVehicle); its ROVER_STATE comes in by setRoverStateSink (connect).
     */
    private de.droiddrone.pc.rover.RoverLinkPort roverPort(ControlLink link) {
        return new de.droiddrone.pc.rover.RoverLinkPort() {
            @Override
            public boolean send(byte packetId, byte[] payload) {
                return link.sendRover(packetId, payload);
            }

            @Override
            public boolean stop() {
                roverAuto.auto().pilotActed("STOP"); // rover round 2: STOP wins over a self-driving start on its way
                return link.sendFcCommand(de.droiddrone.common.FcCommand.mode(de.droiddrone.rover.RoverRules.MODE_HOLD));
            }

            @Override
            public boolean go() {
                roverAuto.auto().pilotActed("GO"); // rover round 2: so does the pilot's GO (MANUAL)
                return link.sendFcCommand(de.droiddrone.common.FcCommand.mode(de.droiddrone.rover.RoverRules.MODE_MANUAL));
            }

            @Override
            public int mode() {
                FcTelemetry t = link.getTelemetry();
                FcTelemetry.Status st = t.getStatus();
                return st != null && MonoClock.ms() - st.receivedAt() < RcSession.FC_ARMED_FRESH_MS ? t.getArduMode() : -1;
            }

            @Override
            public boolean isGroundVehicle() {
                return link.isGroundVehicle();
            }

            @Override
            public boolean stickMode(int mode) { // Rover: MANUAL / SPEED
                return link.sendRoverStickMode(mode);
            }

            @Override
            public ModeAnswer modeAnswer() { // Rover: DO_SET_MODE's answer for MANUAL / SPEED's refusal
                FcTelemetry.CommandAck a = link.getTelemetry().getLastCommandAck();
                return a == null || a.command() != 176 ? null : new ModeAnswer(a.result(), a.receivedAt());
            }

            @Override
            public FcTelemetry telemetry() { // Rover: the warnings (battery, tilt, GPS)
                return link.getTelemetry();
            }

            @Override
            public void event(String line) {
                SwingUtilities.invokeLater(() -> logLine(line));
            }
        };
    }

    /** This PC watches that pilot PC as SPECTATOR now (DEMO mode's card). */
    boolean demoWatching(String pilotPc) {
        Connection c = connection;
        return c != null && c.getLink().isSpectator() && pilotPc.equalsIgnoreCase(config.getString(Names.PHONE_NAME_KEY));
    }

    /** SETUP > Demo mode: in PILOT mode (2026-11-10, the pilot), the drones up, the badge on, FLEET's strip in. */
    private void startDemo() {
        if (demo != null) return;
        if (Tour.running()) {
            Dialogs.message(this, "End the tour first.", "Demo", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (connection == null && observation == null) roleCombo.setSelectedItem(ROLE_PILOT);
        DemoMode d = new DemoMode(this);
        if (!d.start()) return;
        demo = d;
        DemoSaves.begin(AppPaths.dataDir(), MainWindow::demoRoots, lastKnown, this::logLine); // 2026-11-26 Q-99 demo: its flights save
        demoBadge.setVisible(true);
        if (mapWindow != null) mapWindow.setDemoStrip(d.strip());
        updatePhoneList();
    }

    /** SETUP > End demo: everything it brought gone, as the tour's clean-up does. */
    private void endDemo() {
        DemoMode d = demo;
        if (d == null) return;
        demo = null;
        demoBadge.setVisible(false);
        if (mapWindow != null) mapWindow.setDemoStrip(null);
        d.close();
        endDemoSaves(); // 2026-11-26 Q-99 demo: what DEMO's flights saved, deleted - nothing else
        updatePhoneList();
    }

    /**
     * 2026-11-26 Q-99 demo: END DEMO's part for its saved flights - a link still open to a DEMO drone ends first (its
     * files closed), then exactly what DemoSaves noted goes, and its flights leave the map.
     */
    private void endDemoSaves() {
        DemoSaves s = DemoSaves.current();
        if (s == null) return;
        if (connection != null && liveDemo == s) {
            disconnect();
            awaitVideoClosed(VIDEO_CLOSE_MS); // the recording is closed before it is deleted
        }
        if (liveTrack != null) liveTrack.flush();
        liveDemo = null;
        List<Path> written = s.end(line -> SwingUtilities.invokeLater(() -> logLine(line)), task -> { // the retry's line too
            Timer later = new Timer((int) DemoSaves.RETRY_MS, e -> {
                Thread t = new Thread(task, "demoSavesRetry");
                t.setDaemon(true);
                t.start();
            });
            later.setRepeats(false);
            later.start();
        });
        Set<Path> gone = new HashSet<>(written);
        if (keptFlights.removeIf(k -> k.file() != null && gone.contains(DemoSaves.normal(k.file())))) saveKeptFlights();
        if (liveTrack != null && liveTrack.file() != null && gone.contains(DemoSaves.normal(liveTrack.file()))) {
            liveTrack = null;
            track = null;
        }
        pushKept();
    }

    /**
     * DEMO's wedge (2026-11-26, Q-99 flyable demo): what it needs from this window - DEMO's fleet, the radio's channels,
     * the map window's parts, the window's own CONNECT and fleet logic (FleetOps), the tour's clean-up of its drones.
     */
    WedgeDemo.Host wedgeHost(Supplier<de.droiddrone.pc.fleet.Fleet> fleet) {
        return new WedgeDemo.Host() {
            @Override
            public de.droiddrone.pc.fleet.Fleet fleet() {
                return fleet.get();
            }

            @Override
            public int armIndex() { // as connect() wires the session's ARM gate: 3 + its AUX
                int armAux = de.droiddrone.pc.setup.ModeSwitch.parseArmAux(config.getString(de.droiddrone.pc.setup.ModeSwitch.ARM_KEY));
                return armAux > 0 ? 3 + armAux : -1;
            }

            @Override
            public int modeIndex() { // and its mode switch
                de.droiddrone.pc.setup.ModeSwitch modeSw = de.droiddrone.pc.setup.ModeSwitch.parse(config.getString(de.droiddrone.pc.setup.ModeSwitch.KEY));
                return 3 + (modeSw != null ? modeSw.aux() : 2);
            }

            @Override
            public MapView map() {
                showMapWindow();
                MapWindow w = mapWindowIfOpen();
                return w == null ? null : w.map();
            }

            @Override
            public double[] place() { // 2026-11-27 Q-99 demo, shared world: by DEMO's launch point, with its six and the scenario
                return de.droiddrone.pc.fleet.WedgeDrones.rowPlace(de.droiddrone.pc.fleet.FleetLayout.launch());
            }

            @Override
            public javax.swing.JLayeredPane cardLayer() {
                MapWindow w = mapWindowIfOpen();
                return w == null ? null : w.getLayeredPane();
            }

            @Override
            public void sideView(JComponent view) {
                MapWindow w = mapWindowIfOpen();
                if (w != null) w.setDemoSide(view);
            }

            @Override
            public void noteDrones(List<String> names) {
                tourHost.begin(names);
            }

            @Override
            public void forgetDrones(List<String> names) {
                fleetOps.forgetDrones(names);
                tourHost.forget(names);
            }

            @Override
            public void scanNames() {
                nameService.scanSoon();
            }

            @Override
            public boolean namesKnown(List<String> drones) {
                return tourNamesKnown(drones);
            }

            // 2026-11-27 Q-99 demo, shared world: no CONNECT of the wedge's own any more - the pilot flies one (PILOT UAV)
            @Override
            public String flown() {
                return flownArduPhone();
            }

            @Override
            public List<javax.swing.JMenuItem> items(String phone) {
                return fleetOps.allItems(phone);
            }

            @Override
            public de.droiddrone.pc.air.GroupLink.Picture picture() {
                return fleetOps.picture();
            }

            @Override
            public boolean isFollower(String phone) {
                return fleetOps.isFollower(phone);
            }

            @Override
            public boolean isMarked(String phone) {
                return fleetOps.isMarked(phone);
            }

            @Override
            public boolean joining(String phone) { // 2026-12-01 (Q-101): DEMO's reserves on their way in fly twice as fast
                return fleetOps.joining(phone);
            }

            @Override
            public void log(String line) {
                logLine(line);
            }

            @Override
            public void endAsked() {
                endDemo();
            }

            @Override
            public boolean realLinked() {
                return MainWindow.this.realLinked(); // 2026-11-26 (Q-99, safety): then the wedge doesn't come up
            }

            @Override
            public boolean fleetBusy() {
                return fleetOps.busy(); // Q-99 (safety): nor while the fleet logic has drones out
            }

            @Override
            public List<javax.swing.JRootPane> keyPanes() {
                // the map window's, where the wedge is seen (as the old wedge demo's): this window's P and S are MARK and STILL
                MapWindow w = mapWindowIfOpen();
                return w == null ? List.of() : List.of(w.getRootPane());
            }

            @Override
            public boolean radioPresent() {
                JoystickService.Snapshot snap = service.getSnapshot();
                return snap != null && snap.state() != null;
            }

            @Override
            public int prearmIndex() {
                int p = de.droiddrone.pc.setup.ModeSwitch.parsePrearmAux(config.getString(de.droiddrone.pc.setup.ModeSwitch.PREARM_KEY));
                return p > 0 ? 3 + p : -1;
            }

            @Override
            public void fleetSwitch(int event) {
                fleetOps.onSwitch(event);
            }

            @Override
            public List<String> logLines() { // 2026-11-27 B13a (Q-99 demo): DEMO CONTROLS' lines of a wedge drone
                return new ArrayList<>(recentLog);
            }
        };
    }

    /**
     * The ArduPilot drone this PC flies (FleetOps' lead), or null. flownName, not fcPhone: a VIRTUAL drone of the SITL lab
     * is a real phone app and ArduPilot (2026-11-24: CALL RESERVE said "no drone flown here" while one was flown - fcPhone
     * is empty for VIRTUAL ones, as their data is not kept). Out of FleetOps' host (2026-11-26, Q-99: DEMO's wedge asks too).
     */
    private String flownArduPhone() {
        de.droiddrone.pc.ControlLink l = flownLink();
        return l == null || l.getFcInfo() == null || l.getFcInfo().getFcVariant() != FcInfo.FC_VARIANT_ARDUPILOT ? null : flownName;
    }
    /** The LOG card: the boot animation grows a piece of the mark into it. */
    private JComponent logCard;
    /** The controller card's height while it folds or unfolds (MINIMIZE / EXPAND); -1 = its own. */
    private int controllerAnimHeight = -1;
    /** What the pilot chose; the sticks stay visible while the card folds, so their visibility doesn't say. */
    private boolean controllerMinimized;
    private Timer controllerAnim;
    private static final long CONTROLLER_ANIM_MS = 240;
    private ControlLink.State lastState;
    private String lastStateText;
    private int lastSpectators;
    private boolean updatingCombo;
    /** The controller as a plain field when there is only one (or none); the dropdown appears with two or more. */
    private final JLabel joystickField = Theme.label("", Theme.font(Font.BOLD, 13.5f), Theme.TEXT);
    private final CardLayout joystickCards = new CardLayout();
    private final JPanel joystickSlot = new JPanel(joystickCards);
    private Color joystickFrame;

    /** DRAUPNE names (1.0.35): the devices seen on the Tailscale network, and the service that keeps asking them. */
    private final Names names;
    private final NameService nameService;
    /**
     * 2026-11-25: each sleeping drone's camera picture from its check-ins, for the map's hover view - kept while this
     * PC runs, whatever link is open (the name service and each link ask for them and take their pieces).
     */
    private final de.droiddrone.pc.SnapshotStore snapshots;
    private final JLabel phoneLabel = Theme.label("DEVICE", Theme.headingFont(11f), Theme.MUTED);
    /** The phone to fly (as a spectator: the pilot PC to watch), by name; the address comes from the name map. */
    private final JComboBox<String> phoneCombo = new JComboBox<>();
    private final JLabel phoneHint = Theme.label("", Theme.font(Font.PLAIN, 12f), Theme.MUTED);
    private List<Names.Entry> phoneList = List.of();
    private boolean fillingPhones;
    private final JButton connectButton = Theme.primaryButton("Connect");
    /** Connect as: pilot (fly) or spectator (watch only). */
    private final JComboBox<String> roleCombo = new JComboBox<>(new String[]{ROLE_PILOT, ROLE_OBSERVER, ROLE_SPECTATOR}); // 1.0.56: the pilot's order
    private static final String ROLE_PILOT = "Pilot - fly the drone";
    private static final String ROLE_SPECTATOR = "Spectator - watch only";
    /** OBSERVATION (1.0.48): up to six idle drones at once in the video area; CONNECT on a tile flies that one. */
    private static final String ROLE_OBSERVER = "Observation - watch idle drones";
    /** The LINK card's title: the mode CONNECT AS is in (1.0.56, the pilot: not "LINK"). */
    private final JLabel linkTitle = Theme.sectionTitle("Pilot mode");

    /** "PILOT MODE", "OBSERVER MODE" or "SPECTATOR MODE" for a CONNECT AS choice. */
    static String linkTitleFor(Object role) {
        return ROLE_SPECTATOR.equals(role) ? "SPECTATOR MODE" : ROLE_OBSERVER.equals(role) ? "OBSERVER MODE" : "PILOT MODE";
    }

    private void refreshLinkTitle() {
        boolean rover = roverInCard();
        String t = de.droiddrone.pc.Words.forVehicle(linkTitleFor(roleCombo.getSelectedItem()), rover);
        if (!t.equals(linkTitle.getText())) linkTitle.setText(t);
        String tip = de.droiddrone.pc.Words.forVehicle(ROLE_TIP, rover);
        if (!tip.equals(roleCombo.getToolTipText())) {
            roleCombo.setToolTipText(tip);
            roleCombo.repaint(); // the pilot item's words (roleShown)
        }
    }

    /** CONNECT AS's tooltip, in a drone's words (Words.forVehicle gives a rover's). */
    private static final String ROLE_TIP = "<html>Pilot flies. Spectator watches another PC's flight (Allow spectators there).<br>"
            + "Observation watches up to six idle drones; CONNECT on one flies it.</html>";

    /**
     * Round 3 (the pilot's order of 2 Dec): the PILOT MODE card speaks a rover's words ("control", not "pilot") while
     * the vehicle chosen in its list, or connected, is a rover. Never as spectator or observer.
     */
    boolean roverInCard() {
        Connection c = connection;
        return roverWords(observerRole() || ROLE_SPECTATOR.equals(roleCombo.getSelectedItem()), c != null && c.getLink().isSpectator(),
                c != null && c.getLink().isGroundVehicle(), config.getString(Names.PHONE_NAME_KEY));
    }

    /** As {@link #roverInCard}: watching (spectator or observer role, or a spectator's link) never; a rover linked or chosen. */
    static boolean roverWords(boolean watchRole, boolean spectatorLink, boolean groundLink, String chosen) {
        return !watchRole && !spectatorLink && (groundLink || isRoverName(chosen));
    }

    /** What CONNECT AS shows for an item: the pilot's in the chosen vehicle's words (the item itself stays, it is saved). */
    private String roleShown(String item) {
        return ROLE_PILOT.equals(item) ? de.droiddrone.pc.Words.roleItem(roverInCard()) : item;
    }
    private static final String CONNECT_AS_OBSERVATION = "observation";
    static final String OBSERVE_VOLUME_KEY = "observe.volume";
    private final JButton chooseDronesButton = Theme.secondaryButton("Choose drones");
    private ObservationGrid observationGrid;
    private volatile ObservationSession observation;
    private ObservationAudio observationAudio;
    /** The grid's feeds, in its order (the session holds the same). */
    private final List<TileFeed> tileFeeds = new ArrayList<>();
    /** The observed phones, for the name service's thread (a sleeping one is woken at its check-in). */
    private volatile Set<String> observedNames = Set.of();
    private int hoveredTile = -1;
    private long observedMapAt;
    /** CONNECT from the grid: the pilot connection's DISCONNECT offers the grid again. */
    private boolean backToGrid;
    /** Wanted to fly, but another PC flies: told once per connection. */
    private boolean toldNotFlying;
    private final JButton setupButton = Theme.secondaryButton("Setup");
    /** Shown when GitHub has a newer release; downloads and installs it (or opens its page, see startUpdate). */
    private final JButton updateButton = Theme.primaryButton("Update");
    private volatile UpdateCheck.Release update;
    private boolean updating;
    private final JLabel statePill = new JLabel("OFFLINE", SwingConstants.CENTER);
    private final JLabel fcValue = statValue();
    /** The connected phone's name (or the watched PC's), big on the LINK card while connected (the pilot, 1.0.51). */
    private final JLabel connectedNameLabel = Theme.label("", Theme.headingFont(20f), Theme.TEXT);
    private String connectedName;
    /** The connected real phone's name, whose flight controller type LastKnown keeps (fleet PRD AP-1); null: a made-up one. */
    private String fcPhone;
    /** The drone this PC connected to last, VIRTUAL ones too (the fleet's "flown here"; fcPhone is for what is kept). */
    private volatile String flownName;
    private final JLabel phoneValue = statValue();
    private final JLabel phoneAppValue = statValue();
    private final JLabel phoneBatteryValue = statValue();
    /** The phone app is older than the one this PC brings: what to do about it. */
    private final WrappingText phoneAppWarning = new WrappingText("", Theme.font(Font.BOLD, 12.5f), Theme.WARN);
    /** Connected to a phone with an older app: UPDATE PHONE APP (phone app pc.32 on: over the link, 1.0.41). */
    private final JButton updatePhoneButton = Theme.secondaryButton("Update drone app");
    /** The remote update asked for: when, and the version; 0 = none. */
    private long remoteUpdateAskedAt, remoteUpdateSentAt;
    /** How the last phone update ended, and until when the card says so (MonoClock ms). */
    private String phoneUpdateSaid = "";
    private long phoneUpdateSaidUntil;
    private String remoteUpdateVersion;
    private FcTelemetry.PhoneUpdate lastPhoneUpdate;
    /** Phone apps from this one on take a remote update. */
    static final String REMOTE_UPDATE_MIN_PHONE = "2.3.0-pc.32";
    private boolean phoneAppWarned;
    private final WrappingText phoneWarning = new WrappingText("", Theme.font(Font.BOLD, 12.5f), Theme.BAD);
    /** Round 10: the LINK card's controller line - what only the old controller card said (ControllerSetupWords.linkLine). */
    private final WrappingText controllerLine = new WrappingText("", Theme.font(Font.BOLD, 12.5f), Theme.BAD);
    /** Tailscale's view of the phone, checked every few seconds; null when not using Tailscale or no address yet. */
    private volatile Tailscale.PhoneState phoneState;
    /** Tailscale's way to the phone ("direct" / "relay fra"), for the link log; "" when unknown. */
    private volatile String phonePath = "";
    private final ScheduledExecutorService phoneWatch =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "phoneWatch");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });
    /** Q-009: Tailscale's ping for a phone silent to PILOT UAV, on the phone check's thread. */
    private final PhoneSilence phoneSilence = new PhoneSilence(Tailscale::pingOnce, phoneWatch, MonoClock::ms);
    private final JTextArea log = new JTextArea();

    private final JComboBox<Joystick.Info> joystickCombo = new JComboBox<>();
    private final JButton calibrateButton = Theme.secondaryButton("Calibrate");
    // the controller's status lines, beside its name in the card's top row (1.0.39, the pilot): folded, the card is that one row
    // the controller card's status lines: selectable and copyable (1.0.51, the pilot)
    private final CopyableText calibrationLabel = new CopyableText(" ", Theme.font(Font.BOLD, 11f), Theme.MUTED, Theme.PANEL);
    private final CopyableText rcStateLabel = new CopyableText(" ", Theme.headingFont(11f), Theme.MUTED, Theme.PANEL);
    private final CopyableText fcStateLabel = new CopyableText(" ", Theme.headingFont(11f), Theme.MUTED, Theme.PANEL);
    private final GimbalView leftGimbal = new GimbalView("Throttle / Yaw", "YAW", "THR");
    private final GimbalView rightGimbal = new GimbalView("Pitch / Roll", "ROLL", "PIT");
    private final ChannelBars channelBars = new ChannelBars();
    /** The sticks and channel bars; hidden when the controller panel is minimized, so the video gets the room. */
    private JComponent gimbalPanel;
    /** The channel bars as they scroll (F-090): away while the card folds. */
    private JComponent channelList;
    private final JButton minimizeButton = textButton("MINIMIZE", "Hide sticks and channels");
    private static final String MINIMIZED_KEY = "controllerMinimized";
    static final String UPSIDE_DOWN_KEY = CameraTurn.KEY;

    /**
     * A made-up drone (DEMO, the tour, the virtual fleet) leaves no flights, recordings or last places (1.0.71) -
     * unless the test bench asks for them, which has nothing but made-up drones to test the saving with.
     */
    static boolean savesNothing(Names.Entry e) {
        // 2026-11-26 Q-99 demo: nor while DEMO runs - its drones save, so PREVIOUS FLIGHTS, the debrief and LAST KNOWN
        // can be shown; DemoSaves notes all of it and END DEMO deletes exactly that
        return e != null && e.isVirtual() && !Boolean.getBoolean("draupne.bench.madeUpSaves") && !DemoSaves.saves(e.name());
    }

    /**
     * 2026-11-26 Q-99 demo: whether a link to this drone counts in this PC's "possibly flying" flag (PossiblyFlying:
     * map tiles slowed, clips, previews and downloads held, alerts quiet while one may fly). DEMO's made-up drones don't
     * - nothing real is in the air. The SITL lab's and the virtual fleet program's count as before (their tests check
     * it), and so does everything while the lab runs beside DEMO.
     */
    static boolean countsAsFlying(Names.Entry target, boolean demoRunning, boolean labRunning) {
        return !(demoRunning && !labRunning && target != null && target.isVirtual());
    }

    /**
     * 2026-12-01 (F-246): what a link tells this PC's "possibly flying" flag; null: it is not attached. A link made to
     * watch (WATCH, a spectator's) flies nothing here: attached, the watched drone's ARMED held this PC after STOP
     * WATCHING as if a drone of its own was lost armed (SLOWED, IT'S DOWN - RESUME, 10 min). A pilot's link that turns
     * spectator (another PC flies that phone) keeps the last word of its own flight controller - nothing when it never
     * flew here, the lost-drone window as before when it did: the watched drone's words never count. A link that flies
     * is read as before.
     */
    static java.util.function.Supplier<PossiblyFlying.Word> flyingWord(ControlLink link) {
        if (link.isWatchOnly()) return null;
        java.util.concurrent.atomic.AtomicReference<PossiblyFlying.Word> own = new java.util.concurrent.atomic.AtomicReference<>(PossiblyFlying.Word.NOTHING);
        return () -> {
            if (link.isSpectator()) return own.get();
            PossiblyFlying.Word w = PossiblyFlying.of(link.getTelemetry().getStatus());
            if (link.isSpectator()) return own.get(); // turned spectator meanwhile: that word may be the watched drone's
            own.set(w);
            return w;
        };
    }

    /** 2026-11-26 Q-99 demo: the SITL lab runs (its lock, its BTR link, or its switch here). */
    private boolean labRunning() {
        return de.droiddrone.pc.SitlLabLock.livePid() > 0
                || de.droiddrone.pc.fleet.LabBtrLink.labAlive(System.currentTimeMillis()) || sitlLab.running();
    }

    /** 2026-11-26 Q-99 demo: the folders DEMO's flights write in (a DEMO ledger's path elsewhere is never deleted). */
    private static List<Path> demoRoots() {
        List<Path> out = new ArrayList<>();
        try {
            out.add(FlightTrack.defaultDir());
        } catch (IOException ignored) {
            // no Tracks folder: no track there
        }
        try {
            out.add(AppPaths.videosDir());
        } catch (IOException ignored) {
            // no Videos folder: no recording there
        }
        out.add(AppPaths.dataDir().resolve("logs"));
        return out;
    }

    /** 2026-11-26 Q-99 demo: this connection's DemoSaves when it is to a DEMO drone (its files noted), else null. */
    private DemoSaves liveDemo;

    public static void open(PcConfig config, Path configFile, JoystickService service) {
        Theme.install();
        boolean firstStart = !Files.exists(configFile); // nothing has saved settings yet
        MainWindow window = new MainWindow(config, configFile, service);
        // all in the glass pane's own coordinates, where the animation paints: FlatLaf's glass pane starts under the
        // title bar (30 px below the layered pane), and measured in the layered pane every piece landed that much too low
        BootReveal.onOpen(window, () -> window.videoView.getParent() == null ? null
                : SwingUtilities.convertRectangle(window.videoView.getParent(), window.videoView.getBounds(), window.getRootPane().getGlassPane()),
                () -> window.boundsInPane(window.linkCard, window.logCard),       // the D's bars grow into the LINK and LOG cards
                // its diagonals: one into the controller card, the other into the MAP card (1.0.52), or both into the
                // controller card while the map is popped out
                () -> window.mapCard != null && window.mapCard.isVisible() && window.boundsInPane(window.mapCard) != null
                        ? window.boundsInPane(window.controllerCard, window.mapCard) : window.boundsInPane(window.controllerCard));
        window.setVisible(true);
        SwingUtilities.invokeLater(window::reportLastUpdate);
        if (firstStart) {
            // the very first start only: walk through the whole setup; after that it opens from SETUP
            window.save(Map.of(SetupWizard.OFFERED_KEY, "true"));
            SwingUtilities.invokeLater(() -> SetupWizard.choose(window)); // round 6 (I): ROVER or DRONE first
        } else if (!"true".equalsIgnoreCase(config.getString(Tour.OFFERED_KEY))) {
            // a PC set up before there was a tour (an update brought it): offered once, after the boot animation;
            // a PC still in its first-time setup gets the offer when that finishes
            if ("true".equalsIgnoreCase(config.getString(SetupWizard.DONE_KEY))) {
                Timer later = new Timer(500, e -> {
                    if (BootReveal.isShowingOn(window)) return; // not over the animation: again in half a second
                    ((Timer) e.getSource()).stop();
                    if (window.isShowing()) Tour.offer(window);
                });
                later.setInitialDelay(1000);
                later.start();
            } else {
                window.save(Map.of(Tour.OFFERED_KEY, "true"));
            }
        } else {
            // the tour was had before an update brought new parts: a tour of just those, offered once, after the boot animation
            List<String> fresh = Tour.unseen(config);
            if (!fresh.isEmpty() && "true".equalsIgnoreCase(config.getString(SetupWizard.DONE_KEY))) {
                Timer later = new Timer(500, e -> {
                    if (BootReveal.isShowingOn(window)) return;
                    ((Timer) e.getSource()).stop();
                    if (window.isShowing()) Tour.offerNew(window, fresh);
                });
                later.setInitialDelay(1000);
                later.start();
            }
        }
    }

    private void startNetwork() {
        networkTimer.start();
        phoneWatch.scheduleWithFixedDelay(this::checkPhone, 1, 5, TimeUnit.SECONDS);
        nameService.onChange(() -> SwingUtilities.invokeLater(this::updatePhoneList)); // the PHONE list follows the network
        nameService.start();
        if (stanagEnabled()) setStanag(true); // 1.0.65: every drone's stream from the start, not from the next connection
        // at once on opening, then every 15 minutes; its own thread, so a slow GitHub never holds up the phone check
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "updateCheck");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        }).scheduleWithFixedDelay(this::checkForUpdate, 0, 15 * 60, TimeUnit.SECONDS); // a release made while the app runs shows within a quarter of an hour
    }

    private MainWindow(PcConfig config, Path configFile, JoystickService service) {
        super("DRAUPNE Link " + AppInfo.version());
        // a test build's mark after the title (the installer's test script looks for the line above as it stands)
        String mark = titleMark(System.getProperty(TITLE_MARK_KEY));
        if (!mark.isEmpty()) setTitle(getTitle() + mark);
        setIconImages(AppIcon.images());
        this.config = config;
        cameraTurn = new CameraTurn(config, this::save);
        cameraTurn.addListener((phone, on) -> {
            // turned elsewhere (a tile, an overwatch card): the main picture too when it is that phone's
            boolean watching = connection != null ? connection.getLink().isSpectator() : ROLE_SPECTATOR.equals(roleCombo.getSelectedItem());
            if (!watching && phone.equalsIgnoreCase(config.getString(Names.PHONE_NAME_KEY)) && videoView.isUpsideDown() != on) {
                videoView.setUpsideDown(on);
            }
        });
        tourHost = new TourHost(config, new TourHooks());
        detection = new DetectionController(config, cameraView, this::save, this::logLine);
        // the detection areas over the video (1.0.58): the chosen drone's, saved and sent as they change
        areaLayer = new DetectionAreaLayer(videoView, () -> detection.areasFor(config.getString(Names.PHONE_NAME_KEY)),
                a -> {
                    detection.setAreas(a, connection);
                    logLine("Motion detection: " + a + ".");
                    videoView.repaint();
                });
        videoView.setAreaLayer(areaLayer);
        areaLayer.setShown(detection.levelFor(config.getString(Names.PHONE_NAME_KEY)) > 0);
        videoMark = new VideoMark(videoView, new MarkHost(), System::currentTimeMillis);
        videoView.setMarkLayer(videoMark);
        stillSaver = new StillSaver(StillSaver.Source.of(videoView, () -> video, this::osdData), AppPaths::videosDir, videoMark::say,
                this::logLine, SwingUtilities::invokeLater);
        this.configFile = configFile;
        this.service = service;
        service.setInputListener(idleSwitches()); // 2026-12-01 (Q-85): the radio's fleet switches with no drone connected
        cameraView.configure(config);
        cameraOnMap = !"false".equalsIgnoreCase(config.getString(CameraView.SHOW_KEY));
        names = new Names(config, this::save);
        cameraTurn.setVirtualTest(n -> {
            Names.Entry e = names.get(n);
            return e != null && e.isVirtual();
        });
        nameService =new NameService(config, names, Tailscale::status, config.getPort(), true, this::save, this::logLine);
        nameService.setSleepHandler(this::onSleepCheck);
        snapshots = new de.droiddrone.pc.SnapshotStore(config::getKey, names);
        nameService.setSnapshots(snapshots); // the link port while no link holds it (2026-11-25)
        FleetManager fleet = new FleetManager(config.getKey(), config.getPort(), config.getString(FLEET_QUEUE_KEY), this::save, this::logLine);
        fleets = new FleetController(fleet, config, names, nameService, overwatch, power, standbyPhones, outOfAction, new FleetHost());
        fleet.setOnTaken(fleets::taken);
        fleet.setAreas(detection::areasFor); // 2026-11-25 (test day, AG-POWER): a FLEET overwatch takes the drone's areas
        nameService.setFleet(fleet, fleets::hello);
        stanagStreams = new StanagController(config, new StanagHost(), SwingUtilities::invokeLater);
        nameService.setStanag(stanagStreams::announced); // the other PCs hear where this one streams to (a clash is warned of)
        nameService.setOverwatchSink(overwatch::offer); // the link port while no link holds it (1.0.47)
        mirror = new MirrorController(new MirrorHooks()); // 1.0.56: spectators see this PC's own view
        nameService.setMirrorHost(mirror.start());
        startOverwatch();
        power.load(config.getString(ASLEEP_KEY));
        outOfAction.putAll(parseOutOfAction(config.getString(CRASHED_KEY_BEFORE))); // marks from 1.0.70 and before
        outOfAction.putAll(parseOutOfAction(config.getString(OUT_OF_ACTION_KEY)));
        fleets.setLastKnown(lastKnown);
        loadKeptFlights();
        recoverFlights();
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (!confirmEndWhileArmed("Close DRAUPNE Link")) return;
                shutdown();
            }
        });

        JPanel root = new JPanel(new BorderLayout(14, 14));
        root.setBackground(Theme.BG);
        root.setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));
        setContentPane(root);
        root.add(buildHeader(), BorderLayout.NORTH);
        linkColumn = buildLinkColumn();
        root.add(linkColumn, BorderLayout.WEST);
        root.add(buildRightColumn(), BorderLayout.CENTER);

        reloadSettings();
        logLine("DRAUPNE Link " + AppInfo.version() + ". Phone app: DRAUPNE Flight " + ApkShare.VERSION
                + " (protocol " + SettingsCommon.versionCompatibleCode + "). Settings: " + shortPath(configFile));
        if (System.getProperty("jpackage.app-path") != null && !SelfUpdate.runsInstalled() && SelfUpdate.installedApp() != null) {
            // 1.0.64: a copy from Downloads (or a zip) beside the installed one - which one is open, said
            logLine("This copy runs from " + AppInfo.runningFrom() + ". The installed one: " + SelfUpdate.installedApp() + " (desktop shortcut).");
        }

        videoView.setOsdSource(this::osdData);
        videoView.setOsdLayout(OsdLayout.load(config::getString));
        alertSound.setEnabled(!"false".equalsIgnoreCase(config.getString(AlertSound.KEY)));
        alertSound.setRingEnabled(!"false".equalsIgnoreCase(config.getString(AlertSound.RING_KEY))); // 1.0.64: its own setting
        // 1.0.71 (the pilot: "automatic with the switch set to on by default"): on unless switched off
        recordVideo = !"false".equalsIgnoreCase(config.getString(RECORD_KEY));
        hardwareDecode = !"false".equalsIgnoreCase(config.getString(HW_DECODE_KEY)); // on unless turned off (1.0.50)
        advanced = "true".equalsIgnoreCase(config.getString(ADVANCED_KEY));
        developer = developerOn(advanced, config.getString(DEVELOPER_KEY)); // round 4
        refreshDeveloperButton();
        videoView.setOsdEnabled(!"false".equalsIgnoreCase(config.getString(OSD_KEY)));
        videoView.setUpsideDown(upsideDownFor(config.getString(Names.PHONE_NAME_KEY))); // the chosen phone's (1.0.41)
        setAudioMuted(mutedFor(config.getString(Names.PHONE_NAME_KEY)), false); // the chosen phone's (1.0.45)
        mapSource = TileSource.parse(config.getString(MAP_SOURCE_KEY));
        coordinateFormat = Coordinates.Format.parse(config.getString(COORDINATES_KEY));
        preferPhone = "phone".equalsIgnoreCase(config.getString(GPS_SOURCE_KEY));
        try {
            pins = new Pins(Pins.defaultFile());
        } catch (IOException e) {
            pins = new Pins(null);
        }
        try {
            graphics = new MapGraphics(MapGraphics.defaultFile());
        } catch (IOException e) {
            graphics = new MapGraphics(null);
        }
        if (pins.brokenMovedTo() != null) logLine("pins.txt had bad lines: moved to " + pins.brokenMovedTo().getFileName() + ".");
        if (pins.notRead() != null) logLine("PINS NOT READ (" + pins.notRead() + "): none shown, pins.txt left as it is. Restart to try again.");
        pins.onProblem(this::logLine);
        graphics.onProblem(this::logLine);
        if (graphics.brokenMovedTo() != null) logLine("graphics.kml unreadable: moved to " + graphics.brokenMovedTo().getFileName() + "; map starts without graphics.");
        miniMap.setPins(pins);
        miniMap.setOnHoverDrone(this::hoverDrone); // the drone's small picture while the mouse rests on its sign (2026-11-24)
        miniMap.setOnMenu(this::hoverMenu); // 2026-11-26 (Q-90): it moves off the right-click menu
        miniMap.setFlyHere(() -> fleetWatchOnly() ? null : flownArduName(), (lat, lon) -> mapWindow().routes().flyHereAuto(lat, lon));
        miniMap.setGuided(guidedHost); // GUIDED POINT HERE / GUIDED HEIGHT on the right-click, its marker (2026-11-24)
        roverAuto.setMap(() -> mapWindowIfOpen() != null ? mapWindowIfOpen().map() : miniMap); // rover round 2: road paths
        miniMap.setCoordinateFormat(() -> coordinateFormat);
        miniMap.setGraphics(graphics);
        miniMap.setSource(mapSource);
        miniMap.setOnSourceChosen(this::setMapSource); // the minimap's right-click choice is saved and shared too
        miniMap.setTracksShown(MapWindow.tracksShown(config.getString(MapWindow.TRACKS_KEY))); // FLIGHT TRACKS (MAP TOOLS > DRAW)
        miniMap.setPathsShown(MapWindow.pathsShown(config.getString(MapWindow.PATHS_KEY))); // FLIGHT PATHS (2026-11-26)
        // bound on the video view, not the window, so the keys also work while it is in the full-screen window
        bindKey(KeyEvent.VK_F3, this::toggleMapWindow);
        bindKey(KeyEvent.VK_F2, () -> {
            videoView.setOsdEnabled(!videoView.isOsdEnabled());
            save(Map.of(OSD_KEY, Boolean.toString(videoView.isOsdEnabled())));
        });
        bindKey(KeyEvent.VK_F11, this::toggleFullScreen);
        // M: the live sound on / off (1.0.45) - a plain letter, so not while a text field takes the typing
        bindKey(KeyEvent.VK_M, () -> {
            if (!(KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() instanceof JTextComponent) && !roverChosen()) toggleMute(); // a rover: no microphone
        });
        // P: MARK, S: STILL - plain letters as M
        bindKey(KeyEvent.VK_P, () -> {
            if (!(KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() instanceof JTextComponent)) videoMark.toggle();
        });
        bindKey(KeyEvent.VK_S, () -> {
            if (!(KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() instanceof JTextComponent)) stillSaver.save();
        });
        bindKey(KeyEvent.VK_ESCAPE, () -> {
            if (videoMark.isArmed()) videoMark.disarm();
            else if (latencyMeter != null) setLatencyTest(false);
            else exitFullScreen();
        });
        new Timer(33, e -> refresh()).start();
        startNetwork();
        // up to 1.0.51 at least 1100x760: more than a 1080p screen at 150 % has (1.0.52, the pilot's cut-off window)
        ScreenFit.least(this, 960, 560);
        // where it was last time (screen, size, maximized); the first time maximized, the size below is what un-maximizing gives
        if (!mainBounds.restore(config.getString(MAIN_BOUNDS_KEY))) {
            ScreenFit.apply(this, 960, 560, 1280, 820);
            setLocationRelativeTo(null);
            setExtendedState(JFrame.MAXIMIZED_BOTH);
        } else if ((getExtendedState() & JFrame.MAXIMIZED_BOTH) == 0) {
            ScreenFit.clampToScreen(this); // kept from a bigger screen or a higher scaling
        }
        saveMainBounds.setRepeats(false);
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentMoved(ComponentEvent e) {
                saveMainBounds.restart();
            }

            @Override
            public void componentResized(ComponentEvent e) {
                saveMainBounds.restart();
            }
        });
        addWindowStateListener(e -> saveMainBounds.restart());
    }

    // ---------------------------------------------------------------- layout

    /** SETUP's menu: the first-time setup, or each part of it on its own. */
    private JPopupMenu setupMenu() {
        JPopupMenu menu = TacticalCombo.menu();
        menu.setBackground(Theme.PANEL_2);
        menu.setBorder(BorderFactory.createLineBorder(Theme.ACCENT, 1));
        addMenuItem(menu, "First-time setup", SetupWizard.menuLine(SetupWizard.finishedOnce(config)), () -> SetupWizard.choose(this)); // round 6 (I)
        // round 4 (I, the pilot): one entry - ROVER or DRONE, a drone then ARDUPILOT or BETAFLIGHT, each into its own guide;
        // controller calibration is CALIBRATE under the video, the rover's keys are in ROVER > DRIVING (round 6)
        addMenuItem(menu, "Set up a new vehicle", "Rover or drone (ArduPilot or Betaflight), step by step", () -> VehicleSetupChooser.open(this,
                () -> RoverSetupPages.open(this), () -> ArduSetupPages.open(this), () -> DroneSetup.openNewDrone(this)));
        addMenuItem(menu, "Set up the controller", "Choose it, see it, calibrate it for a rover or a drone", this::openControllerSetup); // round 10
        if (advanced) { // TOOLS > Advanced; phone and drone setup are in "Set up a new drone" (1.0.52)
            addMenuItem(menu, "PC setup", "Tailscale, firewall, radio, Windows", () -> PcSetupWizard.open(this));
        }
        menu.addSeparator();
        addMenuItem(menu, "Tour", "Buttons and map, one by one", () -> Tour.start(this));
        return menu;
    }

    /** A menu in the header's style. */
    private static JPopupMenu styledMenu() {
        JPopupMenu menu = TacticalCombo.menu();
        menu.setBackground(Theme.PANEL_2);
        menu.setBorder(BorderFactory.createLineBorder(Theme.ACCENT, 1));
        return menu;
    }

    /** VIDEO: the picture, its recording, where it is shown. */
    private JPopupMenu videoMenu() {
        JPopupMenu menu = styledMenu();
        ControlLink.VideoMode videoMode = ControlLink.VideoMode.parse(config.getString(ControlLink.VIDEO_MODE_KEY));
        // every picture AUTO can switch to is a button of its own too (1.0.39, the pilot), and it takes at once
        String sharp = config.getSharpWidth() + "x" + config.getSharpHeight() + ", up to " + config.getSharpBitrateLimitMbps() + " Mbit/s";
        String normal = config.getCameraWidth() + "x" + config.getCameraHeight() + ", up to " + config.getBitrateLimitMbps() + " Mbit/s";
        // a short line (the long one made the menu half the screen wide, the pilot); what each one is, in the tooltip
        MenuRows.ChoiceRow videoRow = new MenuRows.ChoiceRow("Video", "AUTO picks by the link",
                new String[]{"AUTO", "SHARP", "NORMAL", "ROBUST", "SURVIVAL"}, videoMode.ordinal(), i -> {
                    ControlLink.VideoMode m = ControlLink.VideoMode.values()[i];
                    save(Map.of(ControlLink.VIDEO_MODE_KEY, m.name().toLowerCase(Locale.ROOT)));
                    Connection c = connection;
                    if (c != null) c.getLink().setVideoMode(m);
                    String when = c == null ? " Next connection." : "";
                    logLine(switch (m) {
                        case AUTO -> "Video: AUTO - SHARP after 20 s calm at top bitrate; ROBUST, then SURVIVAL, when the link is weak.";
                        case SHARP -> "Video: always SHARP - " + sharp + ".";
                        case NORMAL -> "Video: always NORMAL - " + normal + ".";
                        case ROBUST -> "Video: always ROBUST - 640x360, up to 1 Mbit/s, key frames twice.";
                        case SURVIVAL -> "Video: always SURVIVAL - 480x270, 15 fps, up to 250 kbit/s.";
                    } + when);
                });
        videoRow.setToolTipText("<html>AUTO picks by the link.<br>SHARP " + sharp + "<br>NORMAL " + normal
                + "<br>ROBUST 640x360, up to 1 Mbit/s, key frames twice<br>SURVIVAL 480x270, 15 fps, up to 250 kbit/s<br>Takes effect at once.</html>");
        menu.add(videoRow);
        menu.add(new MenuRows.SwitchRow("Camera upside down", "Turns the picture 180&deg;",
                videoView.isUpsideDown(), this::setUpsideDown));
        MenuRows.ChoiceRow motionRow = new MenuRows.ChoiceRow("Motion detection", "Disarmed: what moves, boxed",
                DetectionController.DETECTION_LEVELS, detection.levelFor(config.getString(Names.PHONE_NAME_KEY)), level -> {
                    detection.set(level, connection);
                    areaLayer.setShown(level > 0);
                });
        motionRow.setToolTipText("<html>Disarmed: the drone boxes what moves in the picture"
                + "<br>(people, cars, animals, birds - not swaying trees; lights at night).<br>"
                + "HIGH also finds camouflage, but may box leaves in gusts: box them LOW or OFF with the areas button by the video.<br>"
                + "Direction on the map. Per drone; needs drone app 2.3.0-pc.35 (HIGH, areas: pc.46).</html>");
        if (advanced) menu.add(motionRow); // TOOLS > Advanced
        // Detection areas: a button beside the video now (2026-11-10, the pilot: "Remove it from the settings")
        if (advanced) menu.add(new MenuRows.SwitchRow("Camera view on the map", "What the camera sees, on the maps",
                cameraOnMap, on -> {
                    cameraOnMap = on;
                    save(Map.of(CameraView.SHOW_KEY, Boolean.toString(on)));
                    refreshMap();
                }));
        menu.add(new MenuRows.SwitchRow("Record video", "Every armed flight, to Videos",
                recordVideo, on -> {
                    recordVideo = on;
                    save(Map.of(RECORD_KEY, Boolean.toString(on)));
                    VideoPipeline v = video;
                    if (v == null) {
                        logLine(on ? "Recording from the next connection." : "Recording off.");
                    } else if (on) {
                        startRecording(v);
                    } else {
                        v.stopRecording();
                        logLine("Recording stopped.");
                    }
                }));
        if (!advanced) return menu; // the rest: TOOLS > Advanced (POP OUT VIDEO and FULL SCREEN are on the video card)
        menu.add(new MenuRows.SwitchRow("OSD", "The HUD over the video (F2)", videoView.isOsdEnabled(), on -> {
            videoView.setOsdEnabled(on);
            save(Map.of(OSD_KEY, Boolean.toString(on)));
        }));
        menu.add(new MenuRows.WindowRow("OSD layout", "Choose and place its elements",
                () -> OsdSettingsDialog.open(this, this)));
        return menu; // POP OUT VIDEO and FULL SCREEN are buttons on the video card, always in sight
    }

    /** LINK: how the connection behaves. */
    private JPopupMenu linkMenu() {
        JPopupMenu menu = styledMenu();
        menu.add(new MenuRows.SwitchRow("Warning sounds", "A beep when the sticks stop reaching it",
                alertSound.isEnabled(), on -> {
                    alertSound.setEnabled(on);
                    save(Map.of(AlertSound.KEY, Boolean.toString(on)));
                }));
        // 1.0.64: the overwatch ring's own switch - Warning sounds off silenced overwatch alerts too
        menu.add(new MenuRows.SwitchRow("Overwatch ring", "Rings when overwatch sees motion",
                alertSound.isRingEnabled(), on -> {
                    alertSound.setRingEnabled(on);
                    save(Map.of(AlertSound.RING_KEY, Boolean.toString(on)));
                }));
        menu.add(new MenuRows.SwitchRow("Allow spectators", "Other PCs watch through this PC",
                Connection.spectatorsAllowed(config), on -> {
                    save(Map.of(Connection.ALLOW_SPECTATORS_KEY, Boolean.toString(on)));
                    Connection c = connection;
                    if (c != null) c.getLink().setSpectatorsAllowed(on);
                    logLine(on ? "Spectators allowed: other PCs can watch through this one."
                            : "Spectators off.");
                }));
        menu.add(new MenuRows.WindowRow("Name map", "Every drone, rover and PC, the port and key",
                this::openNameMap));
        if (!advanced) return menu; // STANAG 4609: TOOLS > Advanced
        menu.addSeparator();
        menu.add(new MenuRows.SwitchRow("STANAG 4609 streams", "One per drone, for ATAK, QGIS, VLC. On a weak link it can delay the sticks",
                stanagEnabled(), on -> {
                    save(Map.of(StanagDialog.ENABLED_KEY, Boolean.toString(on)));
                    setStanag(on);
                    if (!on) logLine("STANAG 4609 streams off.");
                }));
        menu.add(new MenuRows.WindowRow("STANAG 4609 settings", "Address, ports, mission, camera angles",
                this::openStanagSettings));
        return menu;
    }

    /** TOOLS: where the position comes from, tests, and what this is (FIND DRONE is on the map, the motor test in Drone setup). */
    /** Reserves called while asleep: their check-ins are answered "wake" until they are heard awake (G3, LaunchWake). */
    private final LaunchWake launchWake = new LaunchWake();

    /** TOOLS > SITL lab (dev builds only). */
    private final SitlLabSwitch sitlLab = new SitlLabSwitch(line -> SwingUtilities.invokeLater(() -> logLine(line)));

    private JPopupMenu toolsMenu() {
        JPopupMenu menu = styledMenu();
        if (!roverChosen()) menu.add(new MenuRows.ChoiceRow("Position from", "The drone's GPS or its device's", // round 4 (N): a rover's own GPS only
                new String[]{"DRONE", "DEVICE"}, preferPhone ? 1 : 0, i -> {
                    preferPhone = i == 1;
                    save(Map.of(GPS_SOURCE_KEY, preferPhone ? "phone" : "drone"));
                    if (mapWindow != null) mapWindow.setPreferPhone(preferPhone);
                }));
        menu.addSeparator();
        menu.add(new MenuRows.SwitchRow("Latency test", "Measures the real video delay",
                latencyMeter != null, this::setLatencyTest));
        if (advanced) menu.add(new MenuRows.WindowRow("Reset setup", "Settings back to a fresh install", () -> ResetSetup.ask(this)));
        menu.addSeparator();
        menu.add(new MenuRows.SwitchRow("Advanced", "Shows the settings few pilots need",
                advanced, on -> {
                    advanced = on;
                    if (!on && developer) setDeveloper(false); // round 4: the developer menu needs Advanced
                    save(Map.of(ADVANCED_KEY, Boolean.toString(on)));
                    logLine(on ? "Advanced settings shown."
                            : "Advanced settings hidden; their values stay.");
                }));
        if (advanced) menu.add(new MenuRows.SwitchRow("Developer menu", "Demos, labs and tests in DEVELOPER", developer, this::setDeveloper));
        menu.addSeparator();
        JLabel about = Theme.label("PC " + AppInfo.version() + "   /   DRONE APP " + ApkShare.VERSION,
                Theme.headingFont(11f), Theme.MUTED);
        about.setBorder(BorderFactory.createEmptyBorder(6, 14, 8, 14));
        menu.add(about);
        return menu;
    }

    /**
     * Round 4: DEVELOPER - the demos, the labs and the tests (the pilot's list: Fleet demo, Demo, SITL lab, BTR scenario,
     * Virtual fleet, RC check, hardware video decoding), out of SETUP, VIDEO and TOOLS.
     */
    private JPopupMenu developerMenu() {
        JPopupMenu menu = styledMenu();
        // fleet PRD TO-5: the tour's ArduPilot and fleet steps on their own
        addMenuItem(menu, "Fleet demo", "ArduPilot drones, routes, groups, reserves: virtual", () -> Tour.fleetDemo(this));
        // DEMO mode (2026-11-10, the pilot; it takes the Overwatch demo's place): everything virtual up, nothing in the way
        // 2026-11-26 (Q-99 flyable demo): the wedge to fly is part of it - SETUP > Wedge demo went, one entry for both
        if (demo == null) addMenuItem(menu, "Demo mode", "Every virtual drone and scene up, and a wedge to fly", this::startDemo);
        else addMenuItem(menu, "End demo", "Every demo drone and what it left gone", this::endDemo);
        menu.addSeparator();
        menu.add(new MenuRows.WindowRow("Virtual fleet", "Virtual drones, no hardware needed", this::openVirtualFleet));
        // the SITL lab (2026-11-24, the pilot): only in a build run from the source tree, which has the lab's script
        if (SitlLabSwitch.available()) menu.add(new MenuRows.SwitchRow("SITL lab", "6 SITL drones, each with an emulated drone app",
                sitlLab.running(), on -> sitlLab.set(on)));
        // the lab's BTR scenario (2026-11-25, the pilot: it replaces the tour's BTR crash while the lab runs)
        if (SitlLabSwitch.available()) menu.add(new MenuRows.WindowRow("BTR scenario", "The lab's BTR: overwatch, reserves, crash",
                () -> LabBtrScenario.open(this)));
        menu.addSeparator();
        menu.add(new MenuRows.WindowRow("RC check", RcCheckDialog.MENU_LINE, () -> RcCheckDialog.open(this)));
        menu.add(new MenuRows.SwitchRow("Hardware video decoding", "GPU, from the next connection",
                hardwareDecode, on -> {
                    hardwareDecode = on;
                    save(Map.of(HW_DECODE_KEY, Boolean.toString(on)));
                    logLine(on ? "Hardware decoding from the next connection (software if the GPU can't)."
                            : "Software decoding from the next connection.");
                }));
        return menu;
    }

    /** Round 4: TOOLS > Developer menu on or off (on only while Advanced is): kept, and DEVELOPER shown or hidden. */
    private void setDeveloper(boolean on) {
        developer = on && advanced;
        save(Map.of(DEVELOPER_KEY, Boolean.toString(developer)));
        logLine(developer ? "Developer menu shown." : "Developer menu hidden.");
        refreshDeveloperButton();
    }

    /** The setting as read: on only when it says true and Advanced is on (round 4). */
    static boolean developerOn(boolean advanced, String setting) {
        return advanced && "true".equalsIgnoreCase(setting);
    }

    /** DEVELOPER is shown while its setting is on - and while a demo or the SITL lab runs, so either can be ended. */
    static boolean developerShown(boolean developer, boolean demoRunning, boolean labRunning) {
        return developer || demoRunning || labRunning;
    }

    private void refreshDeveloperButton() {
        boolean shown = developerShown(developer, demo != null, sitlLab.running());
        if (developerButton.isVisible() == shown) return;
        developerButton.setVisible(shown);
        headerMenu.revalidate();
        headerMenu.repaint();
    }

    JComponent tourDeveloperButton() {
        return developerButton;
    }

    /**
     * TOOLS > Virtual fleet (Advanced, 1.0.50): starts the fleet program as a process of its own - the installed exe
     * with "fleet", or from source this same Java with this classpath. Closing its window ends it; this window finds
     * its drones at the next scan. Once only: a fleet already announcing itself is left as it is.
     */
    private void openVirtualFleet() {
        if (!VirtualFleet.announced().isEmpty()) {
            logLine("Virtual fleet already runs: its drones are in the DEVICE list as VIRTUAL.");
            return;
        }
        List<String> command = appCommand();
        command.add("fleet");
        try {
            de.droiddrone.pc.Outside.start(new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD));
            logLine("Virtual fleet starting: its drones appear in the DEVICE list as VIRTUAL.");
        } catch (IOException e) {
            logLine("Virtual fleet couldn't start: " + e.getMessage());
        }
    }

    /** This app again: the installed exe, or from source this same Java with this classpath; its arguments go after. */
    private static List<String> appCommand() {
        return de.droiddrone.pc.AppPaths.appCommand();
    }

    /**
     * TOOLS > Advanced > Reset setup (1.0.52): this PC's settings file goes (the name map, the calibration, the tour's
     * and the setup's state, queued fleet modes - all in it); flights, videos, clips, pins, drawings and saved maps
     * stay. The app closes and starts again as a fresh install would: the setup guide, then the tour. The new one
     * waits for this one to have gone (its ports, its settings writes).
     */
    void resetSetupAndRestart() {
        shutdown(() -> {
            try {
                Files.deleteIfExists(configFile);
                List<String> command = appCommand();
                command.addAll(List.of("gui", "--after", Long.toString(ProcessHandle.current().pid())));
                de.droiddrone.pc.Outside.start(new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD));
                AppLog.drain(500);
            } catch (IOException e) {
                System.err.println("Reset setup: " + e.getMessage());
            }
        });
    }

    private JMenuItem addMenuItem(JPopupMenu menu, String title, String detail, Runnable open) {
        JMenuItem item = new JMenuItem(MenuRows.html(title, detail));
        item.setFont(Theme.font(Font.PLAIN, 13.5f));
        item.setForeground(Theme.TEXT);
        item.setBackground(Theme.PANEL_2);
        item.setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));
        item.addActionListener(e -> open.run());
        menu.add(item);
        return item;
    }

    /**
     * The button opens its menu right-aligned under it, so it stays inside the window. A click on the button while
     * its menu is open closes the menu first (any click outside a menu does), and then reached the button and opened
     * it again: a second click must just close it.
     */
    private static void dropdown(JButton button, Supplier<JPopupMenu> menus) {
        long[] menuClosedAt = {0};
        button.addActionListener(e -> {
            if (System.currentTimeMillis() - menuClosedAt[0] < 250) return;
            JPopupMenu menu = menus.get();
            menu.addPopupMenuListener(new PopupMenuListener() {
                @Override
                public void popupMenuWillBecomeVisible(PopupMenuEvent ev) {
                }

                @Override
                public void popupMenuWillBecomeInvisible(PopupMenuEvent ev) {
                    menuClosedAt[0] = System.currentTimeMillis();
                }

                @Override
                public void popupMenuCanceled(PopupMenuEvent ev) {
                }
            });
            TacticalCombo.show(menu, button, button.getWidth() - menu.getPreferredSize().width, button.getHeight() + 4);
        });
    }

    private JComponent buildHeader() {
        JPanel header = new JPanel(new BorderLayout());
        headerPanel = header;
        header.setOpaque(false);
        JPanel titles = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        titles.setOpaque(false);
        titles.add(Theme.label("DRAUPNE", Theme.headingFont(22f), Theme.TEXT));
        titles.add(Theme.label("LINK", Theme.headingFont(22f), Theme.ACCENT));
        demoBadge.setOpaque(true);
        demoBadge.setBackground(Theme.WARN);
        demoBadge.setBorder(BorderFactory.createEmptyBorder(3, 10, 3, 10));
        demoBadge.setToolTipText("DEMO mode: virtual drones. DEVELOPER > End demo");
        demoBadge.setVisible(false);
        titles.add(demoBadge);
        header.add(titles, BorderLayout.WEST);
        statePill.setOpaque(true);
        statePill.setFont(Theme.headingFont(12f));
        statePill.setBorder(BorderFactory.createEmptyBorder(6, 16, 6, 16));
        setPill("OFFLINE", Theme.PANEL_2, Theme.MUTED);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        right.setOpaque(false);
        menuButton.setToolTipText("Setup, video, link and tools");
        setupButton.setToolTipText("Setup: first-time, PC, drone");
        dropdown(setupButton, this::setupMenu);
        videoButton.setToolTipText("Video mode, upside down, recording, OSD");
        dropdown(videoButton, this::videoMenu);
        linkButton.setToolTipText("Warning sounds, spectators, name map");
        dropdown(linkButton, this::linkMenu);
        toolsButton.setToolTipText("GPS source, tests, versions");
        dropdown(toolsButton, this::toolsMenu);
        developerButton.setToolTipText("Demos, labs and tests (TOOLS > Developer menu)"); // round 4
        dropdown(developerButton, this::developerMenu);
        developerButton.setVisible(developerShown(developer, demo != null, false));
        roverMenu = new RoverMenu(() -> roverDriving, roverAuto, config::getString, this::save, () -> config.getString(Names.PHONE_NAME_KEY), // round 6 (I)
                this::openControllerSetup, () -> { headerMenu.revalidate(); headerMenu.repaint(); }); // round 10: CALIBRATION... opens SETUP > Set up the controller
        dropdown(roverMenu.button(), roverMenu::menu);
        updateButton.setVisible(false);
        updateButton.addActionListener(e -> startUpdate());
        popOutButton.addActionListener(e -> togglePopOut());
        // the first added sits nearest MENU: TOOLS, then the rest, SETUP at the far left
        for (JButton b : new JButton[]{developerButton, roverMenu.button(), toolsButton, linkButton, videoButton, setupButton}) headerMenu.addItem(b);
        headerMenu.finishNow();
        right.add(headerMenu);
        // UPDATE next to MENU, outside the slide-out: an update must stay in sight with the menu folded
        right.add(updateButton);
        right.add(Box.createHorizontalStrut(8));
        right.add(statePill);
        header.add(right, BorderLayout.EAST);
        return header;
    }

    /**
     * The link column (1.0.50, the pilot: "it does not show the minimap, but instead has a bunch of empty space"): the
     * LINK card, the MAP card (minimap and POP OUT MAP, a card of its own since 1.0.52) every pixel left over, the log
     * under them (LinkCardLayout.Column); popped out, the MAP card goes and the log takes the room. (Up to 1.0.49 the minimap's height
     * was worked out from the card's preferred size, which a wrapped warning overstated: the minimap went, and the card
     * stood centred in the space it had kept.)
     */
    private static final int MINI_PREFERRED = 90;

    private JPanel buildLinkColumn() {
        JPanel column = new JPanel();
        column.setOpaque(false);

        JPanel link = Theme.card(null);
        linkCard = link;
        // the card's rows scroll when the column is too short for them (a small screen, a warning, the sleep row); the
        // minimap takes what is left over and POP OUT MAP always sits at the bottom (1.0.52, the pilot: "the pop out map
        // button is gone when not connected", the card's top cut off)
        JPanel rows = new LinkCardLayout.Rows(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridwidth = 2;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        c.insets = new Insets(0, 0, 6, 0);
        rows.add(linkTitle, c); // PILOT MODE, OBSERVER MODE or SPECTATOR MODE (1.0.56, the pilot)
        connectedNameLabel.setToolTipText("The device this PC is connected to");
        rows.add(folded(connectedNameLabel, 0), c);
        JPanel fields = new JPanel(new GridBagLayout());
        fields.setOpaque(false);
        fields.add(phoneLabel, c);
        TacticalCombo.install(phoneCombo);
        // a fixed width: the list's items change as the name service hears answers (the first about a second after the
        // start, during the boot animation), and a width that followed them moved the LINK card - and with it the
        // animation's targets - up and down
        phoneCombo.setPrototypeDisplayValue("MobileWhiskey   seen 59 min ago");
        phoneCombo.setToolTipText("The device to connect to: every drone with DRAUPNE Flight open, and every rover, on Tailscale");
        phoneCombo.addActionListener(e -> {
            if (!fillingPhones) choosePhone();
        });
        fields.add(phoneCombo, c);
        // OBSERVATION: the drones are picked in a list of their own (up to six), in place of the one phone
        chooseDronesButton.setToolTipText("Up to six idle drones to observe");
        chooseDronesButton.addActionListener(e -> pickDrones());
        chooseDronesButton.setVisible(false);
        fields.add(chooseDronesButton, c);
        // 1.0.50 (the pilot): no hint line under the PHONE list - it said what the list says (phoneHint is kept, unshown)
        c.gridwidth = 2;
        c.gridy = GridBagConstraints.RELATIVE;
        c.insets = new Insets(10, 0, 6, 0); // the gap the hint line left
        fields.add(Theme.label("CONNECT AS", Theme.headingFont(11f), Theme.MUTED), c);
        c.insets = new Insets(0, 0, 6, 0);
        roleCombo.setSelectedItem(savedRole());
        roleCombo.setToolTipText(ROLE_TIP);
        javax.swing.ListCellRenderer<? super String> roleBase = roleCombo.getRenderer();
        roleCombo.setRenderer((list, value, index, selected, focus) -> roleBase.getListCellRendererComponent(list, roleShown(value), index, selected, focus));
        TacticalCombo.install(roleCombo);
        roleCombo.addActionListener(e -> {
            boolean watch = ROLE_SPECTATOR.equals(roleCombo.getSelectedItem());
            boolean observe = observerRole();
            save(Map.of(Connection.CONNECT_AS_KEY, observe ? CONNECT_AS_OBSERVATION : watch ? "spectator" : "pilot"));
            refreshConnectText();
            refreshLinkTitle();
            updatePhoneList(); // phones to fly, PCs to watch, or the drones to observe
        });
        refreshLinkTitle();
        fields.add(roleCombo, c);
        c.insets = new Insets(0, 0, 0, 0);
        rows.add(fields, c);
        linkFields = fields;
        c.insets = new Insets(4, 0, 14, 0);
        connectButton.addActionListener(e -> {
            if (observation != null) stopObservation();
            else if (connection == null && observerRole()) startObservation();
            else if (connection == null && alertingChosen() != null) overwatchConnect(alertingChosen()); // as the alert's CONNECT (1.0.56)
            else if (connection == null && asleepChosen() != null) wakeAsleep(); // back at its next check
            else if (connection == null) connect();
            // round 5 (the pilot): a rover - no pop-up; an armed one is disarmed first (up to 3 s), then standby, then the end
            else if (roverConnected(connection)) { // 3 Dec: also a rover whose link is down (no drone question)
                roverDisconnect();
            } else if (confirmEndWhileArmed("Standby mode")) disconnectToStandby();
            refreshConnectText();
        });
        connectButton.setFocusable(false); // SPACE on a focused DISCONNECT must never end a flight
        rows.add(connectButton, c);
        c.insets = new Insets(0, 0, 0, 0); // the gaps go in the folds: a folded one leaves none (up to 1.0.51 each kept 14 px)
        rows.add(folded(controllerLine, 0), c); // round 10: NO CONTROLLER, NOT CALIBRATED ... (the controller card is gone)
        rows.add(folded(powerPanel(), 0), c);
        // the link dropped while the drone was armed: one click opens FIND DRONE and copies the MGRS to send on
        lostDroneButton.setBackground(Theme.BAD);
        // 1.0.64: the tooltip says what a press does first - it ends the link
        lostDroneButton.setToolTipText("Ends the link and marks it OUT OF ACTION. Last position in FIND DRONE, MGRS copied");
        lostDroneButton.addActionListener(e -> lostDrone());
        rows.add(folded(lostDroneButton, 14), c);
        // 1.0.50: a drone lost armed holds this PC's downloads, previews and clips for 10 min - the pilot who knows it
        // is down ends that here (never while a link here says armed)
        itsDownButton.setToolTipText("Drone lost armed: downloads slowed for 10 min. Press once it is down");
        itsDownButton.addActionListener(e -> itsDownResume(this));
        rows.add(folded(itsDownButton, 14), c);
        rows.add(folded(itsDownLine, 6), c);

        // what matters in flight stays; the rest folds away with the fields
        // 1.0.51 (the pilot): no ping, telemetry packets or RC frames here - the link log keeps them
        JPanel stats = new JPanel(new GridLayout(2, 2, 8, 6));
        stats.setOpaque(false);
        linkRowNames[0] = addStatNamed(stats, PHONE_ROWS[0], phoneBatteryValue);
        addStat(stats, "FLIGHT CONTROLLER", fcValue);
        c.insets = new Insets(14, 0, 0, 0);
        rows.add(stats, c);
        JPanel details = new JPanel(new GridLayout(2, 2, 8, 6));
        details.setOpaque(false);
        details.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        linkRowNames[1] = addStatNamed(details, PHONE_ROWS[1], phoneValue);
        linkRowNames[2] = addStatNamed(details, PHONE_ROWS[2], phoneAppValue);
        c.insets = new Insets(0, 0, 0, 0);
        rows.add(details, c);
        // the minimap and the way to the map window, always: connected or not, nothing folds away for it
        miniMap.setPreferredSize(new Dimension(300, MINI_PREFERRED)); // and every pixel the card has over
        miniMap.setMinimumSize(new Dimension(100, 40));
        miniMap.setToolTipText("Wheel zooms; right-click adds a pin");
        JButton popMap = Theme.primaryButton("Pop out map");
        popMapButton = popMap;
        popMap.setToolTipText("The map in its own window (F3)");
        popMap.addActionListener(e -> toggleMapWindow());
        c.insets = new Insets(0, 0, 0, 0); // the gaps go in the folds, so a folded one leaves none
        rows.add(folded(phoneWarning, 8), c);
        rows.add(folded(phoneAppWarning, 8), c);
        updatePhoneButton.setToolTipText("The drone installs the new app itself. Disarmed only; the link drops briefly");
        updatePhoneButton.setFocusable(false);
        updatePhoneButton.addActionListener(e -> askRemoteUpdate());
        rows.add(folded(updatePhoneButton, 6), c);
        JScrollPane rowsScroll = new JScrollPane(rows, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER) {
            @Override
            public boolean isValidateRoot() {
                return false; // a fold opening in the rows lays the whole card out again, not just the scroll pane
            }
        };
        rowsScroll.setBorder(BorderFactory.createEmptyBorder());
        rowsScroll.setOpaque(false);
        rowsScroll.getViewport().setOpaque(false);
        rowsScroll.getVerticalScrollBar().setUnitIncrement(16);
        link.setLayout(new BorderLayout());
        link.add(rowsScroll, BorderLayout.CENTER);
        column.add(link);
        // the minimap in a card of its own (1.0.52, the pilot): POP OUT MAP takes the whole card away
        JPanel map = Theme.card(new LinkCardLayout(miniMap, popMap));
        map.add(miniMap);
        map.add(popMap);
        mapCard = map;
        column.add(map);

        JPanel logCard = Theme.card(new BorderLayout(0, 8));
        JPanel logTitle = new JPanel(new BorderLayout());
        logTitle.setOpaque(false);
        logTitle.add(Theme.sectionTitle("Log"), BorderLayout.WEST);
        logTitle.add(copyLogButton(), BorderLayout.EAST);
        logCard.add(logTitle, BorderLayout.NORTH);
        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(true);
        log.setFont(Theme.monoFont(Font.PLAIN, 12.5f)); // the app's mono (2026-11-24: the generic one was a serif Courier, hard to read)
        log.setBackground(Theme.PANEL);
        log.setForeground(Theme.TEXT);
        JScrollPane scroll = new JScrollPane(log);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        logCard.add(scroll, BorderLayout.CENTER);
        column.add(logCard);
        column.setLayout(new LinkCardLayout.Column(link, map, logCard)); // its width and the log's height follow the window
        this.logCard = logCard; // the boot animation grows a piece of the mark into it
        return column;
    }

    /**
     * 1.0.50 (the pilot: "animation between all button and box transitions"): the LINK card's parts that come and go
     * slide open and shut (Fold) instead of jumping. folded() wraps one, its gap above inside the fold; show() and
     * shown() stand in for setVisible() and isVisible().
     */
    private final Map<JComponent, Fold> folds = new HashMap<>();

    private Fold folded(JComponent c, int gapAbove) {
        JComponent content = c;
        if (gapAbove > 0) {
            JPanel gap = new JPanel(new BorderLayout());
            gap.setOpaque(false);
            gap.setBorder(BorderFactory.createEmptyBorder(gapAbove, 0, 0, 0));
            gap.add(c, BorderLayout.CENTER);
            content = gap;
        }
        Fold f = new Fold(content, false);
        folds.put(c, f);
        return f;
    }

    private void show(JComponent c, boolean on) {
        Fold f = folds.get(c);
        if (f == null) c.setVisible(on);
        else f.setShown(on, true);
    }

    private boolean shown(JComponent c) {
        Fold f = folds.get(c);
        return f == null ? c.isVisible() : f.isShown();
    }

    /** A small "COPY" next to the log's title: the whole log to the clipboard, e.g. to send it to someone. */
    private JComponent copyLogButton() {
        JButton copy = textButton("COPY", "Copy the log");
        Timer reset = new Timer(1500, e -> copy.setText("COPY"));
        reset.setRepeats(false);
        // F-114: a busy clipboard is tried again and said; Q-73: through the door (ClipboardCopy -> Outside.copy)
        copy.addActionListener(e -> ClipboardCopy.copy(log.getText(), copy, null, () -> {
            copy.setText("COPIED");
            reset.restart();
        }, null));
        return copy;
    }

    static final String BEEPER_TIP = "BEEPER: hold to make the drone beep, to find it. Disarmed only, 10 s max";
    /**
     * F-177: BEEPER on an ArduPilot drone - greyed, this its tooltip. 2026-12-01 (Q-81): only until ArduPilot's Drone setup
     * has put its Lost Copter Sound on an AUX (was "BEEPER off: ArduPilot ignores it - Betaflight only").
     */
    static final String BEEPER_ARDUPILOT = RcSession.ARDU_BEEPER_NOT_SET_UP;
    /** 2026-12-01 (Q-81): an ArduPilot drone's BEEPER is its AUX in the stick frames - none go while the phone rests. */
    static final String BEEPER_ARDU_RESTING = "BEEPER: wake the drone - ArduPilot beeps only with sticks live.";

    /**
     * F-177 (2026-11-26): why BEEPER is greyed for this flight controller, or null: it may beep. BEEPER is AUX14 up -
     * Betaflight's BEEPER mode; on a resting phone, Betaflight's lost-receiver beep (the phone holds back idle sticks an
     * ArduPilot drone never gets). ArduPilot has no BEEPER mode, and AUX14 is its RC18, past its 16 channels.
     * 2026-12-01 (Q-81, the pilot: "switch"): ArduPilot's Drone setup puts its Lost Copter Sound switch (RCx_OPTION 30)
     * on a free AUX and BEEPER moves that AUX (RcSession.setArduBeeper) - greyed only while that isn't set up or can't be.
     * @param arduOff the session's word for an ArduPilot drone ({@link #arduBeeperOff}): null - it beeps
     */
    static String beeperWhyNot(FcInfo fc, String arduOff) {
        return arduPilot(fc) ? arduOff : null;
    }

    /** 2026-12-01 (Q-81): the flight controller says it is ArduPilot. */
    static boolean arduPilot(FcInfo fc) {
        return fc != null && fc.getFcVariant() == FcInfo.FC_VARIANT_ARDUPILOT;
    }

    /** 2026-12-01 (Q-81): the saved AUX of an ArduPilot drone's Lost Copter Sound (RcSession.ARDU_BEEPER_KEY); 0: none or not a number. */
    static int arduBeeperAux(String saved) {
        try {
            return saved == null || saved.isBlank() ? 0 : Integer.parseInt(saved.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 2026-12-01 (Q-81): why an ArduPilot drone's BEEPER does nothing with this session (none yet: not set up). */
    static String arduBeeperOff(RcSession s) {
        return s == null ? BEEPER_ARDUPILOT : s.arduBeeperOff();
    }

    /**
     * F-177: BEEPER greyed for an ArduPilot drone, its tooltip saying why; back as it was for any other. 2026-12-01
     * (Q-81): an ArduPilot drone set up for it beeps - its tooltip then follows the drone (it was set once, at CONNECT,
     * before the flight controller was known).
     */
    private void refreshBeeper() {
        Connection c = connection;
        RcSession s = session;
        String off = c == null ? null : beeperWhyNot(c.getLink().getFcInfo(), arduBeeperOff(s));
        if (off != null) {
            if (beeperButton.isEnabled()) beeperButton.setEnabled(false); // lets go of a press too (the button's model)
            if (!off.equals(beeperButton.getToolTipText())) beeperButton.setToolTipText(off);
        } else {
            if (!beeperButton.isEnabled()) beeperButton.setEnabled(true);
            String tip = s == null || s.beeperOff() == null ? BEEPER_TIP : s.beeperOff();
            if (!tip.equals(beeperButton.getToolTipText())) beeperButton.setToolTipText(tip);
        }
    }

    /** The log line for a BEEPER press: it beeps, or why not. */
    static String beeperPressedText(RcSession s) {
        if (s.beeperOff() != null) return s.beeperOff() + ".";
        if (!s.isRcEnabled()) return "BEEPER: no sticks sent now - can't beep.";
        // 2026-12-01 (Q-81): the AUX it moves on this drone - an ArduPilot drone's Lost Copter Sound, or AUX14
        return "BEEPER held (AUX" + (s.beeperAux() > 0 ? s.beeperAux() : ModeSwitch.BEEPER_AUX)
                + "): beeps while DISARMED, " + RcSession.BEEPER_MAX_MS / 1000 + " s max.";
    }

    /** BEEPER let go (the window lost focus): the button's press and the session's both. */
    private void releaseBeeper() {
        RcSession s = session;
        boolean held = s != null && s.isBeeperHeld();
        ButtonModel m = beeperButton.getModel();
        if (m.isPressed() || m.isArmed()) {
            m.setArmed(false);
            m.setPressed(false);
        }
        if (s != null) s.setBeeper(false);
        if (held) logLine("BEEPER released: window lost focus.");
    }

    private static JLabel statValue() {
        JLabel label = Theme.label("-", Theme.font(Font.BOLD, 13f), Theme.TEXT);
        label.setHorizontalAlignment(SwingConstants.RIGHT);
        return label;
    }

    private void bindKey(int key, Runnable action) {
        videoView.registerKeyboardAction(e -> action.run(), KeyStroke.getKeyStroke(key, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
    }

    /** As addStat; the name's label kept (rover work: a rover's rows are named for it). */
    private static JLabel addStatNamed(JPanel panel, String name, JLabel value) {
        JLabel label = Theme.label(name, Theme.headingFont(11f), Theme.MUTED);
        panel.add(label);
        panel.add(value);
        return label;
    }

    private static void addStat(JPanel panel, String name, JLabel value) {
        panel.add(Theme.label(name, Theme.headingFont(11f), Theme.MUTED));
        panel.add(value);
    }

    private JComponent buildRightColumn() {
        JPanel column = new JPanel(new BorderLayout(0, 14));
        column.setOpaque(false);

        JPanel video = new JPanel(new BorderLayout());
        video.setBackground(Color.BLACK);
        video.add(videoView, BorderLayout.CENTER);
        videoHolder = video;
        // a narrow strip at the right edge of the picture with two small drawn buttons, one under the other: in
        // sight (the tour points at them, and they sit where the eye goes for window controls), the video keeps the room
        JPanel videoBar = new JPanel();
        videoBar.setLayout(new BoxLayout(videoBar, BoxLayout.Y_AXIS));
        videoBar.setBackground(Color.BLACK);
        videoBar.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        popOutButton.setToolTipText("Pop out video into its own window; again to put it back");
        fullScreenButton.setToolTipText("Full screen (F11); Esc or double-click ends it");
        fullScreenButton.addActionListener(e -> toggleFullScreen());
        for (JButton b : new JButton[]{popOutButton, fullScreenButton}) b.setAlignmentX(CENTER_ALIGNMENT);
        videoBar.add(popOutButton);
        videoBar.add(Box.createVerticalStrut(4));
        videoBar.add(fullScreenButton);
        videoBar.add(Box.createVerticalStrut(4));
        // the only way a drone on the phone beeps (Drone setup silences the rest): AUX14 up while held (1.0.49; was
        // AUX12), Betaflight's BEEPER mode there beeps the buzzer and, disarmed, the motors - to find the drone in grass
        beeperButton.setToolTipText(BEEPER_TIP);
        beeperButton.setAlignmentX(CENTER_ALIGNMENT);
        beeperButton.getModel().addChangeListener(e -> {
            boolean held = beeperButton.getModel().isPressed() && beeperButton.getModel().isArmed();
            RcSession s = session;
            // 1.0.71 (the pilot: it beeps when "beeper is pressed", in standby too): no stick frames go while the phone
            // rests, so BEEPER asks the phone itself (phone app pc.54) - it lets Betaflight miss its receiver that long
            Connection linked = connection;
            // F-177: an ArduPilot drone without its BEEPER set up is greyed (refreshBeeper); a press before that is said, not sent
            String arduOff = held && linked != null ? beeperWhyNot(linked.getLink().getFcInfo(), arduBeeperOff(s)) : null;
            if (arduOff != null) {
                logLine(arduOff + ".");
                return;
            }
            // 2026-12-01 (Q-81): an ArduPilot drone beeps by its AUX in the stick frames - the phone's own beep while it
            // rests is Betaflight's (its lost receiver), so none while the sticks are paused
            if (held && linked != null && arduPilot(linked.getLink().getFcInfo()) && sticksPaused()) {
                logLine(BEEPER_ARDU_RESTING);
                return;
            }
            if (linked != null && !linked.getLink().isSpectator() && sticksPaused() && held != beepAsked) {
                beepAsked = held;
                boolean sent = linked.getLink().sendBeep(held ? (int) (RcSession.BEEPER_MAX_MS / 1000) : 0);
                if (held) logLine(sent ? "BEEPER: the resting drone beeps, " + RcSession.BEEPER_MAX_MS / 1000 + " s max."
                        : "BEEPER: needs drone app pc." + de.droiddrone.common.FleetProtocol.OUT_OF_ACTION_PC_BUILD + " while the drone rests.");
                return;
            }
            if (s == null || s.isBeeperHeld() == held) return;
            s.setBeeper(held);
            if (held) logLine(beeperPressedText(s));
        });
        // a dialog opening (or the pilot clicking elsewhere) while BEEPER is held never sees the release: let go
        addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowLostFocus(WindowEvent e) {
                releaseBeeper();
            }
        });
        videoBar.add(beeperButton);
        videoBar.add(Box.createVerticalStrut(4));
        // the phone's microphone, heard here while the drone is disarmed (1.0.45)
        muteButton.setAlignmentX(CENTER_ALIGNMENT);
        muteButton.addActionListener(e -> toggleMute());
        muteButton.setToolTipText(muteTip(null));
        videoBar.add(muteButton);
        videoBar.add(Box.createVerticalStrut(4));
        // detection areas: on, a drag on the picture draws a box with its own sensitivity; right-click one to change it
        areasButton.setAlignmentX(CENTER_ALIGNMENT);
        areasButton.setToolTipText("<html>Detection areas: boxes on the picture with their own sensitivity.<br>"
                + "On: drag to draw one, right-click one to change or delete it. Again: done.</html>");
        areasButton.addActionListener(e -> {
            videoMark.disarm(); // one cross-cursor mode at a time
            areaLayer.setEditing(!areaLayer.isEditing());
            areasButton.setSelected(areaLayer.isEditing());
        });
        videoBar.add(areasButton);
        videoBar.add(Box.createVerticalStrut(4));
        // MARK: the next click on the picture is a pin on the map; STILL: the picture saved beside the recordings
        markButton.setAlignmentX(CENTER_ALIGNMENT);
        markButton.setToolTipText("Mark (P): the next click on the picture drops a pin; Esc ends it");
        markButton.addActionListener(e -> videoMark.toggle());
        videoBar.add(markButton);
        videoBar.add(Box.createVerticalStrut(4));
        stillButton.setAlignmentX(CENTER_ALIGNMENT);
        stillButton.setToolTipText("Still (S): the picture as PNG files, with and without the OSD");
        stillButton.addActionListener(e -> stillSaver.save());
        videoBar.add(stillButton);
        videoBar.add(Box.createVerticalStrut(8));
        arduModes.setAlignmentX(CENTER_ALIGNMENT);
        videoBar.add(arduModes); // shown only while an ArduPilot drone is connected
        videoBar.add(Box.createVerticalGlue());
        video.add(videoBar, BorderLayout.EAST);
        video.add(roverPanel, BorderLayout.SOUTH); // Rover: shown only while a ground vehicle is connected
        videoView.setToolTipText("Double-click: video only    F11: full screen    F2: OSD    M: sound    P: mark    S: still");
        videoView.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() != 2 || videoMark.claims(e)) return; // not the second half of a click that marked
                if (fullScreen != null) exitFullScreen();
                else if (popOut != null) popOut.setExtendedState(popOut.getExtendedState() ^ JFrame.MAXIMIZED_BOTH);
                else toggleVideoOnly();
            }
        });
        column.add(video, BorderLayout.CENTER);

        JPanel controller = new JPanel(new BorderLayout(18, 12)) {
            @Override
            public Dimension getPreferredSize() {
                Dimension d = super.getPreferredSize();
                if (controllerAnimHeight >= 0) return new Dimension(d.width, controllerAnimHeight);
                // 1.0.71 (the test bench's F-010): in a small window (1366 x 768 at 125 %) the open card took the
                // video's room - the picture a stamp, five of its seven buttons cut off. The video keeps the height
                // of its button column; the sticks get what is left, down to a small pair.
                java.awt.Container column = getParent();
                if (controllerMinimized || column == null || column.getHeight() <= 0) return d;
                int most = column.getHeight() - videoBar.getPreferredSize().height - VIDEO_CARD_EXTRA;
                return d.height <= most ? d : new Dimension(d.width, Math.max(most, d.height - (GIMBALS_HEIGHT - GIMBALS_MIN_HEIGHT)));
            }
        };
        JPanel card = Theme.card(null); // the card look, on a panel that can fold
        controller.setBackground(card.getBackground());
        controller.setBorder(card.getBorder());
        controllerCard = controller;
        JPanel top = new JPanel();
        top.setOpaque(false);
        JPanel topLeft = new JPanel();
        topLeft.setOpaque(false);
        topLeft.setLayout(new BoxLayout(topLeft, BoxLayout.X_AXIS));
        topLeft.add(Theme.sectionTitle("Controller"));
        topLeft.add(Box.createHorizontalStrut(14));
        joystickCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                setText(value instanceof Joystick.Info info ? info.name() : "No controller");
                return this;
            }
        });
        TacticalCombo.install(joystickCombo);
        joystickCombo.addActionListener(e -> onJoystickChosen());
        joystickField.setOpaque(true);
        joystickField.setBackground(Theme.PANEL_2);
        joystickField.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.LINE, 1),
                BorderFactory.createEmptyBorder(0, 10, 0, 10)));
        joystickSlot.setOpaque(false);
        joystickSlot.add(joystickField, "field");
        joystickSlot.add(joystickCombo, "combo");
        joystickSlot.setPreferredSize(new Dimension(320, 32));
        joystickSlot.setMaximumSize(new Dimension(420, 32));
        joystickSlot.setMinimumSize(new Dimension(140, 32)); // a narrow window: the name shortens before a button goes
        topLeft.add(joystickSlot);
        topLeft.add(Box.createHorizontalStrut(10));
        // locked while connected: it shows (stripes, padlock), and a click on it says why, under it (never over the video).
        // No controller: the same kind of notice says so
        ((TacticalButton) calibrateButton).setShowLocked(true);
        // I-010: by the words of the button that ends the link now (STOP before the link is up)
        Map<String, LockedNotice> calibrateLocked = new HashMap<>();
        LockedNotice noController = new LockedNotice(calibrateButton, video, "NO CONTROLLER",
                "Plug the radio in by USB, choose 'USB Joystick (HID)' on it, then CALIBRATE again.");
        calibrateButton.addActionListener(e -> {
            if (hasController()) {
                calibrateAsk(); // round 3 (M): DRONE or ROVER first
                return;
            }
            logLine("CALIBRATE: plug the radio in by USB, choose 'USB Joystick (HID)'.");
            calibrateLocked.values().forEach(LockedNotice::dismiss);
            if (!noController.pop()) calibrateAsk(); // no room for the notice: the choice, then calibrate() says it
        });
        calibrateButton.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (calibrateButton.isEnabled()) return;
                if (roverConnected()) { // round 3: a rover's own calibration while connected - only on a disarmed rover
                    logLine("CALIBRATE: disarm the rover first.");
                    calibrateLocked.computeIfAbsent("rover armed", b -> new LockedNotice(calibrateButton, video, "DISARM FIRST",
                            "The rover is armed (or not heard): disarm it, then CALIBRATE (ROVER).")).pop();
                    return;
                }
                String end = endLinkButton();
                logLine("CALIBRATE locked while connected: " + end + " first.");
                noController.dismiss();
                calibrateLocked.computeIfAbsent(end, b -> new LockedNotice(calibrateButton, video, "CALIBRATE IS LOCKED",
                        "Connected: " + b + " first. No sticks may reach the drone while calibrating.")).pop();
            }
        });
        topLeft.add(calibrateButton); // 1.0.56: RC check moved to TOOLS (the pilot)
        top.add(topLeft);
        JPanel states = new JPanel(new GridLayout(3, 1, 0, 0));
        states.setOpaque(false);
        states.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
        states.add(calibrationLabel);
        states.add(rcStateLabel);
        states.add(fcStateLabel);
        top.add(states);
        minimizeButton.addActionListener(e -> {
            setControllerMinimized(!controllerMinimized, true); // also mid-fold: turns it round
            save(Map.of(MINIMIZED_KEY, Boolean.toString(controllerMinimized)));
        });
        top.add(minimizeButton);
        top.setLayout(new WrapRowLayout(topLeft, states, minimizeButton, 10, 8)); // narrow: the status lines under the buttons
        controller.add(top, BorderLayout.NORTH);

        // F-090: the sticks 440 wide, the channel list beside them; short and narrow, the list keeps the width its rows
        // need and scrolls, the sticks draw small. Folded away together: no gap is left for them
        ControllerSticks sticks = new ControllerSticks(leftGimbal, rightGimbal, channelBars);
        controller.add(sticks, BorderLayout.CENTER);
        gimbalPanel = sticks;
        channelList = sticks.channelList();
        column.add(controller, BorderLayout.SOUTH);
        setControllerMinimized("true".equalsIgnoreCase(config.getString(MINIMIZED_KEY)), false);
        return column;
    }

    /** The stick boxes' height, and the least they are squeezed to in a small window (F-010). */
    private static final int GIMBALS_HEIGHT = ControllerSticks.STICKS_HEIGHT, GIMBALS_MIN_HEIGHT = ControllerSticks.STICKS_MIN_HEIGHT;
    /** What the video card needs besides its button column: its border and the gap to the controller card. */
    private static final int VIDEO_CARD_EXTRA = 44;

    /** Minimized: only the top row stays - the controller's name, its buttons and the status lines; the video grows into the space. */
    /**
     * @param animate fold or unfold over CONTROLLER_ANIM_MS (easing out), the video growing or shrinking with it;
     *                the stick boxes shrink or grow with the card, the channel bars are away meanwhile. The video
     *                is rescaled at each step, so only on the pilot's click, never by itself.
     */
    private void setControllerMinimized(boolean minimized, boolean animate) {
        if (controllerAnim != null) controllerAnim.stop();
        controllerMinimized = minimized;
        int from = controllerCard.getHeight();
        controllerAnimHeight = -1;
        gimbalPanel.setVisible(!minimized);
        channelList.setVisible(!minimized);
        int to = controllerCard.getPreferredSize().height;
        minimizeButton.setText(minimized ? "EXPAND" : "MINIMIZE");
        minimizeButton.setToolTipText(minimized ? "Show sticks and channels" : "Hide sticks and channels");
        if (!animate || !controllerCard.isShowing() || from <= 0 || from == to) {
            controllerCard.revalidate();
            controllerCard.repaint();
            return;
        }
        gimbalPanel.setVisible(true); // the stick boxes shrink with the card; hidden once folded
        channelList.setVisible(false); // squeezed, the bars would run into the status lines under them
        controllerAnimHeight = from;
        long start = System.currentTimeMillis();
        controllerAnim = new Timer(15, e -> {
            float t = Math.min(1f, (System.currentTimeMillis() - start) / (float) CONTROLLER_ANIM_MS);
            float ease = 1 - (1 - t) * (1 - t) * (1 - t);
            controllerAnimHeight = Math.round(from + (to - from) * ease);
            if (t >= 1) {
                ((Timer) e.getSource()).stop();
                controllerAnimHeight = -1;
                gimbalPanel.setVisible(!minimized);
                channelList.setVisible(!minimized);
            }
            controllerCard.revalidate();
            controllerCard.repaint();
        });
        controllerAnim.start();
    }

    /** A small, quiet text button (COPY, MINIMIZE): muted, red on hover. */
    private static JButton textButton(String text, String tooltip) {
        JButton button = new JButton(text);
        button.setFont(Theme.headingFont(11f));
        button.setForeground(Theme.MUTED);
        button.setContentAreaFilled(false);
        button.setBorderPainted(false);
        button.setFocusPainted(false);
        button.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setToolTipText(tooltip);
        button.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                button.setForeground(Theme.ACCENT);
            }

            @Override
            public void mouseExited(MouseEvent e) {
                button.setForeground(Theme.MUTED);
            }
        });
        return button;
    }

    // ---------------------------------------------------------------- behaviour

    /**
     * The PHONE list (as a spectator: the PILOT PC list) from the name map, online first, the saved choice selected;
     * a first device seen is taken as the choice. Called as the name service hears answers.
     */
    private void updatePhoneList() {
        showIntervalFor(false); // F-043: the chosen drone OUT OF ACTION, or no longer: CHECK EVERY says its own
        boolean observe = observerRole();
        phoneCombo.setVisible(!observe);
        chooseDronesButton.setVisible(observe);
        if (observe) {
            showObserveChoice();
            return;
        }
        boolean watch = ROLE_SPECTATOR.equals(roleCombo.getSelectedItem());
        Names.Kind kind = watch ? Names.Kind.PC : Names.Kind.PHONE;
        phoneLabel.setText(watch ? "PILOT PC" : "DEVICE");
        String chosen = config.getString(Names.PHONE_NAME_KEY);
        List<Names.Entry> list = pilotTargets(names, kind);
        if (kind == Names.Kind.PC) list.removeIf(e -> e.name().equalsIgnoreCase(nameService.ownName()));
        // an OUT OF ACTION drone isn't offered (1.0.52, the pilot) - but the chosen one stays, marked, until the pilot
        // picks another (1.0.71, the test bench's F-007: it left the list, which then showed the next drone, while
        // PILOT UAV still meant the marked one - and asked about a drone the list no longer had)
        if (kind == Names.Kind.PHONE) list = offeredPhones(list, outOfAction.keySet(), chosen);
        long now = System.currentTimeMillis();
        int at = -1;
        for (int i = 0; i < list.size(); i++) if (list.get(i).name().equalsIgnoreCase(chosen)) at = i;
        List<String> items = new ArrayList<>();
        for (Names.Entry e : list) {
            Asleep sleeping = e.ip() == null || kind != Names.Kind.PHONE ? null : power.asleep(e.ip());
            items.add(e.name() + (e.isVirtual() ? "  VIRTUAL" : "") + (kind == Names.Kind.PHONE && outOfAction.containsKey(e.name()) ? "   OUT OF ACTION"
                    : sleeping != null ? "   " + sleeping.mode() + " " + power.checkText(sleeping, now)
                    : e.online() ? "   online" : "   seen " + Names.agoText(e.lastSeen(), now)));
        }
        if (list.isEmpty()) items.add(kind == Names.Kind.PHONE ? "No device seen yet" : "No pilot PC seen yet");
        fillingPhones = true;
        try {
            phoneList = list;
            // 1.0.64: only when its lines changed - it was emptied and filled every second while any phone slept
            if (!sameItems(phoneCombo, items)) {
                phoneCombo.removeAllItems();
                for (String item : items) phoneCombo.addItem(item);
            }
            if (phoneCombo.getSelectedIndex() != Math.max(0, at)) phoneCombo.setSelectedIndex(Math.max(0, at));
        } finally {
            fillingPhones = false;
        }
        // 1.0.64: not when the chosen drone is only off the list for being marked CRASHED - the first other phone was
        // chosen and saved without a word, and the next PILOT UAV went to another drone
        boolean chosenCrashed = kind == Names.Kind.PHONE && chosen != null && outOfAction.keySet().stream().anyMatch(chosen::equalsIgnoreCase);
        if (at < 0 && !list.isEmpty() && connection == null && !chosenCrashed) {
            choosePhone(); // the first one seen: taken, so CONNECT just works
            return;
        }
        Names.Entry e = at < 0 ? null : list.get(at);
        Asleep chosenAsleep = e == null || e.ip() == null || kind != Names.Kind.PHONE ? null : power.asleep(e.ip());
        String hint = chosenAsleep != null
                ? e.name() + (chosenAsleep.overwatch() ? " overwatches" : " is in deep sleep") + (chosenAsleep.listening()
                        ? ", listening: PILOT UAV brings it back at once."
                        : ": it checks for this PC in " + PowerController.clock(power.nextCheck(chosenAsleep, now) - now) + ". PILOT UAV brings it back then.")
                : e == null
                ? (kind == Names.Kind.PHONE ? "Open DRAUPNE Flight on the drone, or power the rover, on Tailscale: it shows up here by itself."
                        : "A PC running DRAUPNE Link on your Tailscale network shows up here by itself.")
                : e.isVirtual() ? "VIRTUAL DRONE - the virtual fleet on this PC, not a real drone. " + (e.online() ? e.detail() + "  -  " + e.ip() : "Not running now.")
                : e.online() ? e.detail() + "  -  " + e.ip()
                : e.name() + " was last seen " + Names.agoText(e.lastSeen(), now) + (e.kind() == Names.Kind.ROVER ? ": power the rover."
                        : kind == Names.Kind.PHONE ? ": open DRAUPNE Flight on it." : ".");
        phoneHint.setText(hintHtml(hint));
    }

    /** The line under the PHONE list, wrapping (the chosen device's own device, host and version text is in it). */
    static String hintHtml(String hint) {
        return "<html>" + AsText.html(hint) + "</html>";
    }

    /** Whether the list shows exactly these lines, in this order (then it is left as it is). */
    static boolean sameItems(JComboBox<String> combo, List<String> items) {
        if (combo.getItemCount() != items.size()) return false;
        for (int i = 0; i < items.size(); i++) if (!items.get(i).equals(combo.getItemAt(i))) return false;
        return true;
    }

    /**
     * A phone picked on the map (its sign, or its FLEET row; 2026-11-10, the pilot): not connected, as pilot, it is the
     * PHONE list's choice too; its FLEET row is selected either way.
     */
    void pickedOnMap(String phone) {
        pickedPhone = phone;
        if (mapWindow != null) mapWindow.selectFleet(phone);
        boolean pilot = !observerRole() && !ROLE_SPECTATOR.equals(roleCombo.getSelectedItem()) && observation == null;
        if (connection != null || !pilot || phone == null) return;
        for (int i = 0; i < phoneList.size(); i++) {
            if (!phoneList.get(i).name().equalsIgnoreCase(phone)) continue;
            if (phoneCombo.getSelectedIndex() != i) phoneCombo.setSelectedIndex(i); // chooses it (the list's listener)
            return;
        }
    }

    /** The list's choice: saved by name, its address with it. */
    private void choosePhone() {
        int i = phoneCombo.getSelectedIndex();
        if (i < 0 || i >= phoneList.size()) return;
        Names.Entry e = phoneList.get(i);
        if (mapWindow != null && connectable(e.kind(), false)) mapWindow.selectFleet(e.name()); // FLEET follows (2026-11-10)
        if (!e.name().equalsIgnoreCase(config.getString(Names.PHONE_NAME_KEY)) || !String.valueOf(e.ip()).equals(config.getIp())) {
            save(Map.of(Names.PHONE_NAME_KEY, e.name(), IP_KEY, e.ip() == null ? "" : e.ip()));
            if (connection == null && e.kind() == Names.Kind.PHONE) videoView.setUpsideDown(upsideDownFor(e.name()));
            if (connection == null) setAudioMuted(mutedFor(e.name()), false);
        }
        updatePhoneList();
        refreshConnectText(); // round 3: a rover chosen - CONTROL MODE, CONTROL ROVER
    }

    private void openNameMap() {
        new NameMapDialog(this, names, nameService, config, this::save, this::updatePhoneList).setVisible(true);
    }

    Names names() {
        return names;
    }

    NameService nameService() {
        return nameService;
    }

    /** Shows the saved settings again (the setup wizards change them). */
    void reloadSettings() {
        channelBars.setPurposes(ModeSwitch.purposes(config)); // AUX rows named after Drone setup's switches
        if (connection == null) {
            roleCombo.setSelectedItem(savedRole());
            updatePhoneList();
        }
        rebuildMapper();
    }

    PcConfig config() {
        return config;
    }

    JoystickService service() {
        return service;
    }

    boolean isLinkActive() {
        return connection != null;
    }

    boolean isCalibrated() {
        return calibrated;
    }

    /**
     * The controller card's line while the sticks are not sent, by what they wait for ({@code RcSession.waitingFor}).
     * F-037 (the test bench, 2026-11-19): it said "LOWER THROTTLE TO ENABLE" whatever it was - also with the throttle
     * down and the ARM switch left on, where lowering the throttle does nothing and the switch was not named.
     */
    static String rcOffLine(String waitingFor) {
        String what = waitingFor == null || "THROTTLE DOWN".equals(waitingFor) ? "LOWER THROTTLE TO ENABLE"
                : "ARM SWITCH OFF".equals(waitingFor) ? "ARM SWITCH OFF TO ENABLE"
                : waitingFor; // THROTTLE DOWN, ARM OFF; READING FC; PHONE UPDATING; NO RADIO; MAPPING INCOMPLETE; ARM SWITCH NOT SENT
        return "RC OUTPUT: OFF - " + what;
    }

    private void rebuildMapper() {
        try {
            mapper = config.createMapper();
            mapperError = null;
            calibrated = !config.getAxisCalibrations().isEmpty();
        } catch (IllegalArgumentException e) {
            mapper = null;
            mapperError = e.getMessage();
            calibrated = false;
        }
    }

    private void onJoystickChosen() {
        if (updatingCombo) return;
        Joystick.Info info = (Joystick.Info) joystickCombo.getSelectedItem();
        if (info == null) return;
        chooseJoystick(info);
    }

    /** This controller from now on (the main window's list, or the setup's radio step); remembered by name. */
    void chooseJoystick(Joystick.Info info) {
        service.select(info.id());
        save(Map.of(JOYSTICK_KEY, info.name()));
    }

    /** @return true when a new calibration was saved */
    private boolean hasController() {
        JoystickService.Snapshot snap = service.getSnapshot();
        return snap.selected() != null && snap.state() != null;
    }

    /** Round 3 (M): the rover's calibration window and its lifetime (RoverCalibration). */
    final RoverCalibration roverCalibration = new RoverCalibration();

    /** Round 3 (M): CALIBRATE asks DRONE or ROVER first - DRONE is calibrate() as before, ROVER the rover's own. */
    void calibrateAsk() {
        roverCalibration.choose(this, () -> connection != null, roverDriving, service,
                new de.droiddrone.pc.rover.RoverSettings(config::getString, this::save), () -> calibrate());
    }

    /** Round 10: SETUP > Set up the controller (and ROVER > CALIBRATION...): the controller chosen, seen and calibrated. */
    void openControllerSetup() {
        RoverCalibration.warmAhead(); // its calibrations' 3D models, off the window's thread meanwhile
        ControllerSetupScreen.show(this, controllerSetupHost());
    }

    ControllerSetupScreen.Host controllerSetupHost() {
        return new ControllerSetupScreen.Host() {
            public JoystickService.Snapshot snapshot() {
                return service.getSnapshot();
            }

            public String saved(String key) {
                return config.getString(key);
            }

            public void choose(Map<String, String> store, Joystick.Info select) {
                if (connection != null) return; // locked while connected, as the card's list was
                if (!save(store)) return;
                if (select != null) service.select(select.id());
                logLine("Controller: " + (select == null ? "AUTO" : select.name()) + ("AUTO".equals(store.get(
                        de.droiddrone.pc.rover.RoverDriving.PICK_KEY)) ? " (AUTO: a rover drives with the pad when one is plugged in)" : "") + ".");
            }

            public boolean connected() {
                return connection != null;
            }

            public String endButton() {
                return endLinkButton();
            }

            public boolean roverLinked() {
                return roverConnected();
            }

            public boolean roverDisarmed() {
                return roverCalibrationOffered();
            }

            public String inUseNow() {
                return controllerInUse(service.getSnapshot());
            }

            public boolean mappingValid() {
                return mapper != null;
            }

            public boolean droneCalibrated() {
                return calibrated;
            }

            public short[] channels() {
                return stickChannels(service.getSnapshot());
            }

            public int channelRows() {
                return mapper == null ? 8 : Math.max(4, mapper.getChannelCount());
            }

            public de.droiddrone.pc.setup.ModeSwitch.Purpose[] purposes() {
                return ModeSwitch.purposes(config);
            }

            public void calibrateDrone(Window over) {
                calibrate();
            }

            public void calibrateRover(Window over) {
                if (connection != null && !roverConnected()) return; // a drone's link: locked on the screen
                RoverControlsDialog d = roverCalibration.dialogFor(over, roverConnected() ? roverDriving : null,
                        () -> RoverCalibration.standalone(new de.droiddrone.pc.rover.RoverSettings(config::getString, MainWindow.this::save),
                                service::getSnapshot, () -> connection != null));
                if (d != null) {
                    d.setVisible(true);
                    d.toFront();
                }
            }
        };
    }

    /** Round 10: what drives or flies now, as the old card's name field said it; null: no controller. */
    String controllerInUse(JoystickService.Snapshot snap) {
        de.droiddrone.pc.rover.RoverDriving pd = roverDriving;
        if (pd != null && pd.using() == de.droiddrone.pc.rover.RoverDriving.Use.KEYS) return "Keyboard (KEYS)";
        if (pd != null && pd.using() == de.droiddrone.pc.rover.RoverDriving.Use.PAD && pd.padPresent() && pd.padName() != null) return pd.padName() + " (pad)";
        if (snap.selected() == null && session != null && session.isRcEnabled() && demoKeySticks() != null) return "DEMO KEYS";
        return snap.selected() == null ? null : snap.selected().name();
    }

    /** Round 10: the LINK card's controller line, shown only while it has something to say. */
    private void refreshControllerLine(JoystickService.Snapshot snap) {
        ControllerSetupWords.Line l = ControllerSetupWords.linkLine(controllerLinkState(snap));
        if (l != null) {
            controllerLine.setHtml(l.text());
            if (!l.colour().equals(controllerLine.getForeground())) controllerLine.setForeground(l.colour());
        }
        if (shown(controllerLine) != (l != null)) {
            show(controllerLine, l != null);
            controllerLine.getParent().revalidate();
        }
    }

    /** The facts of that line, as the old card read them (refreshController up to round 10). */
    private ControllerSetupWords.LinkState controllerLinkState(JoystickService.Snapshot snap) {
        de.droiddrone.pc.rover.RoverDriving pd = roverDriving;
        RcSession s = session;
        boolean controller = snap.selected() != null && snap.state() != null || pd != null && pd.padPresent();
        boolean keys = pd != null && s != null && pd.using() == de.droiddrone.pc.rover.RoverDriving.Use.KEYS
                || snap.selected() == null && s != null && s.isRcEnabled() && demoKeySticks() != null;
        Connection c = connection;
        ControlLink l = c == null ? null : c.getLink();
        FcTelemetry.Status fc = l == null ? null : l.getTelemetry().getStatus();
        boolean fresh = fc != null && !l.isFcLost() && MonoClock.ms() - fc.receivedAt() <= 3000 && fc.armedKnown();
        String waiting = s == null || s.isRcEnabled() ? null : s.waitingFor() == null ? "THROTTLE DOWN" : s.waitingFor();
        String blockers = fresh && !fc.blockers().isEmpty()
                ? String.join(" ", fc.blockers().stream().map(FcTelemetry.Blocker::osdName).toList()) : null;
        return new ControllerSetupWords.LinkState(roverChosen(), controller, keys, mapper != null, calibrated, c != null,
                videoView.isOsdEnabled(), waiting, blockers, fresh && s != null && s.isArmSwitchUnknown(), fresh && fc.armed());
    }

    /** The sticks' channels as the old card drew them: what goes out while connected, else the radio through the mapping. */
    short[] stickChannels(JoystickService.Snapshot snap) {
        if (session != null) return session.getLastChannels();
        if (mapper != null && snap.state() != null) return mapper.map(snap.state().axes(), snap.state().buttons());
        return null;
    }

    boolean calibrate() {
        if (connection != null) return false;
        JoystickService.Snapshot snap = service.getSnapshot();
        Window owner = FocusManager.getCurrentManager().getActiveWindow();
        if (snap.selected() == null || snap.state() == null) {
            Dialogs.message(owner == null ? this : owner, "Plug in the radio and choose 'USB Joystick (HID)' on it.",
                    "No controller", JOptionPane.WARNING_MESSAGE);
            return false;
        }
        // the switch steps are named after what Drone setup put on them (ARM, flight modes, GPS rescue)
        // ... and the fleet's DISCARD LEAD and CALL RESERVE buttons always (2026-11-24, the pilot)
        ModeSwitch.Purpose[] purposes = ModeSwitch.calibrationPurposes(config);
        Map<String, String> result = CalibrationDialog.run(owner == null ? this : owner, service, snap.selected(), snap.state(),
                purposes, config.getChannelSpecs(), config.getAxisCalibrations()); // round 4 (M): opens on "Check and save"
        if (result == null) {
            logLine("Calibration cancelled.");
            return false;
        }
        result = new java.util.LinkedHashMap<>(result);
        result.putAll(fleetButtons(purposes, result));
        if (save(result)) {
            save(Map.of(DroneSetup.RADIO_REDO_KEY, "false")); // the switches Drone setup wrote are now the right ones
            rebuildMapper();
            channelBars.setPurposes(ModeSwitch.purposes(config));
            logLine("Calibration saved: " + mappingSummary());
            return true;
        }
        return false;
    }

    /**
     * The fleet's buttons after a calibration: on the radio when the pilot set DISCARD LEAD or CALL RESERVE (its AUX got
     * a control), off when both were skipped. Their AUX numbers stay as saved (5, 6 unless set).
     */
    static Map<String, String> fleetButtons(ModeSwitch.Purpose[] purposes, Map<String, String> result) {
        boolean set = false;
        for (int i = 0; i < purposes.length; i++) {
            ModeSwitch.Purpose p = purposes[i];
            if (p == null || !(p.title().equals("DISCARD LEAD") || p.title().equals("CALL RESERVE"))) continue;
            String spec = result.get(PcConfig.CHANNEL_NAMES[PcConfig.THROTTLE_INDEX + 1 + i]);
            if (spec != null && !spec.isBlank()) set = true;
        }
        return Map.of(de.droiddrone.pc.FleetSwitches.ON_RADIO_KEY, set ? "true" : "false");
    }

    private String mappingSummary() {
        StringBuilder sb = new StringBuilder();
        String[] specs = config.getChannelSpecs();
        for (int i = 0; i < specs.length; i++) {
            if (specs[i] != null) sb.append(PcConfig.CHANNEL_NAMES[i]).append('=').append(specs[i]).append(' ');
        }
        return sb.toString().trim();
    }

    private void connect() {
        if (observation != null) return; // CONNECT on a tile stops the observation first
        if (mapper == null) {
            Dialogs.message(this, "Controller mapping is not usable: " + mapperError + "\nRun Calibrate first.",
                    "Cannot connect", JOptionPane.WARNING_MESSAGE);
            return;
        }
        boolean watch = ROLE_SPECTATOR.equals(roleCombo.getSelectedItem());
        Names.Entry target = names.get(config.getString(Names.PHONE_NAME_KEY));
        if (target == null || !connectable(target.kind(), watch) || target.ip() == null || target.ip().isEmpty()) {
            Dialogs.message(this, watch ? "Pick the pilot PC first (it needs DRAUPNE Link running)."
                    : "Pick the device first (on Tailscale).", "Cannot connect", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (refuseDuplicate(target)) return;
        // 2026-11-26 (Q-99 flyable demo, safety): while DEMO's wedge is up its fleet logic stands on made-up ground - no
        // link to a real drone or pilot PC then (a hand-over comes here too)
        String demoNo = DemoGate.connectRefusal(demoWedgeUp(), target.ip(), watch);
        if (demoNo == null) demoNo = DemoGate.connectRefusal(DemoGate.vehiclesUp(false, demoRoversUp()), target.ip(), watch); // rover work (K)
        if (demoNo != null) {
            logLine(demoNo);
            Dialogs.message(this, demoNo, "Demo", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (!save(Map.of(IP_KEY, target.ip()))) return;
        // 1.0.71 (the pilot: the mark comes off "by hand, asked on connect"): flying a drone marked OUT OF ACTION asks first
        if (!watch && isOutOfAction(target.name())) {
            if (Dialogs.confirm(this, target.name() + " is OUT OF ACTION. Clear the mark and connect?", "Out of action",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
            clearOutOfAction(target.name(), "cleared at connect");
        }
        if (!watch) dropQueuedFor(target.name()); // 1.0.64: PILOT UAV wins over a mode still queued in FLEET
        int port = config.getPort();
        nameService.pause(target.ip()); // the link takes the port on its peer's side, and answers name queries there meanwhile
        boolean wantVideo = !"false".equalsIgnoreCase(config.getString(VIDEO_KEY));
        ControlLink[] linkRef = new ControlLink[1];
        // 1.0.64: the last connection's pipeline ends on its own thread - never two of them on the one view. FL-6: not
        // waited for in a hand-over (the sticks first): its link is closed, nothing more comes to it
        if (!handingOver) awaitVideoClosed(VIDEO_CLOSE_MS);
        videoView.clear(); // and no picture it handed over while ending
        video = wantVideo ? new VideoPipeline(videoView, () -> linkRef[0] == null ? -1 : linkRef[0].getPing()) : null;
        try {
            connection = handingOver ? Connection.openHandOver(config, video) : Connection.open(config, video);
            linkRef[0] = connection.getLink();
            ControlLink flown = connection.getLink();
            // this PC's "possibly flying" flag (1.0.49): every background download waits while this drone may fly
            // kept per drone (1.0.50): a reconnect to it that hears DISARMED ends a lost-drone window at once
            // 2026-11-26 Q-99 demo: not for DEMO's made-up drones (nothing real flies); the lab's and the fleet's as before
            // 2026-12-01 (F-246): never a spectator's link (flyingWord: null) - it flies nothing here
            java.util.function.Supplier<PossiblyFlying.Word> word = flyingWord(flown);
            if (word != null && countsAsFlying(target, demo != null, labRunning()))
                PossiblyFlying.pc().attach(flown, target.name(), word);
            connection.getLink().setNameReply(nameService::replyPacket);
            connection.getLink().setEvents(this::logLine);
            connectedName = target.name() + (target.isVirtual() ? " (VIRTUAL)" : "");
            fcPhone = target.isVirtual() ? null : target.name();
            flownName = target.name();
            startLiveAudio(connection.getLink(), video, target.name());
            if (video != null) video.setHardwareDecode(hardwareDecode);
            if (video != null) video.attach(connection.getLink());
            // 1.0.71: a made-up drone's video is not recorded (the pilot: none of their flights are saved)
            liveRecordings.clear();
            if (video != null) video.setRecordingLabel(savesNothing(target) ? "" : de.droiddrone.pc.flights.FlightRecord.fileLabel(flightLabel(target)));
            if (video != null && recordVideo && !savesNothing(target)) startRecording(video);
            stanagStreams.refreshSoon(); // 1.0.65: this drone's STANAG stream carries its video from now
            videoView.setStatsSource(video == null ? null : video::stats);
        } catch (IOException | RuntimeException e) {
            if (linkRef[0] != null) PossiblyFlying.pc().detach(linkRef[0]);
            connection = null;
            stopLiveAudio();
            nameService.resume();
            VideoPipeline failed = video;
            video = null;
            closeVideo(failed);
            logLine("Connect failed: " + e.getMessage());
            Dialogs.message(this, e.getMessage(), "Cannot connect", JOptionPane.WARNING_MESSAGE);
            return;
        }
        session = new RcSession(connection.getLink(), mapper, msg -> SwingUtilities.invokeLater(() -> logLine(msg)),
                ArmSwitch.parse(config.getString(ArmSwitch.KEY)));
        RcSession s = session;
        if (handingOver) { // F-134: the same radio flies the new lead - its switches go on from where they were
            Boolean rescue = handOverRescue;
            if (rescue != null) s.carryRescueSwitch(rescue);
            if (handOverFlying) s.handedOver(); // from its first frame, not after connect() returns
        }
        s.setFrozenStopMs(config.getRadioFrozenStopS() * 1000L);
        if (!watch) s.setFleetSwitches(de.droiddrone.pc.FleetSwitches.from(config), fleetOps::onSwitch); // fleet E4 / FA4
        // an ArduPilot drone arms only with the throttle at the bottom, as Betaflight (2026-11-24, the pilot)
        int armAux = de.droiddrone.pc.setup.ModeSwitch.parseArmAux(config.getString(de.droiddrone.pc.setup.ModeSwitch.ARM_KEY));
        if (!watch && armAux > 0) {
            ControlLink gated = connection.getLink();
            // PREARM too (2026-11-24, the pilot: "The prearm button does nothing"): set up as Betaflight's, needed before ARM
            int prearmAux = de.droiddrone.pc.setup.ModeSwitch.parsePrearmAux(config.getString(de.droiddrone.pc.setup.ModeSwitch.PREARM_KEY));
            // GPS RESCUE (2026-11-24, the pilot: "GPS rescue button does nothing"): RTL on an ArduPilot drone
            int rescueAux = de.droiddrone.pc.setup.ModeSwitch.parseRescueAux(config.getString(de.droiddrone.pc.setup.ModeSwitch.RESCUE_KEY));
            de.droiddrone.pc.setup.ModeSwitch modeSw = de.droiddrone.pc.setup.ModeSwitch.parse(config.getString(de.droiddrone.pc.setup.ModeSwitch.KEY));
            int modeAux = modeSw != null ? modeSw.aux() : 2;
            s.setModeSwitchIndex(3 + modeAux); // F-114: when the pilot moves it (DISCARD LEAD's new lead on its way out)
            // F-215 (2026-11-26): the switch's mode by command where the channel can't say it - a hold's end, a flick back
            s.setModeCommand(mode -> gated.sendFcCommand(de.droiddrone.common.FcCommand.mode(mode)));
            s.setModeKeptFcMode(() -> { // Q-4 (2026-11-25, AG-LINK): the OSD says MODE KEPT while it differs from the switch's
                de.droiddrone.pc.FcTelemetry t = gated.getTelemetry();
                de.droiddrone.pc.FcTelemetry.Status st = t.getStatus();
                return st != null && MonoClock.ms() - st.receivedAt() < RcSession.FC_ARMED_FRESH_MS ? t.getArduMode() : -1;
            });
            if (rescueAux > 0 && rescueAux != armAux && rescueAux != prearmAux && rescueAux != modeAux)
                // sent once on the switch's flip (2026-11-25, AG-TIDY: F-085's sending again was taken out, the pilot rejected it)
                s.setArduRescue(3 + rescueAux, 3 + modeAux, mode -> gated.sendFcCommand(de.droiddrone.common.FcCommand.mode(mode)));
            s.setArduArmGate(3 + armAux, prearmAux > 0 && prearmAux != armAux ? 3 + prearmAux : -1, () -> {
                de.droiddrone.pc.FcTelemetry.Status st = gated.getTelemetry().getStatus();
                return gated.getTelemetry().fromArduPilot() || st != null && st.isArduPilot();
            });
        }
        // BEEPER only where Drone setup put it, and never on a channel ARM or the radio uses (1.0.49)
        s.setBeeperSetUp("true".equalsIgnoreCase(config.getString(RcSession.BEEPER_KEY)));
        // 2026-12-01 (Q-81): an ArduPilot drone's own - its Lost Copter Sound's AUX, as ArduPilot's Drone setup kept it
        // (after the ARM gate and the mode switch above: never on their channels)
        s.setArduBeeper(arduBeeperAux(config.getString(RcSession.ARDU_BEEPER_KEY)));
        beeperButton.setToolTipText(s.beeperOff() == null ? BEEPER_TIP : s.beeperOff());
        // 2026-12-01 (Q-81): "not set up" is no news for an ArduPilot drone either - only a channel taken is said
        if (!watch && s.beeperOff() != null && !s.beeperOff().equals(RcSession.BEEPER_NOT_SET_UP)
                && !s.beeperOff().equals(RcSession.ARDU_BEEPER_NOT_SET_UP)) logLine(s.beeperOff() + ".");
        connection.getLink().setMaxStickLagMs(config.getMaxStickLagMs());
        if (!watch) {
            connection.getLink().setDetection(detection.levelFor(target.name())); // the drone's own (1.0.46)
            connection.getLink().setDetectionAreas(detection.areasFor(target.name())); // and its areas (1.0.58)
        }
        // STANDBY / DEEP SLEEP: no sticks, and a WAKE starts with the throttle-low rule (not a radio blip's quick resume)
        de.droiddrone.pc.rover.RoverDriving rover = watch ? null : roverDriving(connection.getLink());
        roverDriving = rover;
        if (rover != null) connection.getLink().setRoverStateSink(rover.drive()::onRoverState);
        if (rover != null) rover.settings(new de.droiddrone.pc.rover.RoverSettings(config::getString, this::save)); // Rover: CONTROLS, the pad's feel, tilt
        if (rover != null) rover.name(target.name()); // Rover round 7: its name - its battery cells are kept per rover
        if (rover != null) rover.focusAction(rover.cam()::focus); // Rover round 5 (L): the right-stick click focuses the camera at the picture's centre
        if (rover != null) { VideoPipeline tv = video; rover.trackAction(() -> { de.droiddrone.pc.rover.track.RoverTracking.app().attach(tv, videoView::pictureFlipX, videoView::isUpsideDown); de.droiddrone.pc.rover.track.RoverTracking.of(rover.drive()).toggle(); }); } // Rover round 5 (T): A locks the camera onto the picture's centre / lets go
        ControlLink roverLink = connection.getLink();
        videoView.setRover(roverLink::isGroundVehicle, roverLink::getRoverState); // Rover: its OSD on the video (7)
        videoView.setRoverKindUnknown(() -> roverLink.vehicle() == null); // Rover round 7: no FC kind yet / forgotten after 60 s without link - still a rover's OSD (no mAh/km)
        cameraView.setRover(roverLink::isGroundVehicle, roverLink::getRoverState); // Rover: its camera's view on the map
        // Rover: a settings folder with no ARM switch saved (or another one) still gets the ARM gate on the rover's channel
        roverArmGatePending = !watch && roverArmGateMissing(armAux);
        // A6 (review 2026-12-02): a Rover-named target gets it now, before the first frame can go (again when the kind is known)
        if (roverGateAtConnect(target.name(), armAux, watch)) s.setArduArmGate(ROVER_ARM_INDEX, -1, () -> true);
        service.setInputListener(state -> {
            // Rover: a ground vehicle's pad - its frame (or none) through every rule a radio's goes through; null: as before
            de.droiddrone.pc.rover.RoverDriving.Out pad = rover == null || sticksPaused() ? null
                    : rover.poll(state, service.getSnapshot().selected());
            if (pad != null) {
                if (pad.frame() != null) s.onStandIn(pad.frame()); else s.onInput(null);
                return;
            }
            // 2026-11-26 (Q-99 flyable demo): no radio and a DEMO wedge drone flown - its keys stand in for the sticks
            short[] keys = state == null && !sticksPaused() ? demoKeySticks() : null;
            if (keys != null) s.onStandIn(keys);
            else if (sticksPaused()) s.onPaused(state); else s.onInput(state);
            if (rover != null) rover.drive().radioSticks(s.getLastChannels()); // Rover: GO on the screen wants them at rest
        });
        if (!watch && WindowsTuning.keepAwake(true)) logLine("PC and screen stay awake while connected.");
        power.linkStarted(); // round 5 (N): and nothing sent on this link yet (the last link's ask called a rover too old)
        lastState = null;
        lastStateText = null;
        lastSpectators = 0;
        toldNotFlying = false;
        connection.getLink().setForeignSleepHandler(this::onSleepCheck); // another phone's check-in: sleep on
        connection.getLink().setFleetHello(fleets::hello); // and a fleet mode queued for it goes ahead (1.0.52)
        connection.getLink().setSnapshots(snapshots); // and its camera picture is asked for (2026-11-25)
        connection.getLink().setOverwatchSink(overwatch::offer); // the link holds the link port now (1.0.47)
        connection.getLink().setMirrorHost(mirror.mirrorHost()); // and spectators' mirror asks (1.0.56)
        if (watch && Names.kindOf(target.name()) != Names.Kind.PHONE && target.ip() != null) {
            try { // watching a PC: its own view too - map, fleet, observation (1.0.56)
                mirror.watch(InetAddress.getByName(target.ip()), VirtualFleet.portOf(target.ip(), config.getPort()));
            } catch (IOException e) {
                logLine("Spectator: no mirror - " + e.getMessage());
            }
        }
        power.phoneOverwatching = false;
        // the flight before stays on the map; this one is the live one
        keepFlight(track, liveTrackName);
        liveTrackName = flightName(watch ? null : target.name());
        liveTrackDrone = watch ? null : target.name();
        watchedPhone = null;
        if (!watch) videoView.setUpsideDown(upsideDownFor(target.name())); // the phone's own way up (1.0.41)
        setVirtualShown(!watch && target.isVirtual());
        Asleep sleeping = target.ip() == null ? null : power.asleep(target.ip());
        ControlLink.SleepHello lastCheck = sleeping == null ? null : power.hello(sleeping.ip());
        if (sleeping != null && PowerController.wokenOnThePhone(sleeping, target, lastCheck, saidModeOf(sleeping.ip()), System.currentTimeMillis())) {
            power.clear(sleeping.ip()); // it answers name queries and hasn't checked in for a minute: woken on the phone
            sleeping = null;
        }
        if (!watch && sleeping != null && sleeping.ip().equals(target.ip())) {
            // the phone sleeps: PILOT UAV wakes it - now when it listens all along, else at its next check (1.0.52: no
            // WAKE button, and no connection that keeps quiet)
            power.phoneAsleep = true;
            power.awaitingWake = true;
            power.phoneOverwatching = sleeping.overwatch();
            power.sleepStartAt = MonoClock.ms() - (System.currentTimeMillis() - sleeping.since());
            power.awaitedIp = sleeping.ip(); // its check-in heard before this link counts for the countdown
            power.sentIntervalMin = sleeping.intervalMin();
            if (sleeping.listening()) {
                logLine(sleeping.name() + " is listening: wakes now.");
            } else {
                logLine(sleeping.name() + " wakes at its next check (within " + sleeping.intervalMin() + " min).");
            }
        }
        try {
            linkLog = LinkLog.open(AppPaths.dataDir().resolve("logs"), de.droiddrone.pc.flights.FlightLibrary.keptLinkLog());
            logLine("Link log: " + shortPath(linkLog.file()));
        } catch (IOException e) {
            linkLog = null;
            logLine("No link log: " + e.getMessage());
        }
        if (liveTrack != null) liveTrack.close();
        flightRecord = null;
        lostWhileArmed = false;
        endedByLostDrone = false;
        // 2026-11-26 Q-99 demo: a DEMO drone's flight saves (savesNothing), every file of it noted for END DEMO
        liveDemo = target.isVirtual() ? DemoSaves.current() : null;
        if (liveDemo != null && linkLog != null) liveDemo.note(linkLog.file());
        if (savesNothing(target)) {
            liveTrack = new FlightTrack(null); // 1.0.71: a made-up drone's flight is kept in memory only
            liveVirtual = true;
        } else {
            try {
                liveVirtual = false;
                Path tracks = FlightTrack.defaultDir();
                liveTrack = new FlightTrack(tracks);
                liveTrack.setProblemListener(this::logLine);
                liveTrack.setLabel(de.droiddrone.pc.flights.FlightRecord.fileLabel(flightLabel(target)));
                // the flight's record: on disk now, so a link loss, a closed app or a restarted PC loses nothing
                de.droiddrone.pc.flights.FlightRecord record = de.droiddrone.pc.flights.FlightRecord.start(tracks,
                        isAddress(target.name()) ? "" : target.name(),
                        target.ip(), de.droiddrone.pc.AppInfo.version(), System.currentTimeMillis());
                flightRecord = record;
                de.droiddrone.pc.flights.FlightRecord.live(record);
                liveTrack.setFileListener(record::track);
                if (liveDemo != null) { // 2026-11-26 Q-99 demo: the record names its files; last-position.txt stays the pilot's
                    liveDemo.noteRecord(record);
                    liveTrack.leaveLastPosition();
                }
                if (linkLog != null) record.linkLog(linkLog.file());
                for (Path made : liveRecordings) record.video(made);
            } catch (IOException e) {
                liveTrack = new FlightTrack(null);
                logLine("No track file: " + e.getMessage());
            }
        }
        track = liveTrack; // the flight before is a kept one now (1.0.41)
        pushKept();
        positionFromPhone = null;
        lastArmedAt = 0;
        lostDroneShow.reset();
        modeAsked = ControlLink.POWER_NORMAL;
        linkHistory.clear(); // I-011: the strip is this connection's
        linkLogTimer.start();
        updateFlightLayout();
        standbyPhones.remove(target.ip()); // a Connect wakes a standby phone
        tourHost.noteConnect(target.name());
        logLine((watch ? "Watching " : "Connecting to ") + target.name() + (target.isVirtual() ? " (VIRTUAL)" : "") + " (" + target.ip() + ":" + VirtualFleet.portOf(target.ip(), port) + ")" + (target.online() ? "" : " - last seen " + Names.agoText(target.lastSeen(), System.currentTimeMillis())));
        setLinkEditable(false);
        slowRefreshedAt = 0;
    }

    /**
     * M3 (1.0.49): two devices answer with the target's name (two PCs that both acted as the names master can each
     * have named a phone MobileAlpha). CONNECT could reach the wrong drone, so it is refused, and the pilot is offered
     * to give the other one a free name (NAME_ASSIGN; a phone must be online to take it).
     * @return true when refused
     */
    private boolean refuseDuplicate(Names.Entry target) {
        List<String> ips = nameService.duplicateOf(target.name());
        if (ips == null) return false;
        List<String> others = new ArrayList<>(ips);
        others.remove(target.ip());
        String free = target.kind() == Names.Kind.PHONE ? names.firstFree(Names.Kind.PHONE, List.of()) : null;
        // 1.0.64: the button's own name (there is no CONNECT button): PILOT UAV, or WATCH for a pilot PC
        boolean phone = target.kind() == Names.Kind.PHONE;
        String press = phone ? "PILOT UAV" : target.kind() == Names.Kind.ROVER ? de.droiddrone.pc.Words.connectButton(true) : "WATCH";
        logLine(press + " refused: " + target.name() + " answers from " + String.join(" and ", ips) + ".");
        String text = "Two devices answer as " + target.name() + ": " + String.join(" and ", ips) + ".\n"
                + press + " could reach the wrong " + (phone ? "drone" : "PC") + ": refused until one is renamed.";
        if (free == null || others.isEmpty()) {
            Dialogs.message(this, text + "\nRename one in the NAME MAP.", "Cannot connect", JOptionPane.WARNING_MESSAGE);
            return true;
        }
        String other = others.get(0);
        String[] options = {"Rename " + other + " to " + free, "Cancel"};
        int choice = Dialogs.option(this, AsText.label(text + "\n\n" + target.name() + " in the name map is " + target.ip()
                        + (target.detail().isEmpty() ? "" : " (" + target.detail() + ")") + ".\nRename the device at " + other + " to " + free + "?"),
                "Cannot connect", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[1]);
        if (choice == 0) {
            nameService.assign(other, free);
            logLine("Device at " + other + " asked to become " + free + "; PILOT UAV again once the list shows it.");
        }
        return true;
    }

    /** The OSD and the maps say VIRTUAL while the link is to a drone of the virtual fleet. */
    private void setVirtualShown(boolean on) {
        videoView.setVirtual(on);
        cameraView.setVirtual(on); // 1.0.70: the virtual camera's angle for MARK, the pins on the video and the map's view
        miniMap.setVirtualDrone(on);
        if (mapWindow != null) mapWindow.map().setVirtualDrone(on);
    }

    /** Round 5: DISCONNECT on a rover on its way (RoverDisconnect's steps, a timer's ticks); null: none. */
    private javax.swing.Timer roverEnding;

    /**
     * Round 5 (the pilot: "no pop up is needed just dissarm the rover and put it into standby"): DISCONNECT on a rover -
     * an armed one is asked to DISARM and given up to 3 s to say so (if not: said in the log and beside the button, and
     * the link ends all the same - its own link-loss rule holds and disarms it), then STANDBY, then the link ends. A
     * drone keeps its question.
     */
    private void roverDisconnect() {
        if (roverEnding != null) return; // on its way already
        Connection c = connection;
        de.droiddrone.pc.rover.RoverDriving rd = roverDriving;
        if (c == null || rd == null) {
            disconnect();
            return;
        }
        de.droiddrone.pc.rover.RoverDisconnect steps = new de.droiddrone.pc.rover.RoverDisconnect(
                new de.droiddrone.pc.rover.RoverDisconnect.Port() {
                    public boolean armed() {
                        return de.droiddrone.pc.rover.RoverDisconnect.armed(rd);
                    }

                    public void disarm() {
                        rd.drive().disarm("Disconnect");
                    }

                    public void standby() {
                        if (connection == c && c.getLink().getState() == ControlLink.State.READY)
                            for (int i = 0; i < 3; i++) c.getLink().sendPowerMode(ControlLink.POWER_STANDBY, power.checkIntervalMin);
                    }

                    public void disconnect() {
                        if (connection == c) MainWindow.this.disconnect();
                        refreshConnectText();
                    }
                }, MonoClock::ms, this::logLine, w -> {
                    logLine(w);
                    new LockedNotice(connectButton, videoView, "NOT DISARMED", w).pop();
                });
        if (steps.start()) return;
        roverEnding = new javax.swing.Timer(100, null);
        roverEnding.addActionListener(e -> {
            if (connection != c || steps.tick()) {
                roverEnding.stop();
                roverEnding = null;
            }
        });
        roverEnding.start();
    }

    private void disconnect() {
        // A5 (review 2026-12-02): a rover's last frame is a centred one (ARM as it went) - it never keeps its throttle
        // until its link-loss rule; the joystick thread sends it at its next tick (a few ms)
        de.droiddrone.pc.rover.RoverDriving ending = roverDriving;
        if (ending != null && connection != null && connection.getLink().isGroundVehicle()) {
            ending.finish();
            long until = System.currentTimeMillis() + 150;
            while (!ending.finished() && System.currentTimeMillis() < until) {
                try {
                    Thread.sleep(4);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (power.phoneAsleep && connection != null && !connection.getLink().isSpectator()) {
            String name = config.getString(Names.PHONE_NAME_KEY), ip = config.getString(IP_KEY);
            if (!ip.isEmpty()) {
                long since = System.currentTimeMillis() - (MonoClock.ms() - power.sleepStartAt);
                power.remember(new Asleep(name, ip, since, power.sentIntervalMin, power.phoneOverwatching));
                logLine(name + (power.phoneOverwatching ? " overwatches on: alerts still come to the map." : " sleeps on.")
                        + " PILOT UAV brings it back.");
            }
        }
        service.setInputListener(idleSwitches()); // 2026-12-01 (Q-85): no drone connected - the fleet switches still read
        remoteUpdateAskedAt = 0; // a remote update in flight: the phone goes on with it, this PC stops following it
        updatePhoneButton.setText("Update drone app");
        updatePhoneButton.setEnabled(true);
        WindowsTuning.keepAwake(false);
        power.wanted = ControlLink.POWER_NORMAL;
        power.phoneAsleep = false;
        power.awaitingWake = false;
        power.phoneOverwatching = false;
        if (powerRow != null) show(powerRow, false);
        sampleLinkLog();
        linkLogTimer.stop();
        if (liveTrack != null) liveTrack.close(pins.list()); // stays for FIND DRONE and the map
        tourHost.noteDisconnect();
        keepFlight(liveTrack, liveTrackName); // remembered; shown as the live one until the next connection
        show(lostDroneButton, false);
        lostDroneShow.reset();
        modeAsked = ControlLink.POWER_NORMAL;
        boolean wasArdu = connection != null && connection.getLink().getTelemetry().fromArduPilot();
        // F-188: the phone hears the disconnect only over a link that's up
        boolean heard = connection == null || (connection.getLink().getState() == ControlLink.State.READY
                && !connection.getLink().isLinkStalled());
        // 2026-11-26 (the pilot's session): a phone put to sleep - its drone disarmed, its link down by then - was said to
        // fly its link-loss rule home. Its last word DISARMED: nothing flies
        FcTelemetry.Status lastSt = connection == null ? null : connection.getLink().getTelemetry().getStatus();
        // F-200 (2026-11-26, the pilot's SITL session): its armed state not known on the link yet - a drone on the ground
        // was said to hold in LOITER. Then the drone's own fleet report (landed or disarmed), else its phone's own word
        String leaving = config.getString(Names.PHONE_NAME_KEY);
        boolean disarmed = disarmedAtDisconnect(lastSt == null || !lastSt.armedKnown() ? null : lastSt.armed(),
                connection == null ? null : fleetOps.reportsDown(leaving), connection == null ? null : phoneSaysArmed(leaving));
        // 2026-12-01 (F-246): STOP WATCHING said "No more sticks: Betaflight fails safe." - a spectator sends none
        boolean watching = connection != null && (connection.getLink().isSpectator() || connection.getLink().isWatchOnly());
        boolean ground = roverConnected(connection); // round 3: a rover's words (3 Dec: also with its link down)
        de.droiddrone.rover.RoverWire.State roverLast = roverDriving == null ? null : roverDriving.drive().lastState();
        if (connection != null) {
            if (fleets != null) fleets.pilotLeft(); // before connection goes: which phone, and that it was the pilot's link
            PossiblyFlying.pc().detach(connection.getLink()); // armed at the end: the flag stays for the lost-drone window
            connection.close();
        }
        connection = null;
        mirror.unwatch(); // this PC's own view back (1.0.56)
        setVirtualShown(false);
        stopLiveAudio();
        nameService.resume();
        updateFlightLayout();
        session = null;
        roverDriving = null;
        videoView.setRover(null, null);
        cameraView.setRover(null, null);
        stanagStreams.refresh(); // its STANAG stream lets go of the video before the video ends: back to its page
        // 1.0.64: its end (the recording's, up to 2 s, then its own thread's, up to 1 s) off the Swing thread
        VideoPipeline ended = video;
        video = null;
        closeVideo(ended);
        videoView.setStatsSource(null);
        videoView.clear();
        logLine(disconnectWords(watching, ground, wasArdu, heard, disarmed, roverLast));
        endFlightRecord();
        if (backToGrid) {
            backToGrid = false;
            SwingUtilities.invokeLater(this::offerBackToGrid);
        }
        if (linkLog != null) {
            try {
                linkLog.close();
            } catch (IOException ignored) {
            }
            linkLog = null;
        }
        setLinkEditable(true);
        slowRefreshedAt = 0; // 1.0.64: the card's idle state at the next refresh, not a slow round later
    }

    /**
     * The map's line for a drone heard lately and not asleep. Q-2 (2026-11-25, the pilot): UNATTENDED while its pilot left
     * it on purpose in the air - its phone holds it, and sends it home (RTL) after 10 minutes or at low battery.
     */
    static String activeDoing(Names.Position p, String pilot) {
        if (Boolean.TRUE.equals(p.armed()) && !p.flown() && p.unattended()) return p.sentHome() ? "UNATTENDED - SENT HOME (RTL)" : "UNATTENDED";
        return Boolean.TRUE.equals(p.armed()) && !p.flown() ? "ARMED - NO PILOT"
                : (Boolean.TRUE.equals(p.armed()) ? "ARMED - " : "") + (p.flown() ? "FLOWN" + (pilot == null ? "" : " BY " + pilot) : "IDLE");
    }

    /** What a flight is called in its files: the phone's name, or without one the address it is flown by. */
    private static String flightLabel(Names.Entry target) {
        String name = target.name();
        return name != null && !name.isBlank() ? name : target.ip() == null ? "" : target.ip();
    }

    /** Four numbers with dots (an address typed where a name would be). */
    private static boolean isAddress(String s) {
        return s != null && s.trim().matches("\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?");
    }

    /**
     * 1.0.71: the connection's flight is over. Its record gets its end line (DISCONNECT, LOST DRONE, or LINK LOST when
     * the link went while armed and never came back). The pilot: "don't log flights where the drone was not armed" -
     * such a connection's track, recording and record are deleted, once the recording is closed (off this thread).
     */
    private void endFlightRecord() {
        de.droiddrone.pc.flights.FlightRecord record = flightRecord;
        flightRecord = null;
        if (record == null) return;
        String how = endedByLostDrone ? de.droiddrone.pc.flights.FlightRecord.LOST_DRONE
                : lostWhileArmed ? de.droiddrone.pc.flights.FlightRecord.LINK_LOST : de.droiddrone.pc.flights.FlightRecord.DISCONNECT;
        long endedAt = System.currentTimeMillis();
        record.end(how, endedAt);
        de.droiddrone.pc.flights.FlightRecord.live(null);
        if (record.wasArmed()) {
            logLine(keptLine(endedAt - record.startMs(), how, isRoverName(config.getString(Names.PHONE_NAME_KEY)))); // I-006: every kept flight, one line
            return;
        }
        FlightTrack flown = liveTrack;
        Path trackFile = flown == null ? null : flown.file();
        // never armed: nothing of it stays on the map or in PREVIOUS FLIGHTS
        if (trackFile != null) {
            keptFlights.removeIf(k -> trackFile.equals(k.file()));
            saveKeptFlights();
        }
        List<Path> recordings = List.copyOf(liveRecordings);
        Thread t = new Thread(() -> {
            awaitVideoClosed(VIDEO_CLOSE_MS + 3000); // the files are open until the pipeline has ended
            if (flown != null) flown.flush();
            int gone = de.droiddrone.pc.flights.FlightKeeper.deleteUnarmed(record, trackFile, recordings);
            if (gone > 0) AppLog.line("Not armed in this connection: its track and recording are not kept (" + gone + " files).");
        }, "unarmedFlight");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /**
     * I-006: the log's one line for a flight kept - its length as PREVIOUS FLIGHTS counts it (the connection's), how it
     * ended when not as usual, and where to find it. Up to 1.0.71 a flight ended as usual was kept without a word.
     */
    static String keptLine(long lengthMs, String how) {
        return keptLine(lengthMs, how, false);
    }

    /** Round 3: as above, a rover's a "Drive kept" (its drives are in the same PREVIOUS FLIGHTS list). */
    static String keptLine(long lengthMs, String how, boolean rover) {
        return de.droiddrone.pc.Words.capital(de.droiddrone.pc.Words.trip(rover)) + " kept, " + de.droiddrone.pc.flights.FlightLibrary.durationText(lengthMs)
                + (de.droiddrone.pc.flights.FlightRecord.DISCONNECT.equals(how) ? "" : ", ended by " + how)
                + " - MAP TOOLS > DATA > PREVIOUS FLIGHTS";
    }

    private void sampleLinkLog() {
        LinkLog l = linkLog;
        Connection c = connection;
        FlightTrack tr = liveTrack;
        if (c != null && tr != null) {
            FcTelemetry t = c.getLink().getTelemetry();
            FcTelemetry.Status st = t.getStatus();
            tr.sample(t.getGps(), t.getPhonePosition(), st != null && st.armed(), preferPhone && !roverChosen()); // the file goes on its own thread
            FlightTrack.Point last = tr.last();
            if (last != null) {
                if (track != tr) track = tr; // the new connection's first position: its track is the one shown now
                if (positionFromPhone == null || positionFromPhone != last.phone()) {
                    positionFromPhone = last.phone();
                    logLine(last.phone() ? "Position: device GPS" + (preferPhone ? "." : " (drone GPS has none).")
                            : "Position: drone GPS" + (preferPhone ? " (device GPS has none)." : "."));
                }
            }
        }
        if (c == null) return;
        VideoPipeline v = video;
        VideoPipeline.Stats vs = v == null ? null : v.stats();
        // I-011: the OSD's LINK HISTORY - this tick's ping and the video's lost and damaged frames, as the log row has them
        ControlLink link = c.getLink();
        ControlLink.State state = link.getState();
        boolean up = state == ControlLink.State.READY || state == ControlLink.State.SPECTATING;
        // a red mark only for a link that was up and is lost (F-019: no alarm before the first link, none for a sleeper
        // waited for); before that the line just has no ping
        boolean lost = link.wasEverReady() && !power.awaitingWake && (!up || link.isLinkStalled());
        linkHistory.add(MonoClock.ms(), up ? link.getPing() : -1, vs == null ? -1 : vs.pingBaselineMs(), vs == null ? -1 : vs.damaged(),
                vs == null ? -1 : vs.lost(), lost);
        if (l == null) return;
        RcSession s = session;
        try {
            // F-215 (2026-11-26): and the frame as it went out (the ARM latch, the mode channel's hold and settling)
            l.sample(c.getLink(), service.getSnapshot().selected() != null, s != null && s.isRcEnabled(),
                    vs == null ? 0 : vs.shownFps(), s == null ? null : s.getLastChannels(), phonePath, vs, service.getPollMaxMs(),
                    s == null ? null : s.sentFrame());
        } catch (IOException e) {
            try {
                l.close(); // not only dropped: its file handle, and the older logs sorted out as at any close
            } catch (IOException ignored) {
            }
            linkLog = null;
            logLine("Link log stopped: " + e.getMessage());
        }
    }

    /** The map window and the minimap get the latest position and heading; idle (no link) only once a second. */
    private void refreshMap() {
        MapWindow w = mapWindow != null && mapWindow.isShown() ? mapWindow : null;
        boolean mini = miniMap.isShowing();
        if (w == null && !mini) return;
        Connection c = connection;
        long now = MonoClock.ms();
        FcTelemetry.Gps gps = null;
        int heading = -1;
        boolean headingHeld = false;
        boolean fcLost = false, connected = false;
        String phoneNow = config.getString(Names.PHONE_NAME_KEY);
        if (c == null) {
            if (now - mapIdleUpdatedAt < 1000) return;
            mapIdleUpdatedAt = now;
            // the way it looked when last heard: a drone standing still (asleep, overwatching) still looks there
            if (phoneNow != null && phoneNow.equalsIgnoreCase(lastHeadingPhone)) heading = lastHeading;
        } else {
            ControlLink link = c.getLink();
            FcTelemetry t = link.getTelemetry();
            gps = t.getGps();
            // 1.0.62: the FC's yaw with a compass, else the phone's sensor (pc.48), else none - never the gyro's drift
            // 1.0.71: or the way it travels; an older heading kept (a hover, no compass) is drawn fainter
            LiveHeading.Now best = LiveHeading.now(t);
            double h = best.deg();
            heading = Double.isNaN(h) ? -1 : (int) Math.round(h) % 360;
            headingHeld = best.stale();
            if (!link.isSpectator()) {
                lastHeadingPhone = phoneNow;
                lastHeading = heading;
                lastPose = cameraView.sittingPose(t, track); // FLEET's OVERWATCH on it later: its view (null: unknown)
            }
            fcLost = link.isFcLost();
            ControlLink.State state = link.getState();
            connected = state == ControlLink.State.READY || state == ControlLink.State.SPECTATING;
        }
        CameraFootprint.View view = null;
        VideoPipeline v = video;
        int[] size = v == null ? null : v.pictureSize();
        if (size != null) cameraView.setPictureSize(size[0], size[1]);
        // worked out five times a second off this thread (1.0.49: its terrain steps ran here every 33 ms)
        cameraLive.want(c != null && cameraOnMap && !fcLost ? c.getLink().getTelemetry() : null, track);
        view = cameraLive.latest();
        if (w != null) w.setCameraView(view);
        miniMap.setCameraView(view);
        List<DetectionMarks.Mark> marks = c == null ? detection.marks(now) : detection.marks(c.getLink().getTelemetry(), track,
                videoView.isMirror() != videoView.isUpsideDown(), videoView.isUpsideDown(), now);
        if (w != null) w.setDetections(marks);
        miniMap.setDetections(marks);
        // the chosen drone put to sleep and on time with its check-ins: its sleep sign, not LAST KNOWN (1.0.50) - and
        // the same when it was heard of after the track's last point (an overwatch alert, a sleep check, its phone's
        // position): LAST KNOWN is only for a drone nothing newer is known of (the pilot)
        // F-055: the track's own drone - another phone chosen in the PHONE list after a loss took the lost track's
        // LAST KNOWN away when that one slept or was heard of
        String livePhone = trackDrone(track, liveTrack, liveTrackDrone, config.getString(Names.PHONE_NAME_KEY));
        String liveIp = names.ipOf(livePhone);
        Asleep sleeping = liveIp == null ? null : power.asleep(liveIp);
        boolean liveAsleep = sleeping != null && power.checkInOverdue(sleeping, System.currentTimeMillis()) <= 0;
        if (isOutOfAction(livePhone)) liveAsleep = true; // OUT OF ACTION: its own sign stands at the last point, never LAST KNOWN
        FlightTrack.Point lastFix = track == null ? null : track.last();
        if (!liveAsleep && lastFix != null && livePhone != null && !livePhone.isEmpty()) liveAsleep = heardSince(livePhone, liveIp, lastFix.timeMs());
        // the pilot put it to sleep a moment ago: it goes quiet on purpose before the connection ends (the pilot: "they
        // know where it is as they put it in overwatch") - no LAST KNOWN in between either
        if (!liveAsleep && connection != null && !connection.getLink().isSpectator() && (power.phoneAsleep
                || power.wanted == ControlLink.POWER_DEEP_SLEEP || power.wanted == ControlLink.POWER_OVERWATCH
                || power.wanted == ControlLink.POWER_STANDBY)) liveAsleep = true;
        if (w != null) w.map().setLiveAsleep(liveAsleep);
        miniMap.setLiveAsleep(liveAsleep);
        if (w != null) w.map().setLiveName(livePhone); // F-156: its own live sign stands in for the last point flown
        miniMap.setLiveName(livePhone);
        if (w != null) w.setHeadingHeld(headingHeld);
        miniMap.setHeadingHeld(headingHeld);
        if (w != null) w.update(track, gps, heading, fcLost, connected);
        if (mini) miniMap.update(track, gps, heading, fcLost, connected);
    }

    // ------------------------------------------------------------------ motion detection (1.0.46)

    /** Each drone's motion detection level, and the detections' marks on the maps. */
    private final DetectionController detection;
    private final DetectionAreaLayer areaLayer;
    /** MARK: a click on the picture as a pin on the map; it also draws the video's short lines (PIN ..., STILL SAVED). */
    private final VideoMark videoMark;
    /** STILL: the picture as PNG files beside the recordings. */
    private final StillSaver stillSaver;

    /** What MARK takes from the window: the drone on the video - flown or watched - the pins and the maps. */
    private final class MarkHost implements VideoMark.Host {
        public String off() { // observing, or a spectator of a PC that is: the grid stands in the picture's place
            return VideoMark.off(observation != null || videoView.getParent() == null, latencyMeter != null, areaLayer.isEditing());
        }

        public PinDrop.Sight look(double u, double v) {
            Connection c = connection;
            int[] size = video == null ? null : video.pictureSize();
            if (size != null) cameraView.setPictureSize(size[0], size[1]); // the maps set it only while one is in sight
            return PinDrop.look(cameraView, c == null ? null : c.getLink().getTelemetry(), track, u, v);
        }

        public boolean onMap(Pins.Pin pin) {
            miniMap.repaint();
            if (mapWindow != null) mapWindow.map().repaint();
            return miniMap.allPins().contains(pin);
        }

        public Pins pins() { return pins; }
        public Coordinates.Format format() { return coordinateFormat; }
        public void armed(boolean on) { markButton.setSelected(on); }
        public void log(String line) { logLine(line); }
    }

    /**
     * Connected, with the map not popped out: the minimap follows the drone. (Up to 1.0.38 the connection fields and
     * the detail figures folded away for it; the minimap now has its own place on the LINK card.)
     */
    private void updateFlightLayout() {
        placeMiniMap();
        boolean flying = connection != null && !(mapWindow != null && mapWindow.isShown()); // minimized to the taskbar: not shown
        if (flying) {
            miniMap.setFollow(true);
            mapIdleUpdatedAt = 0;
        }
    }

    /**
     * The map in its own window: no MAP card, the LINK card as tall as its rows and the log takes the rest of the column.
     * Back (the map window closed): the MAP card again, taking the column's spare room, the log its usual height.
     */
    private void placeMiniMap() {
        if (linkColumn == null || mapCard == null || logCard == null) return;
        boolean popped = mapWindow != null && mapWindow.isShown();
        if (mapCard.isVisible() == !popped) return;
        mapCard.setVisible(!popped); // LinkCardLayout.Column: the LINK card as tall as its rows, the log the rest
        linkColumn.revalidate();
        linkColumn.repaint();
    }

    /** The map window if it was ever made, without making it. */
    MapWindow mapWindowIfOpen() {
        return mapWindow;
    }

    MapWindow mapWindow() {
        if (mapWindow == null) {
            mapWindow = new MapWindow(this, tileCache, elevation, pins, graphics, mapSource, coordinateFormat, config.getString(MapWindow.BOUNDS_KEY), this::saveFromMap,
                    this::setMapSource, this::setCoordinateFormat, this::openFindDrone);
            mapWindow.setPreferPhone(preferPhone);
            mapWindow.map().setVirtualDrone(videoView.isVirtual()); // a virtual drone flown now: its map says so too
            mapWindow.setOnShownChanged(this::updateFlightLayout);
            mapWindow.setOnTracksShown(miniMap::setTracksShown); // FLIGHT TRACKS off there: off here too
            mapWindow.setOnPathsShown(miniMap::setPathsShown); // FLIGHT PATHS too
            if (demo != null) mapWindow.setDemoStrip(demo.strip());
            pushKept();
            refreshNetwork();
            mapWindow.bindKey(KeyStroke.getKeyStroke(KeyEvent.VK_F3, 0), this::toggleMapWindow); // F3 there too
            // popped out or back: the minimap follows the drone again
            mapWindow.addComponentListener(new ComponentAdapter() {
                @Override
                public void componentShown(ComponentEvent e) {
                    updateFlightLayout();
                }

                @Override
                public void componentHidden(ComponentEvent e) {
                    updateFlightLayout();
                }
            });
        }
        return mapWindow;
    }

    /**
     * 1.0.52 (the pilot): CONNECT from the map window (an overwatch alert, the fleet strip, a right-click) brings this,
     * the pilot's window, to the front - out of the taskbar too.
     */
    void toPilotWindow() {
        if ((getExtendedState() & JFrame.ICONIFIED) != 0) setExtendedState(getExtendedState() & ~JFrame.ICONIFIED);
        toFront();
        requestFocus();
    }

    /** MAP > Map window, F3: opens it (in front), or hides it. */
    private void toggleMapWindow() {
        MapWindow w = mapWindow();
        if (w.isVisible() && !w.isShown()) { // minimized to the taskbar: back up, not hidden
            w.setExtendedState(w.getExtendedState() & ~JFrame.ICONIFIED);
            w.toFront();
            return;
        }
        if (w.isVisible()) {
            w.setVisible(false);
            return;
        }
        mapIdleUpdatedAt = 0;
        // full screen each time it pops out (2026-11-10, the pilot: "make the map be default full screen"); the
        // window's normal size is kept for its restore button
        w.setExtendedState(w.getExtendedState() | JFrame.MAXIMIZED_BOTH);
        w.setVisible(true);
        w.toFront();
        refreshMap();
    }

    private void setMapSource(TileSource source) {
        mapSource = source;
        miniMap.setSource(source);
        save(Map.of(MAP_SOURCE_KEY, (source == null ? TileSource.DEFAULT : source).id));
        if (mapWindow != null && mapWindow.source() != source) mapWindow.setSource(source);
    }

    private void setCoordinateFormat(Coordinates.Format format) {
        coordinateFormat = format;
        save(Map.of(COORDINATES_KEY, format.id));
        if (mapWindow != null) mapWindow.setFormat(format);
    }

    private FindDroneDialog openFindDrone() {
        return FindDroneDialog.open(this, () -> track, this::isLinkUp, () -> {
            Connection c = connection;
            return c != null && c.getLink().isFcLost();
        }, tileCache, mapSource, pins);
    }

    /**
     * F-200 (2026-11-26): whether the drone let go of is known disarmed - its link's word (null: not known), else its own
     * fresh fleet report (reportDown TRUE: landed or disarmed), else its phone's fresh name reply (phoneArmed).
     */
    static boolean disarmedAtDisconnect(Boolean linkArmed, Boolean reportDown, Boolean phoneArmed) {
        if (linkArmed != null) return !linkArmed;
        if (reportDown != null) return reportDown;
        return Boolean.FALSE.equals(phoneArmed);
    }

    /** F-200: the phone's own fresh word (its name reply, 30 s at most) on whether its drone is armed; null: none. */
    Boolean phoneSaysArmed(String phone) {
        if (phone == null || phone.isBlank()) return null;
        for (NameService.DronePosition d : nameService.dronePositions()) {
            if (!d.name().equalsIgnoreCase(phone) || d.position() == null) continue;
            return System.currentTimeMillis() - d.at() < 30_000 ? d.position().armed() : null;
        }
        return null;
    }

    /**
     * What the drone does once this PC lets go. 2026-11-24: an ArduPilot drone's phone holds it (UnattendedHold) - not
     * Betaflight's failsafe. F-188 (2026-11-26, the LOST DRONE scene): with the link down the phone never hears the
     * disconnect - its own link-loss rule flies it (ArduLinkLossRule: LOITER, home once silent HOME_AFTER_MS); before,
     * the log said it held in LOITER.
     */
    static String disconnectWords(boolean wasArdu, boolean heard, boolean disarmed) {
        if (disarmed) return "Disconnected."; // its last word DISARMED: nothing flies (2026-11-26, the pilot's session)
        if (!wasArdu) return "Disconnected. No more sticks: Betaflight fails safe.";
        return heard ? "Disconnected. The drone holds: LOITER where it is (a route in AUTO flies on)."
                : "Disconnected, link down: the drone's link-loss rule flies it - LOITER, home "
                + de.droiddrone.common.ArduLinkLossRule.HOME_AFTER_MS / 1000 + " s after the loss.";
    }

    /**
     * 2026-12-01 (F-246): as above, or for a spectator's link (watching) that the watching ended - STOP WATCHING said
     * "No more sticks: Betaflight fails safe." of a flight it sent no sticks to.
     */
    static String disconnectWords(boolean watching, boolean wasArdu, boolean heard, boolean disarmed) {
        return watching ? "Stopped watching." : disconnectWords(wasArdu, heard, disarmed);
    }

    /**
     * Round 3 (the pilot's rover session of 2 Dec: "Its phone holds it: LOITER" was said of a rover): as above, and for a
     * ground vehicle (its link's FC drives) what its Pi does - HOLD at once when it hears the disconnect, HOLD after 1 s
     * of silence when the link is down; a route ticked "Continue without link" (and DRIVE BACK, when on) drives on.
     */
    /**
     * Whether the link being ended is a rover's (the pilot's session, 3 Dec: the rover off the network 7 minutes, its link
     * no longer said "ground vehicle" - DISCONNECT asked the drone's question and said the drone's words): its link says
     * so, or a rover's state came in on this link (roverHeard), or its name is a rover's.
     */
    static boolean roverConnection(boolean linkSaysGround, boolean roverDriving, String target) {
        return linkSaysGround || roverDriving || isRoverName(target);
    }

    /** A rover's connection now (see roverConnection). */
    private boolean roverConnected(Connection c) {
        return c != null && roverConnection(c.getLink().isGroundVehicle(), roverHeard(roverDriving), config.getString(Names.PHONE_NAME_KEY));
    }

    /**
     * This PC drives a rover on this link: a rover's state (ROVER_STATE, only a rover's Pi sends one) came in on it. Not
     * "there is a pad driving": the window builds one for every link it pilots, a drone's too - and a drone keeps its
     * armed question at DISCONNECT.
     */
    static boolean roverHeard(de.droiddrone.pc.rover.RoverDriving d) {
        return d != null && d.drive().lastState() != null;
    }

    /**
     * The "it's down" resume's words for these vehicles: {the button / title, the log's line} - for rovers only (their
     * names) "Stopped - resume" and "... stopped"; else the drone's as before.
     */
    static String[] resumeWords(List<String> names) {
        boolean rovers = !names.isEmpty() && names.stream().allMatch(MainWindow::isRoverName);
        if (rovers) return new String[]{"Stopped - resume", "STOPPED - RESUME: " + String.join(", ", names) + " stopped; downloads resume."};
        return new String[]{"It's down - resume", "IT'S DOWN - RESUME: " + (names.isEmpty() ? "the lost drone" : String.join(", ", names))
                + " down; downloads resume."};
    }

    /**
     * The rover's words when its link is down at DISCONNECT, by the Pi's own rule (RoverPi / RoverLinkLoss): HOLD 1 s
     * (RoverRules.LINK_LOST_MS) after the loss; drives back after its wait only when DRIVE BACK is on (its last state's
     * driving entry); standing still in HOLD with no pilot it disarms after RoverPi's leftDisarmMs (30 s); a route ticked
     * "continue without link" drives on. Else as below.
     * @param last the rover's last state (null: not known - DRIVE BACK's words then "if on")
     */
    static String disconnectWords(boolean watching, boolean ground, boolean wasArdu, boolean heard, boolean disarmed,
                                  de.droiddrone.rover.RoverWire.State last) {
        if (watching || !ground || disarmed || heard) return disconnectWords(watching, ground, wasArdu, heard, disarmed);
        de.droiddrone.rover.RoverDriveWire.State d = de.droiddrone.rover.RoverDriveWire.State.of(last);
        String back = d == null ? "; it drives back after its wait if DRIVE BACK is on"
                : de.droiddrone.pc.rover.DriveSettings.driveBackOn(d) ? "; it drives back after "
                + de.droiddrone.pc.rover.DriveSettings.waitWords(d.waitS) + " (DRIVE BACK is on)" : " and stays there (DRIVE BACK is off)";
        return "Disconnected, link down: the rover stops in HOLD " + de.droiddrone.rover.RoverRules.LINK_LOST_MS / 1000 + " s after the loss"
                + back + "; standing still with no pilot it disarms after 30 s. A route ticked 'continue without link' drives on.";
    }

    static String disconnectWords(boolean watching, boolean ground, boolean wasArdu, boolean heard, boolean disarmed) {
        if (watching || !ground || disarmed) return disconnectWords(watching, wasArdu, heard, disarmed);
        return heard ? "Disconnected. The rover holds: stopped in HOLD (a route ticked 'continue without link' drives on)."
                : "Disconnected, link down: the rover stops in HOLD after 1 s (a route ticked 'continue without link', or DRIVE BACK if on, drives on).";
    }

    /** LOST DRONE: FIND DRONE opens and the last known position's MGRS is on the clipboard, ready to send to a phone. */
    private void lostDrone() {
        // 1.0.52 (the pilot): the drone is down and gone - OUT OF ACTION (1.0.71; before: CRASHED) on the map, the fleet
        // and the PHONE list until the pilot clears it; FIND DRONE still has its last position
        // and the link to it ends at once (1.0.52, the pilot: standby): no more waiting for it, no reconnecting, no
        // link-loss alarms; the LINK card is idle. Its track stays for FIND DRONE and the map; if its phone ever answers
        // again it is heard as any phone is.
        String name = config.getString(Names.PHONE_NAME_KEY);
        Connection c = connection;
        if (c != null && !c.getLink().isSpectator()) {
            // 1.0.64: the button stays a while after the link is back (it popped in and out in weak coverage) - one
            // click then ended a link that flies. Up again: asked first, "keep flying" the default
            // Q-002: and with the link down, asked once when the drone was armed (or not read) as the link went - it
            // may be on its way home, and ending the link ends the tries to get it back. "Keep trying" the default
            ControlLink l = c.getLink();
            LostDroneAsk ask = LostDroneAsk.of(l.getState(), l.isLinkStalled(), l.isFcLost(), l.getTelemetry().getStatus(), MonoClock.ms());
            boolean home = de.droiddrone.pc.SendHome.answersArmed(l, MonoClock.ms()); // Q-3 (2026-11-25, AG-LINK): RTL first
            if (ask != LostDroneAsk.NOTHING) {
                String[] options = {ask.keep(), "End link - lost"};
                int choice = Dialogs.option(this, ask.question(home), ask.title(),
                        JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[0]);
                if (choice != 1) {
                    logLine(ask == LostDroneAsk.LINK_BACK ? "LOST DRONE: link is back - kept." : "LOST DRONE: not ended - still trying.");
                    return;
                }
                if (ask != LostDroneAsk.LINK_BACK) {
                    // the question may have stood a while: answered for a link that was down - not for one that has
                    // come back meanwhile, nor for another (the map window stays open to the pilot beside it)
                    if (connection != c) return;
                    if (LostDroneAsk.of(l.getState(), l.isLinkStalled(), l.isFcLost(), l.getTelemetry().getStatus(), MonoClock.ms()) == LostDroneAsk.LINK_BACK) {
                        logLine("LOST DRONE: link is back - kept.");
                        return;
                    }
                    logLine("LOST DRONE " + ask.confirmedIn() + ": confirmed.");
                }
            }
            if (home && connection == c && de.droiddrone.pc.SendHome.answersArmed(l, MonoClock.ms())) {
                // Q-3 (2026-11-25, the pilot): an ArduPilot drone that still answers goes home first - the link ends once
                // its RTL shows (its phone then leaves a drone going home alone), the "may be flying" hold stays
                logLine("LOST DRONE: " + name + " sent home (RTL).");
                FlightTrack itsTrack = track; // its own, should another drone's link come meanwhile
                de.droiddrone.pc.SendHome.start(l, () -> connection == c, this::logLine, linked -> {
                    // 2026-11-25 (test day, AG-TIDY): the link changed while it went home - LOST DRONE completes all the
                    // same and ends no link (before: never, nothing said); a link to this drone again is the pilot's
                    if (!linked && pilotLinkedTo(name)) logLine("LOST DRONE: " + name + " linked again - not marked.");
                    else lostDroneEnd(name, true, linked, itsTrack);
                });
                return;
            }
        }
        lostDroneEnd(name, false, true, track);
    }

    /**
     * LOST DRONE's end: the link ends (endLink), OUT OF ACTION, FIND DRONE (sentHome: Q-3, the hold stays).
     * @param lostTrack its track (bound to this drone: as it is now, and its own newer place once it checks in, 2026-11-20)
     */
    private void lostDroneEnd(String name, boolean sentHome, boolean endLink, FlightTrack lostTrack) {
        if (endLink && connection != null) {
            logLine("LOST DRONE: link to " + name + " ended.");
            endedByLostDrone = true;
            disconnect();
        }
        markOutOfAction(name, "lost", sentHome);
        FindDroneDialog d = FindDroneDialog.openFor(this, name, lostTrack, () -> lastKnown.get(name), tileCache, mapSource, pins);
        String mgrs = d.mgrs();
        if (mgrs != null) {
            // Q-73 (2026-11-26, the pilot): through the door - the clipboard as before; the sealed bench's record, so a
            // SITL scene can press End link - lost (LabLostScenario). F-114: a busy clipboard is tried again, and said
            ClipboardCopy.copy(mgrs, null, null, () -> logLine("LOST DRONE: last position " + mgrs + " copied."),
                    () -> logLine("LOST DRONE: last position " + mgrs + " - not copied: " + ClipboardCopy.BUSY));
        } else {
            logLine("LOST DRONE: no position yet.");
        }
    }

    /** "name@wallMs;..." to the map (a broken entry is left out). */
    static Map<String, Long> parseOutOfAction(String saved) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (saved == null || saved.isBlank()) return out;
        for (String one : saved.split(";")) { // (the same form as 1.0.52's "drone.crashed")
            int at = one.lastIndexOf('@');
            if (at <= 0) continue;
            try {
                out.put(one.substring(0, at), Long.parseLong(one.substring(at + 1)));
            } catch (NumberFormatException ignored) {
                // left out
            }
        }
        return out;
    }

    private void saveOutOfAction() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Long> e : outOfAction.entrySet()) sb.append(sb.length() == 0 ? "" : ";").append(e.getKey()).append('@').append(e.getValue());
        save(Map.of(OUT_OF_ACTION_KEY, sb.toString(), CRASHED_KEY_BEFORE, "")); // the old key's marks live under the new one now
    }

    /**
     * The drone can't fly any more (1.0.71, the pilot: "a mode to be used whenever a drone is not able to fly anymore,
     * could be because of low battery or it crashed etc. This mode should still only be set manually"; 1.0.52 - 1.0.70:
     * CRASHED, and only for a drone not heard from): LOST DRONE after a link loss, or right-click "Mark OUT OF ACTION"
     * on any drone, whatever its state. From then on, until the pilot clears it (it no longer clears itself when the
     * phone is heard): OUT OF ACTION on the map and the fleet with its last known place, out of the PHONE list, quiet
     * (no check-in warnings, not offered for observation), no longer possibly flying (PossiblyFlying.markDown) - and
     * its phone is asked to sleep deeply, checking in every 30 min, with the drone's beeper left on to be found by.
     * A drone this PC is linked to: the link ends first (asked, while it may be flying).
     * @return whether it was newly marked
     */
    boolean markOutOfAction(String name, String why) {
        return markOutOfAction(name, why, false);
    }

    /** This PC's pilot link (not a spectator's) is to that drone now. */
    private boolean pilotLinkedTo(String name) {
        Connection c = connection;
        return c != null && !c.getLink().isSpectator() && name.equalsIgnoreCase(config.getString(Names.PHONE_NAME_KEY));
    }

    /**
     * @param sentHome Q-3 (2026-11-25, the pilot): it was sent home (RTL) and still flies - its "may be flying" hold
     *                 stays; with its link still here, the question was asked already and the link ends now
     */
    private boolean markOutOfAction(String name, String why, boolean sentHome) {
        if (name == null || name.isBlank() || isOutOfAction(name)) return false;
        Connection c = connection;
        // 2026-12-01 (Q-80, the pilot: "Ask first, then send it home (RTL) and mark it, as for the drone you fly"): one in
        // the air on its own (a reserve, a follower, a holder) - before, marked at once while it flew on. In the air: its
        // fleet report says so, or FLEET's ARMED - NO PILOT (its phone's word to the name service)
        boolean armedNoPilot = fleets != null && fleets.cards().stream()
                .anyMatch(k -> k.name().equalsIgnoreCase(name) && FleetCards.ARMED_NO_PILOT.equals(k.badge()));
        if (!sentHome && !pilotLinkedTo(name) && (fleetOps.inTheAirOnItsOwn(name) || armedNoPilot)) {
            if (Dialogs.confirm(this, FleetSendHome.question(name), "OUT OF ACTION", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION)
                return false;
            if (fleetOps.sendHome(name, () -> {
                if (pilotLinkedTo(name)) logLine("OUT OF ACTION: " + name + " linked again - not marked."); // the pilot's now
                else markOutOfAction(name, why, true);
            })) {
                logLine("OUT OF ACTION: " + name + " sent home (RTL).");
                return true;
            }
            logLine("OUT OF ACTION: " + name + " can't be sent home from here - marked.");
            sentHome = true; // asked already; its "may be flying" hold stays
        }
        if (pilotLinkedTo(name)) {
            ControlLink l = c.getLink();
            boolean home = !sentHome && de.droiddrone.pc.SendHome.answersArmed(l, MonoClock.ms()); // Q-3: RTL first
            if (!sentHome && !confirmEndWhileArmed("Mark " + name + " OUT OF ACTION", home)) return false;
            if (home) {
                logLine("OUT OF ACTION: " + name + " sent home (RTL).");
                de.droiddrone.pc.SendHome.start(l, () -> connection == c, this::logLine, linked -> {
                    // 2026-11-25 (test day, AG-TIDY): the link changed while it went home - marked all the same, no link
                    // ended (before: never, nothing said); a link to this drone again is the pilot's
                    if (linked || !pilotLinkedTo(name)) markOutOfAction(name, why, true);
                    else logLine("OUT OF ACTION: " + name + " linked again - not marked.");
                });
                return true;
            }
            logLine("OUT OF ACTION: link to " + name + " ended.");
            disconnect();
        }
        outOfAction.put(name, System.currentTimeMillis());
        saveOutOfAction();
        boolean held = !sentHome && PossiblyFlying.pc().markDown(name); // Q-3: sent home, it still flies: held
        logLine(name + ": OUT OF ACTION - " + ("lost".equals(why) ? "LOST DRONE" : "marked by the pilot") + "."
                + (held ? " Not flying any more: downloads resume." : ""));
        if (fleets != null) {
            fleets.outOfAction(name);
            logLine(name + ": DEEP SLEEP queued, check every " + de.droiddrone.common.FleetProtocol.OUT_OF_ACTION_CHECK_MIN + " min. Beeper stays on.");
        }
        updatePhoneList();
        return true;
    }

    /**
     * The PHONE list without OUT OF ACTION drones (1.0.52), but the chosen one (1.0.71; up to 1.0.70 only while it
     * was still linked): the list always shows the drone PILOT UAV means.
     */
    static List<Names.Entry> offeredPhones(List<Names.Entry> all, Set<String> outNames, String chosen) {
        List<Names.Entry> out = new ArrayList<>(all);
        out.removeIf(e -> outNames.contains(e.name()) && !e.name().equalsIgnoreCase(chosen));
        return out;
    }

    /** 1.0.71: what this PC last knew of every phone (MAP TOOLS > DATA > LAST KNOWN reads it). */
    de.droiddrone.pc.LastKnown lastKnown() {
        return lastKnown;
    }

    /** FLEET's detail line for a phone: "LAST 32V NM 97254 42617  12 MIN" (the grid as the map writes grids), or null. */
    String lastKnownLine(String phone) {
        de.droiddrone.pc.LastKnown.Entry k = lastKnown.get(phone);
        if (k == null || !k.hasPlace()) return null;
        return "LAST " + Coordinates.format(coordinateFormat == null ? Coordinates.Format.MGRS : coordinateFormat, k.lat(), k.lon())
                + "  " + de.droiddrone.pc.LastKnown.age(System.currentTimeMillis() - k.placeAt());
    }

    /** The pilot's Clear OUT OF ACTION (map or fleet right-click). */
    void clearOutOfActionByPilot(String name) {
        clearOutOfAction(name, "cleared");
    }

    /** The pilot's Clear (1.0.71: the only way - being heard again no longer clears it): no longer OUT OF ACTION. */
    private void clearOutOfAction(String name, String why) {
        if (name == null) return;
        String key = null;
        for (String k : outOfAction.keySet()) if (k.equalsIgnoreCase(name)) key = k;
        if (key == null || outOfAction.remove(key) == null) return;
        saveOutOfAction();
        if (fleets != null) fleets.outOfActionCleared(name);
        logLine(name + ": OUT OF ACTION cleared - " + why + ".");
        SwingUtilities.invokeLater(this::updatePhoneList); // offered in the PHONE list again
    }

    boolean isOutOfAction(String name) {
        if (name == null) return false;
        for (String k : outOfAction.keySet()) if (k.equalsIgnoreCase(name)) return true;
        return false;
    }

    private long itsDownCheckedAt;

    /**
     * Once a second: while only a drone lost armed holds this PC back (PossiblyFlying, no link here saying armed), the
     * LINK card says why and offers IT'S DOWN - RESUME.
     */
    private void refreshItsDown() {
        long now = MonoClock.ms();
        if (now - itsDownCheckedAt < 1000) return;
        itsDownCheckedAt = now;
        PossiblyFlying flag = PossiblyFlying.pc();
        boolean show = flag.resumable();
        String why = show ? flag.reason() : null;
        boolean rover = heldIsRover(flag); // 3 Dec: a rover lost armed in ground words
        if (why != null) itsDownLine.setText("<html><div style='width:220px'>Downloads slowed: " + groundWords(why, rover) + ".</div></html>");
        itsDownButton.setText(rover ? "Stopped - resume" : "It's down - resume");
        if (shown(itsDownButton) != show) {
            show(itsDownButton, show);
            show(itsDownLine, show);
            itsDownButton.getParent().revalidate();
        }
    }

    /** 3 Dec: the vehicle this PC's lost-armed flag holds for is a rover (by its name). */
    private static boolean heldIsRover(PossiblyFlying flag) {
        PossiblyFlying.Hold h = flag.why();
        return h != null && isRoverName(h.drone());
    }

    /** 3 Dec: the flag's reason in ground words for a rover ("a drone here may be flying" is no rover's). */
    static String groundWords(String why, boolean rover) {
        if (why == null || !rover) return why;
        return why.replace("a drone here may be flying", "a rover here may still be moving")
                .replace("a drone here is flying", "a rover here is moving");
    }

    /**
     * IT'S DOWN - RESUME (the LINK card, an overwatch card): the pilot knows the drone lost armed is on the ground, so
     * this PC's lost-drone window ends - map tiles, overwatch previews and clips go on. Asks first; never touches a link
     * here that says armed, nor arming or the sticks.
     */
    void itsDownResume(Component parent) {
        PossiblyFlying flag = PossiblyFlying.pc();
        boolean rover = heldIsRover(flag); // 3 Dec: a rover lost armed in ground words
        String why = groundWords(flag.reason(), rover), title = resumeWords(rover ? List.of(flag.why().drone()) : List.of())[0];
        if (!flag.resumable()) {
            PossiblyFlying.Hold hold = flag.why();
            boolean notKnown = hold != null && hold.notKnown(); // F-062: a link that hasn't read it yet doesn't "say armed"
            if (why != null) Dialogs.message(parent, why + (notKnown ? ".\nA link here doesn't know yet: waits until DISARMED."
                    : ".\nA link here says armed: waits until DISARMED."), title, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String[] options = {title, "Cancel"};
        int choice = Dialogs.option(parent, why + (rover ? ".\n\nIs that rover stopped (disarmed or found)?\nDownloads resume. Nothing is sent to it."
                        : ".\n\nIs that drone on the ground (disarmed or found)?\nDownloads resume. Nothing is sent to any drone."),
                title, JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[1]);
        if (choice != 0) return;
        List<String> drones = flag.resume();
        logLine(resumeWords(drones)[1]); // 3 Dec: a rover's in ground words
        itsDownCheckedAt = 0;
        refreshItsDown();
    }

    /** The link GUIDED is handed back to the pilot on, and its rule (one per connection). */
    private ControlLink handBackLink;
    private de.droiddrone.pc.GuidedHandBack guided;
    private de.droiddrone.pc.ArduVehicle handBackVehicle;

    /** GUIDED on take-over goes to POS HOLD (GuidedHandBack): in GUIDED the sticks do nothing. */
    private void guidedToPosHold(ControlLink link, long now) {
        if (link.isSpectator() || link.isWatchOnly()) return;
        de.droiddrone.pc.ArduVehicle vehicle = link.vehicle();
        if (vehicle == null) return; // rover work: a rover's link, its FC not known yet - no mode of a copter's sent to it
        if (link != handBackLink || vehicle != handBackVehicle) { // anew once the vehicle is known
            handBackLink = link;
            handBackVehicle = vehicle;
            guided = new de.droiddrone.pc.GuidedHandBack(vehicle);
        }
        FcTelemetry t = link.getTelemetry();
        FcTelemetry.Status st = t.getStatus();
        boolean armed = t.fromArduPilot() && st != null && now - st.receivedAt() < 2000 && st.armed();
        // S9 (review 2026-11-25): asked again until telemetry shows POS HOLD, the pilot told if it never does
        switch (guided.step(armed, t.getArduMode(), fleetOps.newLeadLeaving(), now)) {
            case SEND -> link.sendFcCommand(de.droiddrone.common.FcCommand.mode(guided.sendMode()));
            case TAKEN -> logLine("Taken over in GUIDED: " + vehicle.modeName(guided.sendMode()) + " - fly it.");
            case FAILED -> logLine("Taken over in GUIDED: " + vehicle.modeName(guided.sendMode()) + " not taken in "
                    + de.droiddrone.pc.GuidedHandBack.GIVE_UP_MS / 1000 + " s - move the mode switch to fly it.");
            default -> { }
        }
        String stuck = guided.why();
        if (stuck != null) fleetOps.safetyNotice(stuck);
    }

    /** 1.0.71: why the drone is not armed while ARM is on - said once in the log (ArmWhy). */
    private final de.droiddrone.pc.ArmWhy armWhy = new de.droiddrone.pc.ArmWhy();

    /** The link dropped (or the FC went) within a few minutes of the drone being armed: LOST DRONE comes up. */
    private void refreshLostDrone(ControlLink link, ControlLink.State state) {
        long now = MonoClock.ms();
        FcTelemetry.Status st = link.getTelemetry().getStatus();
        RcSession flying = link.isSpectator() || state != ControlLink.State.READY ? null : session;
        if (flying != null) { // the pilot: a drone that would not arm "showed nothing"
            boolean fresh = st != null && now - st.receivedAt() < 2000;
            String held = flying.armHeldWhy(); // ARM turned on with the throttle up: held off here, the pilot told why
            // 2026-11-24, the pilot: "When trying to arm without prearm the user needs to get an OSD warning" (and the
            // throttle's) - on the OSD while it holds, the log says it once
            // S10 (review 2026-11-25): and ARM kept on (the latch) - RcSession.osdWhy
            String osd = flying.osdWhy();
            if (osd == null) osd = flying.modeKeptWhy(); // Q-4 (2026-11-25, AG-LINK): taken over in the air, its mode kept
            if (osd != null) fleetOps.safetyNotice(osd);
            String why = armWhy.check(flying.isArmSwitchOn() || flying.isArduArmSwitchOn(), held != null ? held : flying.waitingFor(), fresh, fresh && st.armed(),
                    fresh ? st.blockers().stream().map(FcTelemetry.Blocker::osdName).toList() : List.of(),
                    st != null && st.isArduPilot() ? "ArduPilot" : "Betaflight", now);
            if (why != null) logLine(why);
            guidedToPosHold(link, now);
        }
        boolean armedNow = st != null && st.armed() && now - st.receivedAt() < 2000;
        if (armedNow) {
            lastArmedAt = now;
            de.droiddrone.pc.flights.FlightRecord record = flightRecord;
            if (record != null) record.armed(System.currentTimeMillis()); // 1.0.71: an armed flight is one to keep
        }
        boolean dropped = !link.isSpectator() && (state != ControlLink.State.READY || link.isFcLost() || link.isLinkStalled());
        // how the flight ends if it ends now: the link gone while it was armed (or just had been) and not back since
        if (dropped && lastArmedAt != 0 && now - lastArmedAt < LOST_DRONE_WINDOW_MS) lostWhileArmed = true;
        else if (!dropped) lostWhileArmed = false;
        boolean inWindow = !link.isSpectator() && lastArmedAt != 0 && now - lastArmedAt < LOST_DRONE_WINDOW_MS && track != null && !track.isEmpty();
        // 1.0.64: only once it has lasted, and then it stays through a link that flickers back (LostDroneShow)
        boolean show = lostDroneShow.update(dropped, inWindow, now);
        if (show && !shown(lostDroneButton)) logLine(LostDroneAsk.atLoss(st).offered()); // Q-002: says that the button ends the link
        if (shown(lostDroneButton) != show) {
            show(lostDroneButton, show);
            if (!show) lostDroneButton.setText("Lost drone");
            lostDroneButton.getParent().revalidate();
        }
    }

    private final LostDroneShow lostDroneShow = new LostDroneShow();

    /**
     * 1.0.64: when the red LOST DRONE button shows. It came up the moment the link stalled (0.3 s) and went with the
     * next packet: in weak coverage it popped in and out, pushing the LINK card's rows about - and one click ends the
     * link. Now only after the link has been down (not ready, stalled or the FC lost) for {@link #SHOW_AFTER_MS} on
     * end - a good moment under {@link #BLIP_MS} doesn't start the count again - and, once up, it stays until the link
     * has been good for {@link #HIDE_AFTER_MS} on end (or the lost-drone window is over). Pure: times are passed in.
     */
    static final class LostDroneShow {
        static final long SHOW_AFTER_MS = 5000, HIDE_AFTER_MS = 10_000, BLIP_MS = 1000;
        private long downSince = -1, goodSince = -1;
        private boolean shown;

        /**
         * @param down     the link isn't carrying the sticks now (not ready, stalled, or the FC lost)
         * @param inWindow armed within the lost-drone window, with a position to show
         * @return whether the button shows
         */
        boolean update(boolean down, boolean inWindow, long now) {
            if (!inWindow) {
                reset();
                return false;
            }
            if (down) {
                if (downSince < 0) downSince = now;
                goodSince = -1;
                if (now - downSince >= SHOW_AFTER_MS) shown = true;
            } else {
                if (goodSince < 0) goodSince = now;
                if (now - goodSince >= BLIP_MS) downSince = -1; // really back: the next loss counts from its start
                if (shown && now - goodSince >= HIDE_AFTER_MS) shown = false;
            }
            return shown;
        }

        void reset() {
            downSince = -1;
            goodSince = -1;
            shown = false;
        }
    }

    /**
     * 1.0.64: the link is in fact up - ready, the phone heard, the FC heard, its status fresh: LOST DRONE (still shown
     * from the loss before) asks before it ends such a link.
     * @param statusAgeMs since the FC's last status; -1 none
     */
    static boolean linkBack(ControlLink.State state, boolean stalled, boolean fcLost, long statusAgeMs) {
        return state == ControlLink.State.READY && !stalled && !fcLost && statusAgeMs >= 0 && statusAgeMs < 2000;
    }

    /**
     * F-062: the link is up again and the phone heard, but the flight controller's first status since isn't here yet
     * (the one of before the loss is old): the moments right after a reconnect. LOST DRONE asks then too - it ended
     * such a link at once, as if it were still down.
     */
    static boolean linkUpUnread(ControlLink.State state, boolean stalled, boolean fcLost, long statusAgeMs) {
        return state == ControlLink.State.READY && !stalled && !fcLost && !(statusAgeMs >= 0 && statusAgeMs < 2000);
    }

    /**
     * Q-002 (the maintainer, 2026-11-22: "Ask once, only when the drone was armed at the loss"): what LOST DRONE asks
     * before it ends the link. With the link down it was one click - no more reconnecting, OUT OF ACTION, its phone
     * told to sleep - also for a drone that was armed as the link went and may be coming home on its GPS rescue: not
     * to be taken back until PILOT UAV was pressed again. One question at most, "keep" the default; with the flight
     * controller's last word DISARMED, none, as ever. Pure: the window hands in what its link says.
     */
    enum LostDroneAsk {
        /** The link is down and the flight controller's last word was DISARMED: ended at the one click. */
        NOTHING,
        /** The link is up again (1.0.64; F-062: also before its first status). */
        LINK_BACK,
        /** The link is down and the flight controller's last word was ARMED. */
        ARMED_AT_LOSS,
        /** The link is down and whether the drone was armed was not read (F-062: not known counts as armed). */
        NOT_KNOWN_AT_LOSS;

        /** @param last the flight controller's last status on this link, or null */
        static LostDroneAsk of(ControlLink.State state, boolean stalled, boolean fcLost, FcTelemetry.Status last, long now) {
            long age = last == null ? -1 : now - last.receivedAt();
            return linkBack(state, stalled, fcLost, age) || linkUpUnread(state, stalled, fcLost, age) ? LINK_BACK : atLoss(last);
        }

        /** What the flight controller last said before the link went: its last status, however old. */
        static LostDroneAsk atLoss(FcTelemetry.Status last) {
            if (last != null && last.armed()) return ARMED_AT_LOSS;
            return last != null && last.armedKnown() ? NOTHING : NOT_KNOWN_AT_LOSS;
        }

        String title() {
            return this == ARMED_AT_LOSS ? "Lost drone while armed?" : this == NOT_KNOWN_AT_LOSS ? "Lost drone - armed?" : "Lost drone";
        }

        /** The question; null when nothing is asked. */
        String question() {
            String ends = "\nLost drone ends the link: no more reconnecting, and it is marked OUT OF ACTION.";
            return switch (this) {
                case NOTHING -> null;
                case LINK_BACK -> "Link is back. End it and mark the drone lost?";
                case ARMED_AT_LOSS -> "The drone was armed when the link was lost: it may still be flying." + ends;
                case NOT_KNOWN_AT_LOSS -> "Not known if the drone was armed when the link was lost." + ends;
            };
        }

        /**
         * Q-3 (2026-11-25, the pilot): an ArduPilot drone that still answers, armed, is sent home (RTL) first
         * (SendHome) - said in the question.
         */
        String question(boolean sentHome) {
            String q = question();
            return q != null && sentHome ? q + "\nIt is sent home (RTL) first." : q;
        }

        /** The default answer's button. */
        String keep() {
            return this == LINK_BACK ? "Keep flying" : "Keep trying";
        }

        /** For the log, after "LOST DRONE": what the pilot confirmed it in. */
        String confirmedIn() {
            return this == ARMED_AT_LOSS ? "while armed" : "with the armed state not known";
        }

        /** The log's line when the button comes up, by what the flight controller last said: plain that it ends the link. */
        String offered() {
            String button = " LOST DRONE ends the link and shows the last position.";
            return (this == ARMED_AT_LOSS ? "Link lost while armed." : this == NOT_KNOWN_AT_LOSS ? "Link lost, armed not known." : "Link lost.") + button;
        }
    }

    /**
     * The LINK card says LINK STALLED once the phone has been silent this long (ControlLink.isLinkStalled is true from
     * 0.3 s; the card waits a little longer so one late packet on 4G doesn't blink it) - when it was first seen silent.
     */
    static final long CARD_STALL_MS = 500;
    private long stallSeenAt;

    /** The LINK card's words for a link that is up: LINK STALLED, FC LOST (red) or LINK READY (green). */
    static String readyPill(long stalledMs, boolean fcLost, int spectators) {
        String watching = spectators > 0 ? " +" + spectators + " WATCHING" : "";
        if (stalledMs >= CARD_STALL_MS) return "LINK STALLED" + watching;
        if (fcLost) return "FC LOST" + watching;
        return "LINK READY" + watching;
    }

    /** How long after the last armed report a dropped link still counts as a lost drone. */
    private static final long LOST_DRONE_WINDOW_MS = 10 * 60_000;

    /** The phone list and CONNECT AS: only while not connected (1.0.39, the pilot) - the room goes to the minimap. */
    private JComponent linkFields;

    /**
     * 1.0.64: the button that ends this link, by its name on the card (the texts said "disconnect": no such button).
     * I-010: STOP until this connection's first LINK READY; a sleeper waited for keeps the words it had.
     */
    String endLinkButton() {
        Connection c = connection;
        return endLinkButton(c != null && c.getLink().isSpectator(), c == null || c.getLink().wasEverReady() || power.phoneAsleep);
    }

    static String endLinkButton(boolean watching) {
        return endLinkButton(watching, true);
    }

    static String endLinkButton(boolean watching, boolean linkWasUp) {
        return watching ? "STOP WATCHING" : PowerController.endText(linkWasUp);
    }

    private void setLinkEditable(boolean editable) {
        if (linkFields != null && linkFields.isVisible() != editable) {
            linkFields.setVisible(editable);
            linkFields.revalidate();
        }
        phoneCombo.setEnabled(editable);
        roleCombo.setEnabled(editable);
        joystickCombo.setEnabled(editable);
        calibrateButton.setEnabled(editable);
        calibrateButton.setToolTipText(editable ? null : "Locked while connected: " + endLinkButton() + " first");
        refreshConnectText();
        connectButton.setBackground(editable ? Theme.ACCENT : Theme.BAD);
    }

    private boolean stanagEnabled() {
        return "true".equalsIgnoreCase(config.getString(StanagDialog.ENABLED_KEY));
    }

    /** The STANAG 4609 streams on or off (1.0.65: one per drone, see StanagController); the screen's OSD is taken for them while on. */
    private void setStanag(boolean on) {
        videoView.setOsdStreaming(on);
        stanagStreams.setOn(on);
        if (on) stanagPictures.start();
        else stanagPictures.stop();
    }

    private void openStanagSettings() {
        new StanagDialog(this, config, m -> {
            if (!save(m)) return;
            cameraView.configure(config);
            logLine("STANAG 4609: " + StanagDialog.target(config) + ", camera " + m.get(CameraView.HFOV_KEY)
                    + " deg wide, tilt " + m.get(CameraView.TILT_KEY) + " deg.");
            stanagStreams.restart(); // the new address / names from now
            refreshMap();
        }, stanagStreams::rows, stanagStreams::warning).setVisible(true);
    }

    /** What the STANAG streams are told of this window (1.0.65). */
    private final class StanagHost implements StanagController.Host {
        private Map<String, NameService.DronePosition> positions = Map.of();
        private long positionsAt;

        private NameService.DronePosition position(String phone) {
            long now = System.currentTimeMillis();
            if (now - positionsAt > 500 || now < positionsAt) { // once a refresh, not once a drone
                Map<String, NameService.DronePosition> m = new HashMap<>();
                for (NameService.DronePosition d : nameService.dronePositions()) m.put(d.name().toLowerCase(Locale.ROOT), d);
                positions = m;
                positionsAt = now;
            }
            return positions.get(phone.toLowerCase(Locale.ROOT));
        }

        @Override
        public List<FleetCards.Card> cards() {
            return fleets == null ? null : FleetCards.markBlind(fleets.cards(), MainWindow.this::isBlind);
        }

        /** The phone this PC's own pilot link was to last, and when it was last seen up (wall ms). */
        private String flownHere;
        private long flownHereAt;

        @Override
        public String livePhone() {
            Connection c = connection;
            if (c == null) return null;
            String phone = c.getLink().isSpectator() ? c.getLink().getPilotPhone() : config.getString(Names.PHONE_NAME_KEY);
            if (phone == null || phone.isEmpty()) return null;
            if (!c.getLink().isSpectator()) {
                flownHere = phone;
                flownHereAt = System.currentTimeMillis();
            }
            return phone;
        }

        @Override
        public boolean spectating() {
            Connection c = connection;
            return c != null && c.getLink().isSpectator();
        }

        @Override
        public VideoPipeline liveVideo() {
            return connection == null ? null : video;
        }

        @Override
        public StanagFeed.Osd liveOsd() {
            return new StanagFeed.Osd() {
                public OsdRenderer.Data data() { return videoView.lastOsdData(); }
                public OsdLayout layout() { return videoView.shownLayout(); } // round 7: a rover's stream as its picture - no mAh/km, no flying elements
                public boolean flipX() { return videoView.isMirror() != videoView.isUpsideDown(); }
                public boolean flipY() { return videoView.isUpsideDown(); }
                public double displayMs() { return videoView.displayMs(); }
            };
        }

        @Override
        public java.util.function.LongFunction<de.droiddrone.pc.video.Klv.Frame> liveKlv(String phone) {
            Connection c = connection;
            if (c == null) return null;
            ControlLink link = c.getLink();
            String mission = config.getString(StanagDialog.MISSION_KEY).trim(), country = StanagDialog.country(config);
            return ms -> cameraView.klv(ms, link.getTelemetry(), track, mission, country, phone);
        }

        @Override
        public List<StanagController.Tile> tiles() {
            List<StanagController.Tile> out = new ArrayList<>();
            String mission = config.getString(StanagDialog.MISSION_KEY).trim(), country = StanagDialog.country(config);
            for (TileFeed f : tileFeeds) {
                String phone = f.phone();
                boolean calibrated = compassCalibrated(phone);
                out.add(new StanagController.Tile(phone, f.video(), () -> tileOsd.get(phone), ms -> {
                    FcTelemetry.Observed ob = f.link().telemetry().getObserved();
                    if (ob == null || !ob.position().hasPosition()) return null; // the network's word on its place instead
                    de.droiddrone.common.Observe.Position p = ob.position();
                    double nan = Double.NaN;
                    return new de.droiddrone.pc.video.Klv.Frame(ms * 1000, mission, phone, CameraView.SENSOR,
                            HeadingChoice.choose(p, calibrated).deg(), nan, nan, nan, p.lat, p.lon, nan,
                            p.hfovDeg > 0 ? p.hfovDeg : nan, nan, nan, nan, nan, nan, nan, nan, nan, null, country);
                }));
            }
            return out;
        }

        @Override
        public List<OverwatchHub.View> views() {
            return overwatch.views();
        }

        @Override
        public ClipIndex clips() {
            return overwatch.index();
        }

        @Override
        public StanagKlv.Place place(String phone, boolean overwatching) {
            NameService.DronePosition d = position(phone);
            CameraFootprint.View sector = null;
            if (overwatching) { // its sector as the map draws it (the pilot: "transferred with the data as well")
                for (OverwatchHub.Watched w : overwatch.watched()) {
                    if (w.drone().equalsIgnoreCase(phone) && w.pose() != null) sector = watchedView(w.pose());
                }
            }
            if (d != null) return new StanagKlv.Place(d.position().lat(), d.position().lon(), Double.NaN, d.headingDeg(), sector);
            if (sector != null) return new StanagKlv.Place(sector.pose().lat(), sector.pose().lon(), Double.NaN, sector.pose().headingDeg(), sector);
            return StanagKlv.Place.UNKNOWN;
        }

        @Override
        public String flownBy(String phone) {
            NameService.DronePosition d = position(phone);
            if (d == null || !d.position().flown() || System.currentTimeMillis() - d.at() > 30_000) return null;
            // its last answer says "flown" - by this PC, until a moment ago: that word is stale, not another PC's
            if (phone.equalsIgnoreCase(flownHere) && System.currentTimeMillis() - flownHereAt < 60_000) return null;
            String pilot = d.position().pilotIp().isEmpty() ? null : names.nameAt(d.position().pilotIp());
            if (pilot != null && pilot.equalsIgnoreCase(nameService.ownName())) return null;
            return pilot == null ? "" : pilot;
        }

        @Override
        public boolean upsideDown(String phone) {
            return cameraTurn.upsideDown(phone);
        }

        @Override
        public boolean virtual(String phone) {
            Names.Entry e = names.get(phone);
            return e != null && e.isVirtual();
        }

        @Override
        public OsdLayout osdLayout() {
            return videoView.getOsdLayout();
        }

        @Override
        public Map<String, String> otherStreams() {
            return nameService.stanagStreams();
        }

        @Override
        public void log(String line) {
            logLine(line);
        }

        @Override
        public void save(Map<String, String> settings) {
            MainWindow.this.save(settings);
        }
    }

    /**
     * 1.0.64: in memory at once (getString has it from here on), the file on the writer's thread, one after another in
     * the order asked. Every save read the file, wrote it and moved it into place (up to three tries, 40 ms apart) on
     * the Swing thread - also the ones other phones' check-ins bring while a drone is flown. A write that fails is
     * said in the log; this run keeps the change.
     * @return true (callers took false for "not saved": nothing here fails any more)
     */
    boolean save(Map<String, String> updates) {
        Map<String, String> copy = new LinkedHashMap<>(updates); // the caller's map may change after this
        config.apply(copy);
        try {
            settingsWriter.execute(() -> writeSettings(copy));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            writeSettings(copy); // closing: the writer has ended - written here
        }
        return true;
    }

    private void writeSettings(Map<String, String> updates) {
        try {
            config.write(configFile, updates);
        } catch (IOException e) {
            logLine("Could not save settings: " + e.getMessage());
        }
    }

    OsdLayout osdLayout() {
        return videoView.getOsdLayout();
    }

    /** SETTINGS > OSD: shows on the live OSD at once (also in the popped-out video) and is saved. */
    void setOsdLayout(OsdLayout layout) {
        videoView.setOsdLayout(layout);
        save(layout.toSettings()); // the whole file, on every switch or drag: on the writer's thread (save)
    }

    /** Writes settings in the background, one after another (in order). */
    private final ExecutorService settingsWriter = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "settingsWriter");
        t.setDaemon(true);
        return t;
    });

    /** The window's place, a moment after it moved, resized, maximized or came back: off the Swing thread (save). */
    private void saveMainBounds() {
        String v = mainBounds.current();
        if (v != null) save(Map.of(MAIN_BOUNDS_KEY, v));
    }

    /**
     * 1.0.64: a video pipeline ends here, off the Swing thread, one after another: its close waits for the recording's
     * end (up to 2 s) and for its own thread (up to 1 s), and the window stood still for it at every disconnect.
     */
    private final ExecutorService videoCloser = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "videoCloser");
        t.setDaemon(true);
        return t;
    });
    /** The last pipeline's close, while it runs. */
    private volatile java.util.concurrent.Future<?> videoClosing;
    /** A close is waited for this long at most: the recording's end (up to 2 s) and the pipeline's thread (1 s), and a little. */
    private static final long VIDEO_CLOSE_MS = 3500;

    /** The pipeline (already off the window's field) to its end; null: nothing. */
    private void closeVideo(VideoPipeline old) {
        if (old == null) return;
        try {
            videoClosing = videoCloser.submit(() -> {
                old.close();
                // a picture it handed over while it ended: off again, unless a new connection has the view by now
                SwingUtilities.invokeLater(() -> {
                    if (video == null && connection == null) videoView.clear();
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            old.close(); // closing: here
        }
    }

    /**
     * Waits for a pipeline still ending: a connection right after a disconnect must not share the view with it, and
     * the exit and the tour's clean-up need its recording closed whole.
     * @return whether one was still ending
     */
    private boolean awaitVideoClosed(long maxMs) {
        java.util.concurrent.Future<?> f = videoClosing;
        if (f == null || f.isDone()) return false;
        try {
            f.get(maxMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) {
            // it ends when it ends: the link it showed is closed, nothing more comes from it
        }
        return true;
    }

    private void shutdown() {
        shutdown(null);
    }

    /** @param beforeExit run once the settings are written and before the app exits (Reset setup), or null */
    private void shutdown(Runnable beforeExit) {
        if (demo != null) endDemo(); // its settings put back before they are written out
        stanagPictures.stop();
        stanagStreams.close(); // every STANAG stream ended whole, before the videos they tap
        phoneWatch.shutdownNow();
        nameService.stop();
        overwatch.close();
        mirror.close();
        if (popOut != null) popOut.dispose();
        if (observation != null) stopObservation();
        backToGrid = false;
        if (connection != null) disconnect();
        lastKnown.flush(); // 1.0.71: every phone's last place on disk before the exit
        awaitVideoClosed(VIDEO_CLOSE_MS); // 1.0.64: the pipeline ends on its own thread - its recording whole before the exit
        if (osdRecorder != null) osdRecorder.finish(3000); // the file with the OSD closed whole, not cut off by the exit
        if (osdEncoders != null) osdEncoders.close(); // 2026-12-01 (Q-109, F-248): the copy's encoder process, once its file is closed
        settingsWriter.shutdown(); // what is queued (the OSD layout, the window's place) reaches the file before the exit
        try {
            settingsWriter.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        AppLog.drain(2000); // the last lines ("Installing ...") reach the file before the exit
        if (beforeExit != null) beforeExit.run();
        // the window goes first, then the main thread exits: exiting while this thread was still taking the window
        // down (its drop targets) deadlocked in Windows' toolkit shutdown - the process stayed, with no window
        dispose();
        service.stop(); // the main thread leaves its polling loop and exits the app
    }

    /**
     * The update helper's log from the last UPDATE: once per start, says in the log (and in a pop-up when it failed)
     * what happened after the app closed - the installer that ran, or why nothing was installed.
     */
    private void reportLastUpdate() {
        String result = SelfUpdate.takeHelperResult();
        if (result == null) return;
        logLine("Last update: " + result);
        if (!result.startsWith("OK")) {
            Dialogs.message(this, "<html>The last update did not install:<br>" + AsText.html(result)
                    + "<br><br>Press UPDATE again, or get the installer from the release page.</html>",
                    "Update", JOptionPane.WARNING_MESSAGE);
        }
    }

    // ---------------------------------------------------------------- OBSERVATION (1.0.48)

    /** CONNECT AS from the settings. */
    private String savedRole() {
        if (CONNECT_AS_OBSERVATION.equalsIgnoreCase(config.getString(Connection.CONNECT_AS_KEY))) return ROLE_OBSERVER;
        return Connection.watchOnly(config) ? ROLE_SPECTATOR : ROLE_PILOT;
    }

    private boolean observerRole() {
        return ROLE_OBSERVER.equals(roleCombo.getSelectedItem());
    }

    /** The drones chosen for observation, under CHOOSE DRONES. */
    private void showObserveChoice() {
        phoneLabel.setText("DRONES");
        ObserveSet set = ObserveSet.parse(config.getString(ObserveSet.KEY));
        String hint = set.size() == 0 ? "No drone chosen yet: CHOOSE DRONES picks up to " + ObserveSet.MAX + " idle ones."
                : String.join(", ", set.phones()) + "  (" + set.size() + " of " + ObserveSet.MAX + ")";
        phoneHint.setText(hintHtml(hint));
    }

    /** Why each phone can't be observed now (idle phones only; app pc.37 on); absent: it can. */
    private Map<String, String> observeRefusals(List<Names.Entry> phones) {
        Map<String, Names.Position> where = new HashMap<>();
        long now = System.currentTimeMillis();
        for (NameService.DronePosition d : nameService.dronePositions()) {
            if (now - d.at() < 30_000) where.put(d.name().toLowerCase(Locale.ROOT), d.position()); // a fresh word only
        }
        Map<String, String> out = new HashMap<>();
        for (Names.Entry e : phones) {
            Names.Position p = where.get(e.name().toLowerCase(Locale.ROOT));
            String why = isOutOfAction(e.name()) ? "OUT OF ACTION" : ObserveSet.refusal(p, e.version()); // 1.0.71: quiet in the fleet
            if (why != null && p != null && p.flown() && !p.pilotIp().isEmpty()) {
                String pilot = names.nameAt(p.pilotIp());
                if (pilot != null) why = pilot + " flies it";
            }
            if (why != null) out.put(e.name(), why);
        }
        return out;
    }

    /** CHOOSE DRONES: the picker; the set is remembered. */
    private void pickDrones() {
        ObserveSet current = ObserveSet.parse(config.getString(ObserveSet.KEY));
        List<Names.Entry> phones = names.list(Names.Kind.PHONE);
        Set<String> asleep = new HashSet<>();
        for (Names.Entry e : phones) if (e.ip() != null && power.isAsleep(e.ip())) asleep.add(e.name());
        List<String> chosen = ObservePicker.pick(this, phones, current, observeRefusals(phones), asleep, tourMarked);
        if (chosen == null) return;
        ObserveSet next = new ObserveSet();
        chosen.forEach(next::add);
        save(Map.of(ObserveSet.KEY, next.encode()));
        updatePhoneList();
        logLine(next.size() == 0 ? "Observation: no drone chosen." : "Observation: " + String.join(", ", next.phones()) + " chosen.");
    }

    private int volumeFor(String phone) {
        return ObservationSession.volume(config.getString(OBSERVE_VOLUME_KEY + "." + phone));
    }

    private boolean compassCalibrated(String phone) {
        return "true".equalsIgnoreCase(config.getString(HeadingChoice.calibratedKey(phone)));
    }

    /**
     * OBSERVE: the grid takes the video area, one tile per chosen phone that may be observed now (idle, app pc.37 on,
     * in the name map); a sleeping one is woken at its check-in. Nothing flies: no RcSession, no sticks, no Connect.
     */
    private void startObservation() {
        if (observation != null || connection != null) return;
        if (fullScreen != null) exitFullScreen();
        if (popOut != null) { // the picture's window goes first (its listener puts the video back), then the grid
            popOut.dispose();
            SwingUtilities.invokeLater(this::startObservation);
            return;
        }
        ObserveSet saved = ObserveSet.parse(config.getString(ObserveSet.KEY));
        if (saved.size() == 0) {
            pickDrones();
            saved = ObserveSet.parse(config.getString(ObserveSet.KEY));
            if (saved.size() == 0) return;
        }
        Map<String, String> refusals = observeRefusals(names.list(Names.Kind.PHONE));
        ObserveSet set = new ObserveSet();
        for (String p : saved.phones()) {
            Names.Entry e = names.get(p);
            String why = refusals.get(e == null ? p : e.name());
            if (why != null) logLine("Observation: " + p + " left out - " + why + ".");
            else if (e == null || e.ip() == null || e.ip().isEmpty()) logLine("Observation: " + p + " left out - not in the name map.");
            else set.add(e.name());
        }
        if (set.size() == 0) {
            Dialogs.message(this, "None of the chosen drones can be observed now (see the log).",
                    "Observation", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (demo != null) { // its sleeping and standby drones woken at once; this PC's word that they sleep goes with it
            for (String p : demo.observing(set.phones())) {
                String ip = names.ipOf(p);
                if (ip == null) continue;
                power.clear(ip);
                standbyPhones.remove(ip);
            }
        }
        ObservationAudio audio = new ObservationAudio(AlertSound::isPlaying,
                msg -> SwingUtilities.invokeLater(() -> logLine(msg)));
        ObservationGrid grid = new ObservationGrid(gridListener(), cameraTurn, videoView::getOsdLayout, videoView::isOsdEnabled);
        grid.setPhones(set.phones());
        // the selected tile's picture: this PC's NORMAL (its camera size at 30 fps, its bitrate limit)
        ObserverLink.Quality sharp = new ObserverLink.Quality(config.getCameraWidth(),
                config.getCameraHeight(), 30, Math.max(1000, config.getBitrateLimitMbps() * 1000));
        List<TileFeed> feeds = new ArrayList<>();
        long now = MonoClock.ms();
        List<String> mutedPhones = new ArrayList<>();
        try {
            for (int i = 0; i < set.size(); i++) {
                String phone = set.phones().get(i);
                Names.Entry e = names.get(phone);
                TileFeed f = new TileFeed(phone, InetAddress.getByName(e.ip()),
                        VirtualFleet.portOf(e.ip(), config.getPort()), config.getKey(), grid.sink(i), audio, sharp, msg -> SwingUtilities.invokeLater(() -> logLine(msg)));
                feeds.add(f);
                f.link().setDetection(detection.levelFor(phone)); // the drone's own setting (1.0.46): boxes on its tile
                boolean muted = mutedFor(phone);
                audio.setMuted(f.audioId(), muted);
                audio.setVolume(f.audioId(), volumeFor(phone) / 100f);
                if (muted) mutedPhones.add(phone); // asks no sound from the start
            }
        } catch (IOException | RuntimeException ex) {
            for (TileFeed f : feeds) {
                f.stopStream();
                f.release();
            }
            audio.close();
            logLine("Observation failed: " + ex.getMessage());
            Dialogs.message(this, ex.getMessage(), "Cannot observe", JOptionPane.WARNING_MESSAGE);
            return;
        }
        tileFeeds.clear();
        tileFeeds.addAll(feeds);
        observationAudio = audio;
        observationGrid = grid;
        observation = new ObservationSession(set, new ArrayList<>(feeds), audio::close);
        for (String phone : mutedPhones) observation.setMuted(phone, true, now - ObservationSession.MUTED_STOP_MS);
        observedNames = Set.copyOf(set.phones());
        hoveredTile = -1;
        Container home = videoHome();
        home.remove(videoView);
        home.add(grid, BorderLayout.CENTER);
        home.revalidate();
        home.repaint();
        setLinkEditable(false);
        for (String phone : set.phones()) wakeForObserving(phone, now); // 1.0.65: a phone in standby refuses an observer
        stanagStreams.refreshSoon(); // 1.0.65: each observed drone's STANAG stream carries its tile's video
        logLine("Observing " + String.join(", ", set.phones()) + ". Click a tile: sharp; double-click: enlarge; CONNECT on a tile flies it.");
    }

    private ObservationGrid.Listener gridListener() {
        return new ObservationGrid.Listener() {
            @Override
            public void select(int tile) {
                ObservationSession o = observation;
                if (o != null) o.select(tile);
            }

            @Override
            public void enlarge(int tile) {
                ObservationSession o = observation;
                if (o != null) o.toggleEnlarged(tile);
            }

            @Override
            public void connect(int tile) {
                connectFromGrid(tile);
            }

            @Override
            public void mute(int tile, boolean muted) {
                if (tile < 0 || tile >= tileFeeds.size() || observationAudio == null) return;
                TileFeed f = tileFeeds.get(tile);
                observationAudio.setMuted(f.audioId(), muted);
                ObservationSession o = observation;
                if (o != null) o.setMuted(f.phone(), muted, MonoClock.ms());
                save(Map.of(audioMutedKey(f.phone()), Boolean.toString(muted))); // the phone's own choice, as the pilot's MUTE
            }

            @Override
            public void volume(int tile, int volume, boolean done) {
                if (tile < 0 || tile >= tileFeeds.size() || observationAudio == null) return;
                TileFeed f = tileFeeds.get(tile);
                observationAudio.setVolume(f.audioId(), volume / 100f);
                if (done) save(Map.of(OBSERVE_VOLUME_KEY + "." + f.phone(), Integer.toString(volume)));
            }

            @Override
            public void hover(int tile) {
                hoveredTile = tile;
                observedMapAt = 0; // the cone stands out now, not at the next map refresh
            }
        };
    }

    /** The phones that were in standby when OBSERVE took them (1.0.65): back to standby when the grid ends. */
    private final Set<String> wokenForObserving = new HashSet<>();
    /** The phones said once to be too old to be observed from standby. */
    private final Set<String> observeTooOldSaid = new HashSet<>();

    /**
     * 1.0.65 + phone pc.52 (the pilot: "when trying to connect phone to the observing menu it does not work"):
     * DISCONNECT leaves a phone in standby, and a phone in standby refused every observer - its tile stayed empty.
     * From pc.52 the phone wakes for an observer by itself (its next request, a second on, streams); this PC notes
     * which phones it took out of standby, to rest them again when the grid ends. An older phone app can't be woken
     * without flying it (FLEET_MODE knows no "awake"): said once, with what to do.
     */
    private void wakeForObserving(String phone, long now) {
        if (fleets == null || !fleets.inStandby(phone)) return;
        Names.Entry e = names.get(phone);
        int build = e == null ? -1 : FcTelemetry.pcBuild(e.version());
        if (e != null && !e.isVirtual() && build >= 0 && build < ObserveSet.STANDBY_WAKE_BUILD) {
            if (observeTooOldSaid.add(phone)) {
                logLine(phone + ": in standby - its app (pc." + build + ") can't be observed from standby. Update it to pc."
                        + ObserveSet.STANDBY_WAKE_BUILD + " (UPDATE DRONE APP), or start DRAUPNE Flight again on the drone.");
            }
            return;
        }
        if (wokenForObserving.add(phone)) logLine(phone + ": in standby - woken for observation.");
    }

    /** The grid ends: the phones it woke rest in standby again - but not the one the pilot connects to. */
    private void restObserved(String except) {
        for (String phone : wokenForObserving) {
            if (phone.equalsIgnoreCase(except)) continue;
            if (fleets != null && fleets.ask(phone, ControlLink.POWER_STANDBY) == null) logLine(phone + ": back to standby.");
        }
        wokenForObserving.clear();
        observeTooOldSaid.clear();
    }

    /** STOP OBSERVING: every stream stopped, the picture area back to the single video. */
    private void stopObservation() {
        ObservationSession o = observation;
        if (o == null) return;
        o.stop();
        endObservationUi();
        restObserved(null);
        logLine("Observation stopped.");
    }

    private void endObservationUi() {
        observation = null;
        observedNames = Set.of();
        tileFeeds.clear();
        tileOsd.clear();
        stanagStreams.refresh(); // their STANAG streams back to their pages
        observationAudio = null;
        ObservationGrid grid = observationGrid;
        observationGrid = null;
        hoveredTile = -1;
        if (grid != null) grid.dispose();
        if (grid != null && grid.getParent() != null) {
            Container parent = grid.getParent();
            parent.remove(grid);
            parent.add(videoView, BorderLayout.CENTER);
            parent.revalidate();
            parent.repaint();
        }
        miniMap.setObserved(List.of(), null);
        miniMap.repaint();
        if (mapWindow != null) {
            mapWindow.map().setObserved(List.of(), null);
            mapWindow.map().repaint();
        }
        setLinkEditable(true);
    }

    /**
     * CONNECT on a tile: every stream stops at once (latency first), then the usual pilot connection to that phone -
     * its RcSession's gates (throttle low, the arm switch off) as always. DISCONNECT later offers the grid again.
     */
    private void connectFromGrid(int tile) {
        ObservationSession o = observation;
        if (o == null) return;
        if (mapper == null) { // the streams stay: nothing could fly yet
            Dialogs.message(this, "Controller mapping is not usable: " + mapperError + "\nRun Calibrate first.",
                    "Cannot connect", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String phone = o.connect(tile); // every stream stops here
        endObservationUi();
        restObserved(phone);
        if (phone == null) return;
        backToGrid = true;
        roleCombo.setSelectedItem(ROLE_PILOT);
        Names.Entry e = names.get(phone);
        save(Map.of(Names.PHONE_NAME_KEY, phone, IP_KEY, e == null || e.ip() == null ? "" : e.ip()));
        updatePhoneList();
        logLine("From the grid: connecting to " + phone + " as pilot. Throttle low, arm switch off first.");
        connect();
        if (connection == null) backToGrid = false; // nothing opened: the grid is a press of OBSERVE away
    }

    /** After a flight that began on the grid: the same set again, if the pilot wants. */
    private void offerBackToGrid() {
        if (connection != null || observation != null) return;
        int answer = Dialogs.confirm(this, "Back to the grid, same drones?", "Observation",
                JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer != JOptionPane.YES_OPTION) return;
        roleCombo.setSelectedItem(ROLE_OBSERVER);
        startObservation();
    }

    /** Every 33 ms with the rest: the tiles' figures, a phone that got a pilot leaving the grid, the map. */
    private void refreshObservation() {
        ObservationSession o = observation;
        ObservationGrid grid = observationGrid;
        if (o == null || grid == null) return;
        long now = MonoClock.ms();
        boolean invertPitch = "true".equalsIgnoreCase(config.getString(OSD_INVERT_PITCH_KEY));
        setPill("OBSERVING " + tileFeeds.size(), Theme.PANEL_2, Theme.TEXT);
        for (int i = tileFeeds.size() - 1; i >= 0; i--) {
            TileFeed f = tileFeeds.get(i);
            Observe.State st = f.link().state();
            if (st != null && st.state == Observe.ENDED_PILOT) {
                leaveGrid(i, "a pilot connected to it");
            }
        }
        for (int i = 0; i < tileFeeds.size(); i++) {
            TileFeed f = tileFeeds.get(i);
            ObserverLink l = f.link();
            String phone = f.phone();
            long last = l.lastPacketAt();
            boolean asleep = false;
            if (last == 0) {
                Names.Entry e = names.get(phone);
                asleep = e != null && e.ip() != null && power.isAsleep(e.ip());
            }
            String status = ObservationSession.tileStatus(l.state(), l.stateAt(), last, asleep, () -> {
                VideoPipeline.Stats vs = f.video().stats();
                return new int[]{vs.width(), vs.height(), vs.shownFps()};
            }, l.quality() != ObserverLink.Quality.GRID, now);
            FcTelemetry.Observed ob = l.telemetry().getObserved();
            HeadingChoice.Heading hd = HeadingChoice.choose(
                    ob == null ? null : ob.position(), compassCalibrated(phone));
            String note = ob == null ? null : hd.source() == HeadingChoice.Source.NONE ? "no heading"
                    : hd.approximate() ? "heading approx." : null; // F-035: "heading approximate" was cut to "heading approxi..." under a tile
            l.setAudioWanted(o.audioWanted(phone, now));
            ObservationAudio audio = observationAudio;
            OsdRenderer.Data osd = ObservationOsd.data(l.telemetry(), f.video().stats(), last, invertPitch, now);
            if (osd == null) tileOsd.remove(phone);
            else tileOsd.put(phone, osd); // 1.0.65: its STANAG stream draws the same figures
            Observe.State refused = l.state();
            if (refused != null && refused.state == Observe.REFUSED_POWER) wakeForObserving(phone, now); // put to standby meanwhile
            grid.update(i, new ObservationGrid.TileState(status, ObservationSession.speaking(audio, f.audioId(), l, now), o.isMuted(phone),
                    volumeFor(phone), note, l.telemetry().getMotion().shown(now), osd));
        }
        grid.setSelection(o.set().selected(), o.set().enlarged());
        refreshObservedMap(now);
    }

    /** A phone leaves the grid (a pilot connected to it): its tile goes, with a line why. It stays in the chosen set. */
    private void leaveGrid(int tile, String why) {
        ObservationSession o = observation;
        if (o == null || tile >= tileFeeds.size()) return;
        TileFeed f = tileFeeds.remove(tile);
        o.remove(f.phone());
        if (observationGrid != null) observationGrid.removeTile(tile);
        observedNames = Set.copyOf(o.set().phones());
        tileOsd.remove(f.phone());
        wokenForObserving.remove(f.phone()); // a pilot has it: not put to standby when the grid ends
        stanagStreams.refreshSoon();
        logLine(f.phone() + " left the grid: " + why + ". Stays chosen.");
    }

    /**
     * The observed phones on the minimap and the map window, five times a second: each one's marker and view cone in
     * its tile's colour and number, the hovered tile's cone stronger; a click on one selects its tile.
     */
    private void refreshObservedMap(long now) {
        if (now - observedMapAt < 200) return;
        observedMapAt = now;
        ObservationSession o = observation;
        if (o == null) return;
        List<MapView.Observed> marks = new ArrayList<>();
        for (int i = 0; i < tileFeeds.size(); i++) {
            TileFeed f = tileFeeds.get(i);
            FcTelemetry.Observed ob = f.link().telemetry().getObserved();
            if (ob == null || !ob.position().hasPosition() || now - ob.receivedAt() > 30_000) continue;
            Observe.Position p = ob.position();
            HeadingChoice.Heading hd = HeadingChoice.choose(p, compassCalibrated(f.phone()));
            int[] size = f.video().pictureSize();
            double aspect = size == null || size[1] <= 0 ? 16 / 9.0 : (double) size[0] / size[1];
            double hfov = p.hfovDeg > 1 ? p.hfovDeg : cameraView.hfovDeg();
            List<double[]> cone = cameraOnMap
                    ? ObservedCone.edge(p.lat, p.lon, p.altM, hd.deg(), hfov, cameraView.tiltDeg(), aspect)
                    : List.of();
            boolean selected = i == o.set().selected() || i == o.set().enlarged();
            boolean motion = !f.link().telemetry().getMotion().shown(now).isEmpty(); // its phone sees something move now
            marks.add(new MapView.Observed(i + 1, ObservationGrid.colour(i), p.lat, p.lon, hd.deg(), hd.approximate(), cone,
                    i == hoveredTile, selected, motion));
        }
        mirror.observed(marks); // the spectators' mirror (1.0.56)
        IntConsumer click = tile -> {
            ObservationSession s = observation;
            if (s != null && s.set().selected() != tile) s.select(tile);
        };
        miniMap.setObserved(marks, click);
        miniMap.repaint();
        if (mapWindow != null && mapWindow.isShown()) {
            mapWindow.map().setObserved(marks, click);
            mapWindow.map().repaint();
        }
    }

    // ---------------------------------------------------------------- periodic refresh

    /**
     * 1.0.64: the cards, lists, texts and the maps' feed are refreshed this often (every fifth round of the timer, 6 a
     * second). All of refresh() ran at the timer's 30 a second for ever, minimized or not; only the video, its HUD, the
     * sticks and the link's state need that, and those keep it. Under MotionBoxes.SOLID_MS (250), so the map's
     * detection marks still take every record of the phone's.
     */
    static final long SLOW_REFRESH_MS = 160;
    /** The last slow round (MonoClock); 0: the next refresh is one (a connect or disconnect shows at once). */
    private long slowRefreshedAt;

    /** Whether the slow parts are due in a refresh at now. */
    static boolean slowRefreshDue(long now, long lastAt) {
        return lastAt == 0 || now - lastAt >= SLOW_REFRESH_MS;
    }

    private void refresh() {
        mirror.tick(); // 1.0.56: this PC's view to its spectators, or the pilot PC's tiles here
        long now = MonoClock.ms();
        boolean slow = slowRefreshDue(now, slowRefreshedAt);
        if (slow) slowRefreshedAt = now;
        // minimized: the controller card isn't seen (the video may be, popped out) - its sticks and lines aren't drawn
        boolean seen = (getExtendedState() & JFrame.ICONIFIED) == 0;
        JoystickService.Snapshot snap = service.getSnapshot();
        if (seen) {
            refreshJoystickCombo(snap);
            refreshController(snap); // the sticks: every time
        }
        refreshLink(slow); // the link's state, its pill, the power modes, LOST DRONE: every time; its texts slow
        if (slow) refreshControllerLine(snap); // round 10
        if (slow) refreshPowerMarks();
        if (slow) { // fleet GU-5 / GU-9: the OSD's fleet figures, here at 4 a second - never in the picture's paint
            de.droiddrone.pc.ControlLink flown = flownLink();
            fleetOps.refreshOsd(flown == null ? null : flown.getTelemetry(), now);
        }
        alertSound.update(stickWarning(), System.currentTimeMillis());
        refreshAudio();
        refreshBeeper();
        refreshObservation();
        videoView.keepOsdFresh(); // a STANAG stream's (or a recording's) OSD goes on with this window minimized
        if (slow) refreshMap();
        if (slow) refreshGroupSigns(); // 2026-11-27 B9 (Q-99 demo): the group's signs at each of its reports, not once a second
        refreshOverwatch(slow);
        if (slow) refreshItsDown();
        // keeps the HUD (and the latency test's time code) live even when no video frames arrive
        if (connection != null || latencyMeter != null) videoView.repaint();
    }

    private void refreshJoystickCombo(JoystickService.Snapshot snap) {
        // rover work (e): the pad drives - its name in the field (it said "No controller", the frame pulsing red)
        de.droiddrone.pc.rover.RoverDriving pd = roverDriving;
        if (pd != null && pd.using() == de.droiddrone.pc.rover.RoverDriving.Use.KEYS) { // Rover: the keys drive, not "No controller"
            joystickCards.show(joystickSlot, "field");
            if (!"Keyboard (KEYS)".equals(joystickField.getText())) joystickField.setText("Keyboard (KEYS)");
            joystickField.setForeground(Theme.TEXT);
            joystickFrame = Theme.LINE;
            joystickField.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.LINE, 1),
                    BorderFactory.createEmptyBorder(0, 10, 0, 10)));
            joystickField.setToolTipText("The keys drive the rover");
            return;
        }
        if (pd != null && pd.using() == de.droiddrone.pc.rover.RoverDriving.Use.PAD && pd.padPresent() && pd.padName() != null) {
            joystickCards.show(joystickSlot, "field");
            String text = pd.padName() + " (pad)";
            if (!text.equals(joystickField.getText())) joystickField.setText(text);
            joystickField.setForeground(Theme.TEXT);
            if (!Theme.LINE.equals(joystickFrame)) {
                joystickFrame = Theme.LINE;
                joystickField.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.LINE, 1),
                        BorderFactory.createEmptyBorder(0, 10, 0, 10)));
            }
            joystickField.setToolTipText("The pad drives the rover");
            return;
        }
        List<Joystick.Info> list = snap.joysticks();
        // nothing to choose between: a plain field with the controller's name (or that there is none)
        boolean choice = list.size() > 1;
        joystickCards.show(joystickSlot, choice ? "combo" : "field");
        if (!choice) {
            String text = list.isEmpty() ? "No controller" : list.get(0).name();
            if (!text.equals(joystickField.getText())) joystickField.setText(text);
            joystickField.setForeground(list.isEmpty() ? Theme.WARN : Theme.TEXT);
            // no controller: the field's frame pulses red
            Color frame = list.isEmpty() ? Theme.alpha(Theme.ACCENT, Math.round(60 + 195 * pulse())) : Theme.LINE;
            if (!frame.equals(joystickFrame)) {
                joystickFrame = frame;
                joystickField.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(frame, 1),
                        BorderFactory.createEmptyBorder(0, 10, 0, 10)));
            }
            joystickField.setToolTipText(list.isEmpty() ? null : "The only controller found");
        }
        DefaultComboBoxModel<Joystick.Info> model = (DefaultComboBoxModel<Joystick.Info>) joystickCombo.getModel();
        boolean same = model.getSize() == list.size();
        for (int i = 0; same && i < list.size(); i++) same = model.getElementAt(i).equals(list.get(i));
        if (same && Objects.equals(model.getSelectedItem(), snap.selected())) return;
        updatingCombo = true;
        if (!same) {
            model.removeAllElements();
            list.forEach(model::addElement);
        }
        model.setSelectedItem(snap.selected());
        updatingCombo = false;
    }

    /** 0..1, about twice a second: for things that blink to get attention. */
    private static float pulse() {
        return 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() / 160.0);
    }

    /** 2026-11-27 Q-99 demo: the controller card's line while DEMO's keys stand in for the radio and the sticks go out. */
    static final String DEMO_KEYS_LIVE = "RC OUTPUT: LIVE - DEMO KEYS";

    private void refreshController(JoystickService.Snapshot snap) {
        leftGimbal.setDisconnected(snap.selected() == null);
        rightGimbal.setDisconnected(snap.selected() == null);
        short[] channels = null;
        if (session != null) {
            channels = session.getLastChannels();
        } else if (mapper != null && snap.state() != null) {
            channels = mapper.map(snap.state().axes(), snap.state().buttons());
        }
        if (channels != null) {
            leftGimbal.setValues((int) channels[2], (int) channels[PcConfig.THROTTLE_INDEX]);
            rightGimbal.setValues((int) channels[0], (int) channels[1]);
        } else {
            leftGimbal.setValues(null, null);
            rightGimbal.setValues(null, null);
        }
        channelBars.setValues(channels, mapper == null ? 8 : Math.max(4, mapper.getChannelCount()));

        if (mapper == null) {
            setLabel(calibrationLabel, "MAPPING INVALID: " + mapperError, Theme.BAD);
        } else if (!calibrated) {
            setLabel(calibrationLabel, "NOT CALIBRATED - PRESS CALIBRATE", Theme.WARN);
        } else {
            setLabel(calibrationLabel, "CALIBRATED", Theme.OK);
        }

        de.droiddrone.pc.rover.RoverDriving padDrives = roverDriving;
        if (session != null && padDrives != null && padDrives.using() == de.droiddrone.pc.rover.RoverDriving.Use.PAD) {
            // rover work (the rover walk, 2026-12-02): the pad drives - it said NO CONTROLLER - PLUG IN THE RADIO in red
            if (!padDrives.padPresent()) setLabel(rcStateLabel, "PAD LOST - PLUG IT IN", Theme.alpha(Theme.BAD, Math.round(110 + 145 * pulse())));
            else if (session.isRcEnabled()) setLabel(rcStateLabel, "RC OUTPUT: LIVE (PAD)", Theme.OK);
            else setLabel(rcStateLabel, "PAD: CENTRE THE STICKS", Theme.WARN);
        } else if (session != null && padDrives != null && padDrives.using() == de.droiddrone.pc.rover.RoverDriving.Use.KEYS) {
            // Rover: the keys drive (KEYS) - not NO CONTROLLER in red
            setLabel(rcStateLabel, session.isRcEnabled() ? "RC OUTPUT: LIVE (KEYS)" : "KEYS: LET GO OF THE KEYS", session.isRcEnabled() ? Theme.OK : Theme.WARN);
        } else if (snap.selected() == null && session != null && session.isRcEnabled() && demoKeySticks() != null) {
            // 2026-11-27 Q-99 demo (the DEMO bench scene): DEMO's keys fly the drone - it blinked NO CONTROLLER - PLUG IN THE
            // RADIO (USB) in red the whole time the keys flew it
            setLabel(rcStateLabel, DEMO_KEYS_LIVE, Theme.OK);
        } else if (snap.selected() == null) {
            setLabel(rcStateLabel, RoverCardWords.noController(roverChosen()), Theme.alpha(Theme.BAD, Math.round(110 + 145 * pulse()))); // round 7 night: a rover's pad or radio
        } else if (session == null) {
            setLabel(rcStateLabel, "RC OUTPUT: NOT CONNECTED", Theme.MUTED);
        } else if (session.isRcEnabled()) {
            setLabel(rcStateLabel, "RC OUTPUT: LIVE", Theme.OK);
        } else {
            setLabel(rcStateLabel, rcOffLine(session.waitingFor()), Theme.WARN);
        }

        FcTelemetry.Status fc = connection == null ? null : connection.getLink().getTelemetry().getStatus();
        if (connection != null && connection.getLink().isFcLost()) {
            setLabel(fcStateLabel, "FC: NOT ON THE DEVICE - CHECK THE USB DATA CABLE", Theme.BAD);
        } else if (fc == null || MonoClock.ms() - fc.receivedAt() > 3000 || !fc.armedKnown()) {
            // F-062: nor a status read before the mode names came - it said DISARMED - READY TO ARM of a drone in the air
            ControlLink l = connection == null ? null : connection.getLink();
            setLabel(fcStateLabel, l == null ? " " : fcNoStatus(l.wasEverReady(), l.getState() == ControlLink.State.READY,
                    fc != null && fc.armedKnown()), Theme.MUTED);
        } else if (fc.armed()) {
            setLabel(fcStateLabel, "FC: ARMED" + (fc.activeModes().size() > 1 ? "  ·  " + String.join(" ", fc.activeModes()) : ""), Theme.BAD);
        } else if (fc.blockers().isEmpty()) {
            boolean unread = session != null && session.isArmSwitchUnknown(); // I-003: as the OSD's ARM SWITCH NOT READ
            setLabel(fcStateLabel, RoverCardWords.readyToArm(unread, roverConnected(), padDrives == null ? null : padDrives.using()), RoverCardWords.readyToArmColour(unread, roverConnected())); // round 7 night: a rover's own (no drone arm switch)
        } else {
            setLabel(fcStateLabel, "FC: ARMING BLOCKED BY " + fc.blockers().stream().map(FcTelemetry.Blocker::osdName)
                    .reduce((a, b) -> a + ", " + b).orElse("") + "  (DEVELOPER > RC CHECK)", Theme.WARN); // F-043: all in capitals
        }
    }

    /**
     * The card's line for a disarmed FC with nothing blocking: I-003 - with the radio's arm switch not read (no Drone
     * setup), it said READY TO ARM in green while the OSD said ARM SWITCH NOT READ - RUN DRONE SETUP.
     */
    static String readyToArmText(boolean armSwitchUnread) {
        return armSwitchUnread ? "FC: READY TO ARM - ARM SWITCH NOT READ" : "FC: DISARMED - READY TO ARM";
    }

    /** "%APPDATA%\DraupneLink\..." rather than a full path with the Windows user name in it. */
    static String shortPath(Path file) {
        String full = file.toAbsolutePath().toString();
        String appData = System.getenv("APPDATA");
        return appData != null && full.startsWith(appData) ? "%APPDATA%" + full.substring(appData.length()) : full;
    }

    // ---------------------------------------------------------------- updates

    /** Background, at start and every 6 hours: is there a newer release on GitHub? Only tells; installs nothing. */
    private void checkForUpdate() {
        String current = AppInfo.version();
        if ("dev".equals(current)) return;
        if (PossiblyFlying.now()) return; // nothing on the network while a drone here may fly: in 15 min again
        try {
            UpdateCheck.Release r = UpdateCheck.latest();
            if (!UpdateCheck.isNewer(r.version(), current)) return;
            SwingUtilities.invokeLater(() -> {
                if (updating) return;
                boolean first = update == null;
                update = r;
                updateButton.setText("UPDATE " + r.version());
                updateButton.setToolTipText(r.canInstall() && SelfUpdate.installedApp() != null
                        ? "DRAUPNE Link " + r.version() + " (you have " + current + "): installs and restarts"
                        : "DRAUPNE Link " + r.version() + " (you have " + current + "): opens the release page");
                updateButton.setVisible(true);
                if (first) logLine("DRAUPNE Link " + r.version() + " is out (you have " + current + "): press UPDATE.");
            });
        } catch (Exception e) {
            Log.log("Update check: " + e.getMessage()); // offline or GitHub unreachable: try later
        }
    }

    /**
     * UPDATE: download the new installer, check it, close, install and start again. Not while connected (it closes the
     * app). A portable or development copy, or a release without a checked installer, gets the release page instead.
     */
    private void startUpdate() {
        UpdateCheck.Release r = update;
        if (r == null) return;
        if (updating) {
            logLine("Update: already downloading.");
            return;
        }
        Path app = SelfUpdate.installedApp();
        if (!r.canInstall() || app == null) {
            String why = app == null
                    ? "This copy is not the installed one (runs from " + AppInfo.runningFrom()
                    + "): it can't update itself."
                    : "This release has no checkable installer.";
            logLine("Update: " + why + " Opening the release page.");
            Dialogs.message(this, "<html>" + why + "<br><br>The release page opens: download the "
                    + "installer and run it (close DRAUPNE Link first).</html>", "Update", JOptionPane.INFORMATION_MESSAGE);
            PcSetupWizard.openInBrowser(this, r.pageUrl());
            return;
        }
        if (!SelfUpdate.runsInstalled()) { // 1.0.64: a copy elsewhere updates the installed one, which starts after
            logLine("Update: this copy runs from " + AppInfo.runningFrom() + "; the installed one (" + app + ") is updated and starts.");
        }
        if (connection == null && PossiblyFlying.now()) {
            // 2026-11-20 (a reader of this code): a link lost while armed leaves no connection - and UPDATE closed the
            // app while that drone was perhaps on its failsafe, its pilot looking for it
            logLine("Update: refused - a drone of this PC may still be flying.");
            Dialogs.message(this, "<html>A drone of this PC may still be flying.<br><br>Updating closes DRAUPNE Link.<br>"
                    + "Land it (or wait), then UPDATE.</html>", "Update", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (connection != null) {
            logLine("Update: refused while connected - " + endLinkButton() + " first.");
            Dialogs.message(this, "<html>Connected to the drone.<br><br>Updating closes DRAUPNE Link: "
                    + "the sticks would stop.<br>" + endLinkButton() + " first, then UPDATE.</html>",
                    "Update", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        int answer = Dialogs.confirm(this, updateQuestion(r.version()), "Update", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) return;
        updating = true;
        updateButton.setText("DOWNLOADING");
        logLine("Downloading DRAUPNE Link " + r.version() + "...");
        Thread t = new Thread(() -> {
            try {
                Path installer = SelfUpdate.download(r, (done, total) -> SwingUtilities.invokeLater(
                        () -> updateButton.setText("DOWNLOADING " + (total > 0 ? Math.min(100, done * 100 / total) : 0) + "%")));
                SwingUtilities.invokeLater(() -> {
                    if (connection != null) {
                        updateFailed(r, "connected during the download - " + endLinkButton() + ", then UPDATE");
                        return;
                    }
                    if (PossiblyFlying.now()) {
                        updateFailed(r, "a drone of this PC may still be flying - land it, then UPDATE");
                        return;
                    }
                    try {
                        SelfUpdate.installAndRestart(installer, app, r.installerSha256());
                        logLine("Installing DRAUPNE Link " + r.version() + ": closing, restarts when done. Log: "
                                + SelfUpdate.helperLog());
                        shutdown();
                    } catch (IOException ex) {
                        updateFailed(r, ex.getMessage());
                    }
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> updateFailed(r, ex.getMessage()));
            }
        }, "update");
        t.setDaemon(true);
        t.start();
    }

    static String updateQuestion(String version) {
        return "<html>Update to DRAUPNE Link " + AsText.html(version) + " now?<br><br>"
                + "It downloads, closes, installs (Windows asks once) and restarts.<br>"
                + "Settings stay.</html>";
    }

    static String updateFailedQuestion(String why) {
        return "<html>The update didn't work: " + AsText.html(why) + "<br><br>Open the release page?</html>";
    }

    private void updateFailed(UpdateCheck.Release r, String why) {
        updating = false;
        updateButton.setText("UPDATE " + r.version());
        logLine("Update failed: " + why);
        // 1.0.64: no box over a flight - the download runs in the background, and the pilot may have connected since
        if (connection != null || PossiblyFlying.now()) {
            logLine("Release page: " + r.pageUrl());
            return;
        }
        int answer = Dialogs.confirm(this, updateFailedQuestion(why),
                "Update", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer == JOptionPane.YES_OPTION) PcSetupWizard.openInBrowser(this, r.pageUrl());
    }

    // ---------------------------------------------------------------- the phone on Tailscale

    /** Background, every few seconds: is the phone (the address in the settings) on the Tailscale network? */
    private void checkPhone() {
        try {
            String ip = config.getIp();
            // 1.0.71 (the test bench's F-011): a virtual phone is an address on this PC - Tailscale never has it, and
            // DEMO, the tour and the virtual fleet said "not on your Tailscale network, run SETUP" about it in red
            boolean tailscale = !ip.isEmpty() && !VirtualFleet.isVirtual(ip);
            Tailscale.Status status = tailscale ? Tailscale.status() : null;
            Tailscale.PhoneState state = status == null ? null : Tailscale.phoneState(status, ip);
            String path = status == null ? "" : Tailscale.phonePath(status, ip);
            if (!path.equals(phonePath) && !path.isEmpty() && !phonePath.isEmpty()) {
                String from = phonePath;
                SwingUtilities.invokeLater(() -> logLine("Tailscale path to the device: " + from + " -> " + path
                        + (path.startsWith("relay") ? " (relayed: more delay)" : "")));
            }
            phonePath = path;
            Connection c = connection;
            if (c != null) c.getLink().setLinkPath(path); // a relay holds bad coverage mode, RELAY on the OSD
            SwingUtilities.invokeLater(() -> setPhoneState(state));
        } catch (RuntimeException e) {
            Log.log("Device check: " + e);
        }
    }

    private void setPhoneState(Tailscale.PhoneState state) {
        Tailscale.PhoneState old = phoneState;
        phoneState = state;
        if (state == old) return;
        if (state != null && state.isProblem() && !isLinkUp()) {
            logLine("Warning: " + phoneProblem(state));
        } else if (state == Tailscale.PhoneState.ONLINE && old != null && old.isProblem()) {
            logLine("The device is back on Tailscale.");
        }
    }

    private boolean isLinkUp() {
        Connection c = connection;
        return c != null && c.getLink().getState() == ControlLink.State.READY;
    }

    /** A live link proves the phone is reachable, whatever Tailscale's (slower) online flag says. */
    private Tailscale.PhoneState shownPhoneState() {
        Tailscale.PhoneState s = phoneState;
        return s != null && s.isProblem() && isLinkUp() ? Tailscale.PhoneState.ONLINE : s;
    }

    private void refreshPhone() {
        Tailscale.PhoneState s = shownPhoneState();
        if (s == null) {
            setLabel(phoneValue, "-", Theme.MUTED);
        } else {
            setLabel(phoneValue, switch (s) {
                case ONLINE -> "Online";
                case OFFLINE -> "OFFLINE";
                case NOT_FOUND -> "NOT FOUND";
                case PC_OFF -> "PC OFF TAILSCALE";
                case NOT_INSTALLED -> "NO TAILSCALE";
            }, s.isProblem() ? Theme.BAD : Theme.OK);
        }
        boolean warn = s != null && s.isProblem();
        if (warn) phoneWarning.setHtml(phoneProblem(s));
        if (shown(phoneWarning) != warn) {
            show(phoneWarning, warn);
            phoneWarning.getParent().revalidate();
        }
    }

    private static String phoneProblem(Tailscale.PhoneState s) {
        return switch (s) {
            case OFFLINE -> "Device not on Tailscale. Switch Tailscale on there; check mobile data.";
            case NOT_FOUND -> "Device address not on your Tailscale network. Run SETUP > Set up a new drone.";
            case PC_OFF -> "Tailscale on this PC is off or signed out: connect it.";
            case NOT_INSTALLED -> "Tailscale not installed. Run SETUP > PC setup.";
            case ONLINE -> "";
        };
    }

    /** What the HUD shows right now; null when not connected. Called on the Swing thread while painting. */
    private OsdRenderer.Data osdData() {
        Connection c = connection;
        if (c == null) return null;
        ControlLink l = c.getLink();
        VideoPipeline v = video;
        boolean spectator = l.isSpectator();
        RcSession s = spectator ? null : session;
        OsdRenderer.Data d = OsdDataBuilder.build(new OsdDataBuilder.In(spectator, l.isWatchOnly(),
                l.getState() == (spectator ? ControlLink.State.SPECTATING : ControlLink.State.READY),
                v != null && v.hasStream(), videoView.msSincePicture(), videoView.msSinceStreamStart(),
                l.getTelemetry().getStatus(), l.getTelemetry().getPhoneState(), s != null, s != null && s.isRcEnabled(),
                s == null ? 0 : s.msSinceInputChanged(), s == null ? null : s.lastResumeBanner(), s != null && s.isFrozenStopped(),
                s != null && s.isArmSwitchUnknown(), s == null ? null : s.waitingFor(), s == null ? null : s.getLastChannels(),
                power.wanted == ControlLink.POWER_STANDBY, spectator ? -1 : stickLagMs(l), osdLinkHint(s),
                spectator ? l.getPilotView() : null, spectator ? l.getPilotLeft() : null, l.getPing(), l.isFcLost(),
                l.getTelemetry(), v == null ? null : v.stats(), "true".equalsIgnoreCase(config.getString(OSD_INVERT_PITCH_KEY)),
                v != null && v.recordingFile() != null, spectator && l.isSpectatorPaused(), l.isLinkStalled(), l.isRelayed(),
                MonoClock.ms(),
                // 1.0.64: waiting for a sleeper is WAKING - m:ss, not LINK LOST; and the tier under normal is tagged
                !spectator && power.awaitingWake, spectator ? -1 : wakeInMs(), spectator ? null : l.getTier(),
                // F-019: CONNECTING until this connection's first link, LINK LOST only after one was up
                !spectator && !l.wasEverReady(), linkHistory));
        // fleet GU-5 / GU-8 / GU-9: the fleet's figures - this PC's own drone's as last worked out in the refresh (no work
        // here, on the picture's path), a spectator's the pilot PC's as mirrored; a watcher of a drone has none.
        // Before the PINS check: with the pins off the fleet's elements went too.
        OsdFleet fleet = spectator ? mirror.fleetOsdShown() : l.isWatchOnly() ? null : fleetOps.osd();
        if (fleet != null) d = d.withFleet(fleet);
        if (!videoView.getOsdLayout().isOn(OsdElement.PINS) || miniMap == null) return d;
        // the pins the maps show (watching: the pilot PC's), from the pose of when the picture was taken
        FcTelemetry t = l.getTelemetry();
        long now = MonoClock.ms();
        VideoPipeline.Stats st = d.video();
        long shift = spectator || st == null ? 0 : VideoPins.shiftMs(st.g2gMs(), videoView.displayMs(), l.getPing());
        int[] size = v == null ? null : v.pictureSize();
        if (size != null) cameraView.setPictureSize(size[0], size[1]);
        return d.withPins(videoPins.marks(t, track, miniMap.allPins(), t.isArmedNow(now, 2000), shift, now));
    }

    /** The worst stick lateness the phone saw in the last second, in a fresh report; -1 = unknown. */
    private static int stickLagMs(ControlLink link) {
        FcTelemetry.PhoneRcLag lag = link.getTelemetry().getPhoneRcLag();
        if (lag == null || MonoClock.ms() - lag.receivedAt() > 2500) return -1;
        return lag.maxLagMs();
    }

    /** The second file of a recording, with the OSD drawn in (1.0.42); one for the window, used by each connection. */
    private OsdRecorder osdRecorder;
    /**
     * 2026-12-01 (Q-109, F-248): the copy's encoder in a process of its own, not STANAG's (OpenH264 crashed the app
     * under the copy): a crash ends that process, not the app. Started with the copy's first picture.
     */
    private de.droiddrone.pc.video.EncoderProcess osdEncoders;

    private void startRecording(VideoPipeline v) {
        try {
            Path dir = AppPaths.videosDir();
            boolean withOsd = !"false".equalsIgnoreCase(config.getString(RECORD_OSD_KEY));
            if (withOsd && osdRecorder == null) { // 2026-12-01 (Q-109, F-248): with its own encoder process
                osdEncoders = new de.droiddrone.pc.video.EncoderProcess(AppPaths::appCommand, AppPaths.dataDir().resolve("logs"), this::logLine, "OSD recording", "", "osd-encoder.log");
                osdRecorder = new OsdRecorder(OsdRecorder.Source.of(videoView), this::logLine, osdEncoders);
            }
            v.setRecordingTap(withOsd ? osdRecorder : null);
            // a recording made while the tour flies one of its drones is noted by its exact path (and its OSD copy's),
            // so the tour's end takes that and nothing else of the pilot's videos
            v.setRecordingFileListener(file -> {
                TourTraces t = tourHost.traces();
                if (t != null && t.inConnection()) {
                    t.note(file);
                    t.note(OsdRecorder.osdFile(file));
                }
                // 1.0.71: every part of the recording belongs to the flight's record (a new file at each size change)
                liveRecordings.add(file);
                de.droiddrone.pc.flights.FlightRecord record = flightRecord;
                if (record != null) record.video(file);
            });
            v.setRecordingEmptyListener(file -> { // a part begun on a full disk, deleted: not the flight's
                liveRecordings.remove(file);
                de.droiddrone.pc.flights.FlightRecord record = flightRecord;
                if (record != null) record.videoDropped(file);
            });
            v.setRecordingProblemListener(this::logLine); // a recording that stops or starts again by itself is said in the window
            v.startRecording(dir);
            logLine("Recording to " + dir + (withOsd ? ", plus a copy with the OSD." : "."));
            String low = de.droiddrone.pc.DiskSpace.warning(dir);
            if (low != null) logLine(low);
        } catch (IOException e) {
            logLine("Could not record: " + e.getMessage());
        }
    }

    /** The warning that stops the sticks, if one shows now: what the alert sound is about. */
    private String stickWarning() {
        Connection c = connection;
        if (c == null) return null;
        ControlLink l = c.getLink();
        if (l.isSpectator()) return null; // watching: no sticks to lose, no alarm
        if (PowerController.quietWhileWaking(power.awaitingWake, l.getState())) return null;
        // F-019: no link was up in this connection - nothing lost, no sticks ever sent: CONNECTING, no alarm
        if (l.getState() != ControlLink.State.READY && !l.wasEverReady()) return null;
        if (l.getState() != ControlLink.State.READY) return "LINK LOST";
        if (l.isLinkStalled()) return "LINK STALL";
        if (l.isFcLost()) return "NO FLIGHT CONTROLLER";
        FcTelemetry.Status st = l.getTelemetry().getStatus();
        if (st != null && MonoClock.ms() - st.receivedAt() < 2000
                && st.blockers().stream().anyMatch(b -> b.osdName().equals("FAILSAFE"))) return "FAILSAFE";
        // a hung radio that still reports itself: the OSD alone is easy to miss with eyes on the picture
        RcSession s = session;
        boolean armed = st != null && st.armed() && MonoClock.ms() - st.receivedAt() < 2000;
        if (armed && s != null && s.isRcEnabled() && s.msSinceInputChanged() > OsdDataBuilder.RADIO_FROZEN_MS) return "RADIO FROZEN";
        if (stickLagMs(l) > OsdDataBuilder.STICKS_LATE_MS) return "STICKS LATE";
        return null;
    }

    /**
     * Under CONNECTING / LINK LOST on the OSD: the reason, when Tailscale knows it; PILOT UAV unanswered for 8 s, the
     * questions (I-004) or, the phone online and its Tailscale answering, "closed, or another key?" (Q-009); else that
     * the sticks still go out.
     */
    private String osdLinkHint(RcSession session) {
        Connection c = connection;
        if (c != null && c.getLink().waitsForTailscale()) return OsdDataBuilder.NO_TAILSCALE; // S-LINK-2: nothing goes out
        return OsdDataBuilder.linkHint(shownPhoneState(), pilotWait(connection), session != null && session.isRcEnabled());
    }

    /** I-004 / Q-009: the pilot's wait on this connection - what it has heard; null when watching or not connected. */
    private PhoneSilence.Wait pilotWait(Connection c) {
        ControlLink l = c == null ? null : c.getLink();
        if (l == null || l.isWatchOnly() || l.isSpectator()) return null;
        return new PhoneSilence.Wait(l.wasEverReady(), l.getState(), power.awaitingWake, c.openFor(), l.wasEverHeard(),
                phoneSilence.pongAgo(c));
    }

    /** Q-009, at the card's slow round: Tailscale's ping when due; the log's line once, as the hint first shows. */
    private void followSilence(Connection c) {
        if (phoneSilence.follow(c, config.getIp(), shownPhoneState(), pilotWait(c))) logLine(phoneSilence.logLine(c));
    }

    RcSession rcSession() {
        return session;
    }

    /** The link while connected, else null. */
    ControlLink activeLink() {
        return connection == null ? null : connection.getLink();
    }

    /**
     * 2026-12-01 (Q-85, the pilot: "Read them always: CALL RESERVE works, DISCARD says why not"): the joystick's listener
     * while no drone is connected - only the radio's DISCARD LEAD and CALL RESERVE are read (FleetOps.onSwitchNoDrone).
     */
    private de.droiddrone.pc.IdleFleetSwitches idleSwitches() {
        return new de.droiddrone.pc.IdleFleetSwitches(() -> mapper, config, fleetOps::onSwitchNoDrone, MonoClock::ms);
    }

    /** What would be sent right now (when not connected). */
    short[] previewChannels() {
        JoystickService.Snapshot snap = service.getSnapshot();
        return mapper == null || snap.state() == null ? null : mapper.map(snap.state().axes(), snap.state().buttons());
    }

    // ---------------------------------------------------------------- STANDBY / DEEP SLEEP

    /**
     * The power row of the LINK card, shown while connected: STANDBY (video, GPS and telemetry slowed on the phone,
     * the link stays, back in two seconds), DEEP SLEEP (the phone drops the link, locks its screen and sleeps,
     * listening for this PC for 20 s every CHECK EVERY minutes), WAKE. Neither sleep while the drone is armed.
     */
    private JPanel powerPanel() {
        powerRow = new JPanel(new GridBagLayout());
        powerRow.setOpaque(false);
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        c.insets = new Insets(0, 0, 6, 0);
        // 1.0.52 (the pilot): "There should only ever be three buttons" - PILOT UAV / STANDBY MODE above, these two; no WAKE
        // (PILOT UAV on a sleeping drone wakes it at its next check)
        JPanel buttons = new JPanel(new GridLayout(1, 0, 6, 0));
        buttons.setOpaque(false);
        sleepButtonsRow = buttons;
        buttons.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                fitSleepButtons();
            }
        });
        // 1.0.56 (the pilot): STANDBY joins them for a phone in DEEP SLEEP or OVERWATCH - queued for its next check
        standbyButton.setToolTipText("Standby at its next check");
        standbyButton.addActionListener(e -> askPower(ControlLink.POWER_STANDBY, standbyButton));
        deepSleepButton.setToolTipText("Drone sleeps, checking in every CHECK EVERY. Not connected: queued for its next check");
        deepSleepButton.addActionListener(e -> askPower(ControlLink.POWER_DEEP_SLEEP, deepSleepButton));
        buttons.add(deepSleepButton);
        buttons.add(overwatchButton);
        overwatchButton.setToolTipText("<html>DEEP SLEEP with the camera watching: motion calls this PC (map window) and is recorded.<br>"
                + "Not connected: queued for its next check. Disarmed only; ~15-25 h on a 5000 mAh device battery</html>");
        overwatchButton.addActionListener(e -> askPower(ControlLink.POWER_OVERWATCH, overwatchButton));
        JPanel sleepButtons = new JPanel(new GridLayout(1, 1, 0, 6));
        sleepButtons.setOpaque(false);
        sleepButtons.add(buttons);
        sleepFold = new Fold(sleepButtons, true); // folds away while the drone is armed, and back when it is disarmed
        powerRow.add(sleepFold, c);
        queuedLine.setToolTipText("Sent when the drone next listens; FLEET in the map window cancels it");
        // a mode queued for the chosen phone (not connected); F-075: scrolled into sight when it opens on a low window
        powerRow.add(folded(queuedLine, 0).whenOpened(() -> LinkCardLayout.reveal(queuedLine)), c);
        JPanel interval = new JPanel(new BorderLayout(8, 0));
        interval.setOpaque(false);
        interval.add(Theme.label("CHECK EVERY", Theme.headingFont(11f), Theme.MUTED), BorderLayout.WEST);
        TacticalCombo.install(checkIntervalCombo);
        checkIntervalCombo.setToolTipText("<html>How often a sleeping drone listens for this PC. More often: a little more power.<br>"
                + "Constant: always listening, PILOT UAV reaches it at once. For DEEP SLEEP and OVERWATCH alike</html>");
        // F-046 (the pilot, 2026-11-20): one interval for DEEP SLEEP and OVERWATCH (1.0.56 - 1.0.71: each its own)
        power.checkIntervalMin = savedInterval(CHECK_INTERVAL_KEY, ControlLink.POWER_DEEP_SLEEP);
        showIntervalFor(false);
        checkIntervalCombo.addActionListener(e -> {
            if (fillingInterval) return;
            int at = checkIntervalCombo.getSelectedIndex();
            if (at >= CHECK_INTERVALS.length) return; // OUT OF ACTION's 30 min: shown, not chosen (F-043)
            int v = CHECK_INTERVALS[Math.max(0, at)];
            power.checkIntervalMin = v;
            save(Map.of(CHECK_INTERVAL_KEY, Integer.toString(v)));
        });
        interval.add(checkIntervalCombo, BorderLayout.CENTER);
        powerRow.add(interval, c);
        checkEveryRow = interval;
        // 1.0.50 (the pilot): no status text under CHECK EVERY (powerStatus still feeds the log and tooltips where used)
        return powerRow;
    }

    /**
     * Ending the link stops the sticks, and an armed drone then fails safe: while the FC says armed (or the link is
     * down right after it did - the drone may still be in the air), ask first, with "keep flying" as the default.
     * F-062: and while it isn't known whether the drone is armed - a link's first seconds, before Betaflight's mode
     * names have come, read as DISARMED until then ({@link ArmedCheck}); the question then says so.
     * @return true to go on
     */
    private boolean confirmEndWhileArmed(String action) {
        return confirmEndWhileArmed(action, false);
    }

    /** @param sentHome Q-3: the drone is sent home (RTL) first - the question says so */
    private boolean confirmEndWhileArmed(String action, boolean sentHome) {
        ArmedCheck check = armedCheck();
        if (!check.asks()) return true;
        String[] options = {"Keep flying", action};
        de.droiddrone.pc.ControlLink fl = flownLink();
        boolean ardu = fl != null && fl.getFcInfo() != null && fl.getFcInfo().getFcVariant() == FcInfo.FC_VARIANT_ARDUPILOT;
        String question = sentHome ? check.questionSentHome(action) : check.question(action, ardu);
        int choice = Dialogs.option(this, question, check.title(action), JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, options, options[0]);
        if (choice == 1) {
            logLine(action + " " + check.confirmedIn() + ": confirmed.");
            return true;
        }
        return false;
    }

    /** F-062: what the guards go by for this PC's own link: armed, perhaps still flying, not known - or nothing to protect. */
    private ArmedCheck armedCheck() {
        Connection c = connection;
        return c == null ? ArmedCheck.CLEAR : ArmedCheck.of(c.getLink(), lastArmedAt, MonoClock.ms());
    }

    /** The FC reported armed within the last two seconds. */
    private boolean fcArmedNow() {
        if (connection == null) return false;
        FcTelemetry.Status st = connection.getLink().getTelemetry().getStatus();
        return st != null && st.armed() && MonoClock.ms() - st.receivedAt() < 2000;
    }

    /**
     * A power button pressed - the LINK card's, or FLEET's for the phone flown here (F-176: pressed is the control
     * pressed, in whichever window; it was always the LINK card's button, so FLEET's DEEP SLEEP and OVERWATCH shook it and
     * said why in the main window).
     */
    private void askPower(int mode, JComponent pressed) {
        if (demoPower(mode)) return;
        if (mode == ControlLink.POWER_OVERWATCH && roverWatch.asks(pressed)) return; // round 9 (R3): a rover asks STATIC or SWEEP first
        String phone = config.getString(Names.PHONE_NAME_KEY);
        Connection linked = connection;
        boolean spectator = linked != null && linked.getLink().isSpectator();
        String[] no = powerRefusal(mode, chosenPowerMode(), phone, linked != null, spectator, power.phoneAsleep,
                linked == null || powerIdle(linked.getLink()), fcArmedNow());
        if (no != null) {
            refused(pressed, mode, no[0], no[1]);
            return;
        }
        if (connection != null && power.phoneAsleep && !connection.getLink().isSpectator()) {
            // waiting for a sleeping phone to wake: another sleep mode instead - let it sleep on, queue the new one
            disconnect();
            if (!phone.isEmpty()) fleetRequest(phone, mode, power.intervalFor(mode), pressed);
            showIntervalFor(mode == ControlLink.POWER_OVERWATCH);
            return;
        }
        if (connection == null) {
            // 1.0.52 (the pilot): the mode changes without connecting - queued, sent when the phone next listens
            if (!phone.isEmpty() && !ROLE_SPECTATOR.equals(roleCombo.getSelectedItem())) fleetRequest(phone, mode, power.intervalFor(mode), pressed);
            if (mode != ControlLink.POWER_STANDBY) showIntervalFor(mode == ControlLink.POWER_OVERWATCH);
            return;
        }
        // telemetry stale right after an arm: it may still fly, and every power mode stops the sticks - ask, as DISCONNECT does
        if (!confirmEndWhileArmed(mode == ControlLink.POWER_STANDBY ? "STANDBY"
                : mode == ControlLink.POWER_OVERWATCH ? "OVERWATCH" : "DEEP SLEEP")) return;
        if (mode == ControlLink.POWER_OVERWATCH && !prepareOverwatch(pressed)) return;
        power.wanted = mode;
        power.askedAt = MonoClock.ms();
        power.notSent();
        modeAsked = mode; // 1.0.64: its button says so ("DEEP SLEEP...") until the phone is there, or its time is up
        modeAskedAt = power.askedAt;
        slowRefreshedAt = 0;
        int build = connection.getLink().getTelemetry().getPhonePcBuild();
        int wantedInterval = power.intervalFor(mode);
        if (mode != ControlLink.POWER_STANDBY) showIntervalFor(mode == ControlLink.POWER_OVERWATCH);
        boolean rover = roverChosen();
        power.sentIntervalMin = sentInterval(wantedInterval, build, rover); // round 4 (N): a rover's overwatch always watches
        if (!rover && mode != ControlLink.POWER_STANDBY && power.sentIntervalMin != wantedInterval) { // round 5: a drone's only
            logLine("CHECK EVERY Constant needs drone app 2.3.0-pc." + SleepCheck.ALWAYS_MIN_PC_BUILD
                    + " (it has " + (build < 0 ? "an older one" : "pc." + build) + "): " + power.sentIntervalMin + " min instead.");
        }
        String listens = PowerController.listensText(power.sentIntervalMin);
        logLine(mode == ControlLink.POWER_STANDBY ? "STANDBY asked: camera off; PILOT UAV brings it back."
                : mode == ControlLink.POWER_OVERWATCH ? "OVERWATCH asked: sleeps with the camera watching; motion calls the map window. "
                + listens + "."
                : "DEEP SLEEP asked: drops the link and sleeps. " + listens + ".");
    }

    /**
     * F-176 (2026-11-26): why a power press - DEEP SLEEP, OVERWATCH or STANDBY on the LINK card, or FLEET's for the phone
     * flown here - is refused now: {title, words}; null: it goes on (asked of the phone, queued for its next check, or
     * asked first while the drone may still fly). askPower's order: the mode it is in, a mode change under way, then -
     * linked to the phone awake - the drone armed.
     * @param connected a link to the chosen phone (a pilot's or a spectator's)
     * @param idle      the linked phone in no power mode, none asked of it
     */
    static String[] powerRefusal(int mode, int current, String phone, boolean connected, boolean spectator, boolean phoneAsleep,
                                 boolean idle, boolean armed) {
        String word = PowerController.modeWord(mode);
        if (current == mode && mode != ControlLink.POWER_STANDBY) return new String[]{"ALREADY " + word, phone + " is already in " + word + "."};
        if (connected && !spectator && !phoneAsleep && !idle) return new String[]{"WAIT", "The drone is changing mode."};
        if (!connected || phoneAsleep && !spectator) return null; // queued for its next check
        if (armed) {
            return new String[]{"ARMED", (mode == ControlLink.POWER_STANDBY ? "No standby" : "No sleep") + " while the drone is armed: disarm first."};
        }
        return null;
    }

    /** F-176: a power press refused, said where it was pressed ({@link #sayRefused}). */
    private void refused(JComponent pressed, String phone, int mode, String title, String text) {
        sayRefused(pressed, videoView, phone, PowerController.modeWord(mode), title, text, this::logLine);
    }

    /** The same for the chosen phone (the LINK card's buttons). */
    private void refused(JComponent pressed, int mode, String title, String text) {
        refused(pressed, config.getString(Names.PHONE_NAME_KEY), mode, title, text);
    }

    /**
     * F-176 (2026-11-26, the SITL lab: OVERWATCH refused in the air with no word on screen, on the LINK card and on
     * FLEET's row): a power press refused - DEEP SLEEP, OVERWATCH, STANDBY or CHECK EVERY, on the LINK card or a FLEET
     * row - is said where it was pressed: the control pressed shakes, the words go under it (over it with no room under)
     * in its own window, kept off the video when that is in the same window; and a line in the log.
     * @return the words are up (false: no room for them in that window - the log says it all the same)
     */
    static boolean sayRefused(JComponent pressed, Component video, String phone, String word, String title, String text,
                              java.util.function.Consumer<String> log) {
        if (log != null) log.accept(refusedLine(phone, word, text));
        if (pressed == null) return false;
        Window at = SwingUtilities.getWindowAncestor(pressed);
        boolean videoBeside = video != null && at != null && SwingUtilities.getWindowAncestor(video) == at;
        return NotPossible.say(pressed, videoBeside ? video : pressed, title, text);
    }

    /** F-176: a refused press's line in the log - "MobileAlpha: OVERWATCH refused - No sleep while the drone is armed: disarm first." */
    static String refusedLine(String phone, String word, String text) {
        return (phone == null || phone.isBlank() ? "" : phone + ": ") + word + " refused - " + text;
    }

    // ------------------------------------------------------------------ OVERWATCH SLEEP (1.0.47)

    /**
     * Before the OVERWATCH request: the phone app must know it (pc.36), the camera must give the motion detection a
     * picture; then a new token, and where the drone stands and looks - remembered, so an alert after a restart of this
     * PC still draws the camera's view on the map.
     */
    private boolean prepareOverwatch(JComponent pressed) {
        ControlLink link = connection.getLink();
        int build = link.getTelemetry().getPhonePcBuild();
        if (build >= 0 && build < 36) {
            refused(pressed, ControlLink.POWER_OVERWATCH, "UPDATE THE DRONE APP", "OVERWATCH needs DRAUPNE Flight "
                    + OverwatchProtocol.MIN_PHONE_VERSION + ": UPDATE DRONE APP.");
            return false;
        }
        FcTelemetry.PhonePower pp = link.getTelemetry().getPhonePower();
        if (pp != null && build >= 36 && (pp.caps() & CAP_OVERWATCH) == 0) {
            refused(pressed, ControlLink.POWER_OVERWATCH, "NO PICTURE TO WATCH", "This drone's camera gives motion detection no picture: "
                    + "it can't overwatch. Use DEEP SLEEP.");
            return false;
        }
        String name = config.getString(Names.PHONE_NAME_KEY);
        int token;
        do {
            token = new SecureRandom().nextInt();
        } while (token == 0);
        overwatchToken = token;
        CameraFootprint.Pose pose = cameraView.sittingPose(link.getTelemetry(), track);
        overwatch.watch(name, token, pose);
        saveWatched();
        if (pose == null) logLine("OVERWATCH: no position or heading - alerts won't show the camera view on the map.");
        return true;
    }

    /** PHONE_POWER caps bit 3 (pc.36): the camera gives the motion detection its picture - the phone can overwatch. */
    static final int CAP_OVERWATCH = 8;

    /** The hub's drones into the settings: name|token|lat|lon|alt|heading|pitch|roll|tilt|hfov|vfov;... */
    private void saveWatched() {
        StringBuilder b = new StringBuilder();
        for (OverwatchHub.Watched w : overwatch.watched()) {
            if (b.length() > 0) b.append(';');
            b.append(w.drone().replace("|", "").replace(";", "")).append('|').append(Integer.toHexString(w.token()));
            CameraFootprint.Pose p = w.pose();
            if (p != null) {
                for (double v : new double[]{p.lat(), p.lon(), p.altM(), p.headingDeg(), p.pitchDeg(), p.rollDeg(), p.tiltDeg(), p.hfovDeg(), p.vfovDeg()}) {
                    b.append('|').append(v);
                }
            }
        }
        String v = b.toString();
        save(Map.of(OVERWATCH_KEY, v));
    }

    /** At the start: the drones put to overwatch before, the hub's listener, its thread. */
    private void startOverwatch() {
        for (String one : config.getString(OVERWATCH_KEY).split(";")) {
            String[] p = one.split("\\|");
            if (p.length < 2 || p[0].isBlank()) continue;
            try {
                int token = Integer.parseUnsignedInt(p[1], 16);
                CameraFootprint.Pose pose = null;
                if (p.length >= 11) {
                    double[] v = new double[9];
                    for (int i = 0; i < 9; i++) v[i] = Double.parseDouble(p[2 + i]);
                    pose = new CameraFootprint.Pose(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8]);
                }
                overwatch.watch(p[0], token, pose);
            } catch (NumberFormatException ignored) {
                // a broken entry: left out
            }
        }
        // 1.0.64: an alert of an overwatch another PC set is taken up when it names a phone of ours, from its own address
        overwatch.setOurPhone((name, from) -> {
            Names.Entry e = names.get(name);
            return e != null && e.kind() == Names.Kind.PHONE && from != null && from.getHostAddress().equals(e.ip());
        });
        overwatch.setListener(new OverwatchHub.Listener() {
            @Override
            public void onNews(String drone) {
                SwingUtilities.invokeLater(() -> {
                    overwatchNews(drone);
                    stanagStreams.refresh(); // 1.0.65: its STANAG stream shows the alert at once (a clip that plays ends)
                });
            }

            @Override
            public void onDropped(String drone, int reason, int batteryPercent, int tempDeci) {
                SwingUtilities.invokeLater(() -> overwatchDropped(drone, reason, batteryPercent));
            }

            @Override
            public void onClips(String drone) {
                SwingUtilities.invokeLater(() -> {
                    if (mapWindow != null) mapWindow.clipsChanged(drone);
                    stanagStreams.refresh();
                });
            }

            @Override
            public void log(String line) {
                SwingUtilities.invokeLater(() -> logLine(line));
            }
        });
        try {
            overwatch.start();
        } catch (IOException e) {
            logLine("Overwatch alerts unavailable: " + e.getMessage());
        }
    }

    /**
     * A drone's overwatch alert (the pilot's rules): only the map window shows it - in front, with a sound - unless a
     * drone on this PC may be flying (PossiblyFlying: armed, or armed within the lost-drone window before its link went
     * quiet - 1.0.49): then quietly, no sound, nothing raised over the video. With the map window closed, POP OUT MAP
     * says OVERWATCH and nothing pops up.
     */
    private void overwatchNews(String drone) {
        boolean flying = overwatch.isFlying();
        logLine("OVERWATCH: " + drone + " sees motion." + (flying ? " Shown quietly, preview paused: " + Objects.requireNonNullElse(PossiblyFlying.reasonNow(), "a drone here may be flying") + "."
                : mapWindow != null && mapWindow.isShown() ? " See the map window." : " POP OUT MAP to see it."));
        if (!flying) alertSound.ring();
        else quietAlerts.add(drone); // 1.0.64: rung once the flight is over, if still unanswered (refreshOverwatch)
        MapWindow w = mapWindow;
        if (w != null && w.isShown()) {
            w.overwatchNews(drone, !flying);
        } else {
            setOverwatchBadge(true);
        }
    }

    /** 1.0.64: the alerts that came quietly while a drone here may have been flying; nothing rang for them after landing. */
    private final Set<String> quietAlerts = new java.util.LinkedHashSet<>();

    /**
     * 1.0.64: the quiet alerts still to answer - their card is up, or shrunk to its badge after the motion ended (a
     * short event in a long flight); not one dismissed, connected to or closed. The flight over, these ring once.
     */
    static List<String> unanswered(java.util.Collection<String> quiet, List<OverwatchHub.View> views) {
        List<String> out = new ArrayList<>();
        for (String d : quiet) {
            for (OverwatchHub.View v : views) {
                if (v.drone().equalsIgnoreCase(d) && v.shown() != AlertCard.Shown.HIDDEN) {
                    out.add(v.drone());
                    break;
                }
            }
        }
        return out;
    }

    /** Each refresh: the flight over, the alerts that came quietly meanwhile ring once and are said (1.0.64). */
    private void ringQuietAlerts(List<OverwatchHub.View> views) {
        if (quietAlerts.isEmpty() || overwatch.isFlying()) return; // they only come in while flying: not flying = it is over
        List<String> open = unanswered(quietAlerts, views);
        quietAlerts.clear();
        if (open.isEmpty()) return;
        for (String d : open) logLine("OVERWATCH: " + d + " saw motion while you flew.");
        alertSound.ring();
        MapWindow w = mapWindow;
        if (w == null || !w.isShown()) setOverwatchBadge(true);
    }

    private void overwatchDropped(String drone, int reason, int batteryPercent) {
        logLine("OVERWATCH: " + drone + " went to deep sleep - " + PowerFloor.describe(reason)
                + (batteryPercent >= 0 && batteryPercent <= 100 ? " (battery " + batteryPercent + " %)" : "") + ". PILOT UAV brings it back.");
        String ip = names.ipOf(drone);
        Asleep a = ip == null ? null : power.asleep(ip);
        if (a != null && a.overwatch()) power.remember(new Asleep(a.name(), a.ip(), a.since(), a.intervalMin(), false));
        if (connection != null && power.phoneOverwatching && drone.equalsIgnoreCase(config.getString(Names.PHONE_NAME_KEY))) power.phoneOverwatching = false;
        ringWatchLost(drone); // 1.0.64: it no longer watches - heard, not only logged
    }

    // ---- 1.0.64: an overwatch that no longer watches (blind, or dropped to deep sleep at the floor) was a log line only

    /**
     * The hub's own word that a drone's overwatch camera stopped (its STATE_BLIND, phone app pc.49). The hub keeps it
     * to itself so far (Session.blindSaid): nobody blind by this until it has an accessor to put here.
     */
    private final java.util.function.Predicate<String> hubBlind = this::hubSaysBlind;

    /** 1.0.64: the hub's word (its STATUS) or the check-ins', whichever is newer (FleetController.overwatchTrouble). */
    private boolean hubSaysBlind(String drone) {
        return fleets != null && fleets.overwatchTrouble(drone) == OverwatchHub.Trouble.BLIND;
    }
    /** The drones overwatching blind at the last look (lower case), and the watching ones (address -> name). */
    private Set<String> blindDrones = Set.of();
    private final Map<String, String> watchingByIp = new HashMap<>();
    /** When each drone's "no longer watches" last rang (MonoClock): its check-in and the hub may both say it. */
    private final Map<String, Long> watchLostRang = new HashMap<>();

    /**
     * A sleeping phone overwatches but sees nothing: its last check-in says its motion detection gets no pictures
     * (pc.47), or the hub heard its camera stop. Only one on time with its check-ins.
     */
    static boolean watchesBlind(Asleep a, ControlLink.SleepHello lastCheckIn, long overdueMs, boolean hubSaysBlind) {
        if (a == null || !a.overwatch() || overdueMs > 0) return false;
        return hubSaysBlind || lastCheckIn != null && lastCheckIn.watchesBlind();
    }

    /**
     * A phone that overwatched and is now in deep sleep by its own doing: its check-in gives the floor's reason
     * (battery, heat). One the pilot moved to DEEP SLEEP has none.
     */
    static boolean droppedAtFloor(boolean wasOverwatching, Asleep now, ControlLink.SleepHello lastCheckIn) {
        return wasOverwatching && now != null && !now.overwatch() && lastCheckIn != null && lastCheckIn.floorReason() != 0;
    }

    private boolean isBlind(String drone) {
        return drone != null && blindDrones.contains(drone.toLowerCase(Locale.ROOT));
    }

    /** Each slow refresh: who watches blind now, who dropped out of overwatch - a ring for each news, unless flying. */
    private void refreshWatchLost() {
        long wall = System.currentTimeMillis();
        Set<String> blind = new HashSet<>();
        Map<String, String> watching = new HashMap<>();
        for (Asleep a : power.allAsleep()) {
            ControlLink.SleepHello h = power.hello(a.ip());
            if (a.overwatch()) watching.put(a.ip(), a.name());
            if (watchesBlind(a, h, power.checkInOverdue(a, wall), hubBlind.test(a.name()))) {
                blind.add(a.name().toLowerCase(Locale.ROOT));
                if (!isBlind(a.name())) ringWatchLost(a.name());
            } else if (droppedAtFloor(watchingByIp.containsKey(a.ip()), a, h)) {
                ringWatchLost(a.name());
            }
        }
        blindDrones = blind;
        watchingByIp.clear();
        watchingByIp.putAll(watching);
    }

    /** The overwatch ring for a drone that stopped watching: once per drone in ten minutes, never while flying. */
    private void ringWatchLost(String drone) {
        long now = MonoClock.ms();
        String id = drone.toLowerCase(Locale.ROOT);
        Long last = watchLostRang.get(id);
        if (last != null && now - last < 10 * 60_000L) return;
        if (overwatch.isFlying()) return; // quiet while a drone here may fly; the badge and the map's sign say it
        watchLostRang.put(id, now);
        alertSound.ring();
    }

    /** POP OUT MAP says OVERWATCH while an alert waits and the map window is closed (the pilot: nothing pops up). */
    private void setOverwatchBadge(boolean on) {
        if (popMapButton == null || on == overwatchBadge) return;
        overwatchBadge = on;
        popMapButton.setText(on ? "Pop out map - OVERWATCH" : "Pop out map");
        popMapButton.setBackground(on ? Theme.WARN : null);
        popMapButton.setToolTipText(on ? "Overwatch saw motion: open the map (F3)" : "The map in its own window (F3)");
    }

    /**
     * Every refresh: the map window gets the alerts, or POP OUT MAP its badge. (Whether this PC flies the hub reads
     * itself, from PossiblyFlying - since 1.0.49 also for the lost-drone window after a quiet link.)
     */
    private void refreshOverwatch(boolean slow) {
        List<OverwatchHub.View> views = overwatch.views();
        MapWindow w = mapWindow;
        // 1.0.64: the rest at the slow pace (refresh); an open card's live preview keeps the timer's
        if (!slow) {
            if (w != null && w.isShown()) w.setOverwatch(views);
            return;
        }
        ringQuietAlerts(views);
        refreshWatchLost();
        // the drones in OVERWATCH now, on time with their check-ins: their camera's view on both maps (1.0.50, the pilot)
        List<OverwatchPanel.Watching> watching = new ArrayList<>();
        List<MapView.OverwatchMark> miniMarks = new ArrayList<>();
        long wall = System.currentTimeMillis();
        for (Asleep a : power.allAsleep()) {
            if (!a.overwatch() || power.checkInOverdue(a, wall) > 0) continue;
            for (OverwatchHub.Watched wd : overwatch.watched()) {
                if (!wd.drone().equalsIgnoreCase(a.name()) || wd.pose() == null) continue;
                watching.add(new OverwatchPanel.Watching(wd.drone(), wd.pose()));
                miniMarks.add(new MapView.OverwatchMark(wd.drone(), wd.pose().lat(), wd.pose().lon(), watchedView(wd.pose()),
                        Double.NaN, false, false, null, true));
            }
        }
        miniMap.setOverwatchMarks(miniMarks);
        if (w != null) w.setOverwatchWatching(watching);
        if (w != null && w.isShown()) {
            w.setOverwatch(views);
            setOverwatchBadge(false);
        } else if (!overwatchBadge) {
            for (OverwatchHub.View v : views) {
                if (v.shown() == AlertCard.Shown.CARD && !v.ended()) {
                    setOverwatchBadge(true);
                    break;
                }
            }
        }
    }

    /**
     * The minimap's view of a watching drone's camera: on the ground, out to the watch range, over the terrain once it
     * has come (one loader for the minimap's watching drones), worked out again every 10 s until then.
     */
    private CameraFootprint.View watchedView(CameraFootprint.Pose p) {
        Object[] cached = watchedViews.get(p);
        long now = System.currentTimeMillis();
        if (cached != null && (!((CameraFootprint.View) cached[0]).flatGround() || now - (long) cached[1] < 10_000)) {
            return (CameraFootprint.View) cached[0];
        }
        if (watchTerrain == null) watchTerrain = new CameraFootprint.Terrain(tileCache);
        watchTerrain.around(p.lat(), p.lon());
        CameraFootprint.View v = CameraFootprint.sitting(p, watchTerrain);
        if (watchedViews.size() > 32) watchedViews.clear();
        watchedViews.put(p, new Object[]{v, now});
        return v;
    }

    private final Map<CameraFootprint.Pose, Object[]> watchedViews = new HashMap<>();
    private CameraFootprint.Terrain watchTerrain;

    /** CONNECT on an overwatch card: the phone wakes (told over the overwatch link) and this PC connects to it as its pilot. */
    void overwatchConnect(String drone) {
        Connection c = connection;
        String flown = config.getString(Names.PHONE_NAME_KEY);
        boolean same = c != null && !c.getLink().isSpectator() && drone.equalsIgnoreCase(flown);
        if (!same && c != null && (PossiblyFlying.now() || armedCheck().asks())) {
            // armed now or within the lost-drone window: never a click away from cutting this PC's own sticks
            // (F-062: nor while its link hasn't read yet whether its drone is armed)
            Dialogs.message(this, "This PC flies another drone (or did moments ago: it may still be flying).\n"
                    + "Land it, press " + endLinkButton() + ", then PILOT UAV on " + drone + ".", "Overwatch", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        // 1.0.50 (the pilot): no confirm - CONNECT on the card connects (the 1.0.49 question is gone); a PC that may
        // fly another drone is still refused above
        // 1.0.64: read before the hub closes the card - whether the alert still runs (the phone hears CONNECT now)
        boolean live = alertingDrone(drone, alertingNow(overwatch.views(), System.currentTimeMillis())) != null;
        overwatch.connect(drone);
        toPilotWindow(); // 1.0.52 (the pilot): the card is in the map window; flying happens here
        if (same) {
            wakePhone(); // this PC's link to it waits dormant: the Connects go out again now
            return;
        }
        if (c != null) disconnect();
        String ip = names.ipOf(drone);
        // woken now, not at its next check - only while its alert runs: an old alert's phone sleeps on its timer again,
        // and without its record it was connected to with no countdown, LINK LOST beeping until its check (1.0.64)
        if (ip != null && power.isAsleep(ip) && live) power.clear(ip);
        connectFromMap(drone, false);
    }

    /** The pilot's DISMISS on a card. */
    void overwatchDismiss(String drone) {
        overwatch.dismiss(drone);
        stanagStreams.refreshSoon();
    }

    OverwatchHub overwatch() {
        return overwatch;
    }

    // ------------------------------------------------------------------ phones asleep while no link is open

    /** The phone chosen in the PHONE list, if it is asleep; null otherwise (or as a spectator). */
    /**
     * The chosen phone's mode lights its button (1.0.51, the pilot): OVERWATCH while it overwatches, DEEP SLEEP while it
     * sleeps - connected or not. Not while the tour's demo drives the buttons.
     */
    private void refreshPowerMarks() {
        if (tourPowerDemo) return;
        int mode = chosenPowerMode();
        ((TacticalButton) deepSleepButton).setCurrent(mode == ControlLink.POWER_DEEP_SLEEP);
        ((TacticalButton) overwatchButton).setCurrent(mode == ControlLink.POWER_OVERWATCH);
        // CHECK EVERY follows the mode it is in (1.0.56: OVERWATCH and DEEP SLEEP keep their own)
        if (mode == ControlLink.POWER_OVERWATCH || mode == ControlLink.POWER_DEEP_SLEEP) showIntervalFor(mode == ControlLink.POWER_OVERWATCH);
        refreshQueued();
    }

    /**
     * The chosen phone's mode, connected or not (-1 unknown): the link's word, else asleep / overwatching as this PC
     * knows it, a standby this PC left it in, or its own last word to the fleet (pc.40, within 10 min).
     */
    private int chosenPowerMode() {
        Connection c = connection;
        int mode = PowerController.shownPowerMode(c == null ? null : c.getLink(), asleepChosen(), power.phoneAsleep, power.phoneOverwatching);
        if (mode >= 0 || c != null) return mode;
        String ip = config.getString(IP_KEY), phone = config.getString(Names.PHONE_NAME_KEY);
        if (ROLE_SPECTATOR.equals(roleCombo.getSelectedItem()) || phone.isEmpty()) return -1;
        if (!ip.isEmpty() && standbyPhones.containsKey(ip)) return ControlLink.POWER_STANDBY;
        FleetManager.Heard h = fleets == null ? null : fleets.manager().heard(phone);
        if (h != null && h.status() != null && h.status().mode >= 0 && System.currentTimeMillis() - h.at() < 10 * 60_000L) return h.status().mode;
        return -1;
    }

    /** A mode queued for the chosen phone: one short line under the sleep buttons. */
    private final JLabel queuedLine = Theme.label(" ", Theme.headingFont(11f), Theme.WARN);

    private void refreshQueued() {
        FleetManager.Wanted w = fleets == null || connection != null ? null : fleets.manager().wanted(config.getString(Names.PHONE_NAME_KEY));
        String text = w == null ? null : queuedText(w.mode(), asleepChosen());
        if (text != null && !text.equals(queuedLine.getText())) queuedLine.setText(text);
        if (shown(queuedLine) != (text != null)) show(queuedLine, text != null);
    }

    /**
     * The line for a mode queued for the chosen phone. 1.0.64: "(AT CHECK-IN)" only for a phone asleep on a timer - it
     * was said for an awake one too, which takes the mode at the next scan.
     */
    static String queuedText(int mode, Asleep chosen) {
        return "QUEUED: " + PowerController.modeWord(mode) + (chosen != null && !chosen.listening() ? " (AT CHECK-IN)" : "");
    }

    /** 1.0.64: PILOT UAV on a phone with a mode still queued in FLEET: the queue goes - it took the mode mid-connection. */
    private void dropQueuedFor(String phone) {
        if (fleets == null) return;
        FleetManager.Wanted w = fleets.manager().wanted(phone);
        if (w == null) return;
        fleets.manager().cancel(phone);
        logLine("Queued " + PowerController.modeWord(w.mode()) + " for " + phone + " dropped.");
    }

    /** How long until the waited-for sleeping phone checks in (ms), or -1 when it listens all along or is unknown. */
    private long wakeInMs() {
        return power.wakeInMs(MonoClock.ms(), connection == null ? null : connection.getLink().getSleepHello());
    }

    /** 1.0.64: the map window's settings - off the Swing thread, as every save now (save). */
    private void saveFromMap(Map<String, String> updates) {
        save(updates);
    }

    /** The check-ins the waited-for phone has missed that the log has told. */
    private int missedSaid;

    private void refreshConnectText() {
        Connection c = connection;
        boolean waiting = c != null && power.phoneAsleep;
        // 1.0.64: a check-in missed is said (the countdown started over without a word)
        int missed = !waiting ? 0 : power.missedCheckIns(MonoClock.ms(), System.currentTimeMillis(), c.getLink().getSleepHello());
        if (missed != missedSaid) {
            if (missed > missedSaid && !isOutOfAction(config.getString(Names.PHONE_NAME_KEY))) logLine(config.getString(Names.PHONE_NAME_KEY) + " missed its check-in" + (missed > 1 ? " (" + missed + " now)" : "") + ". Waiting for the next.");
            missedSaid = missed;
        }
        String text = PowerController.connectText(c != null, c != null && c.getLink().isSpectator(), observation != null, observerRole(),
                ROLE_SPECTATOR.equals(roleCombo.getSelectedItem()), waiting, wakeInMs(), missed > 0, c == null || c.getLink().wasEverReady());
        if (c != null && STANDBY_MODE_TEXT.equals(text) && c.getLink().isGroundVehicle()) text = ROVER_DISCONNECT_TEXT; // rover work
        text = de.droiddrone.pc.Words.forVehicle(text, roverInCard()); // round 3: CONTROL ROVER
        refreshLinkTitle();
        if (!text.equals(connectButton.getText())) {
            connectButton.setText(text);
            // what a press does while it waits (it read like a status, and a press let the phone sleep on)
            String tip = waiting && !c.getLink().isSpectator() ? "Press: stop waiting - the drone sleeps on"
                    : PowerController.STOP.equals(text) ? PowerController.STOP_TIP : null;
            if (!java.util.Objects.equals(tip, connectButton.getToolTipText())) connectButton.setToolTipText(tip);
            // I-010: CALIBRATE's lock names the button as it reads now (STOP, then STANDBY MODE once the link is up)
            if (!calibrateButton.isEnabled()) calibrateButton.setToolTipText("Locked while connected: " + endLinkButton() + " first");
        }
    }

    /** F-055: whose the track on the map is - the live track's drone, else (a kept flight, not known) the chosen phone. */
    static String trackDrone(FlightTrack shown, FlightTrack live, String liveDrone, String chosen) {
        return shown != null && shown == live && liveDrone != null && !liveDrone.isEmpty() ? liveDrone : chosen;
    }

    /**
     * F-055 (the pilot, 2026-11-20): after a loss the lost drone's sign stood where it answered a name scan before
     * take-off, away from the end of its track. Its sign goes where the track ends when the track's end is newer than
     * the place the network last had of it.
     * @return {lat, lon} for the sign
     */
    static double[] signPlace(String name, double lat, double lon, long placeAtWall, String trackDrone, FlightTrack.Point trackEnd) {
        if (trackEnd != null && trackDrone != null && name.equalsIgnoreCase(trackDrone) && trackEnd.timeMs() > placeAtWall) {
            return new double[]{trackEnd.lat(), trackEnd.lon()};
        }
        return new double[]{lat, lon};
    }

    private Asleep asleepChosen() {
        if (ROLE_SPECTATOR.equals(roleCombo.getSelectedItem())) return null;
        String ip = config.getString(IP_KEY);
        return ip.isEmpty() ? null : power.asleep(ip);
    }

    /**
     * The drone was heard of after wallMs (a track point's time): its phone's position in a name reply, an overwatch
     * alert from it, or a sleep check. Then the map shows that newer word, not LAST KNOWN.
     */
    private boolean heardSince(String phone, String ip, long wallMs) {
        for (NameService.DronePosition d : nameService.dronePositions()) {
            if (d.name().equalsIgnoreCase(phone) && d.at() - d.position().ageS() * 1000L > wallMs) return true;
        }
        for (OverwatchHub.View v : overwatch.views()) {
            if (v.drone().equalsIgnoreCase(phone) && v.alertAtWall() > wallMs) return true;
        }
        ControlLink.SleepHello h = ip == null ? null : power.hello(ip);
        return h != null && h.receivedAt() > wallMs;
    }

    /**
     * A sleeping phone's check-in that isn't this PC's link's own phone (the name service's thread with no link open,
     * or the link's for another phone): listed and drawn, then {@link PowerController#checkIn} remembers and answers it.
     */
    private Boolean onSleepCheck(String ip, byte[] d) {
        ip = de.droiddrone.pc.NameService.sleeperAddress(ip, d, config.getKey(), names); // the SITL lab's 127.0.0.1 (2026-11-24)
        // pc.40: who and where it is - listed and drawn even when no scan reached it before it slept (the tour's drones)
        if (d.length >= 8 + FleetProtocol.STATUS_BYTES) {
            FleetProtocol.Where where = FleetProtocol.Where.read(d,
                    8 + FleetProtocol.STATUS_BYTES, d.length, config.getKey());
            if (where != null && !where.name.equalsIgnoreCase(nameService.ownName())) {
                ControlLink.SleepHello said = ControlLink.SleepHello.read(d, d.length, System.currentTimeMillis());
                int mode = said.status() != null && said.status().mode >= 0 ? said.status().mode : said.overwatch() ? 3 : 2;
                // 1.0.64 / phone pc.50: its sleep notice says where its camera looks (none when Android calls it unreliable)
                FleetProtocol.Notice notice = FleetProtocol.Notice.read(d, d.length, config.getKey());
                double heading = notice != null && notice.headingUsable() ? notice.headingDeg : Double.NaN;
                if (nameService.heardAsleep(ip, where, mode, heading)) SwingUtilities.invokeLater(this::updatePhoneList);
                if (mode == 3 && !Double.isNaN(heading) && where.hasPosition()) {
                    String name = where.name;
                    SwingUtilities.invokeLater(() -> {
                        if (fleets != null) fleets.noticeHeading(name, where.lat, where.lon, heading);
                    });
                }
            }
        }
        return power.checkIn(ip, d);
    }

    /** The asleep book's way back into the window: the log and the settings on the Swing thread. */
    private final class PowerHost implements PowerController.Host {
        @Override
        public String nameAt(String ip) {
            return names.nameAt(ip);
        }

        @Override
        public boolean observed(String name) {
            return observedNames.contains(name);
        }

        @Override
        public void observedCheckIn(String ip, String name) {
            SwingUtilities.invokeLater(() -> {
                power.clear(ip);
                logLine(name + " checked in: woken for observation.");
            });
        }

        @Override
        public boolean wakeFor(String name) {
            return launchWake.wanted(name, System.currentTimeMillis());
        }

        @Override
        public void wokenFor(String ip, String name) {
            // G3 (review 2026-11-25): the call and its sleep record stay until it is heard awake - both went at the
            // first "wake", and with that one lost the window's next hello got "sleep on" or no answer
            if (launchWake.answered(name, System.currentTimeMillis())) logLater(name + " checked in: woken for its launch.");
        }

        @Override
        public void heardAwake(String name) {
            launchWake.heardAwake(name);
        }

        @Override
        public void logLater(String line) {
            SwingUtilities.invokeLater(() -> logLine(line));
        }

        @Override
        public void saveAsleep(String saved) {
            SwingUtilities.invokeLater(() -> save(Map.of(ASLEEP_KEY, saved)));
        }
    }

    /** The power mode a phone said in its last own answer to the name service (Names.POWER_UNKNOWN: not known). */
    private int saidModeOf(String ip) {
        return nameService == null ? Names.POWER_UNKNOWN : nameService.saidMode(ip);
    }

    /** Not connected, the chosen phone asleep: the power row stays, with when it checks next and WAKE. */
    private void refreshAsleep() {
        Asleep a = asleepChosen();
        if (powerRow == null || a == null) return;
        long now = System.currentTimeMillis();
        ControlLink.SleepHello h = power.hello(a.ip());
        // it answers the name service's queries, and hasn't checked in for a minute: it is awake (woken on the phone)
        Names.Entry e = names.get(a.name());
        if (PowerController.wokenOnThePhone(a, e, h, saidModeOf(a.ip()), now)) {
            logLine(a.name() + " is awake again.");
            power.clear(a.ip());
            return;
        }
        if (!shown(powerRow)) show(powerRow, true);
        sleepFold.setShown(true, true);
        standbyButton.setEnabled(true); // 1.0.56 (the pilot): STANDBY at its next check
        showStandbyButton(true);
        deepSleepButton.setEnabled(true); // another mode is queued for its next check; the same one is said to be on
        overwatchButton.setEnabled(true);
        checkIntervalCombo.setEnabled(true);
        String alive = "";
        if (h != null) {
            long ago = (now - h.receivedAt()) / 1000;
            alive = "Heard " + (ago < 60 ? ago + " s" : ago / 60 + " min") + " ago"
                    + (h.batteryPercent() >= 0 ? ", battery " + h.batteryPercent() + " %" : "") + (h.charging() ? " (charging)" : "") + ". ";
        }
        powerStatus.setText("<html>" + a.name() + " is in " + a.mode() + ". " + alive + (a.listening() ? "It is listening: PILOT UAV brings it back at once.</html>"
                : "Next check in " + PowerController.clock(power.nextCheck(a, now) - now) + ". PILOT UAV brings it back then.</html>"));
    }

    /**
     * Not connected, the chosen phone awake or in standby (1.0.52, the pilot: "change the mode ... without connecting"):
     * the sleep buttons stay and queue their mode for it. Not as a spectator or observer, nor with no phone chosen.
     */
    private void refreshIdlePower() {
        boolean pilot = !observerRole() && !ROLE_SPECTATOR.equals(roleCombo.getSelectedItem()) && observation == null;
        boolean on = pilot && !config.getString(Names.PHONE_NAME_KEY).isEmpty();
        if (shown(powerRow) != on) show(powerRow, on);
        if (!on) return;
        sleepFold.setShown(true, true);
        int m = chosenPowerMode(); // asleep as its own word or the fleet's says: STANDBY too (1.0.56)
        boolean sleeping = m == ControlLink.POWER_DEEP_SLEEP || m == ControlLink.POWER_OVERWATCH;
        standbyButton.setEnabled(sleeping);
        showStandbyButton(sleeping);
        deepSleepButton.setEnabled(true);
        overwatchButton.setEnabled(true);
        checkIntervalCombo.setEnabled(true);
    }

    /**
     * The chosen phone, when its overwatch alert is on the map (1.0.56, the pilot: PILOT UAV on it does what the alert's
     * CONNECT does - wakes it at once over the overwatch link); null otherwise, or not as pilot.
     */
    private String alertingChosen() {
        if (!ROLE_PILOT.equals(roleCombo.getSelectedItem())) return null;
        return alertingDrone(config.getString(Names.PHONE_NAME_KEY), alertingNow(overwatch.views(), System.currentTimeMillis()));
    }

    /** An alert whose motion ended this long ago still counts as running: the phone talks to this PC a moment longer. */
    static final long ALERT_RECENT_MS = 30_000;

    /**
     * 1.0.64: the drones whose alert is on screen and running now - its card up (not dismissed, not shrunk to a badge),
     * its motion going on or ended under {@link #ALERT_RECENT_MS} ago. Every view the hub keeps counted before:
     * dismissed, ended, hours old - and PILOT UAV on such a phone, long back in its timed sleep, took the alert's path.
     */
    static List<String> alertingNow(List<OverwatchHub.View> views, long wallNow) {
        List<String> out = new ArrayList<>();
        for (OverwatchHub.View v : views) {
            if (v.shown() != AlertCard.Shown.CARD) continue;
            if (v.ended() && (v.endedAtWall() < 0 || wallNow - v.endedAtWall() >= ALERT_RECENT_MS)) continue;
            out.add(v.drone());
        }
        return out;
    }

    /** The phone as its alert names it, if one of these alerting drones is it (any case); else null. */
    static String alertingDrone(String phone, List<String> alerting) {
        if (phone == null || phone.isEmpty()) return null;
        for (String d : alerting) if (d.equalsIgnoreCase(phone)) return d;
        return null;
    }

    /** PILOT UAV on a sleeping phone: connect as its pilot; the link answers its next check "wake". */
    private void wakeAsleep() {
        Asleep a = asleepChosen();
        if (a == null) return;
        if (!ROLE_PILOT.equals(roleCombo.getSelectedItem())) roleCombo.setSelectedItem(ROLE_PILOT);
        save(Map.of(Names.PHONE_NAME_KEY, a.name()));
        connect();
    }

    // ------------------------------------------------------------------ the live sound (1.0.45)

    /**
     * The phone's microphone on this PC while connected: LiveAudio plays it (its own low-priority thread), the
     * recording takes it too. The link's threads only hand each frame on.
     */
    private void startLiveAudio(ControlLink link, VideoPipeline v, String phone) {
        stopLiveAudio();
        LiveAudio audio = new LiveAudio(AlertSound::isPlaying, msg -> SwingUtilities.invokeLater(() -> logLine(msg)));
        liveAudio = audio;
        setAudioMuted(mutedFor(phone), false);
        audioStatesTold.clear();
        lastAudioState = null;
        link.setAudioListener(new ControlLink.AudioListener() {
            @Override
            public void onAudioConfig(AudioConfig c) {
                audio.onConfig(c);
                if (v != null) v.recordAudioConfig(c);
            }

            @Override
            public void onAudioFrame(AudioConfig c, byte[] frame, long arrivedMs) {
                audio.onFrame(frame);
                if (v != null) v.recordAudio(c, frame, arrivedMs);
            }
        });
    }

    private void stopLiveAudio() {
        if (liveAudio != null) liveAudio.close();
        liveAudio = null;
    }

    private static String audioMutedKey(String phone) {
        return AUDIO_MUTED_KEY + "." + phone;
    }

    /** The phone's own choice; never set: not muted. */
    private boolean mutedFor(String phone) {
        return phone != null && !phone.isEmpty() && "true".equalsIgnoreCase(config.getString(audioMutedKey(phone)));
    }

    /** MUTE or M: silent here at once; after 10 s muted the phone stops sending; the choice kept for this phone. */
    private void toggleMute() {
        audioAutoMuted = false;
        setAudioMuted(!audioMuted, true);
        String phone = config.getString(Names.PHONE_NAME_KEY);
        if (phone != null && !phone.isEmpty()) save(Map.of(audioMutedKey(phone), Boolean.toString(audioMuted)));
        logLine(audioMuted ? "Sound muted (M)." : "Sound on (M).");
    }

    private void setAudioMuted(boolean muted, boolean byHand) {
        audioMuted = muted;
        muteButton.setGlyph(muted ? GlyphButton.Glyph.MUTED : GlyphButton.Glyph.SOUND);
        LiveAudio a = liveAudio;
        if (a != null) a.setMuted(muted);
        Connection c = connection;
        if (c != null) c.getLink().setAudioMuted(muted);
        if (byHand) muteButton.setToolTipText(muteTip(lastAudioState));
    }

    /** What the live audio does, said once a connection in the log, and always in the button's tooltip. */
    private void refreshAudio() {
        if (roverChosen()) return; // round 4 (N): a rover has no microphone - no "sound muted", no "M unmutes"
        autoMuteAtArming();
        Connection c = connection;
        ControlLink.AudioState s = c == null ? ControlLink.AudioState.NONE : c.getLink().audioState();
        if (s == lastAudioState) return;
        lastAudioState = s;
        muteButton.setToolTipText(muteTip(s));
        if (c == null || !audioStatesTold.add(s)) return;
        String line = switch (s) {
            case OLD_PHONE -> "Live sound needs DRAUPNE Flight 2.3.0-pc." + ControlLink.AUDIO_MIN_PC_BUILD + " (the drone has "
                    + c.getLink().getTelemetry().getPhoneAppVersion() + ").";
            case ON -> "Live sound on" + (audioMuted ? ", muted here (M)." : " (M mutes).");
            case HELD -> "Live sound held: drone armed or state unknown" + (audioMuted ? "." : " (needs drone app pc.39 in the air).");
            case FAILED -> "Live sound: the drone's microphone didn't start (allowed for DRAUPNE Flight?).";
            default -> null;
        };
        if (line != null) logLine(line);
    }

    /**
     * Armed = muted (1.0.50, the pilot's rule): at the arming MUTE goes on by itself; the pilot may unmute in the air
     * (M), and the phone (pc.39 on) then sends the sound armed too. At the disarm the sound comes back if it was muted
     * by the arming alone.
     */
    private void autoMuteAtArming() {
        Connection c = connection;
        long now = MonoClock.ms();
        boolean armed = c != null && !c.getLink().isSpectator() && c.getLink().getTelemetry().isArmedNow(now, 2000);
        if (armed && !audioSawArmed) {
            armedSoundAt = now;
            armMuteDone = false;
        }
        // a virtual drone's motors spinning up are heard first (1.0.52, the pilot), then armed = muted; a real drone
        // mutes at once, so its phone doesn't send sound over the uplink at take-off
        long spinUp = videoView.isVirtual() ? SPIN_UP_HEARD_MS : 0;
        if (armed && !armMuteDone && now - armedSoundAt >= spinUp) {
            armMuteDone = true;
            if (!audioMuted) {
                audioAutoMuted = true;
                setAudioMuted(true, true);
                logLine("Armed: sound muted. M unmutes.");
            }
        } else if (!armed && audioSawArmed) {
            if (c != null && !c.getLink().getTelemetry().isDisarmedNow(now, 2000)) return; // a 4G gap: wait for the word
            if (audioAutoMuted && audioMuted) {
                setAudioMuted(false, true);
                logLine("Disarmed: sound on.");
            }
            audioAutoMuted = false;
        }
        audioSawArmed = armed;
    }

    private String muteTip(ControlLink.AudioState s) {
        String what = (audioMuted ? "SOUND MUTED: M or click to hear" : "SOUND: M or click to mute")
                + ". Arming mutes it";
        if (s == null) return what;
        return switch (s) {
            case OLD_PHONE -> what + ". Needs drone app pc." + ControlLink.AUDIO_MIN_PC_BUILD + ".";
            case HELD -> what + ". Now: held, drone armed.";
            case FAILED -> what + ". Now: the drone's microphone didn't start.";
            case STOPPED -> what + ". Now: the drone stopped sending.";
            case ON -> what + ". Now: on.";
            default -> what + ".";
        };
    }

    // ------------------------------------------------------------------ the camera's way up, per phone (1.0.41)

    /** The phone's own setting; one never set takes the old PC-wide one (up to 1.0.40). */
    private boolean upsideDownFor(String phone) {
        return cameraTurn.upsideDown(phone);
    }

    /** Each phone's way up (1.0.55): the tiles, the overwatch cards and clips, previous flights read it too. */
    CameraTurn cameraTurn() {
        return cameraTurn;
    }

    // ------------------------------------------------------------------ kept flights (1.0.41)

    private void loadKeptFlights() {
        String saved = config.getString(KEPT_FLIGHTS_KEY);
        if (saved == null || saved.isBlank()) return;
        String[] all = saved.split("\\|");
        for (int i = Math.max(0, all.length - MAX_KEPT_FLIGHTS); i < all.length; i++) { // a list from before 1.0.71 may be long: its newest
            String one = all[i];
            int at = one.indexOf('>');
            if (at <= 0) continue;
            try {
                // (the path too: a damaged settings file with a character no path may hold stopped the app at every start)
                Path file = Path.of(one.substring(at + 1));
                FlightTrack t = FlightTrack.read(file);
                if (!t.isEmpty()) keptFlights.add(new KeptFlight(one.substring(0, at), file, t.points()));
            } catch (IOException | RuntimeException e) {
                // the file is gone: the flight with it
            }
        }
    }

    /**
     * 1.0.71, at the start: flights the app never got to close (the pilot's lost flight was on the screen until the PC
     * restarted for an update, then gone). An armed one is kept - back on the map, and in PREVIOUS FLIGHTS marked APP
     * CLOSED; a never-armed one's files go. And from now on, when Windows ends the app, the live flight's files are
     * closed whole first.
     */
    private void recoverFlights() {
        // 2026-11-26 Q-99 demo: a DEMO the app never ended (killed) - its flights go first, never recovered as real ones
        DemoSaves.leftOvers(AppPaths.dataDir(), MainWindow::demoRoots, this::logLine);
        try {
            Path tracks = FlightTrack.defaultDir();
            for (de.droiddrone.pc.flights.FlightRecord r : de.droiddrone.pc.flights.FlightKeeper.recover(tracks)) {
                String when = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(r.startMs()), java.time.ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
                logLine("Flight " + (r.label().isEmpty() ? "" : r.label() + " ") + when + " was not closed (app or PC stopped): kept.");
                // 2026-11-25 (test day, AG-LINK): armed within the lost-drone window - it may still fly, as after a link loss
                if (PossiblyFlying.pc().recovered(r.label(), r.armedLastMs(), System.currentTimeMillis()))
                    logLine(r.label() + " may still be flying: downloads slowed (IT'S DOWN - RESUME ends it).");
                Path file = r.track();
                if (file == null || !Files.isRegularFile(file)) continue;
                boolean there = false;
                for (KeptFlight k : keptFlights) if (file.equals(k.file())) there = true;
                if (there) continue;
                try {
                    FlightTrack t = FlightTrack.read(file);
                    String name = (r.label().isEmpty() ? "Flight" : r.label()) + " " + when.substring(11);
                    if (!t.isEmpty()) keptFlights.add(new KeptFlight(name, file, t.points()));
                } catch (IOException | RuntimeException e) {
                    // unreadable: PREVIOUS FLIGHTS still lists what it can
                }
            }
            saveKeptFlights();
        } catch (IOException | RuntimeException e) {
            logLine("Flights not checked: " + e.getMessage());
        }
        Thread hook = new Thread(this::closeFlightAtExit, "saveAtExit");
        Runtime.getRuntime().addShutdownHook(hook);
    }

    /**
     * The JVM is going (Windows ending the session, the app killed politely) with a connection still open: its track
     * gets its ending and its recording is closed, so both read whole. The record stays without an end line - at the
     * next start it is found and kept as APP CLOSED (or, never armed, deleted). Not the Swing thread.
     */
    private void closeFlightAtExit() {
        if (flightRecord == null) return;
        try {
            FlightTrack t = liveTrack;
            if (t != null) {
                t.close();
                t.flush();
            }
            VideoPipeline v = video;
            if (v != null) v.stopRecording();
            if (osdRecorder != null) osdRecorder.finish(1500);
            de.droiddrone.pc.flights.FlightRecord.flush();
        } catch (RuntimeException ignored) {
            // the exit goes on whatever happens here
        }
    }

    private void saveKeptFlights() {
        StringBuilder b = new StringBuilder();
        for (KeptFlight k : keptFlights) {
            if (k.file() == null) continue;
            if (b.length() > 0) b.append('|');
            b.append(k.name().replace("|", " ").replace(">", " ")).append('>').append(k.file());
        }
        save(Map.of(KEPT_FLIGHTS_KEY, b.toString()));
    }

    /** A flight ended (a new connection, the pilot on another phone, DISCONNECT): it stays on the map. */
    private void keepFlight(FlightTrack t, String name) {
        if (t == null || t.isEmpty()) return;
        Path file = t.file();
        for (KeptFlight k : keptFlights) if (file != null && file.equals(k.file())) return; // kept already
        keptFlights.add(new KeptFlight(name == null ? "Flight " + (keptFlights.size() + 1) : name, file, t.points()));
        trimKeptFlights();
        saveKeptFlights();
        pushKept();
    }

    /**
     * The most earlier flights the map keeps (1.0.71, the test bench's F-015: every flight stayed - on the map, in
     * memory and in one line of the settings file - until the pilot took it off; after 549 flights that line was
     * 110 KB, written anew at every save, and the mini-map 549 paths with their labels on each other). The oldest
     * leave the map; their files stay, and PREVIOUS FLIGHTS > ON MAP brings any of them back.
     */
    static final int MAX_KEPT_FLIGHTS = 30;

    private void trimKeptFlights() {
        int over = keptFlights.size() - MAX_KEPT_FLIGHTS;
        if (over <= 0) return;
        keptFlights.subList(0, over).clear();
    }

    /** The map views get the kept flights, but the one shown live (the flight just ended stays the live one until the next). */
    private void pushKept() {
        Path live = track == null ? null : track.file();
        List<MapView.Kept> list = new ArrayList<>();
        List<Integer> index = new ArrayList<>();
        for (int i = 0; i < keptFlights.size(); i++) {
            KeptFlight k = keptFlights.get(i);
            if (live != null && live.equals(k.file())) continue;
            list.add(new MapView.Kept(k.name(), k.points()));
            index.add(i);
        }
        IntConsumer remove = shown -> {
            if (shown < 0 || shown >= index.size()) return;
            KeptFlight k = keptFlights.remove((int) index.get(shown));
            saveKeptFlights();
            logLine("Flight " + k.name() + " off the map (file kept).");
            pushKept();
        };
        Runnable clear = () -> {
            int n = list.size();
            if (Dialogs.confirm(this, "Take all " + n + " earlier flight" + (n == 1 ? "" : "s") + " off the map?\n"
                    + "Files are kept.", "Earlier flights", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
            keptFlights.removeIf(k -> live == null || !live.equals(k.file()));
            saveKeptFlights();
            logLine(n + " earlier flight" + (n == 1 ? "" : "s") + " taken off the map.");
            pushKept();
        };
        list.addAll(tourHost.flights()); // after the kept ones: removing one of those never reaches these
        miniMap.setKept(list, remove, clear);
        if (mapWindow != null) mapWindow.map().setKept(list, remove, clear);
    }

    private static String flightName(String who) {
        return (who == null || who.isEmpty() ? "Flight" : who) + " " + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
    }

    /** Watching, and the pilot flies another phone now: the flight so far is kept, a new one starts. */
    private void followWatchedPhone(ControlLink link) {
        String phone = link.getPilotPhone();
        if (phone == null) return;
        if (watchedPhone != null && !phone.equals(watchedPhone)) {
            keepFlight(liveTrack, liveTrackName);
            if (liveTrack != null) liveTrack.close(pins.list());
            try {
                liveTrack = liveVirtual ? new FlightTrack(null) : new FlightTrack(FlightTrack.defaultDir());
                liveTrack.setProblemListener(this::logLine);
                if (!liveVirtual) liveTrack.setLabel(de.droiddrone.pc.flights.FlightRecord.fileLabel(phone));
                DemoSaves demoSaves = liveVirtual ? null : liveDemo;
                if (demoSaves != null) { // 2026-11-26 Q-99 demo: watching DEMO's pilot PC - this track is DEMO's too
                    liveTrack.setFileListener(demoSaves::note);
                    liveTrack.leaveLastPosition();
                }
            } catch (IOException e) {
                liveTrack = new FlightTrack(null);
            }
            track = liveTrack;
            logLine("The pilot now flies " + phone + " (was " + watchedPhone + "): new track started.");
            pushKept();
        }
        if (!phone.equals(watchedPhone)) {
            liveTrackName = flightName(phone);
            liveTrackDrone = phone;
            de.droiddrone.pc.flights.FlightRecord record = flightRecord;
            if (record != null && watchedPhone == null) record.drone(phone); // watching: the flight is that phone's
            stanagStreams.refreshSoon(); // the watched video is another drone's now: its STANAG stream takes it
        }
        watchedPhone = phone;
    }

    // ------------------------------------------------------------------ every drone on the network (1.0.41)

    /**
     * Once a second: the other drones on the map (where their phones say they are, phone app pc.32), and the PHONE
     * list's sleep countdowns.
     */
    private void refreshNetwork() {
        long now = System.currentTimeMillis();
        String flying = connection == null ? null : connection.getLink().isSpectator() ? connection.getLink().getPilotPhone()
                : config.getString(Names.PHONE_NAME_KEY);
        // the flown drone is left out only once its live position is on the map: until then (a CONNECT waiting for a
        // sleeping or overwatching phone to wake, its new track still empty) its own sign stays (1.0.50, the pilot)
        boolean liveShown = false;
        if (connection != null && track != null && track.last() != null) {
            ControlLink.State st = connection.getLink().getState();
            liveShown = st == ControlLink.State.READY || st == ControlLink.State.SPECTATING;
        }
        List<MapView.NetDrone> drones = new ArrayList<>();
        Map<String, Long> placeAt = new HashMap<>(); // 2026-11-27 B9 (Q-99 demo): when each sign's place was heard
        List<de.droiddrone.pc.flights.ClosestApproach.Other> airborne = new ArrayList<>(); // AC-14
        for (NameService.DronePosition d : nameService.dronePositions()) {
            if (liveShown && d.name().equalsIgnoreCase(flying)) continue; // shown live already
            Names.Position p = d.position();
            long age = now - d.at() + p.ageS() * 1000L;
            // B3: an armed rover is nothing to come close to in the air
            if (Boolean.TRUE.equals(p.armed()) && age <= 10_000 && !d.name().equalsIgnoreCase(flying) && !VirtualFleet.isVirtual(names.ipOf(d.name()))
                    && !isRoverName(d.name())) {
                airborne.add(new de.droiddrone.pc.flights.ClosestApproach.Other(d.name(), p.lat(), p.lon(), Double.NaN));
            }
            if (observedNames.contains(d.name())) continue; // OBSERVATION draws it, numbered
            String ip = names.ipOf(d.name());
            Asleep sleeping = ip == null ? null : power.asleep(ip);
            String pilot = p.pilotIp().isEmpty() ? null : names.nameAt(p.pilotIp());
            // 1.0.50 (the pilot): asleep and overwatching drones get signs of their own, never the lost one's - until
            // they miss their check-ins, then they are unknown; a drone gone quiet while flown or armed is lost
            MapView.Kind kind;
            String doing;
            boolean blind = false;
            String standbyName = ip == null || sleeping != null ? null : standbyPhones.get(ip);
            if (standbyName != null && Boolean.TRUE.equals(p.armed())) {
                standbyPhones.remove(ip); // armed ends standby on the phone
                standbyName = null;
            }
            int said = p.powerMode(); // pc.39: what the phone said it was doing at the last scan that heard it
            // 1.0.64: fresh as long as the scan asks a resting phone (once a minute): with 30 s a phone another PC put to
            // standby read STANDBY and NOT HEARD by turns
            if (standbyName == null && sleeping == null && said >= 1 && said <= 3 && now - d.at() <= NameService.saidFreshMs(said)) {
                // put to sleep by another PC (or by this one, forgotten): its own word, while it is heard
                kind = said == 3 ? MapView.Kind.OVERWATCH : said == 1 ? MapView.Kind.STANDBY : MapView.Kind.ASLEEP;
                doing = (said == 1 ? "STANDBY" : said == 2 ? "DEEP SLEEP" : "OVERWATCH") + " (the drone says)";
            } else if (standbyName != null) {
                kind = age > 120_000 ? MapView.Kind.UNKNOWN : MapView.Kind.STANDBY; // its own sign (was the moon: "jumps to deep sleep")
                doing = age > 120_000 ? "STANDBY - NOT HEARD " + Names.agoText(now - age, now).toUpperCase(Locale.ROOT) + " - UNKNOWN"
                        : "STANDBY - PILOT UAV wakes it";
            } else if (sleeping != null) {
                long overdue = power.checkInOverdue(sleeping, now);
                if (overdue > 0) {
                    kind = MapView.Kind.UNKNOWN;
                    doing = sleeping.mode() + " - MISSED CHECK-IN, NOT HEARD " + Names.agoText(power.lastHeard(sleeping), now).toUpperCase(Locale.ROOT) + " - UNKNOWN";
                } else {
                    kind = sleeping.overwatch() ? MapView.Kind.OVERWATCH : MapView.Kind.ASLEEP;
                    // 1.0.64: an overwatch that sees nothing says so on the map (its eye crossed out), not only in the log
                    blind = isBlind(sleeping.name());
                    doing = sleeping.mode() + (blind ? " - BLIND" : "")
                            + (sleeping.listening() ? " - LISTENING" : " - check in " + PowerController.clock(power.nextCheck(sleeping, now) - now));
                }
            } else if (age > 30_000) {
                boolean wasFlying = Boolean.TRUE.equals(p.armed()) || p.flown();
                kind = wasFlying ? MapView.Kind.LOST : MapView.Kind.UNKNOWN;
                doing = (wasFlying ? "LINK LOST" + (Boolean.TRUE.equals(p.armed()) ? " WHILE ARMED" : "") : "NOT HEARD - UNKNOWN") + " - " + Names.agoText(now - age, now);
            } else {
                kind = MapView.Kind.ACTIVE;
                doing = activeDoing(p, pilot);
            }
            // a mode queued here: the sign stays as confirmed, an arrow to the queued one beside it (2026-11-10, the pilot)
            FleetManager.Wanted queuedMode = fleets == null ? null : fleets.manager().wanted(d.name());
            MapView.Kind queued = null;
            if (queuedMode != null && !Boolean.TRUE.equals(p.armed())) {
                queued = MapView.queuedKind(queuedMode.mode());
                if (queued != null) doing += " - " + PowerController.modeWord(queuedMode.mode()) + " QUEUED "
                        + FleetCards.queuedAgo(queuedMode.queuedAt() <= 0 ? -1 : now - queuedMode.queuedAt()).toUpperCase(Locale.ROOT);
            }
            // 1.0.71: what this PC knows of every phone's place is kept on disk (never a made-up drone's)
            // 2026-11-26 Q-99 demo: a DEMO drone's too (LAST KNOWN shown in the demo; END DEMO puts its line back)
            if (!VirtualFleet.isVirtual(ip) || Boolean.getBoolean("draupne.bench.madeUpSaves") || DemoSaves.saves(d.name()))
                lastKnown.place(d.name(), p.lat(), p.lon(), d.at() - p.ageS() * 1000L);
            Long outAt = outOfAction.get(d.name());
            if (outAt != null) { // 1.0.71: it stays until the pilot clears it - a phone heard again is still out of action
                kind = MapView.Kind.OUT_OF_ACTION;
                doing = "OUT OF ACTION - " + Names.agoText(outAt, now).toUpperCase(Locale.ROOT);
                queued = null;
                blind = false;
            }
            if (kind == MapView.Kind.UNKNOWN) { // 1.0.71 (the pilot: "show last mode when unknown"): what it was, first
                // 2026-11-26 Q-99 demo: in DEMO a made-up drone's last mode is kept too (END DEMO takes it off)
                de.droiddrone.pc.LastKnown.Entry known = VirtualFleet.isVirtual(ip) && !DemoSaves.on() ? null : lastKnown.get(d.name());
                String was = known == null ? null : de.droiddrone.pc.LastKnown.wasText(known.mode(), age);
                if (was != null) doing = was + " - " + doing;
            }
            if (kind == MapView.Kind.LOST) queued = null;
            String state = (VirtualFleet.isVirtual(ip) ? "VIRTUAL - " : "") + doing;
            String fleetState = fleetOps.stateOf(d.name()); // fleet FD-2: TRANSIT, YOUR TURN, IN GROUP ... on its label
            if (fleetState != null) state = state + " - " + fleetState;
            // F-055: the sign where its track ends, when that is newer than the network's place of it
            FlightTrack lt = liveTrack;
            FlightTrack.Point end = lt == null ? null : lt.last();
            long scanAt = d.at() - p.ageS() * 1000L;
            double[] at = signPlace(d.name(), p.lat(), p.lon(), scanAt, liveTrackDrone, end);
            // 2026-11-27 B9 (Q-99 demo): a drone of the group stands where its newest group report has it, when that is
            // newer (twice a second) - the name scan's place is up to 5 s old: the followers' signs trailed the group's
            // outline and jumped 48-69 m. Everything else on the sign stays the scan's
            long atWall = end != null && liveTrackDrone != null && d.name().equalsIgnoreCase(liveTrackDrone) && end.timeMs() > scanAt
                    ? end.timeMs() : scanAt;
            double[] report = fleetOps.groupPlace(d.name(), now);
            at = groupSignPlace(at, atWall, report);
            placeAt.put(d.name(), report != null && report[2] > atWall ? (long) report[2] : atWall);
            // armed with nobody at its sticks (its phone has no pilot's link): a sign of its own (2026-11-24, the pilot)
            boolean armedAlone = Boolean.TRUE.equals(p.armed()) && !p.flown();
            // its corner badges (2026-11-24, the pilot's SIGNAL icons): LOW BATTERY by its FLEET card, CHECK-IN OVERDUE or
            // LISTENING while it rests, VIRTUAL for the lab's and demo's
            int badges = (VirtualFleet.isVirtual(ip) ? DroneIcons.Badge.VIRTUAL.bit() : 0);
            if (sleeping != null && power.checkInOverdue(sleeping, now) > 0) badges |= DroneIcons.Badge.OVERDUE.bit();
            else if (sleeping != null && sleeping.listening()) badges |= DroneIcons.Badge.LISTENING.bit();
            if (fleets != null) for (FleetCards.Card fc : fleets.cards()) {
                if (fc.name().equalsIgnoreCase(d.name()) && FleetCards.lowBattery(fc)) badges |= DroneIcons.Badge.BATTERY.bit();
            }
            if (fleetOps.isFollower(d.name())) badges |= DroneIcons.followerFlags(fleetOps.stateOf(d.name())); // out of its place
            // AUTOPILOT (2026-11-24): TAKEOFF from the call / AUTOLAUNCH on, else an armed drone nobody flies by its mode
            badges |= DroneIcons.apBits(fleetOps.takingOff(d.name()) ? DroneIcons.AP_TAKEOFF
                    : armedAlone ? DroneIcons.apCodeOf(p.arduMode(), Names.kindOf(d.name()) == Names.Kind.ROVER) // rover: its modes
                    : DroneIcons.AP_NONE);
            drones.add(new MapView.NetDrone(d.name(), at[0], at[1], state, kind, p.flown(), pilot, queued, d.headingDeg(),
                    blind && kind == MapView.Kind.OVERWATCH, fleetOps.isMarked(d.name()), fleetOps.isFollower(d.name()), armedAlone, badges));
        }
        networkAirborne = airborne;
        // the flown drone's own place too (the network says nothing of it while this PC flies it)
        if (connection != null && !liveVirtual && !connection.getLink().isSpectator() && flying != null && !flying.isEmpty()) {
            FlightTrack.Point at = liveTrack == null ? null : liveTrack.last();
            if (at != null) lastKnown.place(flying, at.lat(), at.lon(), at.timeMs());
        }
        // 1.0.71: a phone the network has no place of now - not heard since this PC started, or gone quiet - stands at
        // the last place this PC knew it at (kept on disk): an OUT OF ACTION drone with its sign, any other as UNKNOWN
        Set<String> shown = new HashSet<>();
        for (MapView.NetDrone x : drones) shown.add(x.name().toLowerCase(Locale.ROOT));
        for (de.droiddrone.pc.LastKnown.Entry k : lastKnown.all()) {
            if (!k.hasPlace() || shown.contains(k.name().toLowerCase(Locale.ROOT))) continue;
            if (liveShown && k.name().equalsIgnoreCase(flying)) continue;
            if (observedNames.contains(k.name()) || names.get(k.name()) == null) continue; // observed here, or forgotten
            Long outAt = null;
            for (Map.Entry<String, Long> e : outOfAction.entrySet()) if (e.getKey().equalsIgnoreCase(k.name())) outAt = e.getValue();
            String last = "LAST KNOWN " + Names.agoText(k.placeAt(), now).toUpperCase(Locale.ROOT);
            if (outAt != null) {
                drones.add(new MapView.NetDrone(k.name(), k.lat(), k.lon(), "OUT OF ACTION - " + last, MapView.Kind.OUT_OF_ACTION, false, null));
            } else if (connection == null || !k.name().equalsIgnoreCase(flying)) {
                // the chosen phone's own flight on the map already ends in its LAST KNOWN mark: not a second sign on it
                if (track != null && track.last() != null
                        && k.name().equalsIgnoreCase(trackDrone(track, liveTrack, liveTrackDrone, config.getString(Names.PHONE_NAME_KEY)))) continue; // F-055: the track's own
                String was = de.droiddrone.pc.LastKnown.wasText(k.mode(), -1);
                drones.add(new MapView.NetDrone(k.name(), k.lat(), k.lon(), (was == null ? "NOT HEARD" : was) + " - " + last,
                        MapView.Kind.UNKNOWN, false, null));
            }
        }
        lastKnown.saveIfDue(now);
        // 2026-11-27 B9 (Q-99 demo): kept, for the group's drones to move on between these rounds (refreshGroupSigns)
        netOwn = List.copyOf(drones);
        netPlaceAt = placeAt;
        showNetDrones(drones);
        if (!power.noneAsleep() && connection == null && !phoneCombo.isPopupVisible()) updatePhoneList(); // the countdowns
    }

    /**
     * 2026-11-27 B9 (Q-99 demo): the sign's place - the group's newest report {lat, lon, wall ms} when it is newer than the
     * place known (the name scan's, or the track's end).
     */
    static double[] groupSignPlace(double[] known, long knownAtWall, double[] report) {
        return report != null && report[2] > knownAtWall ? new double[]{report[0], report[1]} : known;
    }

    /**
     * 2026-11-27 B9 (Q-99 demo): the drones on the map as of the last round (this PC's own, not a mirror's), and when each
     * one's place was heard (wall clock).
     */
    private List<MapView.NetDrone> netOwn = List.of();
    private Map<String, Long> netPlaceAt = Map.of();

    /**
     * 2026-11-27 B9 (Q-99 demo): every SLOW_REFRESH_MS between the once-a-second rounds - a group's drone whose report came
     * since is moved to it, nothing else of it changed: its phone reports twice a second, and its sign follows each
     * report (a sign moved once a second still jumped twice a drone's step).
     */
    private void refreshGroupSigns() {
        List<MapView.NetDrone> own = netOwn;
        if (own.isEmpty() || mirror.isMirroring() || !fleetOps.active()) return;
        long now = System.currentTimeMillis();
        List<MapView.NetDrone> moved = null;
        Map<String, Long> at = null;
        for (int i = 0; i < own.size(); i++) {
            MapView.NetDrone d = own.get(i);
            Long known = netPlaceAt.get(d.name());
            double[] r = known == null ? null : fleetOps.groupPlace(d.name(), now);
            if (r == null || r[2] <= known || r[0] == d.lat() && r[1] == d.lon()) continue;
            if (moved == null) {
                moved = new ArrayList<>(own);
                at = new HashMap<>(netPlaceAt);
            }
            moved.set(i, new MapView.NetDrone(d.name(), r[0], r[1], d.state(), d.kind(), d.flown(), d.pilot(), d.queued(),
                    d.headingDeg(), d.blind(), d.reserve(), d.follower(), d.armedAlone(), d.badges()));
            at.put(d.name(), (long) r[2]);
        }
        if (moved == null) return;
        netOwn = List.copyOf(moved);
        netPlaceAt = at;
        showNetDrones(moved);
    }

    /** The other drones onto both maps (and the spectators' mirror). */
    private void showNetDrones(List<MapView.NetDrone> drones) {
        // 1.0.56: kept for the spectators' mirror; a spectator shows the pilot PC's drones instead (and flies none)
        List<MapView.NetDrone> shownDrones = mirror.drones(drones);
        java.util.function.BiConsumer<String, Boolean> onDrone = mirror.isMirroring() ? (n, w) -> {
        } : this::connectFromMap;
        miniMap.setNetDrones(shownDrones, onDrone);
        miniMap.setOnClearOutOfAction(this::clearOutOfActionByPilot);
        miniMap.setOnDronePicked(this::pickedOnMap);
        miniMap.setOnMarkOutOfAction(n -> markOutOfAction(n, "marked"));
        miniMap.setFleetOnly(this::fleetOnly); // 2026-11-26 (F-218): no CONNECT for a drone with no phone app
        if (mapWindow != null) {
            mapWindow.map().setNetDrones(shownDrones, onDrone);
            mapWindow.map().setOnClearOutOfAction(this::clearOutOfActionByPilot);
            mapWindow.map().setOnDronePicked(this::pickedOnMap);
            mapWindow.map().setOnMarkOutOfAction(n -> markOutOfAction(n, "marked"));
            mapWindow.map().setFleetOnly(this::fleetOnly); // F-218
        }
    }

    // ------------------------------------------------------------------ FLEET MANAGEMENT (1.0.52)

    private static final String FLEET_QUEUE_KEY = "fleet.queue";
    /** FLEET MANAGEMENT (1.0.52): queued modes and the FLEET tab's cards; set in the constructor. */
    private FleetController fleets;

    /** True when this PC's pilot link is to that phone. */
    /**
     * The BTR scenario's setup (2026-11-25, the pilot: "the setup does not work" - it asked once, and FLEET refused two of
     * the three without a word in the log): this phone to OVERWATCH, always listening. Null once it is; else what holds
     * it, for the card - asked again each time this is called.
     */
    String scenarioOverwatch(String phone) {
        if (overwatchesListening(phone)) return null;
        if (connectedTo(phone)) {
            if (fcArmedNow()) return "CONNECTED HERE AND ARMED: LAND AND DISARM IT";
            disconnect(); // flown here and on the ground: let go, so FLEET can put it to sleep
            return "DISCONNECTED - OVERWATCH NEXT";
        }
        if (fleets == null) return "NO FLEET";
        // its own phone's fresh word: armed (the lab lands it), or disarmed - then this PC's "it may still fly" from when
        // it was flown here earlier lets go of it (as IT'S DOWN would, for this drone only)
        NameService.DronePosition dp = null;
        for (NameService.DronePosition d : nameService.dronePositions()) if (d.name().equalsIgnoreCase(phone)) dp = d;
        Names.Position said = dp == null ? null : dp.position();
        boolean fresh = said != null && System.currentTimeMillis() - dp.at() < 30_000;
        if (fresh && Boolean.TRUE.equals(said.armed())) return "FLYING - THE LAB LANDS IT, WAIT";
        if (fresh && Boolean.FALSE.equals(said.armed())) PossiblyFlying.pc().markDown(phone);
        // the same OVERWATCH queued: its phone takes it at its next word; anything else queued from before is replaced
        if (fleets.queued(phone, ControlLink.POWER_OVERWATCH, de.droiddrone.common.SleepCheck.ALWAYS)) return "OVERWATCH ASKED - WAITING FOR THE DRONE";
        String why = fleets.requestWhy(phone, ControlLink.POWER_OVERWATCH, de.droiddrone.common.SleepCheck.ALWAYS);
        return why == null ? "OVERWATCH ASKED" : why.toUpperCase(Locale.ROOT);
    }

    /** In OVERWATCH, always listening, by this PC's sleep book (F-212: the BTR scenario asks no second OVERWATCH of it). */
    boolean overwatchesListening(String phone) {
        String ip = names.ipOf(phone);
        PowerController.Asleep a = ip == null ? null : power.asleep(ip);
        return a != null && a.overwatch() && a.listening();
    }

    private boolean connectedTo(String phone) {
        return fleets.connectedTo(phone);
    }

    /**
     * A card's button: the mode queued for the phone - or refused, said beside the button. F-176 (2026-11-26): near is
     * the control pressed (FLEET's button or EVERY, in the map window; the LINK card's button) - it shakes and the words
     * go under it, in its own window (they went under the whole FLEET panel, with no room there; FLEET's DEEP SLEEP and
     * OVERWATCH on the phone flown here shook the LINK card's button instead).
     */
    void fleetRequest(String phone, int mode, int intervalMin, JComponent near) {
        if (connection != null && !connection.getLink().isSpectator() && connectedTo(phone)) {
            // the phone this PC flies (2026-11-10, the pilot: "If connected to a phone in pilot mode, it is not possible to
            // select standby from the map"): as the LINK card's STANDBY MODE, DEEP SLEEP and OVERWATCH
            if (mode == ControlLink.POWER_STANDBY) {
                if (fcArmedNow()) {
                    refused(near, phone, mode, "ARMED", "No standby while the drone is armed: disarm first.");
                    return;
                }
                if (confirmEndWhileArmed("Standby mode")) disconnectToStandby();
                refreshConnectText();
            } else {
                askPower(mode, near);
            }
            return;
        }
        if (fleets == null) return;
        String no = fleets.requestWhy(phone, mode, intervalMin);
        if (no != null) refused(near, phone, mode, FleetController.refusalTitle(mode, no), no); // F-199: ALREADY ...
    }

    /**
     * 2026-11-26 (F-218): a drone known to have no phone app - the lab's fleet-only drones (Names.Entry.fleetOnly): the
     * map's CONNECT greyed for it.
     */
    boolean fleetOnly(String phone) {
        Names.Entry e = names.get(phone);
        return e != null && e.fleetOnly();
    }

    /** FLEET's PILOT UAV: as the map's right-click "fly" (a sleeping drone wakes at its next check). */
    void fleetConnect(String phone) {
        if (connectedTo(phone)) return;
        connectFromMap(phone, false);
    }

    void fleetCancel(String phone) {
        if (fleets != null) fleets.cancel(phone);
    }

    /** Once a second: every phone's card for the map window (only while it is open). */
    private void refreshFleet() {
        if (fleets != null) fleets.refresh();
        MapWindow mw = mapWindowIfOpen(); // fleet G4: the follower group on the map
        java.util.function.Supplier<de.droiddrone.pc.air.GroupLink.Picture> tg = tourGroup;
        // GU-8: a spectator draws the pilot PC's group (its own while not mirroring)
        if (mw != null) mw.setGroup(mirror.groupShown(tg != null ? tg.get() : fleetOps.picture()));
        fleetOps.tickReserves(); // fleet area F: calls waiting for a column, orders sent again until answered
        for (String called : launchWake.called()) { // G3: a reserve woken for its call reports now - awake
            if (!fleetOps.reportingNow(called)) continue;
            // a report since its check-in's "wake" (the lab, 2026-11-25: one from before its sleep, then one from just
            // after it - it keeps reporting a few seconds - counted, and it slept through its first check-in)
            if (!launchWake.reportHeard(called, fleetOps.heardAgoMs(called), System.currentTimeMillis())) continue;
            String ip = names.ipOf(called);
            if (ip != null && power.isAsleep(ip)) power.clear(ip);
        }
        recordClosestApproach();
    }

    /** Other drones the network says are armed, from the last network refresh: where each is (AC-14). */
    private volatile List<de.droiddrone.pc.flights.ClosestApproach.Other> networkAirborne = List.of();

    /**
     * Fleet AC-14: once a second while this PC flies a real drone and it is armed, the nearest other DRAUPNE drone in
     * the air goes into the flight's record - for PREVIOUS FLIGHTS. Those the fleet tracks count with their height, the
     * others the network says are armed by their place only.
     */
    private void recordClosestApproach() {
        de.droiddrone.pc.flights.FlightRecord record = flightRecord;
        de.droiddrone.pc.ControlLink l = flownLink();
        if (record == null || l == null || liveVirtual) return;
        FcTelemetry t = l.getTelemetry();
        if (!t.isArmedNow(MonoClock.ms(), 2000)) return;
        FcTelemetry.Gps gps = t.getGps();
        if (gps == null || !gps.positionOk()) {
            record.closestWatched();
            return;
        }
        // 2026-11-26 Q-99 demo: a DEMO drone (saved now) has no fcPhone - its own name, so it is never its own nearest
        String flown = fcPhone != null ? fcPhone : flownName;
        Map<String, de.droiddrone.pc.flights.ClosestApproach.Other> others = new java.util.LinkedHashMap<>();
        for (de.droiddrone.pc.flights.ClosestApproach.Other o : networkAirborne) others.put(o.name().toLowerCase(Locale.ROOT), o);
        for (de.droiddrone.pc.flights.ClosestApproach.Other o : fleetOps.airborne()) others.put(o.name().toLowerCase(Locale.ROOT), o);
        record.closest(de.droiddrone.pc.flights.ClosestApproach.nearest(flown, gps.latDeg(), gps.lonDeg(), fleetOps.altAmslOf(flown),
                others.values()), System.currentTimeMillis());
    }

    /** Fleet TO-2: the tour's or DEMO's virtual group on the map in place of this PC's own (null: its own). */
    private volatile java.util.function.Supplier<de.droiddrone.pc.air.GroupLink.Picture> tourGroup;

    void setTourGroup(java.util.function.Supplier<de.droiddrone.pc.air.GroupLink.Picture> g) {
        tourGroup = g;
    }

    // ------------------------------------------------------------------ the map's hover views (2026-11-24)

    /** The one unpinned hover view, and the pinned ones (kept until their X). */
    private DroneViewWindow hoverView;
    private final List<DroneViewWindow> pinnedViews = new ArrayList<>();
    private javax.swing.Timer hoverClose;
    static final int HOVER_LEAVE_MS = 800;

    /**
     * The map's mouse rests on a drone's sign (name and the place on the screen), or left it (null): its small picture
     * beside the sign; unpinned, it closes once the mouse is off both the sign and the view (HOVER_LEAVE_MS).
     */
    /** The drones' camera pictures from their check-ins (the bench reads them). */
    de.droiddrone.pc.SnapshotStore snapshots() {
        return snapshots;
    }

    /** The map's hover view now, or null (the bench reads it). */
    /** The pilot video's frames shown a second now (the bench reads it); -1: no video. */
    int shownFpsForBench() {
        VideoPipeline v = video;
        VideoPipeline.Stats s = v == null ? null : v.stats();
        return s == null ? -1 : s.shownFps();
    }

    DroneViewWindow hoverView() {
        return hoverView;
    }

    void hoverDrone(MapView.Hover hover) {
        hoverDrone(hover, this);
    }

    /**
     * As above, the view owned by the window the mouse is in (2026-11-25, the test night's lab run, F-102: owned by this
     * window, a hover in the popped-out map window brought this window up over the map - the hover closed at once, the
     * mouse being off the map then, and the map was hidden). 2026-11-26 (Q-90): the view up and to the right of the
     * drone's sign, clear of its tag and of where the right-click menu opens (DroneViewWindow.hoverBounds).
     */
    void hoverDrone(MapView.Hover hover, java.awt.Window in) {
        pinnedViews.removeIf(v -> !v.isDisplayable());
        if (hoverView != null && hoverView.pinned()) { // pinned while hovered: it stays, as the others
            pinnedViews.add(hoverView);
            hoverView = null;
        }
        if (hover == null) {
            closeHoverSoon();
            return;
        }
        String phone = hover.name();
        if (hoverClose != null) hoverClose.stop();
        for (DroneViewWindow v : pinnedViews) if (v.phone().equalsIgnoreCase(phone)) return; // pinned already
        if (hoverView != null && hoverView.isDisplayable() && hoverView.phone().equalsIgnoreCase(phone)) return;
        if (hoverView != null) hoverView.closeAnimated();
        // 2026-11-25: with its camera picture from its check-ins, shown while no live picture comes. G9 (review
        // 2026-11-25): not while by its own word it is somewhere else now (asleep or awake). Q-1 (the pilot's answer,
        // the test night): a resting drone (STANDBY, DEEP SLEEP, OVERWATCH) is not woken by a hover - its picture
        // only, VIEW on the hover for live video
        boolean resting = DroneViewWindow.restingMode(saidModeOf(names.ipOf(phone)));
        hoverView = DroneViewWindow.openHover(in == null ? this : in, phone, fleetHostAddress(phone), config.getKey(),
                hover, () -> hoverPicture(snapshots, phone, nameService.dronePositions()), resting);
        // 2026-11-25 (test day, AG-POWER): VIEW on a drone in deep sleep or overwatch - woken at its check-in while the
        // view is open (an observer alone wakes only standby)
        if (hoverView != null) hoverView.onLiveWanted(on -> power.wantLive(phone, on));
    }

    /**
     * 2026-11-26 (Q-90): a map's right-click menu opens at menu (on the screen) - the hover view moves off it, or goes at
     * once where it has no room clear of it. A pinned view stays where the pilot put it.
     */
    void hoverMenu(java.awt.Rectangle menu) {
        DroneViewWindow v = hoverView;
        if (v == null || menu == null || v.pinned() || !v.isDisplayable() || v.keepClearOf(menu)) return;
        v.closeNow();
        hoverView = null;
    }

    /**
     * The hover's camera picture of a drone: its newest, unless it is reported elsewhere now (G9) - by its name reply or
     * check-in, never this PC's own older record. 2026-11-25 (test day, AG-POWER): with the GPS that place came from
     * (SnapshotStore.latest(name, Position)): the lab's STANDBY reply with the phone's own place hid its drone's picture.
     */
    static de.droiddrone.pc.SnapshotStore.Snapshot hoverPicture(de.droiddrone.pc.SnapshotStore store, String phone,
                                                                 java.util.Collection<NameService.DronePosition> positions) {
        for (NameService.DronePosition d : positions)
            if (d.name().equalsIgnoreCase(phone) && d.position() != null) return store.latest(phone, d.position());
        return store.latest(phone);
    }

    /** Where a drone says it is: its name reply or its check-in (never this PC's own older record); null: not known. */
    private double[] reportedPlace(String phone) {
        for (NameService.DronePosition d : nameService.dronePositions())
            if (d.name().equalsIgnoreCase(phone) && d.position() != null) return new double[]{d.position().lat(), d.position().lon()};
        return null;
    }

    private void closeHoverSoon() {
        if (hoverClose != null) hoverClose.stop();
        hoverClose = new javax.swing.Timer(HOVER_LEAVE_MS, e -> {
            DroneViewWindow v = hoverView;
            if (v == null || v.pinned()) return;
            java.awt.PointerInfo pi = java.awt.MouseInfo.getPointerInfo();
            if (pi != null && v.covers(pi.getLocation())) { // on the view itself: asked again later
                closeHoverSoon();
                return;
            }
            v.closeAnimated(); // fades out (2026-11-25)
            hoverView = null;
        });
        hoverClose.setRepeats(false);
        hoverClose.start();
    }

    /** A drone's phone as the fleet reaches it (its observation stream comes from there). */
    private java.net.InetSocketAddress fleetHostAddress(String phone) {
        String ip = names.ipOf(phone);
        return ip == null ? null : new java.net.InetSocketAddress(ip, de.droiddrone.pc.fleet.VirtualFleet.portOf(ip, config.getPort()));
    }

    /** The ArduPilot drone this PC flies now - VIRTUAL ones of the SITL lab too - or null (FLY HERE, the fleet). */
    // ------------------------------------------------------------------ GUIDED POINT from the map (2026-11-24)

    /** The guided point sent and accepted, and the link it went on (G4: forgotten when another place goes to it). */
    private final GuidedPoint.Kept guidedKept = new GuidedPoint.Kept();
    /** The height the pilot gave the first time in this run (m over home); NaN: not asked yet - asked once per run. */
    private volatile double guidedHeightM = Double.NaN;

    /** Both maps' GUIDED POINT host. */
    final MapView.GuidedHost guidedHost = new MapView.GuidedHost() {
        @Override
        public String drone() {
            if (roverAuto.goHereWhyNot() != null) return null; // rover round 2: a disarmed rover gets no GO HERE
            return guidedDrone();
        }

        @Override
        public String whyNot() {
            String rover = roverAuto.goHereWhyNot(); // rover round 2: "arm first"
            return rover != null ? rover : guidedWhyNot();
        }

        @Override
        public double[] point() {
            if (roverAuto.ground()) return roverAuto.mapPoint(); // rover round 2: its point {lat, lon, metres to it}
            GuidedPoint.Point p = guidedNow();
            return p == null ? null : new double[]{p.lat(), p.lon(), p.heightM()};
        }

        @Override
        public double heightM() {
            return guidedHeightM;
        }

        @Override
        public void here(String drone, double lat, double lon) {
            guidedHere(drone, lat, lon);
        }

        @Override
        public void changeHeight() {
            guidedChangeHeight();
        }

        @Override
        public boolean flies() {
            return !roverAuto.ground(); // rover round 2: no FLY HERE, no heights for a rover
        }

        @Override
        public double[] lineFrom() {
            return roverAuto.mapFrom(); // rover round 2: the straight line from the rover to its point
        }

        @Override
        public java.util.List<double[]> path() {
            return roverAuto.mapPath(); // rover round 2: the route the rover's box shows or it drives
        }

        @Override
        public java.util.List<javax.swing.JMenuItem> moreItems(double lat, double lon) {
            return roverAuto.menuItems(lat, lon); // rover round 3: ROUTE TO HERE, HOME, DRIVES ... (no strip any more)
        }
    };

    /** The ArduPilot drone flown here that may get a guided point: not while watching, nor in a DISCARD hand-over. */
    String guidedDrone() {
        if (fleetWatchOnly() || fleetOps.newLeadLeaving()) return null;
        String flown = flownArduName();
        if (flown != null) return flown;
        // 2026-11-24, the pilot ("selected or flying"): the drone picked on the map / in FLEET, flying on its own
        String picked = pickedPhone;
        return picked != null && fleetOps.guidable(picked) ? picked : null;
    }

    /** Why GUIDED POINT can't go now (the right-click shows it greyed with this), null when it can. */
    String guidedWhyNot() {
        if (guidedDrone() != null) return null;
        if (fleetWatchOnly()) return "watching only";
        if (fleetOps.newLeadLeaving()) return "the new lead is still leaving the group";
        de.droiddrone.pc.ControlLink l = flownLink();
        if (l == null) return "fly a drone, or pick one flying on its own";
        if (l.getFcInfo() == null) return "its flight controller not read yet";
        if (l.getFcInfo().getFcVariant() != FcInfo.FC_VARIANT_ARDUPILOT) return "ArduPilot drones only";
        return "not known which drone this is - reconnect";
    }

    /** The drone last picked on the map or in FLEET (GUIDED POINT for a drone nobody pilots). */
    private volatile String pickedPhone;

    /** The guided point standing now: same link, in GUIDED (or just sent), nothing else sent there since; else forgotten. */
    GuidedPoint.Point guidedNow() {
        de.droiddrone.pc.ControlLink l = flownLink();
        return guidedKept.now(l, l == null ? -1 : l.getTelemetry().getArduMode(), MonoClock.ms());
    }

    /**
     * G4 (review 2026-11-25): GO LOOK, DISCARD LEAD's hold or a route's GO went to the drone on this link: its guided
     * point is no longer where it goes - forgotten, its marker and GUIDED HEIGHT with it. Any thread.
     */
    void guidedSuperseded(de.droiddrone.pc.ControlLink l) {
        guidedKept.otherSent(l);
        SwingUtilities.invokeLater(() -> {
            miniMap.repaint();
            MapWindow mw = mapWindowIfOpen();
            if (mw != null) mw.map().repaint();
        });
    }

    /**
     * GUIDED POINT HERE for the drone the menu named (G7, review 2026-11-25: it picked again at the click - the point
     * could go to another drone, or nowhere without a word).
     */
    private void guidedHere(String labelled, double lat, double lon) {
        if (roverAuto.goHere(labelled, lat, lon)) return; // rover round 2: GO HERE - the approval box first
        String d = guidedMay(labelled);
        if (d == null) return;
        double h = guidedHeightM;
        if (Double.isNaN(h)) { // the first time in this run: asked, then kept
            de.droiddrone.pc.ControlLink l = d.equals(flownArduName()) ? flownLink() : null;
            de.droiddrone.pc.FcTelemetry.Altitude a = l == null ? null : l.getTelemetry().getAltitude();
            Double asked = askGuidedHeight(GuidedPoint.suggested(a == null ? Double.NaN : a.meters()));
            if (asked == null) return;
            h = guidedHeightM = asked;
            // G6 / G7: the question is modal - another drone flown, or this one piloted, meanwhile: asked again
            d = guidedMay(labelled);
            if (d == null) return;
        }
        // Q-6: the map's ground at the point looked up off Swing's thread - asked about here when low - then sent
        guidedGroundChecked(d, lat, lon, h, checked -> guidedSend(labelled, lat, lon, checked));
    }

    /** GUIDED POINT HERE, its height checked against the ground (Q-6): to the drone the menu named, if it still may. */
    private void guidedSend(String labelled, double lat, double lon, double h) {
        String d = guidedMay(labelled); // G6 / G7: the ground's question may have been open a while
        if (d == null) return;
        if (!d.equals(flownArduName())) { // a drone nobody pilots: its phone takes the point (FleetOps)
            String why = fleetOps.guidedFor(d, lat, lon, h);
            if (why != null) fleetOps.problem("GUIDED POINT: " + why + ".");
            // G6 (review 2026-11-25): sent, not taken yet - FleetOps says "goes there" once its report says GUIDED
            else logLine("GUIDED POINT: " + d + " to " + Math.round(h) + " m ...");
            return;
        }
        de.droiddrone.pc.ControlLink l = flownLink();
        if (l == null) {
            logLine("GUIDED POINT not sent: " + d + "'s link is gone.");
            return;
        }
        // 2026-12-01 (Q-79): known on the ground - AUTOLAUNCH first if marked, then the point (before: sent to the disarmed drone)
        if (l.getTelemetry().isDisarmedNow(MonoClock.ms(), RcSession.FC_ARMED_FRESH_MS)) {
            guidedAfterLaunch(d, lat, lon, h);
            return;
        }
        sendGuided(l, d, new GuidedPoint.Point(lat, lon, h, MonoClock.ms()));
    }

    /**
     * 2026-12-01 (Q-79, the pilot: "make it autolaunch if able then move to the guided point, if not marked as safe to
     * autolaunch tell the user that"): GUIDED POINT HERE for the drone flown here on the ground. Marked SAFE TO AUTOLAUNCH:
     * its link here ends (its phone takes no launch while a pilot flies it), AUTOLAUNCH takes it up, then it goes to the
     * point (FleetOps.launchToPoint). Not marked: said, nothing else.
     */
    private void guidedAfterLaunch(String d, double lat, double lon, double h) {
        if (!fleetOps.isMarked(d)) {
            fleetOps.problem("GUIDED POINT: " + d + GuidedPoint.NOT_MARKED + "."); // the log and the OSD
            return;
        }
        logLine("GUIDED POINT: " + d + " on the ground - link ends, AUTOLAUNCH, then to the point.");
        disconnect();
        String why = fleetOps.launchToPoint(d, lat, lon, h);
        if (why != null) fleetOps.problem("GUIDED POINT: " + why + ".");
    }

    /** G7: the drone a point can go to now, when it is the one the menu named; else null, and why in the log. */
    private String guidedMay(String labelled) {
        String d = guidedDrone();
        String no = GuidedPoint.refused(labelled, d, d == null ? guidedWhyNot() : null);
        if (no == null) return d;
        logLine("GUIDED POINT not sent: " + no + ".");
        return null;
    }

    private void guidedChangeHeight() {
        GuidedPoint.Point p = guidedNow();
        de.droiddrone.pc.ControlLink l = flownLink();
        String d = guidedDrone();
        if (d == null) {
            String why = guidedWhyNot();
            logLine("GUIDED HEIGHT not set: " + (why == null ? "no drone for a guided point now" : why) + "."); // G7: every refusal said
            return;
        }
        if (p == null || l == null) { // F-155 (2026-11-25, the pilot): no point standing - the height the next one goes to
            double suggest = guidedHeightM;
            if (Double.isNaN(suggest)) {
                de.droiddrone.pc.ControlLink fl = d.equals(flownArduName()) ? l : null;
                de.droiddrone.pc.FcTelemetry.Altitude a = fl == null ? null : fl.getTelemetry().getAltitude();
                suggest = GuidedPoint.suggested(a == null ? Double.NaN : a.meters());
            }
            Double h = askGuidedHeight(suggest);
            if (h == null) return;
            guidedHeightM = h;
            logLine("GUIDED HEIGHT " + Math.round(h) + " m: for the next guided point.");
            return;
        }
        Double h = askGuidedHeight(p.heightM());
        if (h == null) return;
        guidedHeightM = h;
        guidedGroundChecked(d, p.lat(), p.lon(), h, sent -> { // Q-6
            if (guidedNow() != p || flownLink() != l) { // G4: modal - gone meanwhile, never the old point again
                logLine("GUIDED HEIGHT not sent: the point is gone (another place sent, or out of GUIDED).");
                return;
            }
            sendGuided(l, d, p.withHeight(sent, MonoClock.ms()));
        });
    }

    /**
     * Q-6 (2026-11-25, the pilot): the height asked, checked against the map's ground at the point - under
     * GuidedPoint.MIN_OVER_GROUND_M over it the pilot is asked "35 m over home is 5 m over the ground there - go higher?"
     * (yes: that much over it). The map's ground only (it may be offline: then nothing is asked); the drone's home from
     * its own fleet report, else the map's ground where its home is.
     */
    private void guidedGroundChecked(String drone, double lat, double lon, double heightM, java.util.function.DoubleConsumer then) {
        double fleetHome = fleetOps.homeAmslOf(drone);
        de.droiddrone.pc.ControlLink l = drone != null && drone.equals(flownArduName()) ? flownLink() : null;
        de.droiddrone.pc.FcTelemetry.Home hm = l == null ? null : l.getTelemetry().getHome();
        Thread t = new Thread(() -> { // the store's disk, the map's tiles: never on Swing's thread
            double ground = mapGround(lat, lon);
            double home = !Double.isNaN(fleetHome) ? fleetHome : hm == null ? Double.NaN : mapGround(hm.latDeg(), hm.lonDeg());
            SwingUtilities.invokeLater(() -> {
                double h = GuidedPoint.groundChecked(heightM, home, ground, q -> Dialogs.confirm(this, q, "GUIDED POINT",
                        javax.swing.JOptionPane.YES_NO_OPTION) == javax.swing.JOptionPane.YES_OPTION);
                if (h != heightM) logLine("GUIDED POINT: " + Math.round(h) + " m over home - " + Math.round(GuidedPoint.MIN_OVER_GROUND_M)
                        + " m over the ground there.");
                then.accept(h);
            });
        }, "guidedGround");
        t.setDaemon(true);
        t.start();
    }

    /** The map's ground there (AMSL): the offline store, else the map's height tiles; NaN: not known. Never on Swing's thread. */
    private double mapGround(double lat, double lon) {
        try {
            double g = de.droiddrone.pc.route.TerrainStore.onDisk().heightM(lat, lon);
            if (!Double.isNaN(g)) return g;
            Double t = new de.droiddrone.pc.route.TerrariumLookup(tileCache).heightM(lat, lon); // the map's own tiles
            return t == null ? Double.NaN : t;
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }

    /**
     * The height, m over home; null: cancelled. G5 (review 2026-11-25): a height not taken is asked again with the
     * limits shown - it was held to them, or "1,000" read as 1: never a height the pilot didn't type.
     */
    private Double askGuidedHeight(double now) {
        String notTaken = null, typed = Long.toString(Math.round(now));
        while (true) {
            typed = Dialogs.input(this, GuidedPoint.question(notTaken), typed);
            if (typed == null) return null;
            Double h = GuidedPoint.parseHeight(typed);
            if (h != null) return h;
            logLine("GUIDED POINT: \"" + typed.trim() + "\" not taken (" + Math.round(GuidedPoint.MIN_HEIGHT_M) + "-"
                    + Math.round(GuidedPoint.MAX_HEIGHT_M) + " m).");
            notTaken = typed;
        }
    }

    /** DO_REPOSITION through the tunnel, off Swing's thread; accepted: the point stands (and shows on the maps). */
    private void sendGuided(de.droiddrone.pc.ControlLink l, String drone, GuidedPoint.Point p) {
        logLine("GUIDED POINT: " + drone + " to " + Math.round(p.heightM()) + " m ...");
        Thread t = new Thread(() -> {
            String why = GuidedPoint.send(new de.droiddrone.pc.setup.ardu.TunnelWire(l), p.lat(), p.lon(), p.heightM());
            SwingUtilities.invokeLater(() -> {
                if (why != null) {
                    fleetOps.problem("GUIDED POINT: " + drone + " - " + why); // the log and the OSD
                    return;
                }
                guidedKept.sent(p, l);
                logLine("GUIDED POINT: " + drone + " goes there at " + Math.round(p.heightM()) + " m (GUIDED).");
                miniMap.repaint();
                MapWindow mw = mapWindowIfOpen();
                if (mw != null) mw.map().repaint();
            });
        }, "guidedPoint");
        t.setDaemon(true);
        t.start();
    }

    String flownArduName() {
        de.droiddrone.pc.ControlLink l = flownLink();
        return l == null || l.getFcInfo() == null || l.getFcInfo().getFcVariant() != FcInfo.FC_VARIANT_ARDUPILOT ? null : flownName;
    }

    /** Fleet AP-12: GO LOOK - the ArduPilot drone this PC flies goes to the alert's ground point and looks at it. */
    void goLook(String alertedBy, double[] at) {
        if (at == null) { // 2026-11-25 (test day, AG-POWER): the press did nothing, and nothing said why
            logLine("GO LOOK: " + alertedBy + "'s heading isn't known - no direction to go.");
            return;
        }
        de.droiddrone.pc.ControlLink l = flownLink();
        boolean sent = l != null && l.getTelemetry().isArmedNow(MonoClock.ms(), 3000)
                && l.sendFcCommand(de.droiddrone.common.FcCommand.goLook(at[0], at[1]));
        if (sent) {
            guidedSuperseded(l); // G4: a DO_REPOSITION in GUIDED - its guided point is not where it goes now
            logLine("GO LOOK: to " + alertedBy + "'s alert, the camera on it.");
        } else {
            logLine("GO LOOK: needs an ArduPilot drone this PC flies, in the air.");
        }
    }

    /** Fleet: this PC's own pilot link now (not a spectator's or a watcher's), or null. */
    de.droiddrone.pc.ControlLink flownLink() {
        Connection c = connection;
        if (c == null) return null;
        de.droiddrone.pc.ControlLink l = c.getLink();
        return l.isSpectator() || l.isWatchOnly() ? null : l;
    }

    /** The fleet's way back into the window. */
    private final class FleetHost implements FleetController.Host {
        @Override
        public String fleetState(String phone) {
            return fleetOps.stateOf(phone); // fleet FD-2 / FL-10
        }

        @Override
        public boolean safeToLaunch(String phone) {
            return fleetOps.isMarked(phone); // AL-1: the launch badge on its FLEET row, as on the map
        }

        @Override
        public boolean isFollower(String phone) { // FLEET's row: the follower sign (2026-11-24, the pilot's SIGNAL icons)
            return fleetOps.isFollower(phone);
        }

        @Override
        public boolean takingOff(String phone) { // FLEET's row: the TAKEOFF sign from the call on (2026-11-24)
            return fleetOps.takingOff(phone);
        }

        @Override
        public double heightOf(String phone) { // FLEET's row (2026-11-24): the drone flown here by its own link, others by their reports
            Connection c = connection;
            if (c != null && phone.equalsIgnoreCase(flownName) && c.getLink().getTelemetry().getAltitude() != null)
                return c.getLink().getTelemetry().getAltitude().meters();
            return fleetOps.heightOf(phone);
        }

        @Override
        public Connection connection() {
            return connection;
        }

        @Override
        public int detectionFor(String phone) {
            return detection.levelFor(phone);
        }

        @Override
        public boolean mutedFor(String phone) {
            return MainWindow.this.mutedFor(phone);
        }

        @Override
        public void saveWatched() {
            MainWindow.this.saveWatched();
        }

        @Override
        public void logLine(String text) {
            MainWindow.this.logLine(text);
        }

        @Override
        public MapWindow mapWindowIfOpened() {
            return mapWindow;
        }

        @Override
        public List<FleetCards.Card> fleetShown(List<FleetCards.Card> own) {
            // 1.0.64: this PC's own cards say OVERWATCH - BLIND (a spectator shows the pilot PC's as they come)
            return mirror.fleetShown(FleetCards.markBlind(own, MainWindow.this::isBlind));
        }

        @Override
        public CameraFootprint.Pose lastPose(String phone) {
            return phone != null && phone.equalsIgnoreCase(lastHeadingPhone) ? lastPose : null;
        }
    }

    // ------------------------------------------------------------------ SPECTATOR's mirror (1.0.56)

    /** Spectators see this PC's own view; watching a PC, its view here: MirrorController. */
    private MirrorController mirror;

    MirrorController mirror() {
        return mirror;
    }

    /** The tour's spectator steps: SPECTATOR is selected under CONNECT AS. */
    boolean tourSpectatorRole() {
        return ROLE_SPECTATOR.equals(roleCombo.getSelectedItem());
    }

    /** ...and this PC watches a pilot PC's flight now. */
    boolean tourSpectating() {
        Connection c = connection;
        return c != null && c.getLink().getState() == ControlLink.State.SPECTATING;
    }

    private final class MirrorHooks implements MirrorController.Host {
        @Override
        public void logLine(String text) {
            MainWindow.this.logLine(text);
        }

        @Override
        public boolean spectatorsAllowed() {
            return Connection.spectatorsAllowed(config);
        }

        @Override
        public String key() {
            return config.getKey();
        }

        @Override
        public int mode() {
            if (observation != null) return de.droiddrone.pc.Mirror.OBSERVER;
            Connection c = connection;
            return c != null && !c.getLink().isSpectator() && !c.getLink().isWatchOnly() ? de.droiddrone.pc.Mirror.PILOT : de.droiddrone.pc.Mirror.IDLE;
        }

        @Override
        public String phone() {
            return config.getString(Names.PHONE_NAME_KEY);
        }

        @Override
        public List<TileFeed> tileFeeds() {
            return observation == null ? List.of() : List.copyOf(tileFeeds);
        }

        @Override
        public int selectedTile() {
            ObservationSession o = observation;
            return o == null ? -1 : o.set().selected();
        }

        @Override
        public int enlargedTile() {
            ObservationSession o = observation;
            return o == null ? -1 : o.set().enlarged();
        }

        @Override
        public List<FleetCards.Card> fleetCards() {
            return fleets == null ? null : fleets.cards();
        }

        @Override
        public Pins pins() {
            return pins;
        }

        @Override
        public MapGraphics graphics() {
            return graphics;
        }

        @Override
        public Container videoHome() {
            return MainWindow.this.videoHome();
        }

        @Override
        public JComponent videoView() {
            return videoView;
        }

        @Override
        public ObservationGrid newGrid(ObservationGrid.Listener listener) {
            return new ObservationGrid(listener, cameraTurn, videoView::getOsdLayout, videoView::isOsdEnabled);
        }

        @Override
        public MapView miniMap() {
            return miniMap;
        }

        @Override
        public MapWindow mapWindowIfOpened() {
            return mapWindow;
        }

        @Override
        public boolean invertPitch() {
            return "true".equalsIgnoreCase(config.getString(OSD_INVERT_PITCH_KEY));
        }

        @Override
        public de.droiddrone.pc.air.GroupLink.Picture fleetGroup() {
            java.util.function.Supplier<de.droiddrone.pc.air.GroupLink.Picture> tg = tourGroup;
            return tg != null ? tg.get() : fleetOps.picture();
        }

        @Override
        public OsdFleet fleetOsd() {
            return flownLink() == null ? null : fleetOps.osd();
        }
    }

    /**
     * GU-8: this PC only watches - a spectator (of a pilot PC, or of a drone another PC flies) or an observation PC. It
     * shows the fleet's map and OSD elements and gets none of its controls.
     */
    boolean fleetWatchOnly() {
        Connection c = connection;
        if (c != null && (c.getLink().isSpectator() || c.getLink().isWatchOnly())) return true;
        return observation != null || (mirror != null && mirror.isMirroring());
    }

    /** Right-click on a drone on the map: fly it (as pilot), or watch it through the PC that flies it. */
    /** A hand-over's connect() runs (FL-6): its link is ControlLink.handOver's, the old video's end not waited for. */
    private boolean handingOver;
    /** F-134: the old session's GPS RESCUE switch (null: not known) and whether the new lead flies, for the new session. */
    private Boolean handOverRescue;
    private boolean handOverFlying;

    /**
     * Fleet FL-6 / FL-5: the group's new lead, flown now. DISCARD LEAD is the pilot's own switch (E4): no question -
     * the link to the old lead ends and the new lead's opens on the same port, its sticks as soon as its phone's session
     * is up. Its report (flying: fresh, armed, in the air) stands for its FC's own word until that comes.
     */
    private void handOverTo(String phone, boolean flying) {
        if (connectedTo(phone)) return;
        Connection was = connection;
        if (was == null || observation != null || was.getLink().isWatchOnly()) {
            connectFromMap(phone, false);
            return;
        }
        logLine("NEW LEAD " + phone + ": sticks to it.");
        RcSession old = session;
        handOverRescue = old == null ? null : old.rescueSwitch(); // F-134
        handOverFlying = flying;
        handingOver = true;
        try {
            disconnect();
            roleCombo.setSelectedItem(ROLE_PILOT);
            save(Map.of(Names.PHONE_NAME_KEY, phone));
            updatePhoneList();
            connect();
        } finally {
            handingOver = false;
        }
        if (session != null && flying) session.handedOver();
    }

    private void connectFromMap(String phone, boolean watch) {
        connectFromMap(phone, watch, true);
    }

    /**
     * 2026-11-27 Q-99 demo (the DEMO bench scene): as above; front false: the windows stay as they are. DEMO's wedge
     * connected to its lead by itself - at Demo mode and at RESTART, nothing pressed in the map window - and this window
     * jumped over the map window, where the keys fly (W did nothing, S saved a STILL here). 2026-11-27 Q-99 demo, shared
     * world: it connects to nothing now (the pilot's PILOT UAV does) - kept for a caller that must leave the windows be.
     */
    private void connectFromMap(String phone, boolean watch, boolean front) {
        if (front) toPilotWindow();
        if (observation != null && watch) {
            Dialogs.message(this, "Observing: STOP OBSERVING first.", "Observing", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        // 1.0.52 (the pilot: "PILOT UAV needs to put the connect as to pilot"): every PILOT UAV - fleet, map, alert -
        // flies: an observation (no sticks, streams only) ends first and CONNECT AS goes to Pilot below
        if (observation != null) stopObservation();
        if (connection != null) {
            Dialogs.message(this, "Connected: " + endLinkButton() + " first, then " + de.droiddrone.pc.Words.connectButton(isRoverName(phone)) + " on " + phone + ".",
                    "Connected", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String target = phone;
        if (watch) {
            NameService.DronePosition d = nameService.dronePositions().stream().filter(x -> x.name().equals(phone)).findFirst().orElse(null);
            target = d == null || d.position().pilotIp().isEmpty() ? null : names.nameAt(d.position().pilotIp());
            if (target == null) {
                Dialogs.message(this, "The PC flying " + phone + " isn't in the name map yet.", "Watch", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
        }
        roleCombo.setSelectedItem(watch ? ROLE_SPECTATOR : ROLE_PILOT);
        save(Map.of(Names.PHONE_NAME_KEY, target));
        updatePhoneList();
        logLine("From the map: " + (watch ? "watching " + phone + " through " + target : "connecting to " + phone) + ".");
        connect();
    }

    /** Flying with spectators: this PC's OSD warnings, for theirs (4 a second at most). */
    private void sharePilotView(ControlLink link) {
        long now = MonoClock.ms();
        if (now - pilotViewSentAt < 200) return;
        pilotViewSentAt = now;
        OsdRenderer.Data d = osdData();
        if (d == null) return;
        link.setPilotView(new ControlLink.PilotView(d.linkReady(), d.rcLive(), d.radioFrozen(), d.armSwitchUnknown(), d.relayed(),
                d.linkStalled(), d.rcWaiting(), d.banner(), d.linkHint(), d.channels(), config.getString(Names.PHONE_NAME_KEY),
                videoView.isUpsideDown()));
    }

    /** Back to normal on this PC's own link (an overwatch card's CONNECT on the drone this PC waits for). */
    private void wakePhone() {
        power.wanted = ControlLink.POWER_NORMAL;
        power.askedAt = MonoClock.ms();
        power.notSent();
        if (connection != null && power.phoneAsleep) {
            connection.getLink().setDormant(false);
            logLine(SleepCheck.isAlways(power.sentIntervalMin) ? "Waking: the drone is listening: now."
                    : "Waking: at the drone's next check (within " + power.sentIntervalMin + " min).");
        } else {
            logLine("Back to normal asked.");
        }
    }

    /** Connected and settled: in NORMAL, nothing asked, the link ready (a mode can be asked for). */
    private boolean powerIdle(ControlLink link) {
        FcTelemetry.PhonePower pp = link.getTelemetry().getPhonePower();
        int reported = pp == null ? -1 : pp.mode();
        return link.getState() == ControlLink.State.READY && power.wanted == ControlLink.POWER_NORMAL && reported <= 0;
    }

    /**
     * DEEP SLEEP and OVERWATCH as FLEET's buttons (2026-11-10, the pilot): grey text and outline for the mode the chosen
     * phone is in, red for the other. STANDBY MODE, STANDBY and PILOT UAV stay as they were.
     */
    private void markModeButtons() {
        int m = chosenPowerMode();
        // 1.0.64: the one asked of the connected phone and not there yet: "DEEP SLEEP...", yellow as a queued mode
        int asked = connection == null ? ControlLink.POWER_NORMAL : modeAsked;
        markModeButton(deepSleepButton, m == ControlLink.POWER_DEEP_SLEEP, ControlLink.POWER_DEEP_SLEEP, asked, sleepPad);
        markModeButton(overwatchButton, m == ControlLink.POWER_OVERWATCH, ControlLink.POWER_OVERWATCH, asked, sleepPad);
        fitSleepButtons(); // "DEEP SLEEP..." is longer than "DEEP SLEEP"
    }

    private static void markModeButton(JButton b, boolean current, int mode, int asked, int pad) {
        String text = modeButtonText(mode, asked);
        if (!text.equals(b.getText())) b.setText(text);
        boolean pending = asked == mode;
        Color fg = pending ? Theme.WARN : current ? Theme.MUTED : Theme.ACCENT;
        if (fg.equals(b.getForeground())) return;
        b.setForeground(fg);
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(pending ? Theme.WARN : current ? Theme.LINE : Theme.ACCENT, 1),
                BorderFactory.createEmptyBorder(7, pad, 7, pad)));
    }

    /** The room left and right of the sleep buttons' words: 16 as every button's, less in a row too narrow for them. */
    private int sleepPad = 16;

    /**
     * F-020 (the bench, 2026-11-19): STANDBY, DEEP SLEEP and OVERWATCH keep their words whole. Three of them in the
     * LINK card of a small window read "STAN...", "DEEP SLEEP", "OVER...": the room beside the words is cut first, then
     * the words are set smaller, all of the row alike.
     */
    private void fitSleepButtons() {
        JPanel row = sleepButtonsRow;
        if (row == null || row.getWidth() <= 0 || row.getComponentCount() == 0) return;
        int n = row.getComponentCount();
        int cell = (row.getWidth() - 6 * (n - 1)) / n;
        int pad = 16;
        float size = 13.5f;
        while (true) {
            Font f = Theme.headingFont(size);
            int widest = 0;
            for (Component c : row.getComponents()) {
                if (c instanceof JButton b && b.getText() != null) widest = Math.max(widest, b.getFontMetrics(f).stringWidth(b.getText()));
            }
            if (widest + 2 * pad + 4 <= cell || (pad <= 4 && size <= 9.5f)) break;
            if (pad > 4) pad -= 2;
            else size -= 0.5f;
        }
        sleepPad = pad;
        Font f = Theme.headingFont(size);
        for (Component c : row.getComponents()) {
            if (!(c instanceof JButton b)) continue;
            if (!f.equals(b.getFont())) b.setFont(f);
            if (b.getBorder() instanceof javax.swing.border.CompoundBorder frame && frame.getInsideBorder().getBorderInsets(b).left != pad) {
                b.setBorder(BorderFactory.createCompoundBorder(frame.getOutsideBorder(), BorderFactory.createEmptyBorder(7, pad, 7, pad)));
            }
        }
    }

    /** Once a refresh while connected: keeps asking until the phone is in the mode wanted, and says where things are. */
    private void refreshPower(ControlLink link) {
        long now = MonoClock.ms();
        FcTelemetry.PhonePower pp = link.getTelemetry().getPhonePower();
        int reported = pp == null ? -1 : pp.mode();
        boolean ready = link.getState() == ControlLink.State.READY;
        if (!shown(powerRow)) show(powerRow, true);
        // 2026-11-10 (the pilot: "always show all buttons in pilot mode"): they stay while armed too - a press then
        // shakes and says why (was: folded away while armed)
        sleepFold.setShown(true, true);
        if (power.wanted != ControlLink.POWER_NORMAL && fcArmedNow()) {
            power.wanted = ControlLink.POWER_NORMAL;
            power.notSent();
            logLine("Drone armed: sleep cancelled, drone woken.");
        }
        refreshModeAsked(reported, now); // 1.0.64: a mode asked and not taken in 15 s is taken back
        if (ready && roverWatch.keepsWatch(roverChosen(), power.wanted, now)) return; // round 9 (R3): a PC that connects keeps a rover's watch
        // the phone said DEEP SLEEP (or OVERWATCH, 1.0.47), then the link went: it sleeps now, and this PC must not wake
        // it until WAKE
        boolean sleepMode = power.wanted == ControlLink.POWER_DEEP_SLEEP || power.wanted == ControlLink.POWER_OVERWATCH;
        if (sleepMode && reported == power.wanted && !power.phoneAsleep && !link.isConnected()) {
            power.phoneAsleep = true;
            power.awaitingWake = true;
            power.phoneOverwatching = power.wanted == ControlLink.POWER_OVERWATCH;
            power.sleepStartAt = pp.receivedAt() + pp.sleepInS() * 1000L;
            power.awaitedIp = config.getString(IP_KEY);
            link.setDormant(true, power.phoneOverwatching); // F-200: OVERWATCH said when it overwatches
            logLine(power.phoneOverwatching ? "Drone overwatches: motion shows in the map window. "
                    + PowerController.listensText(power.sentIntervalMin) + "; PILOT UAV brings it back."
                    : "Drone in deep sleep. " + PowerController.listensText(power.sentIntervalMin) + "; PILOT UAV brings it back.");
            autoDisconnect(link, "asleep"); // 1.0.50, the pilot: the sleep buttons end the connection by themselves
        }
        if (power.phoneAsleep) {
            if (link.isConnected()) {
                power.phoneAsleep = false;
                power.phoneOverwatching = false;
                power.wanted = ControlLink.POWER_NORMAL;
                power.notSent();
                link.setDormant(false);
                link.setHoldConnects(false);
                link.restartVideo();
                logLine("Drone awake.");
                power.clear(config.getString(IP_KEY));
            } else {
                boolean always = SleepCheck.isAlways(power.sentIntervalMin);
                // the phone's own word from its last check (pc.22): when the next one is, and its battery
                ControlLink.SleepHello hello = link.getSleepHello();
                String alive = "";
                if (hello != null && hello.receivedAt() >= power.sleepStartAt - 5000 && power.phoneOverwatching && !hello.overwatch()
                        && hello.receivedAt() != power.lastHelloLogged) {
                    power.phoneOverwatching = false; // the floor: it left overwatch for deep sleep by itself (1.0.47)
                    logLine("OVERWATCH ended on the drone: " + (hello.floorReason() != 0 ? PowerFloor.describe(hello.floorReason())
                            : "it left overwatch") + " - now in deep sleep.");
                }
                if (hello != null && hello.receivedAt() >= power.sleepStartAt - 5000) {
                    power.linkHello(power.awaitedIp, hello, now, System.currentTimeMillis()); // FLEET's card counts from it too
                    long ago = (now - hello.receivedAt()) / 1000;
                    alive = "Heard " + (ago < 60 ? ago + " s" : ago / 60 + " min") + " ago"
                            + (hello.batteryPercent() >= 0 ? ", battery " + hello.batteryPercent() + " %" : "")
                            + (hello.charging() ? " (charging)" : "") + ". ";
                    if (hello.receivedAt() != power.lastHelloLogged) {
                        power.lastHelloLogged = hello.receivedAt();
                        logLine("Drone asleep: device battery " + (hello.batteryPercent() >= 0 ? hello.batteryPercent() + " %" : "unknown")
                                + (hello.charging() ? ", charging" : "") + (SleepCheck.isAlways(hello.nextCheckMin())
                                ? ", listening." : ", next check in " + hello.nextCheckMin() + " min."));
                    }
                }
                // the same countdown as REGAINING CONTROL and FLEET's card: from the newest check-in heard (2026-11-11)
                long next = power.nextCheckMono(now, System.currentTimeMillis(), hello);
                long left = Math.max(0, next - now) / 1000;
                // 1.0.64: waking it, the Connects go only round its expected check-in, not every 0.5 s till then
                // held only with its own check-in heard (the window known), never once it has missed one (its windows are
                // no longer where they were counted to be), nor while it answers this PC awake (PowerController.holdConnects)
                link.setHoldConnects(power.holdConnects(now, System.currentTimeMillis(), hello));
                String in = String.format(Locale.ROOT, "%d:%02d", left / 60, left % 60);
                powerStatus.setText(link.isDormant()
                        ? "<html>" + (power.phoneOverwatching ? "OVERWATCH - its camera watches; an alert shows in the map window. " : "DEEP SLEEP - ") + alive
                        + (always ? "The drone is listening for this PC.</html>"
                        : "The drone checks for this PC every " + power.sentIntervalMin + " min; next check in " + in + ".</html>")
                        : always ? "<html>Waking - " + alive + "The drone is listening: it wakes now, then its camera starts.</html>"
                        : "<html>Waking - " + alive + "The drone takes it at its next check, in " + in + ", then its camera starts.</html>");
                // waiting for it to wake (REGAINING CONTROL): the other sleep mode instead is queued, the same one is
                // said to be on already
                standbyButton.setEnabled(true); // 1.0.56: STANDBY instead, queued for its next check
                showStandbyButton(true);
                deepSleepButton.setEnabled(true);
                overwatchButton.setEnabled(true);
                checkIntervalCombo.setEnabled(true);
            }
            return;
        }
        if (ready && power.wanted != reported) {
            if (now - power.sentAt >= 200) {
                if (power.wanted == ControlLink.POWER_OVERWATCH) {
                    // the drone's own motion detection level (OFF counts as NORMAL here: watching is the point), and its
                    // microphone in the clip unless this PC has the drone's sound muted
                    int level = detection.levelFor(config.getString(Names.PHONE_NAME_KEY));
                    if (level == 0) level = 2;
                    int flags = mutedFor(config.getString(Names.PHONE_NAME_KEY)) ? 0 : OverwatchProtocol.MODE_FLAG_SOUND;
                    link.sendOverwatch(power.sentIntervalMin, level, flags, overwatchToken);
                } else {
                    link.sendPowerMode(power.wanted, power.wanted == ControlLink.POWER_NORMAL ? power.checkIntervalMin : power.sentIntervalMin);
                }
                power.sent(now);
            }
            if (power.unanswered(now, pp != null)) {
                powerStatus.setText("<html>The drone app doesn't answer: STANDBY and DEEP SLEEP need DRAUPNE Flight 2.3.0-pc.21 or newer (tap its Update available line).</html>");
                if (!powerSilentSaid) { // 1.0.64: said in the log - the status line is on no card, and nothing told why no mode came
                    powerSilentSaid = true;
                    logLine("The drone doesn't answer the power mode: its app is older than 2.3.0-pc.21. Update it.");
                }
            } else if (power.wanted != ControlLink.POWER_NORMAL || reported > 0) {
                powerStatus.setText("Asking the drone...");
            } else {
                powerStatus.setText(" ");
            }
        } else if (!ready) {
            powerStatus.setText(" ");
        } else if (reported == ControlLink.POWER_STANDBY) {
            powerStatus.setText("<html>STANDBY - the drone's camera is off, its GPS and telemetry slowed, its screen dimmed. No sticks are sent.</html>");
            if (power.wanted == ControlLink.POWER_STANDBY && !link.isSpectator()) { // 1.0.50: STANDBY ends the connection too
                String ip = config.getString(IP_KEY);
                if (!ip.isEmpty()) standbyPhones.put(ip, config.getString(Names.PHONE_NAME_KEY));
                autoDisconnect(link, "standby");
            }
        } else if (reported == ControlLink.POWER_DEEP_SLEEP) {
            powerStatus.setText("Going to deep sleep in " + pp.sleepInS() + " s...");
        } else if (reported == ControlLink.POWER_OVERWATCH) {
            powerStatus.setText("Going to overwatch in " + pp.sleepInS() + " s...");
        } else {
            powerStatus.setText("<html>Before take-off: STANDBY saves power and is back in 2 s; DEEP SLEEP saves more and is back at the drone's next check; "
                    + "OVERWATCH sleeps with the camera watching.</html>");
        }
        boolean idle = ready && power.wanted == ControlLink.POWER_NORMAL && reported <= 0;
        showStandbyButton(false); // connected: STANDBY MODE is the top button
        standbyButton.setEnabled(idle && !fcArmedNow());
        deepSleepButton.setEnabled(true); // a press that can't (armed, changing mode) shakes and says why
        overwatchButton.setEnabled(true);
        checkIntervalCombo.setEnabled(idle);
    }

    /**
     * DISCONNECT (1.0.50, the pilot - there is no STANDBY button): a pilot's phone, disarmed, is told STANDBY on the way
     * out (three times, unnumbered - the link closes right after), so it sits with its camera off until the next CONNECT
     * wakes it (about 2 s); its map sign is the moon meanwhile. Armed, watching, asleep, a sleep mode asked (F-200) or an
     * app older than pc.21: an ordinary disconnect.
     */
    private void disconnectToStandby() {
        Connection c = connection;
        FcTelemetry.PhonePower pp = c == null ? null : c.getLink().getTelemetry().getPhonePower();
        if (c != null && !c.getLink().isSpectator() && !power.phoneAsleep && !fcArmedNow() && c.getLink().getState() == ControlLink.State.READY
                && c.getLink().getTelemetry().getPhonePcBuild() >= 21
                && !sleepAsked(power.wanted, modeAsked, pp == null ? -1 : pp.mode())) {
            for (int i = 0; i < 3; i++) c.getLink().sendPowerMode(ControlLink.POWER_STANDBY, power.checkIntervalMin);
            String ip = config.getString(IP_KEY);
            if (!ip.isEmpty()) standbyPhones.put(ip, config.getString(Names.PHONE_NAME_KEY));
            logLine("Drone in standby: PILOT UAV wakes it in ~2 s.");
        }
        disconnect();
    }

    /**
     * F-200 (2026-11-26, the pilot's SITL session: DISCONNECT 2 s after OVERWATCH was asked sent the phone STANDBY - "Phone
     * in standby" - over the overwatch it was taking): a sleep mode is asked of the phone - wanted, asked and not
     * answered yet, or the phone says it is going there. No STANDBY on the way out then.
     */
    static boolean sleepAsked(int wanted, int asked, int reported) {
        return isSleep(wanted) || isSleep(asked) || isSleep(reported);
    }

    private static boolean isSleep(int mode) {
        return mode == ControlLink.POWER_DEEP_SLEEP || mode == ControlLink.POWER_OVERWATCH;
    }

    /**
     * STANDBY, DEEP SLEEP and OVERWATCH end the connection by themselves once the phone is in the mode (1.0.50, the
     * pilot). A sleeping phone stays in the PHONE list with WAKE and its check-in countdown; a standby one wakes at the
     * next CONNECT. Later on the Swing thread, and only if that same link is still this PC's connection.
     */
    private void autoDisconnect(ControlLink link, String why) {
        if (autoDisconnecting) return;
        autoDisconnecting = true;
        SwingUtilities.invokeLater(() -> {
            autoDisconnecting = false;
            Connection c = connection;
            if (c == null || c.getLink() != link || fcArmedNow()) return;
            logLine(why.equals("standby") ? "STANDBY: disconnected; PILOT UAV wakes the drone (~2 s)."
                    : "Disconnected: the drone sleeps (PILOT UAV brings it back).");
            disconnect();
        });
    }

    private boolean autoDisconnecting;
    /** Phones left in STANDBY by this PC's auto-disconnect: their map sign is the moon until they are connected to again. */
    private final Map<String, String> standbyPhones = new ConcurrentHashMap<>();

    /** In STANDBY no sticks go out: the session sees "no radio" and, on waking, waits for a low throttle again. */
    private boolean sticksPaused() {
        return power.sticksPaused();
    }

    /**
     * Whether the link's Connects are held back while a sleeper is woken: only with its window known (its own check-in
     * heard), outside that window (PowerController.holdConnects) - and, 1.0.64, not once it has missed a check-in.
     */
    static boolean holdsConnects(boolean anchored, boolean missedCheckIn, boolean outsideItsWindow) {
        return anchored && !missedCheckIn && outsideItsWindow;
    }

    // ---- 1.0.64: DEEP SLEEP / OVERWATCH pressed while connected - nothing on the card changed until the phone reported

    /** The mode asked of the connected phone that it hasn't reported yet (POWER_NORMAL: none), and when (MonoClock). */
    private int modeAsked = ControlLink.POWER_NORMAL;
    private long modeAskedAt;
    /** The phone gets this long to report the mode asked; then the request is taken back (the sticks stayed paused). */
    static final long MODE_TAKE_MS = 15_000;

    /**
     * The mode asked wasn't taken: still wanted, the phone hasn't reported it (nor gone to sleep), and its time is up.
     * @param reported the phone's own mode (-1 none yet)
     */
    static boolean modeNotTaken(int asked, int wanted, int reported, boolean phoneAsleep, long askedForMs) {
        return asked != ControlLink.POWER_NORMAL && wanted == asked && reported != asked && !phoneAsleep && askedForMs >= MODE_TAKE_MS;
    }

    /** A sleep button's words: "DEEP SLEEP..." while its mode is asked and the phone hasn't gone there yet. */
    static String modeButtonText(int mode, int asked) {
        return PowerController.modeWord(mode) + (asked == mode && mode != ControlLink.POWER_NORMAL ? "..." : "");
    }

    /** Once a refresh while connected: a mode asked and never taken goes back to normal, said in the log. */
    private void refreshModeAsked(int reported, long now) {
        if (modeAsked == ControlLink.POWER_NORMAL) return;
        if (power.wanted != modeAsked) { // taken back elsewhere (armed, WAKE): no longer pending
            modeAsked = ControlLink.POWER_NORMAL;
            return;
        }
        if (!modeNotTaken(modeAsked, power.wanted, reported, power.phoneAsleep, now - modeAskedAt)) return;
        logLine(config.getString(Names.PHONE_NAME_KEY) + " didn't take " + PowerController.modeWord(modeAsked) + ".");
        modeAsked = ControlLink.POWER_NORMAL;
        power.wanted = ControlLink.POWER_NORMAL; // as the arming's cancel: NORMAL is asked again, the sticks come back
        power.notSent();
    }

    /** @param slow the texts' round too (1.0.64: SLOW_REFRESH_MS); the link's state and what follows it every time */
    private void refreshLink(boolean slow) {
        if (slow) {
            refreshDeveloperButton(); // round 4: shown while a demo or the lab runs
            refreshPhone();
            refreshConnectText(); // the wake countdown
            markModeButtons();
        }
        if (connection == null) {
            if (!slow) return; // nothing to follow without a link: the card's idle state, slow
            videoView.setIdleText("Not connected");
            if (tourSleepHidden && !tourPowerDemo) {
                if (powerRow != null && shown(powerRow)) show(powerRow, false);
            } else if (asleepChosen() != null && !tourPowerDemo) refreshAsleep();
            else if (powerRow != null && !tourPowerDemo) refreshIdlePower();
            if (observation == null) setPill("OFFLINE", Theme.PANEL_2, Theme.MUTED); // observing: refreshObservation's
            fcValue.setText("-");
            showConnectedName(null);
            refreshPhoneApp(null);
            arduModes.update(null, -1, null, MonoClock.ms());
            roverPanel.follow(null);
            roverCalibration.follow(null, false); // round 3 (M): the rover's calibration ends with its link
            if (sleepButtonsRow != null && !sleepButtonsRow.isVisible()) sleepButtonsRow.setVisible(true); // a rover's link over
            roverLook(isRoverName(config.getString(Names.PHONE_NAME_KEY))); // round 4 (N): CHECK EVERY, DEEP SLEEP, MUTE for the chosen kind
            return;
        }
        ControlLink link = connection.getLink();
        ControlLink.State state = link.getState();
        // fleet AP-6: the mode buttons of this PC's own ArduPilot drone (not a spectator's or a watcher's)
        FcTelemetry modeT = link.getTelemetry();
        arduModes.update(modeT.getStatus(), modeT.getArduMode(), modeT.getLastCommandAck(), MonoClock.ms(),
                !link.isSpectator() && !link.isWatchOnly(), link.vehicle()); // GU-8: never on a spectator's or a watcher's video
        RcSession gateFor = session;
        if (roverArmGatePending && gateFor != null && link.isGroundVehicle()) { // Rover: the ARM gate on its channel (8)
            roverArmGatePending = false;
            gateFor.setArduArmGate(ROVER_ARM_INDEX, -1, () -> true);
            logLine("Rover: ARM on AUX1, centred sticks to arm.");
        }
        roverPanel.follow(roverDriving); // Rover: none for a spectator or a watcher (no driving made for them)
        if (roverConnected() && calibrateButton.isEnabled() != roverCalibrationOffered()) calibrateButton.setEnabled(roverCalibrationOffered()); // round 3
        roverCalibration.follow(roverDriving, true); // round 3 (M): never outlives its connection (R4-6)
        String stateText = connection.describe(state);
        if (state != lastState || !Objects.equals(stateText, lastStateText)) {
            // 1.0.64: not "Waiting for the phone... (DRAUPNE Flight open? ...)" while a sleeper is waited for, nor
            // when the phone just went to sleep as asked: it sleeps
            FcTelemetry.PhonePower said = link.getTelemetry().getPhonePower();
            boolean asleep = !link.isSpectator() && sleepsAsMeant(state, power.awaitingWake, power.wanted, said == null ? -1 : said.mode());
            if (!asleep) logLine(stateText);
            lastState = state;
            lastStateText = stateText;
        }
        if (!link.isSpectator()) refreshPower(link);
        // rover work (the rover walk, 2026-12-02): a rover has no phone's DEEP SLEEP, OVERWATCH or CHECK EVERY - unless it
        // reports the parked part (round 2: builder N's, the phone's own packets)
        boolean roverLink = roverParkedHidden(link.isGroundVehicle(), link.getRoverState());
        if (sleepButtonsRow != null && sleepButtonsRow.isVisible() == roverLink) sleepButtonsRow.setVisible(!roverLink);
        roverLook(link.isGroundVehicle() || isRoverName(config.getString(Names.PHONE_NAME_KEY))); // round 4 (N): no CHECK EVERY etc. for a rover
        if (!link.isSpectator() && link.getSpectatorCount() > 0) sharePilotView(link);
        if (link.isSpectator()) {
            followWatchedPhone(link);
            ControlLink.PilotView pv = link.getPilotView();
            if (pv != null && pv.upsideDown() != videoView.isUpsideDown()) videoView.setUpsideDown(pv.upsideDown()); // the pilot's phone's way up
        }
        if (video != null && link.isSpectator()) video.setDrawEveryFrame(true); // watching: smooth, not least delay
        if (link.isSpectator() && !link.isWatchOnly() && !toldNotFlying) {
            toldNotFlying = true;
            tellNotFlying(link);
        }
        int spectators = link.getSpectatorCount();
        if (spectators != lastSpectators) {
            lastSpectators = spectators;
            if (spectators == 0) logLine("No spectators now.");
        }
        if (video == null) {
            videoView.setIdleText("Video off (video=false in settings)");
        } else if (state != ControlLink.State.READY && link.waitsForTailscale()) {
            videoView.setIdleText(stateText); // S-LINK-2: "No Tailscale on this PC: the link waits for it."
        } else if (state == ControlLink.State.SPECTATOR_WAITING) {
            videoView.setIdleText("Spectator: waiting for the pilot PC...");
        } else if (state == ControlLink.State.SPECTATING && !video.hasStream()) {
            videoView.setIdleText("Spectator: waiting for the pilot's video...");
        } else if (power.phoneAsleep) {
            videoView.setIdleText(!link.isDormant() ? "Waking the drone at its next check..."
                    : power.phoneOverwatching ? "OVERWATCH - alerts in the map window"
                    : "DEEP SLEEP");
        } else if (state != ControlLink.State.READY && state != ControlLink.State.SPECTATING) {
            videoView.setIdleText("Waiting for the link...");
        } else if (power.wanted == ControlLink.POWER_STANDBY) {
            videoView.setIdleText("STANDBY - camera off");
        } else if (link.isGroundVehicle() && roverCameraGone.look(link.getRoverState(), MonoClock.ms(), videoView::clear)) {
            videoView.setIdleText(ROVER_NO_CAMERA);
        } else if (!video.hasStream()) {
            videoView.setIdleText(link.isGroundVehicle() ? roverCameraText(link.getRoverState(), MonoClock.ms()) : "Starting the drone's camera...");
        } else {
            videoView.setIdleText("Waiting for the first key frame...");
        }
        if (state == ControlLink.State.READY && !power.phoneAsleep) power.awaitingWake = false;
        switch (state) {
            case READY -> {
                // M14 (1.0.49): green only while the phone is heard - not for the 2 s before the link counts as lost
                long now = MonoClock.ms();
                if (!link.isLinkStalled()) stallSeenAt = 0;
                else if (stallSeenAt == 0) stallSeenAt = now;
                String text = readyPill(stallSeenAt == 0 ? 0 : now - stallSeenAt, link.isFcLost(), spectators);
                setPill(text, text.startsWith("LINK READY") ? Theme.OK : Theme.BAD, Theme.BG);
            }
            case SPECTATING, SPECTATOR_WAITING -> {
                if (link.waitsForTailscale()) {
                    setPill(NO_TAILSCALE, Theme.WARN, Theme.BG); // S-LINK-2: nothing goes out until it comes
                } else if (link.isWatchOnly()) {
                    setPill(state == ControlLink.State.SPECTATING ? "SPECTATING" : "SPECTATOR", state == ControlLink.State.SPECTATING
                            ? Theme.ACCENT : Theme.WARN, Theme.BG);
                } else {
                    setPill("NOT FLYING - SPECTATOR", Theme.BAD, Theme.BG); // wanted to fly: impossible to miss
                }
            }
            case VERSION_MISMATCH -> setPill("VERSION MISMATCH", Theme.BAD, Theme.BG);
            case CLOSED -> setPill("OFFLINE", Theme.PANEL_2, Theme.MUTED);
            default -> {
                // F-074: LINK LOST in red once this connection's link was up - not of a phone that sleeps as asked
                FcTelemetry.PhonePower said = link.getTelemetry().getPhonePower();
                boolean lost = !link.isSpectator() && !link.isWatchOnly() && link.wasEverReady()
                        && !sleepsAsMeant(state, power.awaitingWake, power.wanted, said == null ? -1 : said.mode());
                String text = waitingPill(state, !link.isSpectator() && power.awaitingWake, lost, link.waitsForTailscale());
                setPill(text, text.equals(LINK_LOST) || lost && text.equals(NO_TAILSCALE) ? Theme.BAD : Theme.WARN, Theme.BG);
            }
        }
        refreshLostDrone(link, state);
        if (!slow) return; // 1.0.64: the card's texts at the slow pace
        followSilence(connection);
        showConnectedName(link.isSpectator() ? "WATCHING " + connectedName : connectedName);
        FcInfo fc = link.getFcInfo();
        fcValue.setText(fc == null ? "-" : fc.getFcName() + " " + fc.getFcVersionStr());
        // fleet PRD AP-1 / GU-1: FLEET shows each drone's FC type (ARDU / BTFL) from its last connection
        if (fc != null && fcPhone != null && !link.isSpectator()) {
            lastKnown.fc(fcPhone, de.droiddrone.pc.LastKnown.fcWord(fc.getFcVariant()), System.currentTimeMillis());
        }
        refreshPhoneApp(state == ControlLink.State.READY ? link.getTelemetry() : null);
    }

    /**
     * The link went (or stays) quiet because the phone sleeps, as meant: PILOT UAV waits for a sleeper's check-in, or
     * the phone reported the sleep mode asked of it before its link dropped. No "is DRAUPNE Flight open?" then.
     */
    static boolean sleepsAsMeant(ControlLink.State state, boolean awaitingWake, int wanted, int reported) {
        if (state != ControlLink.State.CONNECTING) return false;
        boolean sleepAsked = wanted == ControlLink.POWER_DEEP_SLEEP || wanted == ControlLink.POWER_OVERWATCH;
        return awaitingWake || sleepAsked && reported == wanted;
    }

    /**
     * The pill while the link isn't up yet. 1.0.64: WAKING while a sleeping phone is waited for (it said CONNECTING all
     * through the countdown to its check-in).
     */
    static String waitingPill(ControlLink.State state, boolean awaitingWake, boolean lost) {
        return waitingPill(state, awaitingWake, lost, false);
    }

    /** S-LINK-2: NO TAILSCALE first - while this PC has no Tailscale address nothing goes out (red once the link was up). */
    static String waitingPill(ControlLink.State state, boolean awaitingWake, boolean lost, boolean noTailscale) {
        if (noTailscale) return NO_TAILSCALE;
        if (awaitingWake) return "WAKING";
        if (lost) return LINK_LOST; // F-074 (F-019's rule): CONNECTING until the first link, LINK LOST after one was up
        return state == ControlLink.State.CONNECTING ? "CONNECTING" : "WAITING FOR DEVICE";
    }

    static final String LINK_LOST = "LINK LOST";
    static final String NO_TAILSCALE = "NO TAILSCALE";

    /**
     * F-074: the controller card's FC line with no fresh status - NO STATUS YET until this connection's first link and
     * first status; NO DATA once the link was up and is lost, or the status it had stopped coming.
     */
    static String fcNoStatus(boolean everReady, boolean linkUp, boolean statusSeen) {
        return everReady && (!linkUp || statusSeen) ? "FC: NO DATA" : "FC: NO STATUS YET";
    }

    /**
     * Connected as pilot, but another PC flies: this one can't, and is a spectator now. Said where it can't be missed:
     * a message to click away, the log, the red pill and a blinking line on the video. Never a takeover: it stays a
     * spectator until disconnected.
     */
    private void tellNotFlying(ControlLink link) {
        String status = link.spectatorStatus();
        String who = status != null && status.contains("(") ? status.substring(status.indexOf('(') + 1, status.indexOf(')')) : "another PC";
        boolean rover = link.isGroundVehicle(); // round 3: a rover's words
        logLine(de.droiddrone.pc.Words.forVehicle("YOU ARE NOT FLYING: " + who + " is the pilot. This PC is a spectator - sticks not sent.", rover));
        SwingUtilities.invokeLater(() -> Dialogs.message(this, de.droiddrone.pc.Words.forVehicle(
                "<html><div style='width:420px'><b style='font-size:16px;color:#ff5a4f'>You are not flying.</b><br><br>"
                        + "Another PC (" + AsText.html(who) + ") is already the pilot.<br><br>"
                        + "This PC is a <b>spectator</b>: video and OSD only, a little behind. Your "
                        + "sticks are <b>not</b> sent.<br><br>To fly: the other PC disconnects, then "
                        + "STANDBY MODE, then PILOT UAV here.</div></html>", rover),
                de.droiddrone.pc.Words.forVehicle("Not flying - another PC is the pilot", rover), JOptionPane.WARNING_MESSAGE));
    }

    /** The phone app's version and the phone's battery; a warning (and one log line per connection) when the app is old. */
    private void refreshPhoneApp(FcTelemetry t) {
        String newest = ApkShare.VERSION;
        String version = t == null ? null : t.getPhoneAppVersion();
        // Rover: a rover's Pi program ("-rover.M") is no phone app - never OLD by the phone app's version
        boolean old = t != null && !t.isRoverApp() && (version != null ? UpdateCheck.isNewer(newest, version)
                : t.phoneAppSilent(MonoClock.ms()));
        if (t == null) {
            setLabel(phoneAppValue, "-", Theme.MUTED);
            phoneAppWarned = false;
        } else if (version == null) {
            setLabel(phoneAppValue, old ? "OLD - UPDATE IT" : "-", old ? Theme.WARN : Theme.MUTED);
        } else {
            setLabel(phoneAppValue, AsText.label(old ? version + " - OLD" : version), old ? Theme.WARN : Theme.OK);
        }
        int battery = t == null ? -1 : t.getPhoneBatteryPercent();
        if (battery < 0) {
            setLabel(phoneBatteryValue, "-", Theme.MUTED);
        } else {
            setLabel(phoneBatteryValue, battery + "%" + (t.isPhoneCharging() ? " charging" : ""),
                    battery < 20 ? Theme.BAD : battery < 40 ? Theme.WARN : Theme.OK);
        }
        // 1.0.64: how a phone update ended stays 10 s - the next refresh (33 ms later) wrote over it, so "update failed",
        // "Disarm first" and "doesn't answer" were never read
        boolean updateSaid = MonoClock.ms() < phoneUpdateSaidUntil;
        if (updateSaid) {
            phoneAppWarning.setHtml(phoneUpdateSaid);
        } else if (old) {
            phoneAppWarning.setHtml("Old drone app" + (version == null ? "" : " (" + AsText.html(version) + ")")
                    + "; newest is " + newest + ". Update: UPDATE DRONE APP or SETUP &gt; Set up a new drone.");
            if (!phoneAppWarned) {
                phoneAppWarned = true;
                logLine("Warning: old drone app" + (version == null ? " (older than 2.3.0-pc.5)" : " " + version)
                        + "; newest is " + newest + ".");
            }
        }
        if (shown(phoneAppWarning) != (old || updateSaid)) {
            show(phoneAppWarning, old || updateSaid);
            phoneAppWarning.getParent().revalidate();
        }
        boolean pilot = connection != null && !connection.getLink().isSpectator();
        boolean offer = (old && pilot) || remoteUpdateAskedAt != 0;
        if (shown(updatePhoneButton) != offer) {
            show(updatePhoneButton, offer);
            updatePhoneButton.getParent().revalidate();
        }
        if (t != null && pilot) refreshRemoteUpdate(t, version);
        // rover work (b): a rover's rows - PI (its temperature), ROVER ON TAILSCALE, ROVER PROGRAM
        Connection rk = connection;
        boolean rover = rk != null && rk.getLink().isGroundVehicle();
        String[] rows = rover ? ROVER_ROWS : PHONE_ROWS;
        for (int i = 0; i < linkRowNames.length; i++) {
            if (linkRowNames[i] != null && !rows[i].equals(linkRowNames[i].getText())) linkRowNames[i].setText(rows[i]);
        }
        if (rover) {
            de.droiddrone.rover.RoverWire.State rs = rk.getLink().getRoverState();
            setLabel(phoneBatteryValue, rs == null ? "-" : rs.piTempC + " C", rs == null ? Theme.MUTED
                    : rs.piTempC >= 80 ? Theme.BAD : rs.piTempC >= 70 ? Theme.WARN : Theme.OK);
        }
    }

    // ------------------------------------------------------------------ remote update of the phone app (1.0.41)

    /** UPDATE PHONE APP: disarmed, a phone app that takes it, and a yes - then the request goes out until the phone answers. */
    private void askRemoteUpdate() {
        if (connection == null || connection.getLink().isSpectator()) return;
        FcTelemetry t = connection.getLink().getTelemetry();
        String version = t.getPhoneAppVersion();
        String newest = ApkShare.VERSION;
        PossiblyFlying.Hold hold = PossiblyFlying.pc().why();
        if (hold != null) { // armed, or armed moments before the telemetry went quiet (1.0.49); F-062: or not known yet
            String why = PossiblyFlying.reasonNow();
            new LockedNotice(updatePhoneButton, videoView, hold.notKnown() ? "WAIT" : "ARMED", "No update while the drone may be flying: it restarts the drone app and the sticks."
                    + (why == null ? "" : " (" + why + ".)")).pop();
            return;
        }
        if (version == null || UpdateCheck.isNewer(REMOTE_UPDATE_MIN_PHONE, version)) {
            Dialogs.message(this, "The drone runs " + (version == null ? "an old drone app" : version) + ": can't update it from here.\n"
                    + "Update once on the drone (SETUP > Set up a new drone).\n"
                    + "From " + REMOTE_UPDATE_MIN_PHONE + " on, UPDATE DRONE APP works.", "Update drone app", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (!UpdateCheck.isNewer(newest, version)) {
            Dialogs.message(this, "The drone already runs " + version + ".", "Update drone app", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        int answer = Dialogs.confirm(this, "Update the drone to DRAUPNE Flight " + newest + "?\n\n"
                + "The drone downloads (~23 MB) and installs it; the link drops briefly.\n"
                + "Disarmed only - keep the drone on the ground.", "Update drone app", JOptionPane.YES_NO_OPTION);
        if (answer != JOptionPane.YES_OPTION) return;
        remoteUpdateAskedAt = MonoClock.ms();
        remoteUpdateSentAt = 0;
        remoteUpdateVersion = newest;
        lastPhoneUpdate = null;
        logLine("Drone app update to " + newest + " asked.");
    }

    /**
     * F-058 (the bench's remote update, 2026-11-21): the phone's update state is its answer only if it came after the
     * request had time to reach it - its report goes on with every telemetry, and a FAILED from the last try (say,
     * "Install unknown apps" not allowed, then allowed and UPDATE PHONE APP pressed again) was taken as the answer to
     * the new one before the request was even sent: given up, nothing sent. Up to then: any report after the press.
     * @param sentAt when the request last went out (MonoClock; 0: not yet)
     */
    static boolean updateAnswered(long receivedAt, long sentAt, int pingMs) {
        return sentAt > 0 && receivedAt >= sentAt + Math.max(UPDATE_ANSWER_MIN_MS, Math.max(0, pingMs) + 200L);
    }

    /** The least time between the request going out and a report that can be its answer, ms. */
    static final long UPDATE_ANSWER_MIN_MS = 400;

    /**
     * The log's line when the phone gave no answer to UPDATE PHONE APP within 10 s. F-082 (the bench's update test on
     * Android 11, 2026-11-22: Android ended the phone app when "Install unknown apps" was allowed, and the update asked
     * meanwhile got no answer): a phone app known to take the update ({@link #REMOTE_UPDATE_MIN_PHONE} on) that says
     * nothing lost the link - the old words blamed an old phone app though the PC knew its version. They stay for a
     * version not known or older.
     */
    static String noUpdateAnswer(String phoneVersion) {
        boolean known = phoneVersion != null && phoneVersion.matches(".*\\d.*");
        if (known && !UpdateCheck.isNewer(REMOTE_UPDATE_MIN_PHONE, phoneVersion)) return "No answer from the drone (link lost) - press UPDATE DRONE APP again.";
        return "No answer to the update: drone app older than " + REMOTE_UPDATE_MIN_PHONE + ".";
    }

    /** While a remote update runs: the request again until the phone answers, and its progress on the card. */
    private void refreshRemoteUpdate(FcTelemetry t, String phoneVersion) {
        if (remoteUpdateAskedAt == 0) return;
        long now = MonoClock.ms();
        String want = remoteUpdateVersion;
        if (phoneVersion != null && want != null && !UpdateCheck.isNewer(want, phoneVersion)) {
            logLine("Drone app updated to " + phoneVersion + ".");
            remoteUpdateAskedAt = 0;
            updatePhoneButton.setText("Update drone app");
            updatePhoneButton.setEnabled(true);
            return;
        }
        FcTelemetry.PhoneUpdate u = t.getPhoneUpdate();
        boolean answered = u != null && updateAnswered(u.receivedAt(), remoteUpdateSentAt, connection.getLink().getPing());
        if (!answered && PossiblyFlying.now()) {
            // armed since UPDATE PHONE APP was pressed: the request is not sent (1.0.49) - asked again from the button
            logLine("Drone app update not sent: the drone may be flying.");
            remoteUpdateAskedAt = 0;
            updatePhoneButton.setText("Update drone app");
            updatePhoneButton.setEnabled(true);
            return;
        }
        if (!answered && now - remoteUpdateSentAt >= 1000 && now - remoteUpdateAskedAt < 10_000) {
            connection.getLink().sendRemoteUpdate(want, ApkShare.APK_URL, ApkShare.APK_SHA256);
            remoteUpdateSentAt = now;
        }
        String text;
        boolean over = false;
        if (!answered) {
            text = now - remoteUpdateAskedAt < 10_000 ? "Asking the drone..." : "The drone doesn't answer the update.";
            over = now - remoteUpdateAskedAt >= 10_000;
        } else {
            text = switch (u.state()) {
                case 1 -> "Drone: downloading " + want + "... " + u.percent() + " %";
                case 2 -> "Drone: installing - the link comes back by itself.";
                case 3 -> "Drone: tap Update on its device's screen (Android asks once).";
                case 4 -> "Drone: update failed - " + u.text();
                case 5 -> "Drone: not updated - " + u.text() + ". Disarm first.";
                case 6 -> "Drone: already runs " + u.text() + ".";
                default -> "Drone: " + u.text();
            };
            over = u.state() >= 4;
        }
        if (lastPhoneUpdate == null || u != null && (u.state() != lastPhoneUpdate.state())) {
            if (u != null && answered) logLine(text);
            lastPhoneUpdate = answered ? u : null;
        }
        updatePhoneButton.setText(over ? "Update drone app" : text.length() > 34 ? "Updating the drone..." : text);
        updatePhoneButton.setToolTipText(text);
        updatePhoneButton.setEnabled(over);
        phoneAppWarning.setHtml(AsText.html(text));
        if (!shown(phoneAppWarning)) {
            show(phoneAppWarning, true);
            phoneAppWarning.getParent().revalidate();
        }
        if (over) {
            if (!answered) logLine(noUpdateAnswer(phoneVersion));
            remoteUpdateAskedAt = 0;
            phoneUpdateSaid = AsText.html(text);
            phoneUpdateSaidUntil = now + 10_000;
        }
    }

    /**
     * SETTINGS > Latency test: glass-to-glass latency test. The video area shows a time code; filmed by the drone's camera and read back
     * from the video, it gives the delay from the scene to this screen. Stopping it logs the result.
     */
    private void setLatencyTest(boolean on) {
        if (on == (latencyMeter != null)) return;
        if (on) {
            latencyMeter = new LatencyMeter();
            videoView.setLatencyMeter(latencyMeter);
            logLine("Latency test: point the camera at the code on screen. Esc ends it.");
        } else {
            logLine("Latency test, camera to screen" + (fullScreen != null ? " (full screen)" : "") + ": " + latencyMeter);
            videoView.setLatencyMeter(null);
            latencyMeter.close();
            latencyMeter = null;
        }
    }

    // ---------------------------------------------------------------- for the tour and the setup guide

    JComponent tourMenuButton() {
        return menuButton;
    }

    JComponent tourMinimizeButton() {
        return minimizeButton;
    }

    /** POP OUT VIDEO / VIDEO BACK on the video card: always in sight, connected or not. */
    JComponent tourPopOutButton() {
        return popOutButton;
    }

    /** FULL SCREEN next to it. */
    JComponent tourFullScreenButton() {
        return fullScreenButton;
    }

    JComponent tourLinkCard() {
        return linkCard;
    }

    /** The tour's SLEEP BUTTONS step: the power row is shown while nothing is connected, answering presses as a demo. */
    private boolean tourPowerDemo;

    JComponent tourPowerRow() {
        return powerRow;
    }

    JComponent tourOverwatchButton() {
        return overwatchButton;
    }

    void tourPowerDemo(boolean on) {
        if (connection != null) { // connected: the real row is there and answers for real
            tourPowerDemo = false;
            return;
        }
        tourPowerDemo = on;
        show(powerRow, on);
        if (on) {
            tourSleepHidden = false;
            sleepFold.setShown(true, false);
            checkIntervalCombo.setEnabled(true);
            standbyButton.setEnabled(true);
            deepSleepButton.setEnabled(true);
            overwatchButton.setEnabled(true);
            powerStatus.setText("Demo: press a button to see what it does.");
        } else {
            standbyButton.setEnabled(true);
            deepSleepButton.setEnabled(true);
            overwatchButton.setEnabled(true);
            powerStatus.setText(" ");
        }
        linkCard.revalidate();
        linkCard.repaint();
    }

    /** The demo's answer to a sleep button, instead of the phone's; false when the row is real. */
    private boolean demoPower(int mode) {
        if (!tourPowerDemo || connection != null) return false;
        // 1.0.52: no WAKE - every button answers again (PILOT UAV is the way back)
        String demo = switch (mode) {
            case ControlLink.POWER_OVERWATCH -> "<html>OVERWATCH - DEEP SLEEP with the camera watching: motion calls the map window "
                    + "and is recorded. Under 20 % battery or too hot: deep sleep.</html>";
            case ControlLink.POWER_STANDBY -> "<html>STANDBY - camera off, GPS and telemetry slowed. PILOT UAV: back in ~2 s.</html>";
            case ControlLink.POWER_DEEP_SLEEP -> "<html>DEEP SLEEP - drops the link and sleeps, "
                    + (SleepCheck.isAlways(power.checkIntervalMin) ? "always listening. PILOT UAV: at once.</html>"
                    : "checking in every " + power.checkIntervalMin + " min. PILOT UAV: at its next check.</html>");
            default -> "<html>Back to normal: camera, GPS, sticks.</html>";
        };
        powerStatus.setText(demo);
        logLine("Demo: " + demo.replace("<html>", "").replace("</html>", "")); // the line under the buttons is gone (1.0.50): the log says it
        return true;
    }

    // ---- the tour of 1.0.52

    /** Until the tour's sleep step: the sleep row stays hidden while nothing is connected (the pilot). */
    private boolean tourSleepHidden;

    void tourHideSleep(boolean hide) {
        tourSleepHidden = hide;
        if (hide && connection == null && powerRow != null) show(powerRow, false);
        linkCard.revalidate();
        linkCard.repaint();
    }

    /** The tour's finale: the sound on, so the BTR is heard before the arming (which mutes it as always). */
    void tourSoundOn() {
        if (audioMuted) setAudioMuted(false, true);
    }

    /** The tour starts with the controller card open, so the pilot folds it when asked. */
    void tourExpandController() {
        if (controllerMinimized) setControllerMinimized(false, false);
    }

    JComponent tourBeeperButton() {
        return beeperButton;
    }

    JComponent tourMuteButton() {
        return muteButton;
    }

    JComponent tourPhoneCombo() {
        return phoneCombo;
    }

    JComponent tourConnectButton() {
        return connectButton;
    }

    JComponent tourRoleCombo() {
        return roleCombo;
    }

    JComponent tourDeepSleepButton() {
        return deepSleepButton;
    }

    JComponent tourCheckEvery() {
        return checkEveryRow;
    }

    // ---- the tour's PILOT, STANDBY, sleep and OBSERVER steps (2026-11-09, the pilot)

    /** Before the PILOT step: the drop-down away from PILOT, so the pilot selects it (the tour never does). */
    void tourRoleAwayFromPilot() {
        if (connection == null && observation == null && tourPilotRole()) roleCombo.setSelectedItem(ROLE_OBSERVER);
    }

    boolean tourPilotRole() {
        return ROLE_PILOT.equals(roleCombo.getSelectedItem());
    }

    boolean tourObserverRole() {
        return observerRole();
    }

    /** The mode chosen now, to put back when the tour is over. */
    Object tourRole() {
        return roleCombo.getSelectedItem();
    }

    void tourRestoreRole(Object role) {
        if (role == null || role.equals(roleCombo.getSelectedItem())) return;
        if (observation != null) stopObservation();
        if (connection == null) roleCombo.setSelectedItem(role);
    }

    /** The phone chosen under PHONE. */
    String tourChosenPhone() {
        return config.getString(Names.PHONE_NAME_KEY);
    }

    /** Flying (or connecting to) this phone as pilot. */
    boolean tourFlying(String phone) {
        Connection c = connection;
        return c != null && !c.getLink().isSpectator() && phone != null && phone.equalsIgnoreCase(tourChosenPhone());
    }

    boolean tourConnected() {
        return connection != null;
    }

    /** CHECK EVERY says Constant (the phone listens all along). */
    boolean tourCheckConstant() {
        return SleepCheck.isAlways(power.checkIntervalMin);
    }

    /** CHECK EVERY off Constant (to 5 min), so the tour's step has the pilot set it; nothing when it isn't Constant. */
    void tourCheckNotConstant() {
        if (!tourCheckConstant()) return;
        for (int i = 0; i < CHECK_INTERVALS.length; i++) {
            if (CHECK_INTERVALS[i] == 5 && i < checkIntervalCombo.getItemCount()) checkIntervalCombo.setSelectedIndex(i);
        }
    }

    /** CHECK EVERY's choice now (its index), to put back when the tour is over. */
    int tourCheckIndex() {
        return checkIntervalCombo.getSelectedIndex();
    }

    void tourRestoreCheck(int index) {
        if (index >= 0 && index < checkIntervalCombo.getItemCount() && index != checkIntervalCombo.getSelectedIndex()) {
            checkIntervalCombo.setSelectedIndex(index);
        }
    }

    JComponent tourChooseDrones() {
        return chooseDronesButton;
    }

    /** The tour's drones, marked in the observation picker while its CHOOSE DRONES step is up (empty otherwise). */
    private volatile Set<String> tourMarked = Set.of();

    void tourMarkDrones(java.util.Collection<String> drones) {
        tourMarked = Set.copyOf(drones);
    }

    void tourUnmarkDrones() {
        tourMarked = Set.of();
    }

    Set<String> tourMarkedDrones() {
        return tourMarked;
    }

    /** The drones chosen for observation (the setting), to put back when the tour is over. */
    String tourObserveSet() {
        return config.getString(ObserveSet.KEY);
    }

    /** DEMO mode: these are OBSERVATION's chosen drones (its end puts the set before back). */
    void demoObserve(List<String> phones) {
        ObserveSet s = new ObserveSet();
        for (String p : phones) if (s.size() < ObserveSet.MAX) s.add(p);
        save(Map.of(ObserveSet.KEY, s.encode()));
        updatePhoneList();
    }

    void tourRestoreObserveSet(String saved) {
        if (saved == null || saved.equals(config.getString(ObserveSet.KEY))) return;
        save(Map.of(ObserveSet.KEY, saved));
        updatePhoneList();
    }

    /** Every one of these phones is chosen for observation. */
    boolean tourObserveChosen(List<String> phones) {
        ObserveSet set = ObserveSet.parse(config.getString(ObserveSet.KEY));
        for (String p : phones) if (!set.contains(p)) return false;
        return !phones.isEmpty();
    }

    boolean tourObserving() {
        return observation != null;
    }

    /** One of the observed feeds is muted. */
    boolean tourFeedMuted() {
        ObservationSession o = observation;
        if (o == null) return false;
        for (String p : o.set().phones()) if (o.isMuted(p)) return true;
        return false;
    }

    /** The observation tiles (the video while there are none). */
    JComponent tourObservationGrid() {
        ObservationGrid g = observationGrid;
        return g != null ? g : videoView;
    }

    JComponent tourPopMapButton() {
        return popMapButton;
    }

    /** The map window closed, so the pilot opens it with POP OUT MAP when the tour asks. */
    void tourHideMapWindow() {
        if (mapWindow != null && mapWindow.isVisible()) toggleMapWindow();
    }

    /** An overwatch token registered for a tour drone, as prepareOverwatch does for a real one. */
    int tourWatch(String drone, CameraFootprint.Pose pose) {
        int token;
        do {
            token = new SecureRandom().nextInt();
        } while (token == 0);
        overwatch.watch(drone, token, pose);
        return token;
    }

    /** The video, for the finale's flight. */
    JComponent tourVideo() {
        return videoView;
    }

    /**
     * The video area itself, for steps during which the picture gives way to tiles (the spectator's mirror of a pilot
     * PC that starts observing): the video view left the window then, and the tour read that as its window closed.
     */
    JComponent tourVideoArea() {
        return videoHome() instanceof JComponent c ? c : videoView;
    }

    /** The window's content, for the tour's centred boxes (the welcome, the finish). */
    JComponent tourCentre() {
        return (JComponent) getContentPane();
    }

    /** The tour's finale on this PC: its traces, its clean-up, its flights on the maps. */
    private final TourHost tourHost;

    TourHost tourHost() {
        return tourHost;
    }

    /** The tour's clean-up's way back into the window. */
    private final class TourHooks implements TourHost.Host {
        @Override
        public String linkedPhone() {
            return connection == null ? null : config.getString(Names.PHONE_NAME_KEY);
        }

        @Override
        public void disconnect() {
            MainWindow.this.disconnect();
            awaitVideoClosed(VIDEO_CLOSE_MS); // 1.0.64: the clean-up deletes the tour's recording next - closed first
        }

        @Override
        public void forgetDrone(String n) {
            overwatch.drop(n);
            if (fleets != null) fleets.forgetCell(n);
            if (outOfAction.keySet().removeIf(k -> k.equalsIgnoreCase(n))) saveOutOfAction();
            power.forgetNamed(n);
            standbyPhones.values().removeIf(n::equalsIgnoreCase);
            if (fleets != null) fleets.manager().cancel(n);
            PossiblyFlying.pc().markDown(n);
            names.remove(n);
            // 2026-11-27 Q-99 demo (the DEMO bench scene): its place too - the map drew the name service's last place of
            // every ended DEMO drone on, as "?" or LINK LOST WHILE ARMED
            nameService.forgetPosition(n);
        }

        @Override
        public Path clipsRoot() {
            return overwatch.index().root();
        }

        @Override
        public void dropKeptFlights(BiPredicate<String, Path> tour) {
            if (keptFlights.removeIf(k -> tour.test(k.name(), k.file()))) saveKeptFlights();
        }

        @Override
        public boolean save(Map<String, String> updates) {
            return MainWindow.this.save(updates);
        }

        @Override
        public void logLine(String text) {
            MainWindow.this.logLine(text);
        }

        @Override
        public void pushKept() {
            MainWindow.this.pushKept();
        }

        @Override
        public void showUnits(List<MapGraphics.Item> units) {
            tourUnits(units);
        }

        @Override
        public FlightTrack liveTrack() {
            return liveTrack;
        }

        @Override
        public void forgetLiveTrack() {
            liveTrack = null;
            track = null;
        }

        @Override
        public LinkLog linkLog() {
            return linkLog;
        }

        @Override
        public void updatePhoneList() {
            MainWindow.this.updatePhoneList();
        }
    }

    /** The tour's units on both maps; never in graphics.kml (empty takes them off). */
    void tourUnits(List<MapGraphics.Item> units) {
        miniMap.setTourItems(units);
        if (mapWindow != null) mapWindow.map().setTourItems(units);
    }

    /** A tour drone's pack per cell as if this PC had read it at its last flight (the fleet row's DRONE figure). */
    void tourLastCell(String drone, double cellVolts, long ageMs) {
        fleets.lastCell(drone, cellVolts, System.currentTimeMillis() - ageMs);
    }

    /** The tour's drones: the name service asks the network now (they answer while still awake). */
    void tourScanNames() {
        nameService.scanSoon();
    }

    /** Whether the name map has all these phones (the tour waits for them before putting them to sleep). */
    boolean tourNamesKnown(List<String> drones) {
        for (String d : drones) if (names.get(d) == null) return false;
        return true;
    }

    int tourLinkPort() {
        return config.getPort();
    }

    JComponent tourHeader() {
        return headerPanel;
    }

    /** The controls' bounds in the glass pane (where the boot animation paints); null while any has no parent yet. */
    private Rectangle[] boundsInPane(JComponent... controls) {
        Rectangle[] r = new Rectangle[controls.length];
        for (int i = 0; i < controls.length; i++) {
            JComponent c = controls[i];
            if (c == null || c.getParent() == null || !c.isShowing()) return null;
            r[i] = SwingUtilities.convertRectangle(c.getParent(), c.getBounds(), getRootPane().getGlassPane());
        }
        return r;
    }

    /** Slides the header menu out, so SETUP, VIDEO, LINK and TOOLS are in sight; nothing when it is out already. */
    void tourOpenMenu() {
        headerMenu.setOpen(true);
    }

    JComponent tourSetupButton() {
        return setupButton;
    }

    JComponent tourVideoButton() {
        return videoButton;
    }

    JComponent tourLinkButton() {
        return linkButton;
    }

    JComponent tourToolsButton() {
        return toolsButton;
    }

    /** UPDATE, next to MENU; invisible while no update is known. */
    JComponent tourUpdateButton() {
        return updateButton;
    }

    /** LOST DRONE under CONNECT; invisible until the link drops while armed. */
    JComponent tourLostDroneButton() {
        return lostDroneButton;
    }

    /** The map window in front (F3 does the same, and hides it again). */
    void showMapWindow() {
        MapWindow w = mapWindow();
        if (!w.isVisible()) toggleMapWindow();
        else w.toFront();
    }

    boolean isUpsideDown() {
        return videoView.isUpsideDown();
    }

    /** VIDEO > Camera upside down, also from the setup guide's camera check. */
    void setUpsideDown(boolean on) {
        videoView.setUpsideDown(on);
        // the phone's own (1.0.41, the pilot: "make the upside down setting follow the phone not the computer");
        // watching, the pilot's phone decides (PILOT_VIEW), so nothing is saved
        boolean watching = connection != null ? connection.getLink().isSpectator() : ROLE_SPECTATOR.equals(roleCombo.getSelectedItem());
        String phone = config.getString(Names.PHONE_NAME_KEY);
        if (!watching) cameraTurn.set(phone, on); // every view of that phone's picture turns with it
        logLine(on ? "Picture upside down." : "Picture upright.");
    }

    /**
     * F11: the video alone in exclusive full screen. Windows then puts the picture on the screen directly instead of
     * first composing it into the desktop, which can save up to a screen refresh. Leaving the window (alt-tab, another
     * window) drops back to normal.
     */
    private void toggleFullScreen() {
        if (observationGrid != null) {
            logLine("Not while observing: the grid stays in the main window.");
            return;
        }
        if (fullScreen != null) {
            exitFullScreen();
            return;
        }
        GraphicsDevice device = getGraphicsConfiguration().getDevice();
        JFrame frame = new JFrame(getTitle());
        frame.setUndecorated(true);
        frame.setIconImages(getIconImages());
        frame.getContentPane().setBackground(Color.BLACK);
        frame.add(videoView, BorderLayout.CENTER); // moves it out of this window
        frame.addWindowListener(new WindowAdapter() {
            private boolean active;

            @Override
            public void windowActivated(WindowEvent e) {
                active = true;
            }

            @Override
            public void windowDeactivated(WindowEvent e) {
                if (active) SwingUtilities.invokeLater(MainWindow.this::exitFullScreen);
            }
        });
        fullScreen = frame;
        boolean exclusive = device.isFullScreenSupported();
        if (exclusive) {
            device.setFullScreenWindow(frame);
        } else {
            frame.setBounds(device.getDefaultConfiguration().getBounds());
            frame.setVisible(true);
        }
        videoHolder.revalidate();
        videoHolder.repaint();
        logLine("Full screen (" + (exclusive ? "exclusive" : "window") + "). F11, Esc or double-click to leave.");
    }

    private void exitFullScreen() {
        JFrame frame = fullScreen;
        if (frame == null) return;
        fullScreen = null;
        GraphicsDevice device = frame.getGraphicsConfiguration().getDevice();
        if (device.getFullScreenWindow() == frame) device.setFullScreenWindow(null);
        Container home = videoHome();
        home.add(videoView, BorderLayout.CENTER);
        frame.dispose();
        home.revalidate();
        home.repaint();
        Window back = popOut != null ? popOut : this;
        back.toFront();
    }

    /** Where the video lives when not in full screen: its own window if popped out, else this one. */
    private Container videoHome() {
        return popOut != null ? popOut.getContentPane() : videoHolder;
    }

    /**
     * POP OUT VIDEO: the picture (with its OSD) in a separate, resizable window - e.g. on a second screen - while this
     * window keeps the link, controller and log. Closing that window, or VIDEO BACK, puts it back. Same drawing path,
     * so no extra delay.
     */
    private void togglePopOut() {
        if (popOut != null) {
            popOut.dispose(); // the window listener puts the video back
            return;
        }
        if (observationGrid != null) {
            logLine("Not while observing: the grid stays in the main window.");
            return;
        }
        if (fullScreen != null) exitFullScreen();
        JFrame frame = new JFrame(getTitle() + " - video");
        frame.setIconImages(getIconImages());
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        frame.getContentPane().setBackground(Color.BLACK);
        frame.getContentPane().setLayout(new BorderLayout());
        Dimension size = videoView.getSize();
        frame.getContentPane().setPreferredSize(new Dimension(Math.max(640, size.width), Math.max(360, size.height)));
        popOut = frame;
        frame.add(videoView, BorderLayout.CENTER); // moves it out of this window
        poppedOutNote.setHorizontalAlignment(SwingConstants.CENTER);
        videoHolder.add(poppedOutNote, BorderLayout.CENTER);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                if (popOut != frame) return;
                if (fullScreen != null) exitFullScreen();
                popOut = null;
                videoHolder.remove(poppedOutNote);
                videoHolder.add(videoView, BorderLayout.CENTER);
                videoHolder.revalidate();
                videoHolder.repaint();
                popOutButton.setText("Pop out video");
                popOutButton.setGlyph(GlyphButton.Glyph.POP_OUT);
                logLine("Video back in the main window.");
            }
        });
        frame.pack();
        frame.setLocationByPlatform(true);
        WindowReveal.onOpen(frame); // fades in, like the program's other windows
        frame.setVisible(true);
        videoHolder.revalidate();
        videoHolder.repaint();
        popOutButton.setText("Video back");
        popOutButton.setGlyph(GlyphButton.Glyph.VIDEO_BACK);
        logLine("Video in its own window. VIDEO BACK or close it to return.");
    }

    /** Double-click on the video: hide everything else for a bigger picture, and back. */
    private void toggleVideoOnly() {
        boolean show = !linkColumn.isVisible();
        linkColumn.setVisible(show);
        controllerCard.setVisible(show);
        revalidate();
    }

    /** The connected phone's name on the LINK card; null hides it. */
    private void showConnectedName(String name) {
        boolean on = name != null && connection != null;
        if (on && !name.equals(connectedNameLabel.getText())) connectedNameLabel.setText(name);
        if (on != shown(connectedNameLabel)) show(connectedNameLabel, on);
    }

    private void setPill(String text, Color background, Color foreground) {
        if (text.equals(statePill.getText()) && background.equals(statePill.getBackground())) return;
        statePill.setText(text);
        statePill.setBackground(background);
        statePill.setForeground(foreground);
    }

    private static void setLabel(CopyableText label, String text, Color color) {
        label.show(text, color);
    }

    private static void setLabel(JLabel label, String text, Color color) {
        if (!text.equals(label.getText())) {
            label.setText(text);
            label.setToolTipText(text.isBlank() ? null : text); // the whole line, when a narrow window cuts it short
        }
        label.setForeground(color);
    }

    /** 2026-11-27 B13a (Q-99 demo): the LOG's last lines as shown (Swing thread), for DEMO CONTROLS. */
    private final java.util.ArrayDeque<String> recentLog = new java.util.ArrayDeque<>();
    static final int RECENT_LOG_LINES = 300;

    void logLine(String text) {
        if (!SwingUtilities.isEventDispatchThread()) { // called from link, motor and settings threads too
            SwingUtilities.invokeLater(() -> logLine(text));
            return;
        }
        String line = LocalTime.now().format(TIME) + "  " + text;
        log.append(line + "\n");
        if (recentLog != null) { // 2026-11-27 B13a (Q-99 demo): DEMO CONTROLS' log box for a wedge drone (null: still being built)
            recentLog.addLast(line);
            while (recentLog.size() > RECENT_LOG_LINES) recentLog.removeFirst();
        }
        AppLog.line(text);
        LinkLog l = linkLog;
        if (l != null) {
            try {
                l.event(text);
            } catch (IOException ignored) {
            }
        }
        int excess = log.getLineCount() - 300;
        if (excess > 0) {
            try {
                log.replaceRange("", 0, log.getLineEndOffset(excess - 1));
            } catch (Exception ignored) {
            }
        }
        log.setCaretPosition(log.getDocument().getLength());
    }
}
