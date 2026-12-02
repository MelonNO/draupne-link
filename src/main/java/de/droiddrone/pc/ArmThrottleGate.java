package de.droiddrone.pc;

/**
 * Betaflight's arming rule for an ArduPilot drone (2026-11-24, the pilot: "it should only arm if throttle is at the
 * bottom"): the radio's ARM switch reaches the drone only when it is turned on with the throttle at the bottom. Turned
 * on with the throttle up, it goes out as OFF until the switch is turned off again - as Betaflight does, so a drone
 * never arms with the stick up and the pilot sees why (ArduPilot itself lets it arm in LOITER with the stick at centre).
 * <p>
 * Never in the way of a drone that may fly: a hold starts only while the flight controller has said DISARMED (fresh),
 * and ends the moment it says ARMED. Turning ARM off always goes through. Pure: one frame at a time, on the stick
 * thread.
 * <p>
 * 2026-12-01 F-247: ARM turned on while the flight controller's state is unknown goes out OFF - as it went out before
 * the flip, so nothing changes at the drone - until it says: ARMED lets it through, the first fresh DISARMED judges it
 * as above. Not for a drone that counts as flying without its own word (a group's new lead).
 * <p>
 * Rover work (2026-12-01): on a ground vehicle "throttle at the bottom" is FULL REVERSE. Its rule is the centre: ARM
 * reaches it only when turned on with the steering centred and the throttle at rest (round 4: RoverRules.centred and
 * RoverRules.throttleAtRest; the frame's
 * roll and throttle, {@link ArduVehicle#STEERING_INDEX}). Everything else - PREARM, on from the start, the FC's word -
 * as for a copter.
 */
public final class ArmThrottleGate {
    /** Above this the ARM channel counts as on (ArduPilot's switch is low below 1200 us; the middle arms too). */
    static final int ON_ABOVE_US = 1200;
    /** What the held switch goes out as: low, OFF. */
    static final short OFF_US = 1000;

    /** Why ARM is held: the throttle was up, PREARM was off, or the switch was on from the start (S5). */
    private enum Why { THROTTLE, PREARM, SWITCH }

    private final int armIndex, prearmIndex;
    /** S7: the radio's mapping carries PREARM's channel (true), doesn't (false), or can't tell (null: seen on once). */
    private final Boolean prearmCarried;
    private boolean wasOn, held;
    private Why why;
    /** S5: the ARM switch has been seen off in this session; the FC has said ARMED in it. */
    private boolean seenOff, armedSeen;
    /**
     * 2026-12-01 F-247 (the SITL lab: ARM turned on while the FC's state was unknown went through unjudged, and armed it):
     * ARM turned on while the FC was neither fresh DISARMED nor fresh ARMED - not judged yet. It goes out OFF, as it did
     * before the flip, until the FC's word: ARMED lets it through, the first fresh DISARMED judges it as any ARM. And
     * whether the throttle was up or PREARM off at any frame since the flip.
     */
    private boolean pending, pendingThrottleUp, pendingNoPrearm;

    /** @param armIndex the ARM channel in the frame (0-3 sticks, 4 = AUX1 ...); below 4: no gate */
    public ArmThrottleGate(int armIndex) {
        this(armIndex, -1);
    }

    /**
     * @param prearmIndex the radio's PREARM switch in the frame (below 4: none). 2026-11-24, the pilot: "The prearm button
     *                    does nothing" - Betaflight's PREARM mode, which Drone setup puts on that switch, has no ArduPilot
     *                    twin: here ARM reaches an ArduPilot drone only when turned on while PREARM is on (as Betaflight)
     */
    public ArmThrottleGate(int armIndex, int prearmIndex) {
        this(armIndex, prearmIndex, null);
    }

    /**
     * @param prearmCarried S7 (review 2026-11-25): the radio's mapping drives PREARM's channel - then PREARM is needed
     *                      from the first ARM, not only once seen on (the first ARM without it went through); null: the
     *                      mapping can't tell, seen on once as before
     */
    public ArmThrottleGate(int armIndex, int prearmIndex, Boolean prearmCarried) {
        this.armIndex = armIndex;
        this.prearmIndex = prearmIndex >= 4 && prearmIndex != armIndex ? prearmIndex : -1;
        this.prearmCarried = prearmCarried;
    }

    /** The PREARM switch was seen on in this session: the radio carries it (a channel it never sends stays low). */
    private boolean prearmSeen;

    private boolean prearmOff(short[] ch) {
        if (prearmIndex < 4 || prearmIndex >= ch.length) return false;
        boolean on = ch[prearmIndex] > ON_ABOVE_US;
        if (on) prearmSeen = true;
        return (prearmCarried != null ? prearmCarried : prearmSeen) && !on;
    }

