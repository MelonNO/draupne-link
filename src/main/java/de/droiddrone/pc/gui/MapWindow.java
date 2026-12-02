package de.droiddrone.pc.gui;

import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.map.CellCoverage;
import de.droiddrone.pc.map.Coordinates;
import de.droiddrone.pc.map.Elevation;
import de.droiddrone.pc.map.MapGraphics;
import de.droiddrone.pc.map.Kml;
import de.droiddrone.pc.map.FlightTrack;
import de.droiddrone.pc.map.Mercator;
import de.droiddrone.pc.map.OpenCellId;
import de.droiddrone.pc.map.Pins;
import de.droiddrone.pc.map.RadioHorizon;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.map.TileSource;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The map in a window of its own, for a second screen (MAP > Map window, F3). Hidden until opened; remembers where
 * it was (and whether maximized). A toolbar in the program's style above the map (FOLLOW, GO TO, PINS,
 * DOWNLOAD AREA, FIND DRONE; the map picture and the coordinate format), the figures under it: the place under the
 * mouse and the terrain height there (m and ft), the drone's position, altitude, distance and bearing from the
 * launch point, and which GPS the position comes from (with the phone's accuracy). Right-click on the map drops a
 * pin (Alpha, Bravo ...), or renames or removes one; the CURSOR cell's right-click pins where the mouse last was.
 * Keys: + / - zoom, Home the launch point, End the drone, F3 hides the window. DOWNLOAD AREA (or Alt + drag a box on
 * the map) saves the map for offline use, like Mission Planner's prefetch.
 */
final class MapWindow extends JFrame {
    /**
     * The main window this map belongs to (null in tests). 2026-11-25: read with getOwner() before - a JFrame has no
     * owner, so FLY HERE, GUIDED POINT and the hover views were never on this window's map, only on the small one.
     */
    private final MainWindow mainWindow;

    static final String BOUNDS_KEY = "mapWindow";
    /** MAP TOOLS > DRAW > FLIGHT TRACKS (2026-11-25): "false" hides the flight lines on both maps; anything else shows them. */
    static final String TRACKS_KEY = "map.tracks";

    /** FLIGHT TRACKS as the settings file has it: on unless turned off. */
    static boolean tracksShown(String value) {
        return !"false".equalsIgnoreCase(value == null ? null : value.trim());
    }

    /** MAP TOOLS > DRAW > FLIGHT PATHS (2026-11-26): "false" hides the fading lines behind the drones on both maps. */
    static final String PATHS_KEY = "map.paths";

    /** FLIGHT PATHS as the settings file has it: on unless turned off, as FLIGHT TRACKS. */
    static boolean pathsShown(String value) {
        return tracksShown(value);
    }

    private static final String[] PICTURES = {"TOPO", "WORLD TOPO", "PAPER", "SATELLITE", "OSM"};
    private static final TileSource[] SOURCES = {TileSource.KARTVERKET_TOPO, TileSource.WORLD_TOPO, TileSource.KARTVERKET_RASTER, TileSource.SATELLITE, TileSource.OSM};

    private final MapView map;
    private final TileCache cache;
    private final Elevation elevation;
    /** Fleet PRD area B: the ROUTE window, made at its first use. */
    private RouteWindow routeWindow;

    /** Fleet G4: the follower group to draw (null: none). */
    void setGroup(de.droiddrone.pc.air.GroupLink.Picture p) {
        map.setGroup(p);
    }

    /** The window's own title (2026-11-26, Q-99 flyable demo: the wedge is DEMO's, its DEMO badge says so - no mark here). */
    static final String TITLE = "DRAUPNE Link map";
    /** DEMO's wedge (2026-11-26, Q-99): the slot under the map for its side view. */
    private final JPanel demoSide = new JPanel(new BorderLayout());

    /** DEMO's wedge side view under the map; null takes it away (the slot hides). */
    void setDemoSide(javax.swing.JComponent side) {
        demoSide.removeAll();
        if (side != null) {
            demoSide.add(side, BorderLayout.CENTER);
            // round 6 (the pilot: "a big empty black bar at the bottom of the map"): the slot takes height only while its
            // side view is shown - DEMO's wedge view hides itself while it has no group to draw
            side.addComponentListener(new ComponentAdapter() {
                @Override
                public void componentShown(java.awt.event.ComponentEvent e) {
                    followSide(side);
                }

                @Override
                public void componentHidden(java.awt.event.ComponentEvent e) {
                    followSide(side);
                }
            });
        }
        followSide(side);
    }

    private void followSide(javax.swing.JComponent side) {
        boolean shown = side != null && side.isVisible() && side.getParent() == demoSide;
        if (demoSide.isVisible() != shown) demoSide.setVisible(shown);
        demoSide.revalidate();
        demoSide.repaint();
    }

    RouteWindow routes() {
        if (routeWindow == null) {
            MainWindow main = mainWindow instanceof MainWindow m ? m : null;
            // the terrain from the height tiles first, a tile at a time (2026-11-24: the service's one request per node was
            // "way too slow", and slowed further while a drone may fly)
            routeWindow = new RouteWindow(this, map, elevation, new de.droiddrone.pc.route.TerrariumLookup(cache),
                    () -> main == null ? null : main.flownLink(), () -> track,
                    () -> main != null && main.fleetWatchOnly()); // GU-8: a watching PC sends no route
            if (main != null) routeWindow.setRallyPlace((lat, lon) -> main.fleetOps.rallyForFlown(lat, lon)); // AC-10
            if (main != null) routeWindow.setReturnPlan(main.fleetOps::returnForFlown, main.fleetOps::flownReturnOnDrone); // RT-9 / FD-6
            if (main != null) routeWindow.setOnGo(main::guidedSuperseded); // G4 (review 2026-11-25): its guided point goes
            if (main != null) routeWindow.setLog(main::logLine); // D11 (review 2026-11-25): FLY HERE stopped by a close, said
            if (main != null) routeWindow.setRover(main.roverAuto.routes()); // rover round 2: a rover's route, its own box
        }
        return routeWindow;
    }
    private final MapGraphics graphics;
    private final Pins pins;
    /** MAP TOOLS (1.0.35): the slide-out beside the map, and the elevation profile card under it. */
    private final MapToolsPanel tools;
    private final ElevationProfileView profile = new ElevationProfileView();
    private final JPanel profileCard = Theme.card(new BorderLayout(0, 6));
    private final JLabel profileTitle = Theme.label("ELEVATION PROFILE", Theme.headingFont(11f), Theme.MUTED);
    private final JButton profileFold = Theme.secondaryButton("Hide");
    private boolean profileShown = true;
    private final Consumer<Map<String, String>> saver;
    private final JButton followButton = Theme.secondaryButton("Follow: on");
    /** A hidden download's progress, in the toolbar; a click brings its window back. */
    private final JLabel downloadLine = Theme.label("", Theme.headingFont(12f), Theme.ACCENT);
    private JPanel cursorCell, terrainCell, droneCell;
    private final JComboBox<String> pictureCombo = new JComboBox<>(PICTURES);
    private final JComboBox<String> formatCombo = new JComboBox<>();
    // selectable and copyable (1.0.51, the pilot)
    private final CopyableText cursorValue = value(), terrainValue = value(), droneValue = value(), altitudeValue = value(),
            homeValue = value(), sourceValue = value();
    private Coordinates.Format format;
    private boolean preferPhone;
    private PinManagerDialog pinManager;
    private MapDownloadDialog downloader;
    private double[] cursor;
    private long cursorSerial;
    private final Timer terrainLookup = new Timer(250, e -> lookupTerrain());
    private final Timer saveBounds = new Timer(800, e -> saveBounds());
    private boolean settingCombos;
    private final OverwatchPanel overwatchPanel;
    /** The overwatch clips on this PC: the clip list's, and PREVIOUS FLIGHTS' marks. */
    private final de.droiddrone.pc.overwatch.ClipIndex clips;
    /** FLEET MANAGEMENT (1.0.52): the FLEET tab at the right edge and its cards. */
    private final FleetManagementPanel fleetPanel;
    /** MAP TOOLS > DATA > LAST KNOWN (1.0.71), while open. */
    private LastKnownDialog lastKnownDialog;
    /** The least width of one of the figures under the map (an MGRS position in full). */
    static final int STAT_MIN_WIDTH = 190;
    /** The overwatch drone's pulse on the map: repaints while an alert is on. */
    private int pulseTick;
    private final javax.swing.Timer pulse = new javax.swing.Timer(40, e -> {
        // 1.0.64: 6 a second, not 25, while a drone here may be flying - the whole map was painted 25 times a second
        // beside the live video for as long as an alert showed
        if (overwatchPulsing() && isShowing() && (!de.droiddrone.pc.PossiblyFlying.now() || (pulseTick++ & 3) == 0)) map().repaint();
    });

    MapWindow(JFrame owner, TileCache cache, Elevation elevation, Pins pins, MapGraphics graphics, TileSource source, Coordinates.Format format, String savedBounds,
              Consumer<Map<String, String>> saver, Consumer<TileSource> onSource, Consumer<Coordinates.Format> onFormat, Runnable findDrone) {
        super(TITLE);
        this.mainWindow = owner instanceof MainWindow m ? m : null;
        this.cache = cache;
        this.elevation = elevation;
        this.graphics = graphics;
        this.pins = pins;
        this.saver = saver;
        this.format = format;
        setIconImages(owner.getIconImages());
        setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        terrainLookup.setRepeats(false);
        saveBounds.setRepeats(false);

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(Theme.BG);
        root.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        setContentPane(root);

        map = new MapView(cache);
        map.setPins(pins);
        // FLY HERE (AUTO) on the right-click: the ArduPilot drone this PC flies (not while only watching)
        map.setFlyHere(() -> mainWindow instanceof MainWindow m && !m.fleetWatchOnly() ? m.flownArduName() : null,
                (lat, lon) -> routes().flyHereAuto(lat, lon));
        // the hover view: the drone's small picture while the mouse rests on its sign
        if (mainWindow instanceof MainWindow m) {
            map.setOnHoverDrone(h -> m.hoverDrone(h, this)); // F-102: owned here
            map.setOnMenu(m::hoverMenu); // 2026-11-26 (Q-90): it moves off the right-click menu
        }
        // GUIDED POINT HERE / GUIDED HEIGHT on the right-click, and the point's marker (2026-11-24)
        if (owner instanceof MainWindow m) map.setGuided(m.guidedHost); // a JFrame has no getOwner(): GUIDED was never on this map
        map.setCoordinateFormat(() -> this.format);
        map.setGraphics(graphics);
        tools = new MapToolsPanel(map);
        map.setSource(source);
        map.setOnSourceChosen(s -> {
            onSource.accept(s);
            syncCombos();
        });
        map.setOnCursor(this::cursorAt);
        map.setOnAreaSelected(this::downloadArea);
        map.setOnSelectModeEnded(() -> {
            if (downloader != null) downloader.selectionEnded();
        });

        // ---- toolbar
        JPanel bar = Theme.card(new BorderLayout(12, 0));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        left.setOpaque(false);
        left.add(Theme.sectionTitle("Map"));
        left.add(Box.createHorizontalStrut(6));
        followButton.setToolTipText("Keep the drone centred; dragging the map stops it");
        followButton.addActionListener(e -> {
            map.setFollow(!map.isFollowing());
            syncFollow();
        });
        left.add(followButton);
        // the whole flight: a double-click on the map; the launch point: the Home key (End: the drone)
        // PREVIOUS FLIGHTS: in MAP TOOLS > TOOLS only (1.0.52, the pilot)
        tools.flights.addActionListener(e -> previousFlights());
        // MAP TOOLS (1.0.35): GO TO, PINS and DOWNLOAD AREA live in the slide-out, with the ruler, the drawings and the symbols
        tools.goTo.setToolTipText("Centre on a position: MGRS, UTM or lat, lon");
        tools.goTo.addActionListener(e -> goToPosition());
        tools.pins.setToolTipText("All pins: go to, copy, edit");
        tools.pins.addActionListener(e -> {
            if (pinManager == null || !pinManager.isDisplayable()) {
                pinManager = new PinManagerDialog(this, pins, map, () -> this.format, () -> track, elevation);
            }
            pinManager.setVisible(true);
            pinManager.toFront();
        });
        tools.download.setToolTipText("Save the map offline: this view or a box (Alt + drag)");
        tools.download.addActionListener(e -> downloadArea(map.visibleArea()));
        tools.ruler.addActionListener(e -> map.setTool(MapView.Tool.RULER));
        // fleet PRD RT-1: the ROUTE window opens, the map draws the route's points
        tools.route.addActionListener(e -> {
            routes().open();
            map.setTool(MapView.Tool.ROUTE);
        });
        tools.line.addActionListener(e -> map.setTool(MapView.Tool.LINE));
        tools.rectangle.addActionListener(e -> map.setTool(MapView.Tool.AREA));
        tools.arrow.addActionListener(e -> map.setTool(MapView.Tool.ARROW));
        tools.symbol.addActionListener(e -> map.setTool(MapView.Tool.SYMBOL));
        tools.eraser.addActionListener(e -> map.setTool(MapView.Tool.ERASER));
        tools.placeAt.addActionListener(e -> placeAtPosition());
        tools.keep.addActionListener(e -> map.keepMeasurement());
        tools.clearMeasure.addActionListener(e -> map.clearMeasurement());
        tools.export.addActionListener(e -> map.setTool(MapView.Tool.EXPORT_BOX));
        tools.horizon.addActionListener(e -> map.setTool(MapView.Tool.HORIZON));
        tools.gcsSearch.addActionListener(e -> map.setTool(MapView.Tool.SEARCH));
        horizonSettings = tools.horizonSettings();
        tools.onHorizonSettings(() -> {
            horizonSettings = tools.horizonSettings();
            recomputeHorizon();
            recomputeSearch();
        });
        map.setOnHorizonMast(this::horizonMast);
        map.setOnSearchArea(this::searchArea);
        // I-008: the held chip, clicked, asks IT'S DOWN - RESUME - the LINK card's own question and rule, from here
        if (owner instanceof MainWindow heldOwner) map.setOnHeldChip(() -> heldOwner.itsDownResume(this));
        // 4G COVERAGE (1.0.44): its choices from the settings file; worked out each time the view rests
        de.droiddrone.pc.PcConfig config = owner instanceof MainWindow m ? m.config() : null;
        coverageKey = config == null ? "" : config.getString(COVERAGE_KEY);
        tools.coverageOperator.setSelectedIndex(OpenCellId.Operator.parse(config == null ? null : config.getString(COVERAGE_OPERATOR)).ordinal());
        tools.coverageHeight.setSelectedIndex(heightIndex(config == null ? "" : config.getString(COVERAGE_HEIGHT)));
        tools.coverage.addActionListener(e -> setCoverageOn(!coverageOn));
        tools.coverageOperator.addActionListener(e -> coverageChoiceChanged());
        tools.coverageHeight.addActionListener(e -> coverageChoiceChanged());
        tools.coverageKey.addActionListener(e -> askCoverageKey());
        tools.coverageImport.addActionListener(e -> importCells());
        // AIRSPACE (1.0.64): its toggles and key from the settings file; fetched each time the view rests, shown while on
        airspaceKey = config == null ? "" : config.getString(AIRSPACE_KEY);
        showR = config != null && "true".equals(config.getString(AIRSPACE_R));
        showD = config != null && "true".equals(config.getString(AIRSPACE_D));
        showN = config != null && "true".equals(config.getString(AIRSPACE_N));
        tools.setAirspaceLit(showR, showD, showN);
        tools.rAreas.addActionListener(e -> setAirspace(!showR, showD, showN));
        tools.dAreas.addActionListener(e -> setAirspace(showR, !showD, showN));
        tools.notams.addActionListener(e -> setAirspace(showR, showD, !showN));
        tools.airspaceKey.addActionListener(e -> askAirspaceKey());
        tools.notamPaste.addActionListener(e -> pasteNotams());
        // FLIGHT TRACKS (MAP TOOLS > DRAW, 2026-11-25): from the settings file, on unless turned off; kept there, and
        // the main window's map follows
        tools.setTracksShown(tracksShown(config == null ? null : config.getString(TRACKS_KEY)), false);
        tools.onTracksShown(on -> {
            saver.accept(Map.of(TRACKS_KEY, Boolean.toString(on)));
            onTracksShown.accept(on);
        });
        // FLIGHT PATHS (2026-11-26): the same way, under a key of its own
        tools.setPathsShown(pathsShown(config == null ? null : config.getString(PATHS_KEY)), false);
        tools.onPathsShown(on -> {
            saver.accept(Map.of(PATHS_KEY, Boolean.toString(on)));
            onPathsShown.accept(on);
        });
        map.setOnViewRested(area -> {
            coverageView(area);
            airspaceView(area);
        });
        airspaceTimer.start(); // a NOTAM comes into force or ends on its own time
        javax.swing.SwingUtilities.invokeLater(() -> airspaceView(map.visibleArea()));
        // the pilot: the tools' overlays (radio horizon, search, measurement) show only while TOOLS is out; closed, they hide (still there until crossed out)
        // and their tool ends, so a click cannot move a mast that is not on screen
        tools.onGroupChanged(() -> {
            boolean shown = tools.toolsShown();
            map.setToolOverlaysShown(shown);
            MapView.Tool t = map.tool();
            if (!shown && (t == MapView.Tool.HORIZON || t == MapView.Tool.SEARCH || t == MapView.Tool.RULER)) map.cancelTool();
            profileCard.setVisible(shown && map.hasMeasurement()); // the measurement's elevation profile with it
            if (shown && coverageOn) coverageView(map.visibleArea()); // nothing is fetched while it is hidden
        });
        map.setToolOverlaysShown(tools.toolsShown());
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentHidden(ComponentEvent e) { // the tool ends; the radio horizon and the search stay until crossed out
                if (map.tool() == MapView.Tool.HORIZON || map.tool() == MapView.Tool.SEARCH) map.cancelTool();
            }
        });
        tools.importButton.addActionListener(e -> importKml());
        tools.clearAll.addActionListener(e -> { // 1.0.37: the pins and the measurement go too (the pilot)
            if (graphics.isEmpty() && pins.list().isEmpty() && !map.hasMeasurement()) return;
            // I-007: Cancel is the default (Enter keeps everything), and a copy is saved before anything goes
            java.nio.file.Path backup = clearBackupFile(exportsDir(), java.time.LocalDateTime.now());
            int answer = Dialogs.option(this, "<html>Clear all drawings, symbols, pins and measurements?<br>A copy goes to "
                            + "Documents\\DRAUPNE Link\\Exports\\" + backup.getFileName() + " first.</html>",
                    "Clear all", javax.swing.JOptionPane.DEFAULT_OPTION, javax.swing.JOptionPane.WARNING_MESSAGE, null,
                    CLEAR_OPTIONS, CLEAR_OPTIONS[1]);
            if (answer != 0) return;
            List<MapGraphics.Item> all = new ArrayList<>(graphics.list());
            MapGraphics.Item measured = map.currentMeasurement();
            if (measured != null) all.add(measured);
            try {
                writeClearBackup(backup, all, pins.list());
            } catch (java.io.IOException | RuntimeException ex) {
                Dialogs.message(this, "Nothing cleared: no copy saved (" + ex.getMessage() + ").", "Clear all", javax.swing.JOptionPane.WARNING_MESSAGE);
                return;
            }
            graphics.clear();
            pins.clear();
            map.clearMeasurement();
            map.repaint();
        });
        // I-007: while a tool is on, a chip on the map says how it works - the words of its button's tooltip
        java.util.Map<MapView.Tool, String> hints = new java.util.EnumMap<>(MapView.Tool.class);
        hints.put(MapView.Tool.RULER, tools.ruler.getToolTipText());
        hints.put(MapView.Tool.LINE, tools.line.getToolTipText());
        hints.put(MapView.Tool.AREA, tools.rectangle.getToolTipText());
        hints.put(MapView.Tool.ARROW, tools.arrow.getToolTipText());
        hints.put(MapView.Tool.SYMBOL, tools.symbol.getToolTipText());
        hints.put(MapView.Tool.ERASER, tools.eraser.getToolTipText());
        hints.put(MapView.Tool.EXPORT_BOX, tools.export.getToolTipText());
        hints.put(MapView.Tool.HORIZON, tools.horizon.getToolTipText());
        hints.put(MapView.Tool.SEARCH, tools.gcsSearch.getToolTipText());
        map.setToolHints(hints);
        map.setOnToolChanged(() -> SwingUtilities.invokeLater(tools::syncTools));
        map.setOnMeasurement(m -> SwingUtilities.invokeLater(() -> showProfile(m)));
        map.setOnExportArea(this::exportArea);
        JButton find = Theme.primaryButton("Find drone");
        find.setToolTipText("Last known position, coordinates and map links");
        find.addActionListener(e -> findDrone.run());
        left.add(find);
        findButton = find;
        bar.add(left, BorderLayout.WEST);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        right.setOpaque(false);
        // a download put away with HIDE goes on here; a click brings its window back
        downloadLine.setVisible(false);
        downloadLine.setToolTipText("Download running: click to show");
        downloadLine.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
        downloadLine.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mousePressed(java.awt.event.MouseEvent e) {
                if (downloader != null) {
                    downloader.setVisible(true);
                    downloader.toFront();
                }
            }
        });
        right.add(downloadLine);
        TacticalCombo.install(pictureCombo);
        pictureCombo.setToolTipText("TOPO/PAPER: Kartverket in Norway, world topo outside. SATELLITE: Esri");
        pictureCombo.addActionListener(e -> {
            if (settingCombos) return;
            TileSource s = SOURCES[pictureCombo.getSelectedIndex()];
            map.setSource(s);
            onSource.accept(s);
        });
        right.add(pictureCombo);
        for (Coordinates.Format f : Coordinates.Format.values()) formatCombo.addItem(f.title);
        TacticalCombo.install(formatCombo);
        formatCombo.setToolTipText("Position format: MGRS, UTM, decimal or DMS");
        formatCombo.addActionListener(e -> {
            if (settingCombos) return;
            setFormat(Coordinates.Format.values()[formatCombo.getSelectedIndex()]);
            onFormat.accept(this.format);
        });
        right.add(formatCombo);
        bar.add(right, BorderLayout.EAST);
        root.add(bar, BorderLayout.NORTH);

        JPanel centre = new JPanel(new BorderLayout(0, 12));
        centre.setOpaque(false);
        JPanel mapRow = new JPanel(new BorderLayout(6, 0));
        mapRow.setOpaque(false);
        mapRow.add(tools, BorderLayout.WEST);
        // WEDGE DEMO (2026-11-26, Q-99): its side view under the map, the map's own width; empty and hidden otherwise
        JPanel mapColumn = new JPanel(new BorderLayout(0, 6));
        mapColumn.setOpaque(false);
        mapColumn.add(map, BorderLayout.CENTER);
        demoSide.setOpaque(false);
        demoSide.setVisible(false);
        mapColumn.add(demoSide, BorderLayout.SOUTH);
        mapRow.add(mapColumn, BorderLayout.CENTER);
        // OVERWATCH (1.0.47): the alert cards and the clip list, right of the map
        MainWindow main = owner instanceof MainWindow m ? m : null;
        clips = main != null ? main.overwatch().index() : new de.droiddrone.pc.overwatch.ClipIndex(de.droiddrone.pc.overwatch.ClipIndex.defaultRoot());
        overwatchPanel = new OverwatchPanel(map, clips,
                () -> new de.droiddrone.pc.map.CameraFootprint.Terrain(cache), () -> this.format,
                d -> { if (main != null) main.overwatchConnect(d); },
                d -> { if (main != null) main.overwatchDismiss(d); },
                d -> { if (main != null) main.overwatch().closeBadge(d); },
                () -> { if (main != null) main.itsDownResume(this); });
        if (main != null) overwatchPanel.setCameraTurn(main.cameraTurn()); // each phone's way up (1.0.55)
        if (main != null) overwatchPanel.setGoLook(main::goLook); // fleet AP-12
        fleetPanel = new FleetManagementPanel(new FleetManagementPanel.Actions() {
            @Override
            public void mode(String phone, int mode, int intervalMin) {
                mode(phone, mode, intervalMin, null);
            }

            @Override
            public void mode(String phone, int mode, int intervalMin, javax.swing.JComponent pressed) {
                // F-176 (2026-11-26): a refusal said at the control pressed, here - not under the whole panel
                if (main != null) main.fleetRequest(phone, mode, intervalMin, pressed != null ? pressed : fleetPanelComponent());
            }

            @Override
            public void refused(String phone, String word, String text) {
                if (main != null) main.logLine(MainWindow.refusedLine(phone, word, text));
            }

            @Override
            public void clips(String phone) {
                overwatchPanel.openClips(phone);
            }

            @Override
            public void cancel(String phone) {
                if (main != null) main.fleetCancel(phone);
            }

            @Override
            public void picked(String phone) {
                showDrone(phone);
                if (main != null) main.pickedOnMap(phone); // and in the PHONE list, not connected (2026-11-10)
            }

            @Override
            public void connect(String phone) {
                if (main != null) main.fleetConnect(phone);
            }

            @Override
            public void markOutOfAction(String phone) {
                if (main != null) main.markOutOfAction(phone, "marked");
            }

            @Override
            public void clearOutOfAction(String phone) {
                if (main != null) main.clearOutOfActionByPilot(phone);
            }

            @Override
            public java.util.List<javax.swing.JMenuItem> fleetItems(String phone) {
                return main == null ? java.util.List.of() : main.fleetItems(phone);
            }
        });
        if (main != null) map.setFleetItems(main::fleetItems); // fleet G1: the map's drones too
        // GROUP FLIGHT (2026-11-24, the pilot): FLEET's second tab - the group's people, heights, floor, design, reserves
        if (main != null && main.fleetOps != null) fleetPanel.setGroupPanel(new GroupFlightPanel(main.fleetOps));
        if (main != null) map.setFleetPlaceItems((lat, lon) -> main.fleetOps.placeItems(lat, lon)); // fleet FD-3: DISPATCH here
        if (main != null) map.setGroupFloor(new MapView.GroupFloor() { // FL-14: the floor on the group's label
            public boolean shown() {
                return main.fleetOps.floorControls();
            }

            public void step(double deltaM) {
                main.fleetOps.floor(main.fleetOps.floorM() + deltaM);
            }

            public void typed() {
                main.fleetOps.floorTyped();
            }
        });
        if (main != null) fleetPanel.setLastKnown(main::lastKnownLine); // 1.0.71: the selected phone's last grid, from disk
        tools.lastKnown.setToolTipText("Every drone's last grid, time and battery");
        tools.lastKnown.addActionListener(e -> {
            if (main == null) return;
            if (lastKnownDialog == null || !lastKnownDialog.isDisplayable()) {
                lastKnownDialog = new LastKnownDialog(this, main.lastKnown(), () -> this.format, main::isOutOfAction, (lat, lon) -> {
                    map.centreOn(lat, lon, Math.max(map.zoom(), 15));
                    syncFollow();
                });
            }
            lastKnownDialog.setVisible(true);
            lastKnownDialog.toFront();
        });
        JPanel east = new JPanel(new BorderLayout(6, 0)); // the alerts left of the fleet, both at the right edge
        east.setOpaque(false);
        east.add(overwatchPanel, BorderLayout.CENTER);
        east.add(fleetPanel, BorderLayout.EAST);
        mapRow.add(east, BorderLayout.EAST);
        map.setOnClips(overwatchPanel::openClips);
        tools.clips.addActionListener(e -> {
            if (overwatchPanel.libraryOpen()) overwatchPanel.closeLibrary();
            else overwatchPanel.openClips(null);
        });
        pulse.start();
        centre.add(mapRow, BorderLayout.CENTER);
        JPanel profileHead = new JPanel(new BorderLayout(10, 0));
        profileHead.setOpaque(false);
        profileHead.add(profileTitle, BorderLayout.CENTER);
        JPanel profileButtons = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 6, 0));
        profileButtons.setOpaque(false);
        profileFold.setFont(Theme.headingFont(11f));
        profileFold.addActionListener(e -> {
            profileShown = !profileShown;
            profile.setVisible(profileShown);
            profileFold.setText(profileShown ? "Hide" : "Show");
            profileCard.revalidate();
        });
        profileButtons.add(profileFold);
        JButton profileClose = Theme.secondaryButton("Close");
        profileClose.setFont(Theme.headingFont(11f));
        profileClose.addActionListener(e -> showProfile(null));
        profileButtons.add(profileClose);
        profileHead.add(profileButtons, BorderLayout.EAST);
        profileCard.add(profileHead, BorderLayout.NORTH);
        profileCard.add(profile, BorderLayout.CENTER);
        profileCard.setVisible(false);
        centre.add(profileCard, BorderLayout.SOUTH);
        root.add(centre, BorderLayout.CENTER);

        // ---- the figures
        // six across; a narrow window two rows of three, so a grid position is never cut short (1.0.52)
        JPanel stats = Theme.card(new GridLayout(1, 6, 14, 0) {
            private void fit(java.awt.Container parent) {
                boolean narrow = parent.getWidth() > 0 && parent.getWidth() < 6 * STAT_MIN_WIDTH;
                setRows(narrow ? 2 : 1);
                setColumns(narrow ? 3 : 6);
                setVgap(narrow ? 8 : 0);
            }

            @Override
            public java.awt.Dimension preferredLayoutSize(java.awt.Container parent) {
                fit(parent);
                return super.preferredLayoutSize(parent);
            }

            @Override
            public void layoutContainer(java.awt.Container parent) {
                int rows = getRows();
                fit(parent);
                super.layoutContainer(parent);
                if (rows != getRows()) SwingUtilities.invokeLater(parent::revalidate); // a row more or less: the height follows
            }
        });
        cursorCell = stat(stats, "CURSOR", cursorValue);
        cursorCell.setToolTipText("Right-click: pin at the cursor");
        cursorValue.setMenu(this::cursorMenu);
        cursorCell.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mousePressed(java.awt.event.MouseEvent e) {
                if (SwingUtilities.isRightMouseButton(e)) TacticalCombo.show(cursorMenu(), cursorCell, e.getX(), e.getY());
            }
        });
        terrainCell = stat(stats, "TERRAIN HEIGHT", terrainValue);
        droneCell = stat(stats, "DRONE", droneValue);
        stat(stats, "ALTITUDE (GPS)", altitudeValue);
        stat(stats, "LAUNCH", homeValue);
        stat(stats, "POSITION FROM", sourceValue);
        root.add(stats, BorderLayout.SOUTH);
        clearStats();
        syncCombos();
        syncFollow();

        ScreenFit.least(this, 640, 480);
        if (!restoreBounds(savedBounds)) {
            ScreenFit.apply(this, 640, 480, 1180, 780);
            setLocationRelativeTo(owner);
        } else {
            ScreenFit.clampToScreen(this); // kept from a bigger screen
        }
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentMoved(ComponentEvent e) {
                saveBounds.restart();
            }

            @Override
            public void componentResized(ComponentEvent e) {
                saveBounds.restart();
            }
        });
        addWindowStateListener(e -> saveBounds.restart()); // maximized or back: the flag
        // minimized to the taskbar counts as not shown: the main window's LINK card gets its minimap back
        addWindowStateListener(e -> {
            if (((e.getOldState() ^ e.getNewState()) & ICONIFIED) != 0) onShownChanged.run();
        });

        // keys: + / - zoom, Home the launch point, End the drone
        for (int k : new int[]{java.awt.event.KeyEvent.VK_PLUS, java.awt.event.KeyEvent.VK_ADD, java.awt.event.KeyEvent.VK_EQUALS}) {
            bindKey(javax.swing.KeyStroke.getKeyStroke(k, 0), () -> map.zoomBy(1));
        }
        for (int k : new int[]{java.awt.event.KeyEvent.VK_MINUS, java.awt.event.KeyEvent.VK_SUBTRACT}) {
            bindKey(javax.swing.KeyStroke.getKeyStroke(k, 0), () -> map.zoomBy(-1));
        }
        bindKey(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_HOME, 0), () -> {
            map.centreOnHome();
            syncFollow();
        });
        bindKey(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_END, 0), () -> {
            map.centreOnDrone();
            syncFollow();
        });
        // MAP TOOLS: Esc ends the tool (or clears the measurement), Enter ends the line at its last point
        bindKey(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), () -> {
            if (map.tool() != MapView.Tool.NONE) map.cancelTool();
            else map.clearMeasurement();
        });
        bindKey(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0), map::finishTool);
    }

    /** The elevation profile of a measurement under the map; null hides it. The terrain is looked up as the card shows. */
    private void showProfile(MapGraphics.Item m) {
        if (m == null) {
            profileCard.setVisible(false);
            profile.set(null, null);
            return;
        }
        String name = m.name().isEmpty() || m.name().equals("Measurement") ? "MEASUREMENT" : m.name().toUpperCase(java.util.Locale.ROOT);
        profileTitle.setText("ELEVATION PROFILE   " + name + "   " + MapGraphics.distanceText(m.lengthM())
                + (m.areaM2() > 0 ? "   AREA " + MapGraphics.areaText(m.areaM2()) : ""));
        List<double[]> path = new ArrayList<>();
        for (MapGraphics.LatLon p : m.points()) path.add(new double[]{p.lat(), p.lon()});
        if (m.closed() && !m.points().isEmpty()) path.add(new double[]{m.points().get(0).lat(), m.points().get(0).lon()});
        profile.set(new double[0], new double[0]);
        profileCard.setVisible(true);
        profileCard.revalidate();
        elevation.profile(path, 20, 80, data -> SwingUtilities.invokeLater(() -> {
            if (profileCard.isVisible()) profile.set(data[0], data[1]);
        }));
    }

    /** CLEAR ALL's answers: Cancel the default (I-007). */
    static final Object[] CLEAR_OPTIONS = {"OK", "Cancel"};

    /** Documents\DRAUPNE Link\Exports, where EXPORT puts its files. */
    static java.nio.file.Path exportsDir() {
        return java.nio.file.Path.of(System.getProperty("user.home"), "Documents", "DRAUPNE Link", "Exports");
    }

    /** I-007: CLEAR ALL's copy, dated to the second - two clears in a minute keep two copies. */
    static java.nio.file.Path clearBackupFile(java.nio.file.Path exports, java.time.LocalDateTime now) {
        return exports.resolve("map-cleared-" + now.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")) + ".kml");
    }

    /** I-007: everything CLEAR ALL takes away, as KML (IMPORT brings it back). */
    static void writeClearBackup(java.nio.file.Path file, List<MapGraphics.Item> items, List<Pins.Pin> pins) throws java.io.IOException {
        java.nio.file.Files.createDirectories(file.getParent());
        String name = file.getFileName().toString().replaceAll("(?i)\\.kml$", "");
        MapGraphics.writeKml(file, Kml.write(items, pins, "DRAUPNE Link " + name));
    }

    /**
     * EXPORT: the box drawn with the tool as a picture (PNG, the current map type at the current zoom, with the
     * graphics, pins and track on it and the scale bar) and as KML (every drawing, symbol and pin with a point in the
     * box, and the shown track as a line), both under Documents\\DRAUPNE Link\\Exports, named as the pilot says.
     */
    /** Q-42 (2026-11-25, the suggestion): EXPORT's flight track - none while FLIGHT TRACKS is off, as on the map. */
    static List<FlightTrack.Point> exportedTrack(FlightTrack track, boolean tracksShown) {
        return track == null || !tracksShown ? List.of() : track.points();
    }

    private void exportArea(double[] area) {
        java.nio.file.Path dir;
        try {
            dir = java.nio.file.Files.createDirectories(java.nio.file.Path.of(System.getProperty("user.home"), "Documents", "DRAUPNE Link", "Exports"));
        } catch (java.io.IOException e) {
            Dialogs.message(this, "No Exports folder: " + e.getMessage(), "Export", javax.swing.JOptionPane.WARNING_MESSAGE);
            return;
        }
        String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm"));
        javax.swing.JFileChooser chooser = new javax.swing.JFileChooser(dir.toFile());
        chooser.setDialogTitle("Export box as PNG + KML");
        chooser.setSelectedFile(dir.resolve("map-" + stamp + ".kml").toFile());
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("KML (+ PNG of the same name)", "kml"));
        if (chooser.showSaveDialog(this) != javax.swing.JFileChooser.APPROVE_OPTION) return;
        java.nio.file.Path kml = chooser.getSelectedFile().toPath();
        if (!kml.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".kml")) kml = kml.resolveSibling(kml.getFileName() + ".kml");
        java.nio.file.Path png = kml.resolveSibling(kml.getFileName().toString().replaceAll("(?i)\\.kml$", "") + ".png");
        double south = area[0], north = area[1], west = area[2], east = area[3];
        List<MapGraphics.Item> items = graphics.inside(south, north, west, east);
        List<Pins.Pin> inBox = new ArrayList<>();
        for (Pins.Pin p : pins.list()) if (p.lat() >= south && p.lat() <= north && p.lon() >= west && p.lon() <= east) inBox.add(p);
        boolean tracks = map.tracksShown(); // Q-42 (2026-11-25): FLIGHT TRACKS off - none in the export either
        List<FlightTrack.Point> pts = exportedTrack(track, tracks);
        List<MapGraphics.LatLon> trackPts = new ArrayList<>();
        for (FlightTrack.Point p : pts) if (p.lat() >= south && p.lat() <= north && p.lon() >= west && p.lon() <= east) trackPts.add(new MapGraphics.LatLon(p.lat(), p.lon()));
        if (trackPts.size() >= 2) items = new ArrayList<>(items) {{ add(MapGraphics.Item.line("Flight track", trackPts, 0xffffff, 2)); }};
        try {
            MapGraphics.writeKml(kml, Kml.write(items, inBox, "DRAUPNE Link export " + stamp));
            // the picture: the box at this zoom, at most 4096 px a side
            double zoom = map.zoom();
            int w = (int) Math.round(de.droiddrone.pc.map.Mercator.x(east, zoom) - de.droiddrone.pc.map.Mercator.x(west, zoom));
            int h = (int) Math.round(de.droiddrone.pc.map.Mercator.y(south, zoom) - de.droiddrone.pc.map.Mercator.y(north, zoom));
            double shrink = Math.max(1, Math.max(w, h) / 4096.0);
            if (shrink > 1) {
                zoom -= Math.log(shrink) / Math.log(2);
                w = (int) Math.round(w / shrink);
                h = (int) Math.round(h / shrink);
            }
            MapView shot = new MapView(cache);
            shot.setPins(pins);
            shot.setGraphics(graphics);
            shot.setSource(map.source());
            shot.setFollow(false);
            shot.setTracksShown(tracks); // FLIGHT PATHS never (2026-11-26): live lines of drones the picture doesn't show
            if (track != null) shot.update(track, null, -1, false, false);
            shot.centreOn((south + north) / 2, (west + east) / 2, zoom);
            javax.imageio.ImageIO.write(shot.picture(Math.max(64, w), Math.max(64, h)), "png", png.toFile());
            String line = "Exported " + items.size() + " drawings and " + inBox.size() + " pins: " + kml + " and " + png.getFileName();
            Dialogs.saved(this, "<html>Saved:<br>" + kml + "<br>" + png + "</html>", "Export", kml.toAbsolutePath().getParent()); // I-009: OPEN FOLDER, as REPORT
            System.out.println(line);
        } catch (java.io.IOException | RuntimeException e) {
            Dialogs.message(this, "Export failed: " + e.getMessage(), "Export", javax.swing.JOptionPane.WARNING_MESSAGE);
        }
    }

    /**
     * IMPORT: a KML or KMZ file's lines, areas, arrows, tracks, symbols and points (as pins) onto the map; the map goes
     * to them.
     */
    private void importKml() {
        javax.swing.JFileChooser chooser = new javax.swing.JFileChooser(java.nio.file.Path.of(System.getProperty("user.home"), "Documents", "DRAUPNE Link", "Exports").toFile());
        chooser.setDialogTitle("Import KML");
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("KML, KMZ", "kml", "kmz"));
        if (chooser.showOpenDialog(this) != javax.swing.JFileChooser.APPROVE_OPTION) return;
        java.nio.file.Path file = chooser.getSelectedFile().toPath();
        // read and parsed on a thread of its own (a file at IMPORT's limits takes a second or two, and this window
        // is the map of a flight); IMPORT waits meanwhile
        tools.importButton.setEnabled(false);
        offSwing("kml-import", () -> Kml.readImport(file), (parsed, failed) -> {
            tools.importButton.setEnabled(true);
            if (parsed == null) {
                Dialogs.message(this, AsText.label("Import failed: " + failed), "Import", javax.swing.JOptionPane.WARNING_MESSAGE);
            } else {
                imported(parsed);
            }
        });
    }

    /**
     * Work that must not hold the window: done on a thread of its own, then its result - or, null with it, why there
     * is none, a short line - handed to the Swing thread.
     */
    static <T> void offSwing(String threadName, java.util.concurrent.Callable<T> work, java.util.function.BiConsumer<T, String> then) {
        Thread t = new Thread(() -> {
            T result = null;
            String failed = null;
            try {
                result = work.call();
                if (result == null) failed = "nothing read";
            } catch (StackOverflowError | OutOfMemoryError e) {
                failed = "too big to read";
            } catch (Exception e) {
                failed = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
            }
            T r = result;
            String why = failed;
            SwingUtilities.invokeLater(() -> then.accept(r, why));
        }, threadName);
        t.setDaemon(true);
        t.start();
    }

    /** An import's drawings and pins onto the map - each of the two files written once - and the map moved to them. */
    private void imported(Kml.Parsed parsed) {
        try {
            graphics.addAll(parsed.items());
            pins.addAll(parsed.pins());
            double s = 90, n = -90, w = 180, e = -180;
            int points = 0;
            for (MapGraphics.Item it : parsed.items()) {
                double[] b = it.bounds();
                s = Math.min(s, b[0]);
                n = Math.max(n, b[1]);
                w = Math.min(w, b[2]);
                e = Math.max(e, b[3]);
                points++;
            }
            for (Pins.Pin p : parsed.pins()) {
                s = Math.min(s, p.lat());
                n = Math.max(n, p.lat());
                w = Math.min(w, p.lon());
                e = Math.max(e, p.lon());
                points++;
            }
            if (points > 0) {
                map.setFollow(false);
                map.centreOn((s + n) / 2, (w + e) / 2, Math.max(map.zoom(), 12));
                syncFollow();
            }
            Dialogs.message(this, importedText(parsed.items().size(), parsed.pins().size(), parsed.skipped()),
                    "Import", javax.swing.JOptionPane.INFORMATION_MESSAGE);
        } catch (RuntimeException e) {
            Dialogs.message(this, AsText.label("Import failed: " + e.getMessage()), "Import", javax.swing.JOptionPane.WARNING_MESSAGE);
        }
    }

    /**
     * What IMPORT brought, in the right number (F-075: "1 drawings and symbols, 1 pins imported."), and what of the
     * file it left (I-015: before, dropped without a word).
     */
    static String importedText(int items, int pins, int skipped) {
        return items + (items == 1 ? " drawing or symbol, " : " drawings and symbols, ") + pins + (pins == 1 ? " pin" : " pins") + " imported."
                + (skipped > 0 ? " " + skipped + " skipped: not read here." : "");
    }

    /** PLACE AT: a position typed or pasted in any format the map writes; a point of the drawing on, else a symbol. */
    private void placeAtPosition() {
        String text = (String) Dialogs.input(this,
                "MGRS (32V PN 35026 85877), UTM or lat, lon", "Place at", javax.swing.JOptionPane.PLAIN_MESSAGE, null, null, "");
        if (text == null || text.isBlank()) return;
        double[] ll = Coordinates.parse(text);
        if (ll == null) {
            Dialogs.message(this, "Unreadable position: " + text, "Place at", javax.swing.JOptionPane.WARNING_MESSAGE);
            return;
        }
        map.placeAt(ll[0], ll[1]);
        syncFollow();
    }

    // ---- RADIO HORIZON (1.0.39): the data round the mast loads on one thread, the sums run on another

    private final java.util.concurrent.atomic.AtomicInteger horizonRun = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger horizonSum = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.ExecutorService horizonLoad = java.util.concurrent.Executors.newSingleThreadExecutor(r -> daemon(r, "radioHorizonLoad"));
    private final java.util.concurrent.ExecutorService horizonMath = java.util.concurrent.Executors.newSingleThreadExecutor(r -> daemon(r, "radioHorizonMath"));
    private volatile RadioHorizon.Data horizonData;
    private volatile RadioHorizon.Settings horizonSettings;
    private volatile String horizonLoading; // "forest map n / m" while it comes in

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    }

    /** A mast placed (or moved): its terrain and forest load, the horizon is drawn as soon as the terrain is in. Null: it went. */
    private void horizonMast(MapGraphics.LatLon mast) {
        int run = horizonRun.incrementAndGet();
        horizonData = null;
        horizonLoading = null;
        if (mast == null) {
            tools.horizonStatus.setText(" ");
            return;
        }
        tools.horizonStatus.setText(status("Loading terrain..."));
        horizonLoad.execute(() -> {
            if (horizonRun.get() != run) return;
            long[] last = {0};
            RadioHorizon.load(cache, mast.lat(), mast.lon(), (data, terrainDone, terrainTotal, forestDone, forestTotal) -> {
                if (horizonRun.get() != run) return;
                horizonData = data;
                horizonLoading = forestDone < forestTotal ? "forest map " + forestDone + " / " + forestTotal : null;
                long now = System.currentTimeMillis();
                if (forestDone == 0 || forestDone == forestTotal || now - last[0] >= 3000) { // redrawn as the forest fills in
                    last[0] = now;
                    recomputeHorizon();
                }
            }, () -> horizonRun.get() != run);
        });
    }

    /** The horizon again with the data so far and the heights as set; only the newest asked-for sum runs. */
    private void recomputeHorizon() {
        RadioHorizon.Data data = horizonData;
        if (data == null) return;
        int run = horizonRun.get(), sum = horizonSum.incrementAndGet();
        horizonMath.execute(() -> {
            if (horizonSum.get() != sum || horizonRun.get() != run) return;
            RadioHorizon.Result r = RadioHorizon.compute(data.lat(), data.lon(), horizonSettings, data, data);
            String loading = horizonLoading;
            SwingUtilities.invokeLater(() -> {
                if (horizonRun.get() != run) return;
                map.setHorizon(r, horizonMapLine(r, loading));
                tools.horizonStatus.setText(status(horizonPanelText(r, loading)));
            });
        });
    }

    // ---- GCS SEARCH (1.0.39): the same two threads; a run stands for one wanted area

    private final java.util.concurrent.atomic.AtomicInteger searchRun = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger searchSum = new java.util.concurrent.atomic.AtomicInteger();
    private volatile RadioHorizon.Data searchData;
    private volatile double[] searchAreaWanted;
    private volatile String searchLoading;

    /**
     * GCS SEARCH's area is too big when its corners are more than a mast's range (30 km) from its centre: no spot sees
     * all of it. @param loadRadiusM what {@link RadioHorizon#searchRadiusM} gives: the range plus the centre-to-corner distance
     */
    static boolean searchAreaTooBig(double loadRadiusM) {
        return loadRadiusM > 2 * RadioHorizon.MAX_RANGE_M;
    }

    /** A wanted area drawn: the data round it loads, the heat map is worked out once the terrain is in and again when the forest is. */
    private void searchArea(double[] area) {
        int run = searchRun.incrementAndGet();
        searchData = null;
        searchLoading = null;
        searchAreaWanted = area;
        if (area == null) {
            tools.searchStatus.setText(" ");
            return;
        }
        double cLat = (area[0] + area[1]) / 2, cLon = (area[2] + area[3]) / 2;
        double radius = RadioHorizon.searchRadiusM(area[0], area[1], area[2], area[3]);
        if (searchAreaTooBig(radius)) {
            // F-022: a box drawn on a zoomed-out map asked for the terrain of half a country and said "Loading terrain..."
            // for as long as that took - for an area no mast can see all of
            String line = "Area too big - 60 km across at most";
            tools.searchStatus.setText(status(line));
            map.setSearch(null, line);
            return;
        }
        tools.searchStatus.setText(status("Loading terrain..."));
        horizonLoad.execute(() -> {
            if (searchRun.get() != run) return;
            RadioHorizon.load(cache, cLat, cLon, radius, (data, terrainDone, terrainTotal, forestDone, forestTotal) -> {
                if (searchRun.get() != run) return;
                searchData = data;
                searchLoading = forestDone < forestTotal ? "forest map " + forestDone + " / " + forestTotal : null;
                if (forestDone == 0 || forestDone == forestTotal) recomputeSearch(); // a first look on the terrain, then the real one
                else SwingUtilities.invokeLater(() -> {
                    if (searchRun.get() == run && map.search() == null) map.setSearch(null, "Loading " + searchLoading + "...");
                });
            }, () -> searchRun.get() != run);
        });
    }

    /** The heat map again with the data so far and the settings as set; a newer request stops an older sum. */
    private void recomputeSearch() {
        RadioHorizon.Data data = searchData;
        double[] area = searchAreaWanted;
        if (data == null || area == null) return;
        int run = searchRun.get(), sum = searchSum.incrementAndGet();
        horizonMath.execute(() -> {
            if (searchSum.get() != sum || searchRun.get() != run) return;
            String loading = searchLoading;
            int points = RadioHorizon.SEARCH_POINTS * RadioHorizon.SEARCH_POINTS;
            RadioHorizon.Search r = RadioHorizon.search(area[0], area[1], area[2], area[3], horizonSettings, data, data,
                    done -> SwingUtilities.invokeLater(() -> {
                        if (searchRun.get() == run && searchSum.get() == sum) {
                            String line = "Computing: " + done + " / " + points + " points";
                            map.setSearch(map.search(), line);
                            tools.searchStatus.setText(status(line));
                        }
                    }),
                    () -> searchSum.get() != sum || searchRun.get() != run);
            if (searchSum.get() != sum || searchRun.get() != run) return;
            SwingUtilities.invokeLater(() -> {
                if (searchRun.get() != run) return;
                map.setSearch(r, searchMapLine(r, loading));
                tools.searchStatus.setText(status(searchPanelText(r, loading)));
            });
        });
    }

    // ---- AIRSPACE (1.0.64): openAIP's R-, P- and D-areas (a key), NOTAMs pasted from IPPC.no; on a thread of its own

    static final String AIRSPACE_KEY = "map.airspace.key", AIRSPACE_R = "map.airspace.r", AIRSPACE_D = "map.airspace.d",
            AIRSPACE_N = "map.airspace.notam";
    private final de.droiddrone.pc.map.OpenAipAirspace airspaceData =
            new de.droiddrone.pc.map.OpenAipAirspace(de.droiddrone.pc.map.OpenAipAirspace.defaultDir());
    private final java.util.concurrent.atomic.AtomicReference<Object[]> airspaceAsk = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean airspaceQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.ExecutorService airspaceWork = java.util.concurrent.Executors.newSingleThreadExecutor(r -> daemon(r, "airspace"));
    private volatile String airspaceKey = "";
    private boolean showR, showD, showN;
    private volatile java.util.List<de.droiddrone.pc.map.Airspace> openAip = java.util.List.of();
    private volatile String airspaceNote;
    private final javax.swing.Timer airspaceTimer = new javax.swing.Timer(60_000, e -> publishAirspace());
    /**
     * 2026-11-30 F-238: what PASTE... did ("1 NOTAM added", "1 without an area left out", "NOTAMs removed"), over the
     * counts in AIRSPACE's line for {@link #AIRSPACE_SAID_MS}. It was written there and the counts went over it at once
     * (setAirspace, publishAirspace): a NOTAM left out for having no area was never seen. Swing's thread.
     */
    private String airspaceSaid;
    private long airspaceSaidUntil;
    static final long AIRSPACE_SAID_MS = 10_000;
    /** 2026-11-30 F-238: the line again once the paste's word is over (one shot). */
    private final javax.swing.Timer airspaceSaidTimer = oneShot(e -> {
        airspaceSaid = null; // the last paste's (each restarts this timer)
        publishAirspace();
    });

    private static javax.swing.Timer oneShot(java.awt.event.ActionListener a) {
        javax.swing.Timer t = new javax.swing.Timer(1000, a);
        t.setRepeats(false);
        return t;
    }

    /** 2026-11-30 F-238: PASTE...'s word, over the counts for a while. */
    private void sayAirspace(String text) {
        airspaceSaid = text;
        airspaceSaidUntil = de.droiddrone.pc.MonoClock.ms() + AIRSPACE_SAID_MS;
        airspaceSaidTimer.setInitialDelay((int) AIRSPACE_SAID_MS);
        airspaceSaidTimer.restart();
        publishAirspace();
    }

    /**
     * 2026-11-30 F-238: AIRSPACE's line - the paste's word (null: none) over the counts ("R 2, D 1, NOTAM 1" and openAIP's
     * note; "": none).
     */
    static String airspaceLine(String counts, String said) {
        String text = said == null || said.isEmpty() ? counts : counts.isEmpty() ? said : said + "<br>" + counts;
        return text.isEmpty() ? " " : status(text); // wrapped to the list's width
    }

    private void setAirspace(boolean r, boolean d, boolean n) {
        showR = r;
        showD = d;
        showN = n;
        tools.setAirspaceLit(r, d, n);
        saver.accept(Map.of(AIRSPACE_R, Boolean.toString(r), AIRSPACE_D, Boolean.toString(d), AIRSPACE_N, Boolean.toString(n)));
        airspaceView(map.visibleArea());
    }

    /** The view rested (or a toggle changed): openAIP's areas for it fetched or read, then shown. */
    private void airspaceView(double[] area) {
        if (!showR && !showD) {
            openAip = java.util.List.of();
            airspaceNote = null;
            publishAirspace();
            return;
        }
        if (area == null) return;
        String key = airspaceKey;
        // 1.0.64: the newest view only - each view rest queued a fetch of its own, and they ran one after the other
        airspaceAsk.set(new Object[]{area, key});
        if (airspaceQueued.compareAndSet(false, true)) {
            airspaceWork.execute(() -> {
                airspaceQueued.set(false);
                Object[] ask = airspaceAsk.getAndSet(null);
                if (ask == null) return;
                de.droiddrone.pc.map.OpenAipAirspace.Answer a = airspaceData.areas((double[]) ask[0], (String) ask[1]);
                openAip = a.areas();
                airspaceNote = a.note();
                javax.swing.SwingUtilities.invokeLater(this::publishAirspace);
            });
        }
        publishAirspace(); // the NOTAMs at once
    }

    /** The areas the toggles want, onto the map; the counts in AIRSPACE's status line. */
    private void publishAirspace() {
        java.util.List<de.droiddrone.pc.map.Airspace> shown = new java.util.ArrayList<>();
        int r = 0, d = 0, n = 0;
        for (de.droiddrone.pc.map.Airspace a : openAip) {
            boolean restricted = a.kind() != de.droiddrone.pc.map.Airspace.Kind.DANGER;
            if (restricted ? !showR : !showD) continue;
            shown.add(a);
            if (restricted) r++;
            else d++;
        }
        boolean fromOpenAip = !shown.isEmpty();
        if (showN) {
            java.time.Instant now = java.time.Instant.now();
            for (de.droiddrone.pc.map.NotamParser.Notam notam : savedNotams()) {
                if (notam.overAt(now)) continue;
                if (!notam.activeAt(now) && notam.start() != null && notam.start().isAfter(now.plus(java.time.Duration.ofDays(1)))) continue;
                shown.add(de.droiddrone.pc.map.NotamParser.toAirspace(notam, now));
                n++;
            }
        }
        // the larger first: a small area (a NOTAM in a D-area) is drawn over it
        shown.sort((a, b) -> Double.compare(spread(b), spread(a)));
        map.setAirspace(shown, fromOpenAip ? de.droiddrone.pc.map.OpenAipAirspace.ATTRIBUTION : null);
        StringBuilder line = new StringBuilder();
        if (showR) line.append("R ").append(r);
        if (showD) line.append(line.length() > 0 ? ", " : "").append("D ").append(d);
        if (showN) line.append(line.length() > 0 ? ", " : "").append("NOTAM ").append(n);
        String note = (showR || showD) ? airspaceNote : null;
        if (note != null) line.append(line.length() > 0 ? "<br>" : "").append(note);
        // 2026-11-30 F-238: PASTE...'s word stays over the counts for its time (it was written over at once)
        if (airspaceSaid != null && de.droiddrone.pc.MonoClock.ms() >= airspaceSaidUntil) airspaceSaid = null;
        tools.airspaceStatus.setText(airspaceLine(line.toString(), airspaceSaid));
    }

    private static double spread(de.droiddrone.pc.map.Airspace a) {
        double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
        for (double[] p : a.ring()) {
            minLat = Math.min(minLat, p[0]);
            maxLat = Math.max(maxLat, p[0]);
            minLon = Math.min(minLon, p[1]);
            maxLon = Math.max(maxLon, p[1]);
        }
        return (maxLat - minLat) * (maxLon - minLon);
    }

    private void askAirspaceKey() {
        String text = "<html>R- and D-areas come from openAIP: a free API key.<br>Register at https://www.openaip.net, then "
                + "create a key<br>under your profile's API clients. Saved in the settings file.<br><br>"
                + "Community data under CC BY-NC: the AIP and NOTAMs are the official word.</html>";
        Object answer = Dialogs.input(this, text, "openAIP key", javax.swing.JOptionPane.PLAIN_MESSAGE, null, null, airspaceKey);
        if (answer == null) return;
        airspaceKey = answer.toString().trim();
        saver.accept(Map.of(AIRSPACE_KEY, airspaceKey));
        airspaceView(map.visibleArea());
    }

    /** %APPDATA%\DraupneLink\airspace\notams.txt: the NOTAMs pasted, as pasted; those over are dropped when it is written. */
    static java.nio.file.Path notamFile() {
        return de.droiddrone.pc.map.OpenAipAirspace.defaultDir().resolve("notams.txt");
    }

    private java.util.List<de.droiddrone.pc.map.NotamParser.Notam> savedNotams() {
        try {
            java.nio.file.Path f = notamFile();
            if (!java.nio.file.Files.isRegularFile(f)) return java.util.List.of();
            return de.droiddrone.pc.map.NotamParser.parse(java.nio.file.Files.readString(f));
        } catch (java.io.IOException e) {
            return java.util.List.of();
        }
    }

    /** NOTAMs pasted from IPPC.no: added to those kept (by id), or all cleared. */
    private void pasteNotams() {
        javax.swing.JTextArea area = new javax.swing.JTextArea(16, 60);
        area.setLineWrap(true);
        javax.swing.JPanel box = new javax.swing.JPanel(new java.awt.BorderLayout(0, 6));
        box.add(new javax.swing.JLabel("<html>Paste NOTAMs from IPPC.no (one or many). Each needs its Q) line;<br>"
                + "its area comes from the points or radius in E), else the Q) circle.</html>"), java.awt.BorderLayout.NORTH);
        box.add(new javax.swing.JScrollPane(area), java.awt.BorderLayout.CENTER);
        Object[] options = {"Add", "Clear all", "Cancel"};
        int choice = Dialogs.option(this, box, "NOTAMs", javax.swing.JOptionPane.DEFAULT_OPTION,
                javax.swing.JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
        java.time.Instant now = java.time.Instant.now();
        java.util.List<de.droiddrone.pc.map.NotamParser.Notam> kept = new java.util.ArrayList<>();
        String said = null; // 2026-11-30 F-238: what this paste did, for AIRSPACE's line
        if (choice == 0) {
            java.util.List<de.droiddrone.pc.map.NotamParser.Notam> added = de.droiddrone.pc.map.NotamParser.parse(area.getText());
            java.util.Set<String> ids = new java.util.HashSet<>();
            for (de.droiddrone.pc.map.NotamParser.Notam a : added) ids.add(a.id());
            ids.addAll(de.droiddrone.pc.map.NotamParser.replaced(area.getText())); // 1.0.64: those a NOTAMR / NOTAMC names go
            java.util.Set<String> texts = new java.util.HashSet<>(); // 1.0.64: one without an id pasted again is the same one
            for (de.droiddrone.pc.map.NotamParser.Notam a : added) texts.add(a.raw());
            for (de.droiddrone.pc.map.NotamParser.Notam old : savedNotams()) {
                if (!old.overAt(now) && (old.id().isEmpty() ? !texts.contains(old.raw()) : !ids.contains(old.id()))) kept.add(old);
            }
            kept.addAll(added);
            int blocks = area.getText().toUpperCase(java.util.Locale.ROOT).split("Q\\)", -1).length - 1;
            // 2026-11-30 F-238: said for a while over the counts - written here, the counts went over it at once
            said = added.size() + " NOTAM" + (added.size() == 1 ? "" : "s") + " added"
                    + (blocks > added.size() ? "<br>" + (blocks - added.size()) + " without an area left out" : "");
            if (!showN && !added.isEmpty()) {
                setAirspace(showR, showD, true);
            }
        } else if (choice != 1) {
            return;
        } else { // 1.0.64: asked first - "Clear all" sits beside "Add" and took every saved NOTAM at one click
            int saved = savedNotams().size();
            if (saved == 0) return;
            if (Dialogs.confirm(this, "Remove all " + saved + " saved NOTAMs?", "NOTAMs", javax.swing.JOptionPane.YES_NO_OPTION,
                    javax.swing.JOptionPane.WARNING_MESSAGE) != javax.swing.JOptionPane.YES_OPTION) return;
            said = "NOTAMs removed"; // 2026-11-30 F-238: written over at once as well
        }
        try {
            StringBuilder text = new StringBuilder();
            for (de.droiddrone.pc.map.NotamParser.Notam k : kept) text.append(k.raw()).append("\n\n");
            java.nio.file.Files.createDirectories(notamFile().getParent());
            java.nio.file.Files.writeString(notamFile(), text.toString());
        } catch (java.io.IOException e) {
            said = "NOTAMs not saved: " + e.getMessage(); // 2026-11-30 F-238: so was this
        }
        sayAirspace(said); // 2026-11-30 F-238: the line with it, kept a while (publishAirspace)
    }

    // ---- 4G COVERAGE (1.0.44): the cells and the terrain load and the estimate is worked out on a thread of its own

    static final String COVERAGE_KEY = "map.coverage.key", COVERAGE_OPERATOR = "map.coverage.operator", COVERAGE_HEIGHT = "map.coverage.heightM";
    /** Masts this far outside the view still count, and their cells are fetched with the view's. */
    static final double COVERAGE_MARGIN_M = 3000;
    /** A wider view is worked out from the cells already known: fetching it would take hundreds of the key's requests. */
    static final double COVERAGE_FETCH_MAX_M = 25_000;
    /**
     * Boxes fetched for one view at most (two requests each, of the key's 1,000 a day). 1.0.64: 240 (was 60, "the rest
     * on the next rest": a view of 180 boxes needed three nudges of the map, each starting the picture over).
     */
    static final int COVERAGE_MAX_FETCH = 240;
    /**
     * 1.0.64: the estimate is worked out for the view and this much of its size round it on every side, and kept
     * while the view stays inside - it was worked out anew at every pan and zoom (the pilot: "it seems to reload
     * every time the map is zoomed or moved").
     */
    static final double COVERAGE_PAD = 0.35;
    /** Masts this far outside the estimate's area count when their cells are known already (nothing is fetched for them). */
    static final double COVERAGE_SITES_M = 10_000;

    /** An area with {@link #COVERAGE_PAD} of its size added on every side. */
    static double[] padded(double[] a) {
        double h = (a[1] - a[0]) * COVERAGE_PAD, w = (a[3] - a[2]) * COVERAGE_PAD;
        return new double[]{Math.max(-85, a[0] - h), Math.min(85, a[1] + h), a[2] - w, a[3] + w};
    }

    /** Whether an estimate made for done still serves the view: the view inside it, and not zoomed in past three times. */
    static boolean serves(double[] done, double[] view) {
        return view[0] >= done[0] && view[1] <= done[1] && view[2] >= done[2] && view[3] <= done[3]
                && (view[1] - view[0]) * 3 * (1 + 2 * COVERAGE_PAD) >= done[1] - done[0];
    }
    /** An estimate is shown between fetches every this many boxes. */
    private static final int COVERAGE_SHOW_EVERY = 20;
    /** The estimate's points about this many pixels apart, at most 160 x 120 of them. */
    private static final int COVERAGE_PX = 10;

    private final OpenCellId cellData = new OpenCellId(OpenCellId.defaultDir());
    private final java.util.concurrent.ExecutorService coverageWork = java.util.concurrent.Executors.newSingleThreadExecutor(r -> daemon(r, "cellCoverage"));
    private final java.util.concurrent.atomic.AtomicInteger coverageRun = new java.util.concurrent.atomic.AtomicInteger();
    private boolean coverageOn;
    private volatile String coverageKey = "";
    /** The area last worked out (the view and its margin), whether that is done, and whether it is being worked out now. */
    private double[] coverageArea;
    private volatile boolean coverageComplete;
    private volatile boolean coverageBusy;

    static int heightIndex(String value) {
        int wanted;
        try {
            wanted = Integer.parseInt(value.trim());
        } catch (RuntimeException e) {
            wanted = CellCoverage.DEFAULT_HEIGHT_M;
        }
        int[] h = CellCoverage.HEIGHTS_M;
        for (int i = 0; i < h.length; i++) if (h[i] == wanted) return i;
        for (int i = 0; i < h.length; i++) if (h[i] == CellCoverage.DEFAULT_HEIGHT_M) return i;
        return 0;
    }

    private OpenCellId.Operator coverageOperator() {
        return OpenCellId.Operator.values()[Math.max(0, tools.coverageOperator.getSelectedIndex())];
    }

    private int coverageHeightM() {
        return CellCoverage.HEIGHTS_M[Math.max(0, tools.coverageHeight.getSelectedIndex())];
    }

    void setCoverageOn(boolean on) {
        coverageOn = on;
        tools.setCoverageOn(on);
        coverageArea = null;
        if (!on) {
            coverageRun.incrementAndGet(); // a fetch under way stops
            map.setCoverage(false, null, null);
            tools.coverageStatus.setText(" ");
            return;
        }
        map.setCoverage(true, null, "Computing...");
        coverageView(map.visibleArea());
    }

    boolean coverageOn() {
        return coverageOn;
    }

    private void coverageChoiceChanged() {
        saver.accept(Map.of(COVERAGE_OPERATOR, coverageOperator().name(), COVERAGE_HEIGHT, Integer.toString(coverageHeightM())));
        coverageArea = null;
        if (coverageOn) coverageView(map.visibleArea());
    }

    private void askCoverageKey() {
        String text = "<html>COVERAGE needs a free OpenCelliD access token.<br>Register at https://opencellid.org and copy the "
                + "Access Token<br>from your account page. Saved in the settings file.<br><br>"
                + "1,000 requests a day; each 1.8 km box takes two, once a month.</html>";
        Object answer = Dialogs.input(this, text, "OpenCelliD key", javax.swing.JOptionPane.PLAIN_MESSAGE, null, null, coverageKey);
        if (answer == null) return;
        coverageKey = answer.toString().trim();
        saver.accept(Map.of(COVERAGE_KEY, coverageKey));
        coverageArea = null;
        if (coverageOn) coverageView(map.visibleArea());
    }

    /** A country file from OpenCelliD's downloads page, read on the coverage thread (Norway's is tens of MB unpacked). */
    private void importCells() {
        javax.swing.JFileChooser chooser = new javax.swing.JFileChooser(java.nio.file.Path.of(System.getProperty("user.home"), "Downloads").toFile());
        chooser.setDialogTitle("Import OpenCelliD cells (242.csv.gz = Norway)");
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("OpenCelliD CSV (.csv, .csv.gz)", "csv", "gz"));
        if (chooser.showOpenDialog(this) != javax.swing.JFileChooser.APPROVE_OPTION) return;
        java.nio.file.Path file = chooser.getSelectedFile().toPath();
        tools.coverageStatus.setText(status("Importing " + file.getFileName() + "..."));
        coverageWork.execute(() -> {
            String line;
            try {
                line = cellData.importCsv(file) + " mobile cells imported";
            } catch (java.io.IOException | RuntimeException e) {
                line = "Import failed: " + e.getMessage();
            }
            String done = line;
            SwingUtilities.invokeLater(() -> {
                tools.coverageStatus.setText(status(AsText.html(done))); // a file's name or its reader's words in it: as text
                coverageArea = null;
                if (coverageOn) coverageView(map.visibleArea());
            });
        });
    }


    /** The view rested: unless it is the one already done, its estimate is worked out anew (a newer view stops an older one). */
    private void coverageView(double[] area) {
        if (!coverageOn || !map.toolOverlaysShown()) return;
        // 1.0.64: the one made (or being made) for an area this view lies in stays - no new one for every pan and zoom
        if (coverageArea != null && (coverageComplete || coverageBusy) && serves(coverageArea, area)) return;
        final double[] wide = padded(area);
        coverageArea = wide;
        coverageComplete = false;
        coverageBusy = true;
        int run = coverageRun.incrementAndGet();
        OpenCellId.Operator op = coverageOperator();
        int droneM = coverageHeightM();
        String key = coverageKey;
        double grow = 1 + 2 * COVERAGE_PAD;
        int cols = Math.max(8, Math.min(240, (int) (map.getWidth() * grow) / COVERAGE_PX)), rows = Math.max(8, Math.min(180, (int) (map.getHeight() * grow) / COVERAGE_PX));
        coverageWork.execute(() -> {
            try {
                computeCoverage(run, wide, op, droneM, key, cols, rows);
            } finally {
                if (coverageRun.get() == run) coverageBusy = false;
            }
        });
    }

    /**
     * On the coverage thread: the terrain round the view, then the boxes of cells not fetched yet (nearest the middle
     * first, a capped number, an estimate shown every few), then the estimate from everything known.
     */
    private void computeCoverage(int run, double[] area, OpenCellId.Operator op, int droneM, String key, int cols, int rows) {
        java.util.function.BooleanSupplier cancelled = () -> coverageRun.get() != run;
        if (cancelled.getAsBoolean()) return;
        double[] reach = CellCoverage.grow(area, COVERAGE_MARGIN_M);
        double mid = (area[0] + area[1]) / 2;
        double sizeM = Math.max(Mercator.distanceM(mid, area[2], mid, area[3]), Mercator.distanceM(area[0], area[2], area[1], area[2]));
        List<OpenCellId.Tile> tiles = OpenCellId.tiles(reach[0], reach[1], reach[2], reach[3]);
        long now = System.currentTimeMillis();
        List<OpenCellId.Tile> missing = new ArrayList<>();
        for (OpenCellId.Tile t : tiles) if (!cellData.isFresh(t, now)) missing.add(t);
        boolean noKey = key.isBlank();
        boolean tooWide = sizeM > COVERAGE_FETCH_MAX_M * (1 + 2 * COVERAGE_PAD); // the limit is the view's; the area has its margin
        int toFetch = noKey || tooWide ? 0 : Math.min(missing.size(), Math.min(COVERAGE_MAX_FETCH, cellData.creditsLeft() / 2));
        coverageLine(run, "Loading terrain...");
        RadioHorizon.Data terrain = CellCoverage.loadTerrain(cache, reach, cancelled);
        if (cancelled.getAsBoolean()) return;
        String problem = null;
        int fetched = 0;
        if (toFetch > 0) publishCoverage(run, area, reach, tiles, op, droneM, terrain, cols, rows, "fetching cells 0 / " + toFetch + "...", false);
        for (OpenCellId.Tile t : missing.subList(0, toFetch)) {
            if (cancelled.getAsBoolean()) return;
            OpenCellId.Answer a = cellData.fetch(t, key);
            if (a.cells() == null) {
                problem = switch (a.errorCode()) {
                    case 2 -> "OpenCelliD key unknown";
                    case 7 -> "key's daily requests used up";
                    case 0 -> "no OpenCelliD connection: saved cells only";
                    case OpenCellId.HELD -> "drone may be flying: saved cells only until landed";
                    default -> "OpenCelliD: " + a.error();
                };
                break;
            }
            fetched++;
            if (fetched % COVERAGE_SHOW_EVERY == 0 && fetched < toFetch) {
                publishCoverage(run, area, reach, tiles, op, droneM, terrain, cols, rows, "fetching cells " + fetched + " / " + toFetch + "...", false);
            }
        }
        int left = missing.size() - fetched;
        if (problem == null && left > 0) {
            problem = noKey ? "no OpenCelliD key (MAP TOOLS > TOOLS > Cell key...)" : tooWide ? "zoom in to fetch cells"
                    : cellData.creditsLeft() < 2 ? "key's daily requests used up" : boxesLeftText(left);
        }
        // done for this area whatever is missing: what stopped it (no key, the day's requests, a drone flying) is the
        // same at the next pan - it began again at every one
        publishCoverage(run, area, reach, tiles, op, droneM, terrain, cols, rows, problem, true);
    }

    /**
     * Boxes left unfetched by the cap for one view. 1.0.64: it said "move the map for more" - but the estimate is kept
     * while the view stays inside its padded area ({@link #serves}): only a zoom, or a move out of it, fetches again.
     */
    static String boxesLeftText(int left) {
        return left + " boxes not fetched: zoom or move away for more";
    }

    /** The estimate from the cells known now (fetched boxes, however old, and the imported file), shown with a status line. */
    private void publishCoverage(int run, double[] area, double[] reach, List<OpenCellId.Tile> tiles, OpenCellId.Operator op, int droneM,
                                 RadioHorizon.Data terrain, int cols, int rows, String problem, boolean complete) {
        java.util.Set<OpenCellId.Tile> known = new java.util.HashSet<>();
        // 1.0.64: the masts known up to COVERAGE_SITES_M outside the area count too (only those within 3 km did: the
        // picture changed with the view, a mast 5 km off the screen's edge gone from the sum)
        double[] far = CellCoverage.grow(area, COVERAGE_SITES_M);
        List<OpenCellId.Cell> cells = new ArrayList<>(cellData.importedIn(far[0], far[1], far[2], far[3]));
        java.util.Set<OpenCellId.Tile> near = new java.util.HashSet<>(tiles);
        for (OpenCellId.Tile t : OpenCellId.tiles(far[0], far[1], far[2], far[3])) {
            List<OpenCellId.Cell> c = cellData.cached(t);
            if (c != null) cells.addAll(c);
            if (near.contains(t) && (c != null || cellData.coveredByImport(t))) known.add(t);
        }
        List<CellCoverage.Site> sites = CellCoverage.sites(cells, op);
        CellCoverage.Grid grid = CellCoverage.predict(area, cols, rows, sites, droneM, op, terrain,
                (lat, lon) -> known.contains(OpenCellId.Tile.at(lat, lon)), () -> coverageRun.get() != run);
        if (grid == null) return;
        String line = coverageText(grid, problem);
        SwingUtilities.invokeLater(() -> {
            if (coverageRun.get() != run) return;
            if (complete) coverageComplete = true;
            map.setCoverage(true, grid, line);
            tools.coverageStatus.setText(status(AsText.html(line).replace("  -  ", "<br>"))); // a map service's own error text may be in it
        });
    }

    private void coverageLine(int run, String line) {
        SwingUtilities.invokeLater(() -> {
            if (coverageRun.get() != run) return;
            map.setCoverage(true, map.coverage(), line);
            tools.coverageStatus.setText(status(AsText.html(line)));
        });
    }

    /** The legend's status: how many masts, how much of the view is good and how much weak or worse, and what is wrong if anything. */
    static String coverageText(CellCoverage.Grid g, String problem) {
        int[] c = g.counts();
        int all = c[0] + c[1] + c[2] + c[3];
        StringBuilder b = new StringBuilder();
        b.append(g.sites().size()).append(g.sites().size() == 1 ? " mast" : " masts");
        if (all > 0) {
            b.append(String.format(Locale.ROOT, ", %d %% good, %d %% weak or none", Math.round(100.0 * c[CellCoverage.GOOD] / all),
                    Math.round(100.0 * (c[CellCoverage.WEAK] + c[CellCoverage.NONE]) / all)));
        } else {
            b.append(", no cells known");
        }
        if (g.terrainMissing()) b.append(", some terrain missing");
        // 1.0.64: why it is all green up there (the pilot took it for broken): clear of the ground the masts are in sight
        if (all > 0 && g.droneM() >= CellCoverage.CLEAR_M && c[CellCoverage.GOOD] >= 0.95 * all) {
            b.append("  -  ").append(Math.round(g.droneM())).append(" m is above the trees: strong wherever a mast is in sight. Low down: 10 m");
        }
        if (problem != null) b.append("  -  ").append(problem);
        return b.toString();
    }

    static String searchMapLine(RadioHorizon.Search r, String loading) {
        return "GCS SEARCH  best " + Math.round(r.bestScore() * 100) + " %" + (loading != null ? "  -  " + loading : "");
    }

    /** Short lines for the narrow tools panel (the pilot: the long text was cut off and too small); the colours are in the tooltip. */
    static String searchPanelText(RadioHorizon.Search r, String loading) {
        StringBuilder sb = new StringBuilder();
        double dist = Mercator.distanceM(r.lat(), r.lon(), r.bestLat(), r.bestLon());
        sb.append(String.format(Locale.ROOT, "Best: %d %% of area<br>%s from centre, %03d°",
                Math.round(r.bestScore() * 100), km(dist), Mercator.bearingDeg(r.lat(), r.lon(), r.bestLat(), r.bestLon())));
        if (r.settings().treeM() > 0) sb.append(String.format(Locale.ROOT, "<br>Through %.0f m of forest", r.forestDepthM()));
        if (loading != null) sb.append("<br>Terrain only, loading ").append(loading);
        else if (r.forestUnknownPct() > 0) sb.append("<br>No forest map: ").append(r.forestUnknownPct()).append(" %");
        if (r.terrainMissing()) sb.append("<br>Some terrain missing");
        return sb.toString();
    }

    private static double furthestM(RadioHorizon.Result r) {
        double far = 0;
        for (int b = 0; b < RadioHorizon.BEARINGS; b++) far = Math.max(far, r.reachM(b));
        return far;
    }

    private static String km(double m) {
        return String.format(Locale.ROOT, "%.1f km", m / 1000);
    }

    static String horizonMapLine(RadioHorizon.Result r, String loading) {
        return "RADIO HORIZON  up to " + km(furthestM(r)) + (loading != null ? "  -  " + loading : "");
    }

    static String horizonPanelText(RadioHorizon.Result r, String loading) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "Seen up to %s<br>Ground at mast %.0f m", km(furthestM(r)), r.groundM()));
        if (r.settings().treeM() > 0) sb.append(String.format(Locale.ROOT, "<br>Through %.0f m of forest", r.forestDepthM()));
        if (loading != null) sb.append("<br>Loading ").append(loading);
        else if (r.forestUnknownPct() > 0) sb.append("<br>No forest map: ").append(r.forestUnknownPct()).append(" %");
        if (r.terrainMissing()) sb.append("<br>Some terrain missing");
        return sb.toString();
    }

    private static String status(String text) {
        // Swing draws a "px" of its HTML 1.3 wide: 120 are 156 on the list, what a tool's indented fields have beside the
        // scrollbar (136 were 177: "Loading forest map 400 / 678" was cut at the list's edge instead of wrapped)
        return "<html><div style='width:" + (MapToolsPanel.BODY_WIDTH - 76) + "px'>" + text + "</div></html>";
    }

    // ------------------------------------------------------------------ OVERWATCH (1.0.47)

    private boolean overwatchPulsing() {
        return overwatchPanel != null && overwatchPanel.pulsing();
    }

    /** The hub's alerts, every refresh while this window shows. */
    void setOverwatch(java.util.List<de.droiddrone.pc.overwatch.OverwatchHub.View> views) {
        overwatchPanel.setViews(views);
    }

    /** The drones in OVERWATCH now: their camera's view on this map, alert or not (1.0.50). */
    /** FLEET MANAGEMENT's cards, once a second from the main window (Swing thread). */
    /** A fleet row picked: that drone stands out on the map, panned to when it is off the screen. */
    void showDrone(String phone) {
        map.highlight(phone);
        double[] at = map.positionOf(phone);
        if (at != null && !map.shows(at[0], at[1], 40)) map.panTo(at[0], at[1]);
    }

    void setFleet(java.util.List<FleetCards.Card> cards) {
        fleetPanel.setCards(cards);
    }

    /** DEMO mode's strip in FLEET MANAGEMENT (null: none); FLEET slides out to show it. */
    void setDemoStrip(javax.swing.JComponent strip) {
        fleetPanel.setDemoStrip(strip);
    }

    /** The phone picked elsewhere (the PHONE list, the map): its FLEET row selected too (2026-11-10, the pilot). */
    void selectFleet(String phone) {
        String row = fleetPanel.rowName(phone);
        if (row != null && !row.equals(fleetPanel.selected())) fleetPanel.select(row);
    }

    private javax.swing.JComponent fleetPanelComponent() {
        return fleetPanel;
    }

    void setOverwatchWatching(java.util.List<OverwatchPanel.Watching> watching) {
        overwatchPanel.setWatching(watching);
    }

    /**
     * A new alert: the map pans to the drone when it is off the screen; with attention (this PC doesn't fly) the
     * window comes up in front and its taskbar button asks to be looked at. Flying, it shows quietly.
     */
    void overwatchNews(String drone, boolean attention) {
        overwatchPanel.news(drone);
        if (!attention) return;
        if ((getExtendedState() & ICONIFIED) != 0) setExtendedState(getExtendedState() & ~ICONIFIED);
        toFront();
        try {
            if (java.awt.Taskbar.isTaskbarSupported() && java.awt.Taskbar.getTaskbar().isSupported(java.awt.Taskbar.Feature.USER_ATTENTION_WINDOW)) {
                java.awt.Taskbar.getTaskbar().requestWindowUserAttention(this);
            }
        } catch (RuntimeException ignored) {
            // no taskbar to flash: the window in front and the sound do
        }
    }

    void clipsChanged(String drone) {
        overwatchPanel.clipsChanged(drone);
    }

    /** The tour: MAP TOOLS > TOOLS > CLIPS. */
    javax.swing.JComponent tourClips() {
        tools.showGroup(MapToolsPanel.Group.TOOLS, false);
        return tools.clips;
    }

    /** The tour's MAP TOOLS tab (opens the tools), and the tools inside it. */
    javax.swing.JComponent tourTools() {
        return tools.tabButton();
    }

    /** The tour's DRAW / TOOLS / DATA tabs. */
    javax.swing.JComponent tourGroups() {
        return tools.groupButton(MapToolsPanel.Group.TOOLS);
    }

    javax.swing.JComponent tourHorizon() {
        tools.showGroup(MapToolsPanel.Group.TOOLS, false);
        return tools.horizon;
    }

    javax.swing.JComponent tourCoverage() {
        tools.showGroup(MapToolsPanel.Group.TOOLS, false);
        return tools.coverage;
    }

    javax.swing.JComponent tourSearch() {
        tools.showGroup(MapToolsPanel.Group.TOOLS, false);
        return tools.gcsSearch;
    }

    void openTools(boolean open) {
        tools.setOpen(open, true);
    }

    javax.swing.JComponent tourRuler() {
        tools.showGroup(MapToolsPanel.Group.TOOLS, false);
        return tools.ruler;
    }

    /** Fleet TO-3: MAP TOOLS > TOOLS > ROUTE. */
    javax.swing.JComponent tourRoute() {
        tools.showGroup(MapToolsPanel.Group.TOOLS, false);
        return tools.route;
    }

    javax.swing.JComponent tourDraw() {
        tools.showGroup(MapToolsPanel.Group.DRAW, false);
        return tools.line;
    }

    javax.swing.JComponent tourSymbol() {
        tools.showGroup(MapToolsPanel.Group.DRAW, false);
        return tools.symbol;
    }

    javax.swing.JComponent tourExport() {
        tools.showGroup(MapToolsPanel.Group.DATA, false);
        return tools.export;
    }

    /** Called when the window is minimized or brought back (the LINK card's minimap depends on it); set by the owner. */
    private Runnable onShownChanged = () -> { };

    void setOnShownChanged(Runnable listener) {
        onShownChanged = listener;
    }

    /** Told when FLIGHT TRACKS is turned on or off here (the main window's map follows); set by the owner. */
    private Consumer<Boolean> onTracksShown = on -> { };

    void setOnTracksShown(Consumer<Boolean> listener) {
        onTracksShown = listener;
    }

    /** Told when FLIGHT PATHS is turned on or off here (the main window's map follows); set by the owner. */
    private Consumer<Boolean> onPathsShown = on -> { };

    void setOnPathsShown(Consumer<Boolean> listener) {
        onPathsShown = listener;
    }

    private static CopyableText value() {
        return new CopyableText("-", Theme.monoFont(Font.BOLD, 12.5f), Theme.TEXT, Theme.PANEL);
    }

    private static JPanel stat(JPanel panel, String name, javax.swing.JComponent value) {
        JPanel cell = new JPanel(new GridLayout(2, 1, 0, 3));
        cell.setOpaque(false);
        cell.add(Theme.label(name, Theme.headingFont(11f), Theme.MUTED));
        cell.add(value);
        panel.add(cell);
        return cell;
    }

    MapView map() {
        return map;
    }

    // ---- what the tour points at
    javax.swing.JComponent tourFollow() {
        return followButton;
    }

    /** FIND DRONE in the top bar. */
    private JButton findButton;

    javax.swing.JComponent tourFindDrone() {
        return findButton;
    }

    /** The tour opens PREVIOUS FLIGHTS from here (MAP TOOLS > TOOLS), in front of the map window. */
    void tourOpenPreviousFlights() {
        previousFlights();
    }

    /** PREVIOUS FLIGHTS, with the pins and the overwatch clips: a flight's bar marks those of its time. */
    private void previousFlights() {
        PreviousFlightsDialog.show(this, cache, map.source(), this::showOldTrackOrClear, pins, clips);
    }

    /** PREVIOUS FLIGHTS in MAP TOOLS > DATA (1.0.64; was TOOLS). */
    javax.swing.JComponent tourPreviousFlights() {
        return tools.flights;
    }

    /** The tour's slow switch to a MAP TOOLS list (null folds the open one); done once it is out. */
    void tourSwitch(MapToolsPanel.Group g, Runnable done) {
        tools.tourSwitch(g, done);
    }

    javax.swing.JComponent tourDrawEnd(boolean open) {
        return tools.tourDrawEnd(open);
    }

    javax.swing.JComponent tourSymbolEnd() {
        return tools.tourSymbolEnd();
    }

    javax.swing.JComponent tourPlaceAt() {
        return tools.placeAt;
    }

    javax.swing.JComponent tourToolsEnd() {
        return tools.tourToolsEnd();
    }

    javax.swing.JComponent tourDataEnd() {
        return tools.tourDataEnd();
    }

    /** FLEET MANAGEMENT: its tab, its rows, the selected phone's strip. */
    javax.swing.JComponent tourFleetTab() {
        return fleetPanel.tourTab();
    }

    javax.swing.JComponent tourFleetRows() {
        fleetPanel.setOpen(true, true);
        return fleetPanel.tourRows();
    }

    javax.swing.JComponent tourFleetStrip() {
        fleetPanel.setOpen(true, true);
        return fleetPanel.tourStrip();
    }

    /** The overwatch alert cards (CONNECT on the alert). */
    javax.swing.JComponent tourAlertCards() {
        return overwatchPanel.tourCards();
    }

    javax.swing.JComponent tourPins() {
        tools.showGroup(MapToolsPanel.Group.DRAW, false);
        return tools.pins;
    }

    /** The PINS step is over: the pins sheet it opened goes with it (the pilot, 2026-11-09). */
    void tourClosePins() {
        if (pinManager != null && pinManager.isDisplayable()) pinManager.dispose();
    }

    /** Tests: whether the pins sheet is open. */
    boolean pinsOpenForTest() {
        return pinManager != null && pinManager.isDisplayable() && pinManager.isVisible();
    }

    javax.swing.JComponent tourDownload() {
        tools.showGroup(MapToolsPanel.Group.DATA, false);
        return tools.download;
    }

    javax.swing.JComponent tourTerrain() {
        return terrainCell;
    }

    javax.swing.JComponent tourCursor() {
        return cursorCell;
    }

    javax.swing.JComponent tourDrone() {
        return droneCell;
    }

    /** The MAP TYPE combo (the map picture). */
    javax.swing.JComponent tourMapType() {
        return pictureCombo;
    }

    /** The coordinate format combo. */
    javax.swing.JComponent tourFormat() {
        return formatCombo;
    }

    /** DOWNLOAD AREA, the menu or a box drawn on the map: the download window for that area, with the map type shown. */
    private void downloadArea(double[] area) {
        if (downloader == null || !downloader.isDisplayable()) {
            downloader = new MapDownloadDialog(this, cache, map.effectiveSource(), map.zoom(), area, map::selectAreaNext, line -> {
                downloadLine.setText(line == null ? "" : line);
                downloadLine.setVisible(line != null && downloader != null && !downloader.isVisible());
            });
        } else {
            downloader.setArea(area, map.effectiveSource(), map.zoom());
        }
        downloader.setVisible(true);
        downloader.toFront();
    }

    TileSource source() {
        return map.source();
    }

    void setSource(TileSource source) {
        map.setSource(source);
        syncCombos();
    }

    void setFormat(Coordinates.Format format) {
        this.format = format;
        syncCombos();
        if (lastCursor != null) cursorValue.setText(Coordinates.format(format, lastCursor[0], lastCursor[1]));
        refreshStats();
    }

    /** Which GPS the pilot chose, for the POSITION FROM figure. */
    void setPreferPhone(boolean preferPhone) {
        this.preferPhone = preferPhone;
        refreshStats();
    }

    private void syncCombos() {
        settingCombos = true;
        int i = 0;
        for (int k = 0; k < SOURCES.length; k++) if (SOURCES[k] == map.source()) i = k;
        pictureCombo.setSelectedIndex(i);
        formatCombo.setSelectedIndex(format.ordinal());
        settingCombos = false;
    }

    private void syncFollow() {
        followButton.setText(map.isFollowing() ? "FOLLOW: ON" : "FOLLOW: OFF");
    }

    private FlightTrack track;

    /** The camera's view on the ground (1.0.39), or null: drawn with the next update. */
    void setCameraView(de.droiddrone.pc.map.CameraFootprint.View view) {
        map.setCameraView(view);
    }

    /** The motion detection's marks (1.0.46): drawn with the next update. */
    void setDetections(java.util.List<de.droiddrone.pc.DetectionMarks.Mark> marks) {
        map.setDetections(marks);
    }

    /** 1.0.71: the heading shown is an older one kept: its arrow fainter. */
    void setHeadingHeld(boolean held) {
        map.setHeadingHeld(held);
    }

    void update(FlightTrack track, FcTelemetry.Gps gps, int headingDeg, boolean fcLost, boolean connected) {
        this.track = track;
        map.update(track, gps, headingDeg, fcLost, connected);
        syncFollow();
        refreshStats();
    }

    private void clearStats() {
        cursorValue.setText("-");
        terrainValue.setText("-");
        droneValue.setText("-");
        altitudeValue.setText("-");
        homeValue.setText("-");
        sourceValue.setText("-");
    }

    private void refreshStats() {
        FlightTrack.Point last = track == null ? null : track.last();
        if (last == null) {
            droneValue.setText("-");
            altitudeValue.setText("-");
            homeValue.setText("-");
            sourceValue.setText("-");
            return;
        }
        droneValue.setText(Coordinates.format(format, last.lat(), last.lon()));
        altitudeValue.setText(last.altM() + " M  /  " + Coordinates.feet(last.altM()));
        FlightTrack.Point h = track.home();
        homeValue.setText(h == null ? "NOT ARMED YET" : MapView.distanceText(Mercator.distanceM(h.lat(), h.lon(), last.lat(), last.lon()))
                + "   BRG " + String.format(Locale.ROOT, "%03d°", Mercator.bearingDeg(h.lat(), h.lon(), last.lat(), last.lon())));
        // short: the cell has room for about 22 characters
        String source = last.phone() ? "DEVICE" + (last.accuracyM() > 0 ? " ±" + last.accuracyM() + " M" : " GPS") : "DRONE GPS";
        if (last.phone() != preferPhone) source += "  (FALLBACK)";
        sourceValue.setText(source);
    }

    // ------------------------------------------------------------------ GO TO, an earlier flight, the CURSOR cell

    /** GO TO: a position pasted in any format the map writes; the map centres there, with a pin if asked. */
    private void goToPosition() {
        javax.swing.JTextField field = new javax.swing.JTextField(28);
        JLabel hint = Theme.label("MGRS (32V NM 97254 42617), UTM (32V 597254 6642617) or 59.9139, 10.7522", Theme.font(Font.PLAIN, 12f), Theme.MUTED);
        JPanel box = new JPanel(new BorderLayout(0, 6));
        box.setOpaque(false);
        box.add(field, BorderLayout.NORTH);
        box.add(hint, BorderLayout.SOUTH);
        Object[] options = {"Go", "Go and pin", "Cancel"};
        String formats = hint.getText(); // said once in front of them, however often a position can't be read (F-026)
        while (true) {
            int answer = Dialogs.option(this, box, "Go to position", javax.swing.JOptionPane.DEFAULT_OPTION,
                    javax.swing.JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
            if (answer != 0 && answer != 1) return;
            double[] ll = Coordinates.parse(field.getText());
            if (ll == null) {
                hint.setText("Unreadable position. " + formats);
                hint.setForeground(Theme.BAD);
                continue;
            }
            map.centreOn(ll[0], ll[1], Math.max(map.zoom(), 15));
            syncFollow();
            if (answer == 1) map.addPinAt(ll[0], ll[1], null);
            return;
        }
    }

    /** "2026-11-02 14:05" from track-20261102-140512.gpx; the file's name when it isn't one of ours. */
    static String trackTitle(String fileName) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("track-(\\d{4})(\\d{2})(\\d{2})-(\\d{2})(\\d{2})\\d{2}(?:-[A-Za-z0-9._]+)*\\.gpx").matcher(fileName);
        return m.matches() ? m.group(1) + "-" + m.group(2) + "-" + m.group(3) + " " + m.group(4) + ":" + m.group(5) : fileName;
    }

    /** PREVIOUS FLIGHTS' ON MAP: that flight on the map, fitted (null: OFF MAP takes it off). */
    void showOldTrackOrClear(java.nio.file.Path file) {
        if (file == null) {
            map.setOldTrack(null, null);
            return;
        }
        showOldTrack(file);
    }

    private void showOldTrack(java.nio.file.Path file) {
        try {
            FlightTrack t = FlightTrack.read(file);
            if (t.isEmpty()) {
                Dialogs.message(this, "No positions in " + file.getFileName() + ".", "Previous flights", javax.swing.JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            map.setOldTrack(t.points(), trackTitle(file.getFileName().toString()));
            // ON MAP asks to see a flight: with FLIGHT TRACKS off the map would fit a line it doesn't draw - on again, lit
            if (!map.tracksShown()) tools.setTracksShown(true, true);
            map.fitOldTrack();
            syncFollow();
        } catch (java.io.IOException e) {
            Dialogs.message(this, "Can't read " + file.getFileName() + ": " + e.getMessage(), "Previous flights", javax.swing.JOptionPane.WARNING_MESSAGE);
        }
    }

    /** The CURSOR cell's right-click: a pin where the mouse last was on the map (it has to leave the map to get here). */
    private javax.swing.JPopupMenu cursorMenu() {
        javax.swing.JPopupMenu menu = TacticalCombo.menu();
        menu.setBackground(Theme.PANEL_2);
        double[] at = lastCursor;
        javax.swing.JMenuItem pin = new javax.swing.JMenuItem(at == null ? "Hover over the map first"
                : "Add pin at " + Coordinates.format(format, at[0], at[1]));
        pin.setEnabled(at != null);
        pin.addActionListener(e -> map.addPinAt(at[0], at[1], null));
        menu.add(pin);
        return menu;
    }

    // ------------------------------------------------------------------ the mouse

    /** Where the mouse last was on the map; stays when it leaves (the CURSOR cell's pin). */
    private double[] lastCursor;

    private void cursorAt(double[] latLon) {
        cursor = latLon;
        if (latLon == null) { // off the map: the last place and its height stay, to be copied (1.0.51)
            if (lastCursor == null) {
                cursorValue.setText("-");
                terrainValue.setText("-");
                terrainLookup.stop();
            }
            return;
        }
        lastCursor = latLon;
        cursorSerial++;
        cursorValue.setText(Coordinates.format(format, latLon[0], latLon[1]));
        terrainLookup.restart();
    }

    private void lookupTerrain() {
        double[] c = cursor != null ? cursor : lastCursor;
        if (c == null) return;
        long serial = cursorSerial;
        elevation.lookup(c[0], c[1], z -> SwingUtilities.invokeLater(() -> {
            if (serial != cursorSerial) return; // the mouse moved on
            terrainValue.setText(z == null ? "?" : String.format(Locale.ROOT, "%.0f M  /  %s", z, Coordinates.feet(z)));
        }));
    }

    // ------------------------------------------------------------------ where the window is

    /**
     * A window's place between runs, as "x,y,width,height[,max]": the un-maximized bounds and whether it was
     * maximized. Minimized is never saved (Windows reports -32000,-32000 then), and bounds off every screen that is
     * still there are not restored. For this window and the main one.
     */
    static final class Bounds {
        private final JFrame frame;
        private Rectangle normal; // the last bounds seen while neither maximized nor minimized

        Bounds(JFrame frame) {
            this.frame = frame;
        }

        /** Puts the frame where it was; false (nothing changed) when there is nothing usable to restore. */
        boolean restore(String saved) {
            if (saved == null || saved.isBlank()) return false;
            try {
                String[] p = saved.split(",");
                Rectangle r = new Rectangle(Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()), Integer.parseInt(p[2].trim()), Integer.parseInt(p[3].trim()));
                boolean max = p.length > 4 && "max".equals(p[4].trim());
                GraphicsDevice[] devices = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
                Rectangle[] screens = new Rectangle[devices.length];
                for (int i = 0; i < devices.length; i++) screens[i] = devices[i].getDefaultConfiguration().getBounds();
                Rectangle fitted = fit(r, screens);
                if (fitted == null) return false;
                frame.setBounds(fitted);
                normal = fitted;
                if (max) frame.setExtendedState(frame.getExtendedState() | JFrame.MAXIMIZED_BOTH);
                return true;
            } catch (RuntimeException e) {
                // not ours to parse
            }
            return false;
        }

        /**
         * Where saved bounds go now: on the first screen still there that holds enough of them (200 x 150), made to fit
         * it and moved fully onto it - the screens may have been arranged otherwise since, and a title bar left above
         * the screen's top can't be dragged back. Null when none holds enough, or the bounds are too small to be ours.
         */
        static Rectangle fit(Rectangle r, Rectangle[] screens) {
            if (r.width < 400 || r.height < 300) return null;
            for (Rectangle screen : screens) {
                Rectangle on = screen.intersection(r);
                if (on.width < 200 || on.height < 150) continue;
                int w = Math.min(r.width, screen.width), h = Math.min(r.height, screen.height);
                int x = Math.max(screen.x, Math.min(r.x, screen.x + screen.width - w));
                int y = Math.max(screen.y, Math.min(r.y, screen.y + screen.height - h));
                return new Rectangle(x, y, w, h);
            }
            return null;
        }

        /** The value to save now, or null when the window's state says nothing worth keeping. */
        String current() {
            if (!frame.isVisible()) return null;
            int state = frame.getExtendedState();
            if ((state & JFrame.ICONIFIED) != 0) return null;
            boolean max = (state & JFrame.MAXIMIZED_BOTH) != 0;
            if (!max) normal = frame.getBounds();
            Rectangle r = normal;
            if (r == null) return null;
            return r.x + "," + r.y + "," + r.width + "," + r.height + (max ? ",max" : "");
        }
    }

    private final Bounds bounds = new Bounds(this);

    private boolean restoreBounds(String saved) {
        return bounds.restore(saved);
    }

    private void saveBounds() {
        String value = bounds.current();
        if (value != null) saver.accept(Map.of(BOUNDS_KEY, value));
    }

    /** True when the window is open on screen: not hidden, not minimized to the taskbar. */
    boolean isShown() {
        return isVisible() && (getExtendedState() & ICONIFIED) == 0;
    }

    /** A key that works anywhere in this window (F3, the map's keys). */
    void bindKey(javax.swing.KeyStroke key, Runnable action) {
        getRootPane().registerKeyboardAction(e -> action.run(), key, javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW);
    }

    /** Every opening fades the window in, like the program's other windows (not only the first). */
    @Override
    public void setVisible(boolean visible) {
        boolean opening = visible && !isVisible();
        super.setVisible(visible);
        if (opening) WindowReveal.fadeIn((javax.swing.JComponent) getContentPane());
    }
    // no getMinimumSize() of its own: ScreenFit.least sets it (it was 1120 x 560 here, wider than a 1366 screen at 125 %)
}
