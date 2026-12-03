package de.droiddrone.pc.rover.setup;

/** Rover round 8: a Pi step that failed, with the one plain line for the page - what failed and what the pilot does. */
public final class PiFailure extends Exception {
    public PiFailure(String line) {
        super(line);
    }

    public String line() {
        return getMessage();
    }
}
