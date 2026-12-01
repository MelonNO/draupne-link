package de.droiddrone.pc.gui;

import de.droiddrone.pc.air.AirParams;
import de.droiddrone.pc.air.GroupDesign;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.*;

/** Fleet PRD FL-9, 2026-11-25 WEDGE (Q-51, Q-56, Q-58, Q-60): the designer's wedge numbers. */
class GroupDesignPanelTest {
    @Test
    void theWedgesStepsThePointsHeightAndHowManyFit() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            AirParams d = AirParams.defaults();
            GroupDesignPanel p = new GroupDesignPanel(d);
            assertEquals((int) Math.round(d.backM()), p.back.getValue(), "the back step from the settings");
            assertEquals(Math.round(d.floorM() + d.layerM()) + " m", p.point.getText(), "the point one step over the floor (Q-51)");
            fitsAsTheDesignerCounts(p);

            p.back.setValue(12);
            assertEquals(12, p.params().backM(), "the back step goes into the settings");
            p.cell.setValue(11);
            assertEquals(12, p.params().backM(), "and stays when another number changes");
            assertEquals(11, p.params().cellM());
            assertEquals(d.vertM(), p.params().vertM(), "the vertical protection is not the designer's (Q-57)");

            p.floor.setValue(60);
            assertEquals(Math.round(60 + d.layerM()) + " m", p.point.getText());
            fitsAsTheDesignerCounts(p);
            p.ceiling.setValue(70);
            fitsAsTheDesignerCounts(p);
            p.ceiling.setValue(500);
            fitsAsTheDesignerCounts(p);

            p.setValues(d);
            assertEquals((int) Math.round(d.backM()), p.back.getValue(), "set back to the group's");
            p.setEditable(false);
            assertFalse(p.back.isEnabled());
        });
    }

    /** FIT UNDER CEILING says the most followers whose top stays under the ceiling, as GroupDesign counts it (AC-13). */
    private static void fitsAsTheDesignerCounts(GroupDesignPanel p) {
        AirParams a = p.params();
        int n = GroupDesignPanel.fit(a);
        double ceiling = GroupDesign.ceiling(a);
        if (n > 0) assertTrue(GroupDesign.topM(a, n, 0) <= ceiling, n + " fit");
        if (n < GroupDesignPanel.FIT_MAX) assertTrue(GroupDesign.topM(a, n + 1, 0) > ceiling, (n + 1) + " don't");
        String said = p.fits.getText();
        assertEquals(n == 0 ? "None" : n >= GroupDesignPanel.FIT_MAX ? GroupDesignPanel.FIT_MAX + " or more" : n + " followers", said);
    }
}
