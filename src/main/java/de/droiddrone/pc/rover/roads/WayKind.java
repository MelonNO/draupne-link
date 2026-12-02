package de.droiddrone.pc.rover.roads;

/**
 * The four kinds of way a rover may use - the pilot allowed all four (2026-12-01): forest and tractor tracks, paths and
 * trails, small roads (private, service and minor local roads), public roads with traffic ("the operator is assumed to
 * do a risk assessment"). Steps are never used.
 */
public enum WayKind {
    PUBLIC_ROAD("Public road"), SMALL_ROAD("Small road"), TRACK("Track"), PATH("Path");

    public final String word;

    WayKind(String word) {
        this.word = word;
    }
}
