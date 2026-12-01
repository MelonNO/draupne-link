package de.droiddrone.pc;

import java.util.function.IntConsumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 2026-12-01 (Q-85, the pilot: "say" - "Read them always: CALL RESERVE works, DISCARD says why not"): the radio's
 * DISCARD LEAD and CALL RESERVE while no drone is connected. Only a connected drone's session read them
 * (RcSession.setFleetSwitches), so with none a press did nothing and nothing was said - a pilot pressing CALL RESERVE
 * with the link down never knew. This reads them from the radio between links: the window's joystick listener while no
 * session has it. The switches as the settings have them now (put on the radio or taken off while no drone is
 * connected); each press as {@link FleetSwitches} counts it - a switch already up when this starts never fires.
 */
public final class IdleFleetSwitches implements java.util.function.Consumer<Joystick.State> {
    private final Supplier<RcMapper> mapper;
    private final PcConfig config;
    private final IntConsumer events;
    private final LongSupplier clock;
    private FleetSwitches switches;
    private String switchesKey;

    /**
     * @param mapper the radio's mapping now (null: none valid - nothing is read)
     * @param config the settings the switches are read from (FleetSwitches.from)
     * @param events each press: FleetSwitches' DISCARD_LEAD or CALL_RESERVE (with its count)
     */
    public IdleFleetSwitches(Supplier<RcMapper> mapper, PcConfig config, IntConsumer events, LongSupplier clock) {
        this.mapper = mapper;
        this.config = config;
        this.events = events;
        this.clock = clock;
    }

    /** One radio frame (the joystick's thread; null: no radio). */
    @Override
    public void accept(Joystick.State state) {
        RcMapper m = mapper.get();
        if (state == null || m == null) return;
        short[] ch = m.map(state.axes(), state.buttons());
        if (ch == null) return;
        int ev = switches().onFrame(ch, ch.length, clock.getAsLong());
        if (ev != FleetSwitches.NONE) events.accept(ev);
    }

    /** The switches as the settings have them now - made again (fresh, nothing pressed) only when the settings changed. */
    private FleetSwitches switches() {
        String key = FleetSwitches.onRadio(config) + "/" + config.getString(FleetSwitches.DISCARD_LEAD_KEY) + "/"
                + config.getString(FleetSwitches.CALL_RESERVE_KEY);
        if (switches == null || !key.equals(switchesKey)) {
            switches = FleetSwitches.from(config);
            switchesKey = key;
        }
        return switches;
    }
}
