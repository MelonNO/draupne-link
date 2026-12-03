package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverBattery;

import javax.swing.ButtonGroup;
import javax.swing.JMenu;
import javax.swing.JRadioButtonMenuItem;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Round 7 (the pilot: "make the battery cell count be a adjustable value"): ROVER > WARNINGS > "Battery cells: 4S" - the
 * rover's own count, 1S - 14S, kept per rover by its name in this PC's settings like its warnings (RoverBattery). The
 * OSD's volts per cell and battery %, and the LOW / CRITICAL warnings, use it from the next frame on. Window thread.
 */
final class RoverBatteryMenu {
    private RoverBatteryMenu() {
    }

    /**
     * Round 9: the row in the ROVER tab's WARNINGS page, in the other tabs' style - the count between - and +, 1S - 14S,
     * each step kept at once by the same call as before ({@link RoverBattery#setting}).
     */
    static MenuRows.StepRow row(String rover, Function<String, String> get, Consumer<Map<String, String>> save) {
        int[] shown = {RoverBattery.cells(get, rover)};
        MenuRows.StepRow[] row = {null};
        row[0] = new MenuRows.StepRow("Battery cells", "Volts per cell, battery %, warnings", shown[0] + "S", "14S", new int[]{-1, 1}, dir -> {
            int now = RoverBattery.cells(get, rover), next = Math.max(RoverBattery.MIN_CELLS, Math.min(RoverBattery.MAX_CELLS, now + dir));
            if (next != now) save.accept(RoverBattery.setting(rover, next));
            row[0].value(RoverBattery.cells(get, rover) + "S");
        });
        row[0].setToolTipText("The cells in this rover's pack: volts per cell, battery % and the battery warnings use it");
        return row[0];
    }

    /** The row for this rover (never null: the WARNINGS section asks it only with a rover). */
    static JMenu cells(String rover, Function<String, String> get, Consumer<Map<String, String>> save) {
        int now = RoverBattery.cells(get, rover);
        JMenu m = RoverMenu.section("Battery cells: " + now + "S");
        m.setToolTipText("The cells in this rover's pack: volts per cell, battery % and the battery warnings use it");
        ButtonGroup g = new ButtonGroup();
        for (int n = RoverBattery.MIN_CELLS; n <= RoverBattery.MAX_CELLS; n++) {
            int cells = n;
            JRadioButtonMenuItem i = RoverMenu.style(new JRadioButtonMenuItem(n + "S" + (n == RoverBattery.DEFAULT_CELLS ? " (default)" : ""), n == now));
            i.addActionListener(e -> save.accept(RoverBattery.setting(rover, cells)));
            g.add(i);
            m.add(i);
        }
        return m;
    }
}