    /**
     * The frame as it goes to the drone - the ARM channel set OFF while held.
     * @param fcDisarmed the flight controller said DISARMED, fresh
     * @param fcArmed    the flight controller said ARMED, fresh
     * @return true when this frame turned the hold on (say it once)
     */
    public boolean apply(short[] ch, int throttleIndex, int throttleBottomMaxUs, boolean fcDisarmed, boolean fcArmed) {
        return apply(ch, throttleIndex, throttleBottomMaxUs, fcDisarmed, fcArmed, false);
    }

    /**
     * As above.
     * @param mayFly 2026-12-01 F-247: the FC's state unknown, but the drone counts as flying (a group's new lead handed over,
     *               FL-6): ARM turned on now is not held for the FC's word - ARM OFF to it would disarm it in the air
     */
    public boolean apply(short[] ch, int throttleIndex, int throttleBottomMaxUs, boolean fcDisarmed, boolean fcArmed, boolean mayFly) {
        return apply(ch, throttleIndex, throttleBottomMaxUs, fcDisarmed, fcArmed, mayFly, false);
    }

    /**
     * As above.
     * @param ground a ground vehicle (rover work): the sticks must be centred - steering (frame index 0) and throttle - not
     *               the throttle at the bottom; throttleBottomMaxUs is not used then
     */
    public boolean apply(short[] ch, int throttleIndex, int throttleBottomMaxUs, boolean fcDisarmed, boolean fcArmed, boolean mayFly,
                         boolean ground) {
        if (ch == null || armIndex < 4 || armIndex >= ch.length || throttleIndex < 0 || throttleIndex >= ch.length) return false;
        this.ground = ground;
        boolean on = ch[armIndex] > ON_ABOVE_US;
        boolean noPrearm = prearmOff(ch); // notes a PREARM switch the radio has
        if (!on) seenOff = true;
        if (fcArmed) armedSeen = true;
        boolean started = false;
        if (!on || fcArmed) {
            // S6 (review 2026-11-25): only the switch off or a fresh ARMED ends a hold - not a telemetry gap (two lost
            // heartbeats let it go, and ARM with the throttle up reached the drone)
            held = false;
            pending = false; // 2026-12-01 F-247: off - nothing to judge; ARMED - the drone has it so
        } else {
            // rover work: on a ground vehicle "up" is any stick out of the centre - low throttle is full reverse; round 4:
            // the throttle out of its dead zone already (RoverRules.throttleAtRest), the steering out of its band
            boolean throttleUp = ground
                    ? !(de.droiddrone.rover.RoverRules.centred(ch[ArduVehicle.STEERING_INDEX])
                    && de.droiddrone.rover.RoverRules.throttleAtRest(ch[throttleIndex], -1))
                    : ch[throttleIndex] > throttleBottomMaxUs;
            if (!wasOn && !fcDisarmed && !mayFly) {
                // 2026-12-01 F-247: turned on (or on at the gate's first frame) with the FC's state unknown - held OFF, as
                // it went out before the flip, until the FC says; before, it went through and the first DISARMED let it
                // pass unjudged ("still on as it was")
                pending = true;
                pendingThrottleUp = false;
                pendingNoPrearm = false;
            }
            if (pending) {
                pendingThrottleUp |= throttleUp;
                pendingNoPrearm |= noPrearm;
            }
            if (!held && fcDisarmed) {
                // S5 (review 2026-11-25): ARM on from the start, never off yet and the FC never armed in this session - ArduPilot
                // arms on its LOW to HIGH change, so it must be seen off first (Betaflight's ARMSWITCH rule)
                // 2026-12-01 F-247: an ARM turned on while the state was unknown is judged now, at the first fresh
                // DISARMED, as any ARM: the throttle and PREARM as they were at any frame since the flip
                Why w = !seenOff && !armedSeen ? Why.SWITCH
                        : wasOn && !pending ? null // still on as it was, and judged then: not a new ARM
                        : (pending ? pendingThrottleUp : throttleUp) ? Why.THROTTLE
                        : (pending ? pendingNoPrearm : noPrearm) ? Why.PREARM : null;
                pending = false;
                if (w != null) {
                    held = true;
                    why = w;
                    started = true;
                }
            }
        }
        wasOn = on;
        if (held || pending) ch[armIndex] = OFF_US;
        return started;
    }

    /** 2026-12-01 F-247: ARM turned on while the FC's state was unknown, held OFF until the FC says (not judged yet). */
    public boolean waitingForFc() {
        return pending;
    }

    public boolean held() {
        return held;
    }

    /** The last frame was judged by a ground vehicle's rule (the centre). */
    private boolean ground;

    /** Held because the sticks were not centred, on a ground vehicle (rover work). */
    public boolean heldForSticks() {
        return held && why == Why.THROTTLE && ground;
    }

    /** Held for want of PREARM (the throttle was down). */
    public boolean heldForPrearm() {
        return held && why == Why.PREARM;
    }

    /** S5: held because the switch was on from the start (never seen off in this session). */
    public boolean heldForSwitch() {
        return held && why == Why.SWITCH;
    }

    public int armIndex() {
        return armIndex;
    }
}
