package de.droiddrone.pc.rover.roads;

/**
 * What the pilot is shown along a path before approving it. New marks are added at the end (the order of the
 * existing ones stays). A stretch mark ({@link #point} false) covers metres of the
 * path; a point mark (gate, barrier, ford at one spot) is counted. A ford may be either: a ford node or a way through
 * water.
 */
public enum Mark {
    /** Ways with car traffic: for the pilot's risk assessment. */
    PUBLIC_ROAD("public road", false),
    /** Tagged private: the owner's leave is the pilot's business. */
    PRIVATE("private", false),
    /** A track or path whose surface the map does not say. */
    UNKNOWN_SURFACE("unknown surface", false),
    /** A straight line from the clicked point to the nearest way (or back): no way under it. */
    OFF_WAY("off-way", false),
    /** Water to drive through. */
    FORD("ford", true),
    /** A gate someone may have to open. */
    GATE("gate", true),
    /** Bollards, a cycle barrier or a barrier of unknown kind: may be too narrow. */
    BARRIER("barrier", true),
    // round 3 (the pilot: "the user should decide whats smart and legal not the program"): used, and marked
    /** A motorway or its link (also a public road). */
    MOTORWAY("motorway", false),
    /** A motor road (motortrafikkvei: motor vehicles only). */
    MOTOR_ROAD("motor road", false),
    /** Closed to everyone by its tags. */
    NO_ACCESS("no access", false),
    /** Driven against its one-way. */
    AGAINST_ONEWAY("against one-way", false),
    /** Being built. */
    CONSTRUCTION("under construction", false),
    /** A demanding mountain or alpine trail, or a route with no track on the ground. */
    HARD_TRAIL("hard trail", false),
    /** A locked gate: someone needs the key. */
    LOCKED_GATE("locked gate", true);

    public final String word;
    public final boolean point;

    Mark(String word, boolean point) {
        this.word = word;
        this.point = point;
    }

    int bit() {
        return 1 << ordinal();
    }

    boolean in(int marks) {
        return (marks & bit()) != 0;
    }
}
