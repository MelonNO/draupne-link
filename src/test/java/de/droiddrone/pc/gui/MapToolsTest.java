package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.MapGraphics;
import de.droiddrone.pc.map.Mercator;
import de.droiddrone.pc.map.TileCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** MAP TOOLS (1.0.35): the ruler, the drawings, the symbols and the export box, driven by mouse events like the pilot's. */
class MapToolsTest {
    private static MapView map(Path dir, MapGraphics g) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        map.setGraphics(g);
        map.setFollow(false);
        map.centreOn(59.91, 10.73, 14);
        return map;
    }

    private static void click(MapView map, int x, int y) {
        click(map, x, y, 1);
    }

    private static void click(MapView map, int x, int y, int count) {
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, x, y, count, false, MouseEvent.BUTTON1));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_RELEASED, 0, 0, x, y, count, false, MouseEvent.BUTTON1));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_CLICKED, 0, 0, x, y, count, false, MouseEvent.BUTTON1));
    }

    private static void rightClick(MapView map, int x, int y) {
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON3_DOWN_MASK, x, y, 1, true, MouseEvent.BUTTON3));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_RELEASED, 0, 0, x, y, 1, true, MouseEvent.BUTTON3));
    }

    private static void drag(MapView map, int x0, int y0, int x1, int y1) {
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, x0, y0, 1, false, MouseEvent.BUTTON1));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_DRAGGED, 0, InputEvent.BUTTON1_DOWN_MASK, x1, y1, 1, false, MouseEvent.NOBUTTON));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_RELEASED, 0, 0, x1, y1, 1, false, MouseEvent.BUTTON1));
    }

    private static int count(BufferedImage img, int rgb) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) if ((img.getRGB(x, y) & 0xffffff) == rgb) n++;
        }
        return n;
    }

    /** F-075: IMPORT said "1 drawings and symbols, 1 pins imported." */
    @Test
    void importSaysWhatItBroughtInTheRightNumber() {
        assertEquals("1 drawing or symbol, 1 pin imported.", MapWindow.importedText(1, 1, 0));
        assertEquals("2 drawings and symbols, 0 pins imported.", MapWindow.importedText(2, 0, 0));
        assertEquals("0 drawings and symbols, 3 pins imported.", MapWindow.importedText(0, 3, 0));
    }

    /** I-015: what IMPORT does not read is said, short, not dropped without a word. */
    @Test
    void importSaysWhatItSkipped() {
        assertEquals("12 drawings and symbols, 0 pins imported. 2 skipped: not read here.", MapWindow.importedText(12, 0, 2));
        assertEquals("0 drawings and symbols, 0 pins imported. 1 skipped: not read here.", MapWindow.importedText(0, 0, 1));
    }

    @Test
    void theRulerMeasuresLegsClosesOnItsFirstPointAndCanBeKept(@TempDir Path dir) {
        MapGraphics g = new MapGraphics(null);
        MapView map = map(dir, g);
        int[] changes = {0};
        map.setOnToolChanged(() -> changes[0]++);
        MapGraphics.Item[] told = {null};
        map.setOnMeasurement(m -> told[0] = m);
        map.setTool(MapView.Tool.RULER);
        assertEquals(MapView.Tool.RULER, map.tool());
        click(map, 100, 100);
        click(map, 200, 100);
        click(map, 200, 200);
        assertNull(map.currentMeasurement(), "still drawing");
        click(map, 103, 98); // back at the first point: the loop closes
        MapGraphics.Item m = map.currentMeasurement();
        assertNotNull(m, "a measurement");
        assertEquals(MapView.Tool.NONE, map.tool(), "the tool ended with it");
        assertTrue(m.closed());
        assertEquals(3, m.points().size());
        assertEquals(3, m.legsM().length, "three legs round");
        double[] a = map.toLatLon(100, 100), b = map.toLatLon(200, 100);
        assertEquals(Mercator.distanceM(a[0], a[1], b[0], b[1]), m.legsM()[0], 0.5, "the first leg as the map measures");
        assertTrue(m.areaM2() > 0, "closed: an area");
        assertSame(m, told[0], "the window was told (the elevation profile)");
        assertTrue(count(map.snapshot(400, 300), 0xe31b23) > 100, "the measurement is drawn");
        assertTrue(g.isEmpty(), "not a graphic until KEEP");
        map.keepMeasurement();
        assertEquals(1, g.list().size());
        assertEquals("Measurement 1", g.list().get(0).name());
        assertTrue(g.list().get(0).closed());
        assertNull(map.currentMeasurement());
        assertTrue(changes[0] >= 3, "tool on, tool off, kept: " + changes[0]);

        // Esc with nothing drawn, then a ruler cancelled by right-clicks
        map.setTool(MapView.Tool.RULER);
        click(map, 50, 50);
        click(map, 90, 50);
        rightClick(map, 0, 0); // the last point back
        rightClick(map, 0, 0); // none left: the tool ends
        assertEquals(MapView.Tool.NONE, map.tool());
        assertNull(map.currentMeasurement());
    }

    /**
     * I-007 (the bench's maptools-draw, maptools-gcs-search, maptools-export-import, 1.0.71): a tool was lit and the
     * map said nothing of what to do next. While a tool is on, a chip on the map says it - its button's tooltip.
     */
    @Test
    void aToolThatIsOnSaysOnTheMapHowItWorks(@TempDir Path dir) {
        MapView map = map(dir, new MapGraphics(null));
        map.setToolHints(java.util.Map.of(MapView.Tool.LINE, "Click points; double-click or Enter ends",
                MapView.Tool.SEARCH, "Drag a box round the area needing reception: green where a ground antenna sees all of it, red none, "
                        + "best spot ringed (30 km). The cross on its label removes it"));
        map.snapshot(400, 300);
        assertNull(map.toolChipText, "no tool: no chip");
        map.setTool(MapView.Tool.LINE);
        map.snapshot(400, 300);
        assertEquals("Click points; double-click or Enter ends", map.toolChipText);
        assertTrue(map.toolChip.x >= 0 && map.toolChip.x + map.toolChip.width <= 400, "inside the map: " + map.toolChip);
        map.setTool(MapView.Tool.SEARCH);
        map.snapshot(400, 300);
        assertTrue(map.toolChipText.startsWith("Drag a box round"), map.toolChipText);
        assertTrue(map.toolChip.width <= 400 && map.toolChip.height > 30, "a long one wraps: " + map.toolChip);
        map.cancelTool();
        map.snapshot(400, 300);
        assertNull(map.toolChipText, "the tool ended: gone");
        assertNull(MapView.toolHint(java.util.Map.of(), MapView.Tool.RULER), "a tool with no words: no chip");
        assertEquals("a b", MapView.toolHint(java.util.Map.of(MapView.Tool.RULER, "<html>a<br>b</html>"), MapView.Tool.RULER));
    }

    /** I-007: CLEAR ALL asks with Cancel as the default, and keeps a dated KML of what it takes away first. */
    @Test
    void clearAllKeepsACopyIMPORTBringsBack(@TempDir Path dir) throws Exception {
        assertEquals("Cancel", MapWindow.CLEAR_OPTIONS[1]);
        Path exports = dir.resolve("Exports");
        Path copy = MapWindow.clearBackupFile(exports, java.time.LocalDateTime.of(2026, 11, 22, 15, 30, 7));
        assertEquals("map-cleared-2026-11-22-153007.kml", copy.getFileName().toString());
        MapGraphics.Item line = MapGraphics.Item.line("Line 1", List.of(new MapGraphics.LatLon(59.9, 10.7), new MapGraphics.LatLon(59.91, 10.72)), 0xe31b23, 3);
        de.droiddrone.pc.map.Pins pins = new de.droiddrone.pc.map.Pins(dir.resolve("pins.txt"));
        pins.add("Alpha", 59.95, 10.75);
        MapWindow.writeClearBackup(copy, List.of(line), pins.list());
        assertTrue(java.nio.file.Files.isRegularFile(copy), "written, its folder made");
        de.droiddrone.pc.map.Kml.Parsed back = de.droiddrone.pc.map.Kml.read(java.nio.file.Files.readString(copy));
        assertEquals(1, back.items().size(), "the line in it");
        assertEquals(1, back.pins().size(), "the pin in it");
    }

    @Test
    void aLineEndsWithADoubleClickAnArrowWithEnterAndBothAreHit(@TempDir Path dir) {
        MapGraphics g = new MapGraphics(null);
        MapView map = map(dir, g);
        map.setDrawStyle(0x3b82f6, 4, false);
        map.setTool(MapView.Tool.LINE);
        click(map, 50, 50);
        click(map, 150, 60);
        click(map, 250, 200);
        click(map, 250, 200, 2); // the double-click's second click: the line ends at its last point
        assertEquals(MapView.Tool.NONE, map.tool());
        assertEquals(1, g.list().size());
        MapGraphics.Item line = g.list().get(0);
        assertEquals(MapGraphics.Kind.LINE, line.kind());
        assertEquals("Line 1", line.name());
        assertEquals(3, line.points().size());
        assertEquals(0x3b82f6, line.colorRgb());
        assertEquals(4, line.widthPx());
        assertSame(line, map.itemAt(100, 55), "a click near its first leg finds it");
        assertNull(map.itemAt(50, 250), "nothing there");

        map.setTool(MapView.Tool.ARROW);
        click(map, 300, 50);
        click(map, 350, 120);
        map.finishTool(); // Enter
        assertEquals(2, g.list().size());
        assertEquals(MapGraphics.Kind.ARROW, g.list().get(1).kind());
        assertEquals("Arrow 1", g.list().get(1).name());
        assertTrue(count(map.snapshot(400, 300), 0x3b82f6) > 100, "both are drawn in the chosen colour");
    }

    @Test
    void aRectangleIsDraggedASymbolIsPlacedAndTheExportBoxHandsOverItsArea(@TempDir Path dir) {
        MapGraphics g = new MapGraphics(null);
        MapView map = map(dir, g);
        map.setDrawStyle(0x2ecc40, 2, true);
        map.setTool(MapView.Tool.AREA);
        drag(map, 100, 100, 200, 180);
        assertEquals(1, g.list().size());
        MapGraphics.Item box = g.list().get(0);
        assertEquals(MapGraphics.Kind.AREA, box.kind());
        assertEquals("Area 1", box.name());
        assertEquals(4, box.points().size());
        assertTrue(box.filled());
        double[] nw = map.toLatLon(100, 100), se = map.toLatLon(200, 180);
        assertEquals(nw[0], box.points().get(0).lat(), 1e-9);
        assertEquals(se[1], box.points().get(2).lon(), 1e-9);
        assertSame(box, map.itemAt(150, 100), "its top edge");

        map.setSymbolStyle(MapGraphics.UnitType.ARMOUR, MapGraphics.Affiliation.HOSTILE, MapGraphics.Echelon.COMPANY);
        map.setTool(MapView.Tool.SYMBOL);
        click(map, 300, 150);
        assertEquals(2, g.list().size());
        MapGraphics.Item symbol = g.list().get(1);
        assertEquals(MapGraphics.Kind.SYMBOL, symbol.kind());
        assertEquals("Armour 1", symbol.name());
        assertEquals(MapGraphics.Affiliation.HOSTILE, symbol.affiliation());
        assertEquals(MapGraphics.Echelon.COMPANY, symbol.echelon());
        assertSame(symbol, map.itemAt(300, 150));
        assertTrue(count(map.snapshot(400, 300), MapGraphics.Affiliation.HOSTILE.fillRgb) > 50, "the hostile frame's fill is painted");

        double[][] got = {null};
        map.setOnExportArea(a -> got[0] = a);
        map.setTool(MapView.Tool.EXPORT_BOX);
        drag(map, 60, 60, 260, 220);
        assertNotNull(got[0]);
        double[] a = map.toLatLon(60, 60), b = map.toLatLon(260, 220);
        assertEquals(b[0], got[0][0], 1e-9, "south");
        assertEquals(a[1], got[0][2], 1e-9, "west");
        assertEquals(MapView.Tool.NONE, map.tool());
        assertEquals(2, g.list().size(), "exporting draws nothing");
        assertEquals(1, g.inside(got[0][0], got[0][1], got[0][2], got[0][3]).size(), "the rectangle has a point in the box; the symbol at x 300 is outside");
    }

    /** A double-click on a point picks it up, the next click drops it there; the eraser takes an item off; PLACE AT puts a symbol at a position. */
    @Test
    void pointsMoveByDoubleClickTheEraserErasesAndPlaceAtPlaces(@TempDir Path dir) {
        MapGraphics g = new MapGraphics(null);
        MapView map = map(dir, g);
        map.setTool(MapView.Tool.LINE);
        click(map, 100, 100);
        click(map, 200, 100);
        map.finishTool();
        MapGraphics.Item line = g.list().get(0);
        click(map, 200, 100, 2); // the second point, picked up
        assertTrue(map.isMoving());
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_MOVED, 0, 0, 220, 160, 0, false, MouseEvent.NOBUTTON));
        click(map, 220, 160); // dropped
        assertFalse(map.isMoving());
        MapGraphics.Item moved = g.list().get(0);
        assertNotSame(line, moved);
        double[] at = map.toLatLon(220, 160);
        assertEquals(at[0], moved.points().get(1).lat(), 1e-9, "the second point is where it was dropped");
        assertEquals(line.points().get(0), moved.points().get(0), "the first point stayed");
        // a right-click while moving puts the point back
        click(map, 100, 100, 2);
        assertTrue(map.isMoving());
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_MOVED, 0, 0, 50, 50, 0, false, MouseEvent.NOBUTTON));
        rightClick(map, 50, 50);
        assertFalse(map.isMoving());
        assertEquals(moved, g.list().get(0), "unchanged");

        map.setSymbolStyle(MapGraphics.UnitType.ISR_ROTOR, MapGraphics.Affiliation.FRIEND, MapGraphics.Echelon.TEAM);
        map.placeAt(59.95, 10.80);
        assertEquals(2, g.list().size());
        MapGraphics.Item symbol = g.list().get(1);
        assertEquals(MapGraphics.Kind.SYMBOL, symbol.kind());
        assertEquals(MapGraphics.UnitType.ISR_ROTOR, symbol.unit());
        assertEquals(59.95, symbol.points().get(0).lat(), 1e-9);
        assertFalse(map.isFollowing(), "the map went there");
        double[] centre = map.toLatLon(200, 150);
        assertEquals(59.95, centre[0], 1e-4, "centred on the symbol");

        map.setTool(MapView.Tool.ERASER);
        click(map, 200, 150); // the symbol is at the centre now
        assertEquals(1, g.list().size(), "the symbol is erased");
        assertEquals(MapView.Tool.ERASER, map.tool(), "the eraser stays until Esc");
        map.cancelTool();
        assertEquals(MapView.Tool.NONE, map.tool());
    }

    @Test
    void symbolsPaintEveryTypeAndAffiliation() {
        BufferedImage img = new BufferedImage(60, 60, BufferedImage.TYPE_INT_RGB);
        for (MapGraphics.Affiliation a : MapGraphics.Affiliation.values()) {
            for (MapGraphics.UnitType t : MapGraphics.UnitType.values()) {
                java.awt.Graphics2D g = img.createGraphics();
                g.setColor(java.awt.Color.BLACK);
                g.fillRect(0, 0, 60, 60);
                UnitSymbol.paint(g, 30, 30, t, a, MapGraphics.Echelon.PLATOON, "X");
                g.dispose();
                assertTrue(count(img, a.fillRgb) > 40, t + " " + a + " shows its frame");
                assertTrue(UnitSymbol.bounds(30, 30, t, a).contains(30, 30));
            }
        }
        assertEquals(List.of(), List.of()); // keeps the import used when the lists above change
    }

    @Test
    void theRadioHorizonsMastIsPlacedMovedAndGoesWithTheTool(@TempDir Path dir) {
        MapView map = map(dir, new MapGraphics(null));
        java.util.List<MapGraphics.LatLon> told = new java.util.ArrayList<>();
        map.setOnHorizonMast(told::add);
        map.setTool(MapView.Tool.HORIZON);
        click(map, 200, 150);
        assertEquals(1, told.size());
        double[] centre = map.toLatLon(200, 150);
        assertEquals(centre[0], told.get(0).lat(), 1e-9);
        assertEquals(MapView.Tool.HORIZON, map.tool(), "the tool stays: a new click moves the mast");
        click(map, 100, 100);
        assertEquals(2, told.size(), "one mast at a time: moved");
        // what it reaches, painted green round the mast
        MapGraphics.LatLon mast = told.get(1);
        de.droiddrone.pc.map.RadioHorizon.Result r = de.droiddrone.pc.map.RadioHorizon.compute(mast.lat(), mast.lon(),
                new de.droiddrone.pc.map.RadioHorizon.Settings(10, 120, 15, 2400), (lat, lon) -> 0, (lat, lon) -> de.droiddrone.pc.map.RadioHorizon.OPEN);
        BufferedImage before = map.snapshot(400, 300);
        map.setHorizon(r, "RADIO HORIZON  up to 30.0 km");
        assertSame(r, map.horizon());
        BufferedImage after = map.snapshot(400, 300);
        assertNotEquals(before.getRGB(300, 250), after.getRGB(300, 250), "the ground round the mast is tinted");
        map.cancelTool(); // Esc ends the tool: the result stays
        assertNotNull(map.horizonMast(), "it stays when the tool ends");
        assertSame(r, map.horizon());
        assertNotNull(told.get(told.size() - 1));
        map.paint(new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB).createGraphics()); // where its cross is
        java.awt.Rectangle cross = map.horizonCross();
        assertNotNull(cross, "a cross on its label");
        // TOOLS put away: hidden, not gone, and its cross takes no click
        map.setToolOverlaysShown(false);
        map.paint(new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB).createGraphics());
        assertNull(map.horizonCross(), "hidden with TOOLS");
        click(map, cross.x + cross.width / 2, cross.y + cross.height / 2);
        assertNotNull(map.horizonMast(), "hidden is not crossed out");
        map.setToolOverlaysShown(true);
        map.paint(new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB).createGraphics());
        assertEquals(cross, map.horizonCross(), "TOOLS out again: back where it was");
        click(map, cross.x + cross.width / 2, cross.y + cross.height / 2);
        assertNull(map.horizonMast(), "crossed out: gone");
        assertNull(map.horizon());
        assertNull(told.get(told.size() - 1), "the window is told it went (the loading stops)");
        assertEquals(MapView.Tool.NONE, map.tool(), "the click on the cross did nothing else");
    }

    @Test
    void theToolsFoldOutInThreeGroups(@TempDir Path dir) {
        MapView map = map(dir, new MapGraphics(null));
        MapToolsPanel tools = new MapToolsPanel(map);
        assertFalse(tools.isOpen());
        assertNull(tools.group());
        tools.showGroup(MapToolsPanel.Group.TOOLS, false);
        assertTrue(tools.isOpen(), "a group brings MAP TOOLS out with it");
        assertEquals(MapToolsPanel.Group.TOOLS, tools.group());
        assertTrue(inView(tools.horizon, tools), "RADIO HORIZON is in TOOLS");
        assertTrue(tools.toolsShown(), "TOOLS out: the radio horizon and the search show");
        assertFalse(inView(tools.pins, tools), "PINS is not in TOOLS");
        assertTrue(tools.getPreferredSize().width >= MapToolsPanel.STRIP_WIDTH + MapToolsPanel.BODY_WIDTH, "the strip and the list are out");
        tools.showGroup(MapToolsPanel.Group.DATA, false);
        assertTrue(inView(tools.export, tools), "DATA's list in view");
        assertFalse(inView(tools.horizon, tools), "TOOLS' list put away");
        tools.showGroup(null, false);
        assertTrue(tools.isOpen(), "folding the list leaves the strip");
        int stripOnly = tools.getPreferredSize().width;
        assertTrue(stripOnly < MapToolsPanel.STRIP_WIDTH + 40, "only the strip beside the tab: " + stripOnly);
        tools.showGroup(MapToolsPanel.Group.DRAW, false);
        assertTrue(inView(tools.pins, tools), "PINS is in DRAW (the pilot)");
        assertFalse(tools.toolsShown(), "another list out: the tools' overlays hide");
        int[] told = {0};
        tools.onGroupChanged(() -> told[0]++);
        tools.setOpen(false, false);
        assertEquals(1, told[0], "MAP TOOLS in: told");
        assertNull(tools.group(), "MAP TOOLS in: the list folds with it");
        assertEquals(26, tools.getPreferredSize().width, "only the MAP TOOLS tab");
        // the radio horizon's heights
        tools.mastM.setValue(12);
        tools.aircraftM.setValue(80);
        tools.treeM.setValue(0);
        tools.frequencyMHz.setValue(800);
        assertEquals(new de.droiddrone.pc.map.RadioHorizon.Settings(12, 80, 0, 800), tools.horizonSettings());
    }

    @Test
    void theGcsSearchBoxIsDrawnReplacedAndGoesWithTheTool(@TempDir Path dir) {
        MapView map = map(dir, new MapGraphics(null));
        java.util.List<double[]> told = new java.util.ArrayList<>();
        map.setOnSearchArea(told::add);
        map.setTool(MapView.Tool.SEARCH);
        drag(map, 150, 100, 250, 200);
        assertEquals(1, told.size());
        double[] a = told.get(0), nw = map.toLatLon(150, 100), se = map.toLatLon(250, 200);
        assertEquals(se[0], a[0], 1e-9);
        assertEquals(nw[0], a[1], 1e-9);
        assertEquals(nw[1], a[2], 1e-9);
        assertEquals(se[1], a[3], 1e-9);
        assertEquals(MapView.Tool.SEARCH, map.tool(), "the tool stays: a new box replaces the area");
        drag(map, 100, 100, 104, 103); // too small: nothing
        assertEquals(1, told.size());
        // the heat map, painted
        de.droiddrone.pc.map.RadioHorizon.Search r = de.droiddrone.pc.map.RadioHorizon.search(a[0], a[1], a[2], a[3],
                new de.droiddrone.pc.map.RadioHorizon.Settings(10, 120, 0, 2400), (lat, lon) -> 0, (lat, lon) -> de.droiddrone.pc.map.RadioHorizon.OPEN, null, null);
        BufferedImage before = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        map.paint(before.createGraphics());
        map.setSearch(r, "GCS SEARCH  best 100 %");
        BufferedImage after = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        map.paint(after.createGraphics());
        assertNotEquals(before.getRGB(30, 280), after.getRGB(30, 280), "the heat map tints the map");
        map.cancelTool();
        assertNotNull(map.searchArea(), "it stays when the tool ends");
        map.paint(new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB).createGraphics());
        java.awt.Rectangle cross = map.searchCross();
        assertNotNull(cross);
        int areas = told.size();
        click(map, cross.x + cross.width / 2, cross.y + cross.height / 2);
        assertNull(map.searchArea(), "crossed out: gone");
        assertNull(map.search());
        assertEquals(areas + 1, told.size());
        assertNull(told.get(told.size() - 1), "the window is told it went");
    }

    /**
     * I-009 (the bench's maptools-lines, 1.0.71): two buttons said KEY... - which key was which only the tooltip told.
     * AIRSPACE KEY... and CELL KEY..., each on a row of its own, as wide as its words need.
     */
    @Test
    void theTwoKeysSayWhoseKeyAndFitTheirRows(@TempDir Path dir) {
        Theme.install();
        MapToolsPanel tools = new MapToolsPanel(map(dir, new MapGraphics(null)));
        assertEquals("AIRSPACE KEY...", tools.airspaceKey.getText());
        assertEquals("CELL KEY...", tools.coverageKey.getText());
        assertTrue(tools.airspaceKey.getPreferredSize().width <= MapToolsPanel.BODY_WIDTH - 20, "the airspace row's width: " + tools.airspaceKey.getPreferredSize());
        assertTrue(tools.coverageKey.getPreferredSize().width <= MapToolsPanel.BODY_WIDTH - 20 - 8, "the coverage fields' width: " + tools.coverageKey.getPreferredSize());
        assertEquals(tools.airspaceKey.getParent(), tools.notamPaste.getParent());
        assertTrue(tools.notamPaste.getParent().getLayout() instanceof java.awt.GridLayout l && l.getColumns() == 1, "a row each");
        assertTrue(tools.coverageKey.getParent().getLayout() instanceof java.awt.GridLayout k && k.getColumns() == 1, "a row each");
    }

    @Test
    void theFieldsSlideOutUnderTheButtonPressed(@TempDir Path dir) {
        MapView map = map(dir, new MapGraphics(null));
        MapToolsPanel tools = new MapToolsPanel(map);
        map.setOnToolChanged(tools::syncTools);
        assertEquals(0, tools.horizonFields.getPreferredSize().height, "folded in at first");
        map.setTool(MapView.Tool.HORIZON);
        assertTrue(tools.horizonFields.isOpen());
        assertFalse(tools.searchFields.isOpen());
        tools.horizonFields.finish();
        int open = tools.horizonFields.getPreferredSize().height;
        assertTrue(open > 80, "four fields and the status line: " + open);
        map.setTool(MapView.Tool.SEARCH);
        assertFalse(tools.horizonFields.isOpen(), "the other tool's fields go back in");
        assertTrue(tools.searchFields.isOpen());
        tools.horizonFields.finish();
        tools.searchFields.finish();
        assertEquals(0, tools.horizonFields.getPreferredSize().height);
        assertEquals(open, tools.searchFields.getPreferredSize().height, 2);
        map.cancelTool();
        assertFalse(tools.searchFields.isOpen());
    }

    /** The component is in the panel's tree: in the strip, or in the one list in view (the others are out of it). */
    /**
     * The test bench's F-028: on legs short on the screen the ruler's figures lay on each other and under the total
     * ("362.93 KM 333° KM 211°"). A leg's figure that would lie on the total or on another is left out; with room
     * for all, all are there.
     */
    @Test
    void theRulersFiguresNeverLieOnEachOther(@TempDir Path dir) {
        MapGraphics g = new MapGraphics(null);
        MapView map = map(dir, g);
        map.setSize(900, 700);
        // a small triangle: its legs about 90 px, each figure about as wide
        map.setTool(MapView.Tool.RULER);
        click(map, 200, 200);
        click(map, 290, 200);
        click(map, 245, 280);
        click(map, 202, 201);
        assertNotNull(map.currentMeasurement());
        map.snapshot(900, 700);
        java.util.List<java.awt.Rectangle> small = MapGraphicsLayer.lastLabels;
        assertFalse(small.isEmpty(), "the total is always there");
        for (int i = 0; i < small.size(); i++) {
            for (int j = i + 1; j < small.size(); j++) assertFalse(small.get(i).intersects(small.get(j)), "figures on each other: " + small.get(i) + " and " + small.get(j));
        }
        assertTrue(small.size() < 4, "on a triangle that small not every leg's figure has room: " + small.size() + " boxes");
        map.clearMeasurement();

        // a big one: the total and all three legs' figures, apart
        map.setTool(MapView.Tool.RULER);
        click(map, 150, 150);
        click(map, 750, 150);
        click(map, 450, 600);
        click(map, 152, 151);
        map.snapshot(900, 700);
        java.util.List<java.awt.Rectangle> big = MapGraphicsLayer.lastLabels;
        assertEquals(4, big.size(), "the total and three legs: " + big);
        for (int i = 0; i < big.size(); i++) {
            for (int j = i + 1; j < big.size(); j++) assertFalse(big.get(i).intersects(big.get(j)), "figures on each other: " + big.get(i) + " and " + big.get(j));
        }
    }

    /** F-022: GCS SEARCH's box is too big when its corners are farther from its centre than a mast reaches (30 km). */
    @Test
    void aGcsSearchBoxNoMastCanCoverIsToldApart() {
        // 2 km x 2 km round Lillehammer; then 400 km x 400 km of southern Norway
        assertFalse(MapWindow.searchAreaTooBig(de.droiddrone.pc.map.RadioHorizon.searchRadiusM(61.10, 61.12, 10.45, 10.49)));
        assertFalse(MapWindow.searchAreaTooBig(de.droiddrone.pc.map.RadioHorizon.searchRadiusM(61.0, 61.3, 10.2, 10.8)), "30 km across still is searched");
        assertTrue(MapWindow.searchAreaTooBig(de.droiddrone.pc.map.RadioHorizon.searchRadiusM(59.0, 62.6, 7.0, 14.0)));
        assertTrue(MapWindow.searchAreaTooBig(de.droiddrone.pc.map.RadioHorizon.searchRadiusM(60.8, 61.5, 10.0, 11.3)), "70 km across: no mast sees all of it");
    }

    /**
     * 2026-11-25, the pilot: "add a button to toggle flight tracks should be found under draw". FLIGHT TRACKS is in
     * DRAW, lit while the map shows the flight lines; a press turns them off (the window told, to keep it), another on.
     */
    @Test
    void flightTracksIsInDrawAndTurnsTheMapsLinesOffAndOn(@TempDir Path dir) {
        Theme.install();
        MapView map = map(dir, new MapGraphics(null));
        MapToolsPanel tools = new MapToolsPanel(map);
        tools.showGroup(MapToolsPanel.Group.TOOLS, false);
        assertFalse(inView(tools.flightTracks, tools), "not in TOOLS");
        tools.showGroup(MapToolsPanel.Group.DRAW, false);
        assertTrue(inView(tools.flightTracks, tools), "in DRAW");
        assertEquals("FLIGHT TRACKS", tools.flightTracks.getText());
        assertNotNull(tools.flightTracks.getToolTipText());
        java.awt.Insets in = tools.flightTracks.getInsets();
        int words = tools.flightTracks.getFontMetrics(tools.flightTracks.getFont()).stringWidth(tools.flightTracks.getText());
        assertTrue(words + in.left + in.right <= MapToolsPanel.BODY_WIDTH - 20, "fits its row: " + (words + in.left + in.right));
        assertTrue(map.tracksShown(), "on at first, as before");
        assertEquals(Theme.ACCENT, tools.flightTracks.getBackground(), "lit: shown");

        List<Boolean> told = new java.util.ArrayList<>();
        tools.onTracksShown(told::add);
        tools.flightTracks.doClick();
        assertFalse(map.tracksShown(), "pressed: the map's flight lines off");
        assertEquals(Theme.BG, tools.flightTracks.getBackground(), "not lit");
        assertEquals(List.of(false), told, "the window is told, to keep it");
        tools.flightTracks.doClick();
        assertTrue(map.tracksShown(), "pressed again: on");
        assertEquals(Theme.ACCENT, tools.flightTracks.getBackground());
        assertEquals(List.of(false, true), told);

        tools.setTracksShown(false, false); // as the settings file has it, when the window opens
        assertFalse(map.tracksShown());
        assertEquals(Theme.BG, tools.flightTracks.getBackground());
        assertEquals(2, told.size(), "read, not changed: nothing to keep");
        assertTrue(MapWindow.tracksShown(null), "never set: on");
        assertTrue(MapWindow.tracksShown("true"));
        assertFalse(MapWindow.tracksShown("false"));
        assertFalse(MapWindow.tracksShown(" FALSE "));
    }

    /**
     * FLIGHT TRACKS in the map window: a press is kept in the settings file and the main window's map follows;
     * PREVIOUS FLIGHTS' ON MAP, asked for while it is off, turns it on again (the flight it fits to is drawn).
     */
    /** Q-42 (2026-11-25, the suggestion): EXPORT follows FLIGHT TRACKS - off, no track in the PNG and KML. */
    @Test
    void theExportHasTheTrackOnlyWhileFlightTracksShow() {
        de.droiddrone.pc.map.FlightTrack t = new de.droiddrone.pc.map.FlightTrack(null);
        long now = System.currentTimeMillis();
        t.sample(new de.droiddrone.pc.FcTelemetry.Gps(2, 14, 40.0, 80, -1, 0, 59.9139, 10.7522, -1, 45, 0.8, now - 1000), true);
        t.sample(new de.droiddrone.pc.FcTelemetry.Gps(2, 14, 40.0, 80, -1, 0, 59.9149, 10.7542, -1, 45, 0.8, now), true);
        assertEquals(t.points().size(), MapWindow.exportedTrack(t, true).size());
        assertTrue(MapWindow.exportedTrack(t, false).isEmpty());
        assertTrue(MapWindow.exportedTrack(null, true).isEmpty());
    }

    @Test
    void flightTracksIsKeptAndOnMapTurnsItOnAgain(@TempDir Path dir) throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(Theme::install);
        List<java.util.Map<String, String>> saved = new java.util.concurrent.CopyOnWriteArrayList<>();
        List<Boolean> mini = new java.util.concurrent.CopyOnWriteArrayList<>();
        MapWindow[] w = new MapWindow[1];
        javax.swing.JFrame owner = new javax.swing.JFrame(); // never shown
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                w[0] = new MapWindow(owner, new TileCache(dir.resolve("tiles"), "test", false), new de.droiddrone.pc.map.Elevation("test", false),
                        new de.droiddrone.pc.map.Pins(dir.resolve("pins.txt")), new MapGraphics(dir.resolve("graphics.kml")),
                        de.droiddrone.pc.map.TileSource.KARTVERKET_TOPO, de.droiddrone.pc.map.Coordinates.Format.MGRS, null,
                        saved::add, s -> { }, f -> { }, () -> { });
                w[0].setOnTracksShown(mini::add);
            });
            java.lang.reflect.Field f = MapWindow.class.getDeclaredField("tools");
            f.setAccessible(true);
            MapToolsPanel tools = (MapToolsPanel) f.get(w[0]);
            assertTrue(w[0].map().tracksShown(), "no setting (no main window): on");
            javax.swing.SwingUtilities.invokeAndWait(() -> tools.flightTracks.doClick());
            assertFalse(w[0].map().tracksShown());
            assertTrue(saved.contains(java.util.Map.of(MapWindow.TRACKS_KEY, "false")), "kept: " + saved);
            assertEquals(List.of(false), mini, "the main window's map follows");

            Path gpx = de.droiddrone.pc.flights.FlightFiles.gpx(dir, "2026-11-01T10:00:00", 5,
                    i -> new de.droiddrone.pc.flights.FlightFiles.Pt(59.91 + i * 0.0005, 10.73, 100, true));
            javax.swing.SwingUtilities.invokeAndWait(() -> w[0].showOldTrackOrClear(gpx));
            assertTrue(w[0].map().hasOldTrack());
            assertTrue(w[0].map().tracksShown(), "ON MAP: the flight asked for is drawn");
            assertEquals(Theme.ACCENT, tools.flightTracks.getBackground(), "and the button lit");
            List<String> kept = saved.stream().filter(m -> m.containsKey(MapWindow.TRACKS_KEY)).map(m -> m.get(MapWindow.TRACKS_KEY)).toList();
            assertEquals(List.of("false", "true"), kept, "kept on again");
            assertEquals(List.of(false, true), mini);
        } finally {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                if (w[0] != null) w[0].dispose();
                owner.dispose();
            });
        }
    }

    /**
     * 2026-11-26 (the pilot: "Include a new flight trace that follows as a flight path that slowly disappears"): FLIGHT
     * PATHS sits in DRAW right under FLIGHT TRACKS, lit while the map draws the fading lines; a press turns them off -
     * kept in the settings file under a key of its own, the main window's map following - and FLIGHT TRACKS stays as it is.
     */
    @Test
    void flightPathsSitsUnderFlightTracksAndIsKeptOnItsOwn(@TempDir Path dir) throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(Theme::install);
        List<java.util.Map<String, String>> saved = new java.util.concurrent.CopyOnWriteArrayList<>();
        List<Boolean> mini = new java.util.concurrent.CopyOnWriteArrayList<>(), miniTracks = new java.util.concurrent.CopyOnWriteArrayList<>();
        MapWindow[] w = new MapWindow[1];
        javax.swing.JFrame owner = new javax.swing.JFrame(); // never shown
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                w[0] = new MapWindow(owner, new TileCache(dir.resolve("tiles"), "test", false), new de.droiddrone.pc.map.Elevation("test", false),
                        new de.droiddrone.pc.map.Pins(dir.resolve("pins.txt")), new MapGraphics(dir.resolve("graphics.kml")),
                        de.droiddrone.pc.map.TileSource.KARTVERKET_TOPO, de.droiddrone.pc.map.Coordinates.Format.MGRS, null,
                        saved::add, s -> { }, f -> { }, () -> { });
                w[0].setOnPathsShown(mini::add);
                w[0].setOnTracksShown(miniTracks::add);
            });
            java.lang.reflect.Field f = MapWindow.class.getDeclaredField("tools");
            f.setAccessible(true);
            MapToolsPanel tools = (MapToolsPanel) f.get(w[0]);
            javax.swing.SwingUtilities.invokeAndWait(() -> tools.showGroup(MapToolsPanel.Group.DRAW, false));
            assertTrue(inView(tools.flightPaths, tools), "in DRAW");
            assertEquals("FLIGHT PATHS", tools.flightPaths.getText());
            assertNotNull(tools.flightPaths.getToolTipText());
            java.awt.Container body = tools.flightTracks.getParent();
            assertSame(body, tools.flightPaths.getParent());
            assertEquals(java.util.Arrays.asList(body.getComponents()).indexOf(tools.flightTracks) + 2,
                    java.util.Arrays.asList(body.getComponents()).indexOf(tools.flightPaths), "the row under FLIGHT TRACKS (a gap between)");
            java.awt.Insets in = tools.flightPaths.getInsets();
            int words = tools.flightPaths.getFontMetrics(tools.flightPaths.getFont()).stringWidth(tools.flightPaths.getText());
            assertTrue(words + in.left + in.right <= MapToolsPanel.BODY_WIDTH - 20, "fits its row: " + (words + in.left + in.right));
            assertTrue(w[0].map().pathsShown(), "no setting: on");
            assertEquals(Theme.ACCENT, tools.flightPaths.getBackground(), "lit: shown");

            javax.swing.SwingUtilities.invokeAndWait(() -> tools.flightPaths.doClick());
            assertFalse(w[0].map().pathsShown(), "pressed: off");
            assertEquals(Theme.BG, tools.flightPaths.getBackground(), "not lit");
            assertTrue(saved.contains(java.util.Map.of(MapWindow.PATHS_KEY, "false")), "kept: " + saved);
            assertEquals(List.of(false), mini, "the main window's map follows");
            assertTrue(w[0].map().tracksShown(), "FLIGHT TRACKS as it was");
            assertTrue(miniTracks.isEmpty());
            assertTrue(saved.stream().noneMatch(m -> m.containsKey(MapWindow.TRACKS_KEY)), "nothing kept for it: " + saved);

            javax.swing.SwingUtilities.invokeAndWait(() -> tools.flightPaths.doClick());
            assertTrue(w[0].map().pathsShown(), "pressed again: on");
            assertEquals(Theme.ACCENT, tools.flightPaths.getBackground());
            List<String> kept = saved.stream().filter(m -> m.containsKey(MapWindow.PATHS_KEY)).map(m -> m.get(MapWindow.PATHS_KEY)).toList();
            assertEquals(List.of("false", "true"), kept);
            assertEquals(List.of(false, true), mini);

            javax.swing.SwingUtilities.invokeAndWait(() -> tools.setPathsShown(false, false)); // as the settings file has it
            assertFalse(w[0].map().pathsShown());
            assertEquals(Theme.BG, tools.flightPaths.getBackground());
            assertEquals(2, mini.size(), "read, not changed: nothing to keep");
            assertEquals("map.paths", MapWindow.PATHS_KEY);
            assertTrue(MapWindow.pathsShown(null), "never set: on");
            assertTrue(MapWindow.pathsShown("true"));
            assertFalse(MapWindow.pathsShown(" FALSE "));
        } finally {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                if (w[0] != null) w[0].dispose();
                owner.dispose();
            });
        }
    }

    private static boolean inView(java.awt.Component c, java.awt.Container root) {
        for (java.awt.Container p = c.getParent(); p != null; p = p.getParent()) if (p == root) return true;
        return false;
    }
}
