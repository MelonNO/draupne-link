package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverWire;

import java.util.function.BiConsumer;

/** The PARKED row from other packages' tests: its buttons pressed and read (Swing thread). */
public final class RoverParkBarProbe {
    private final RoverParkBar bar;

    public RoverParkBarProbe(BiConsumer<Integer, Integer> set) {
        bar = new RoverParkBar(set);
    }

    public void show(RoverWire.State s) { bar.show(s); }
    public boolean holdEnabled() { return bar.hold.isEnabled(); }
    public boolean sweepEnabled() { return bar.sweep.isEnabled(); }
    public void pressHold() { bar.hold.doClick(0); }
    public void pressSweep() { bar.sweep.doClick(0); }
    public void pressSave() { bar.save.doClick(0); }
    public void pressClear() { bar.clear.doClick(0); }
    public String text() { return bar.state.getText(); }
}
