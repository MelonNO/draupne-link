package de.droiddrone.pc.gui;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.function.Function;

/** The window's FleetOps for tests in other packages (the SITL gates): the menu items pressed as the pilot presses them. */
public final class FleetOpsAccess {
    private final FleetOps ops;
    private volatile String flown;

    public FleetOpsAccess(String flown, Function<String, InetSocketAddress> addresses, List<String> log) {
        this(flown, addresses, log, (lat, lon) -> Double.NaN);
    }

    /** @param terrain the ground a dispatch plans over (flat ground in the SITL tests) */
    public FleetOpsAccess(String flown, Function<String, InetSocketAddress> addresses, List<String> log,
                          de.droiddrone.pc.route.TerrainSource terrain) {
        this.flown = flown;
        ops = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return FleetOpsAccess.this.flown;
            }

            public InetSocketAddress addressOf(String phone) {
                return addresses.apply(phone);
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String phone) {
                FleetOpsAccess.this.flown = phone;
            }

            public long checkInWaitMs(String phone) {
                return 0;
            }

            public boolean confirm(String question) {
                return true;
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return terrain;
            }

            public String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs) {
                FlyOut f = flyOut;
                return f == null ? "not on this PC" : f.to(drone, lat, lon, altAmsl, speedMs);
            }
        });
    }

    // ---- 2026-11-25 T2 / WEDGE: the window's way out for DISCARD LEAD's new lead, and the group's places as the PC has them

    /** F-114's way out as the window flies it (GuidedPoint.flyOut through the pilot link). Null: taken; else why not. */
    public interface FlyOut {
        String to(String drone, double lat, double lon, double altAmsl, double speedMs);
    }

    private volatile FlyOut flyOut;

    /** Who flies DISCARD LEAD's new lead out of the group for the window (null: nobody - "not on this PC"). */
    public void onFlyOut(FlyOut f) {
        flyOut = f;
    }

    /**
     * The window's OSD refresh (every 250 ms there): DISCARD LEAD's new lead flown out of the group from here (F-114,
     * through {@link #onFlyOut}), POS HOLD once it is out.
     */
    public void refresh() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, de.droiddrone.pc.MonoClock.ms()));
    }

    /** One follower's place as the group's controller has it now: its number (1 = the point), rank, where and how high (AMSL). */
    public record Place(int n, int rank, double lat, double lon, double altAmsl) {}

    /**
     * Every follower in a place now, by drone (empty: no group). Read on the group link's own lock: never in the middle of
     * a tick. The places' lat / lon are the group's centre (GroupLink.centreNow) plus each place's offset from it.
     */
    public java.util.Map<String, Place> places() {
        java.util.Map<String, Place> out = new java.util.LinkedHashMap<>();
        de.droiddrone.pc.air.GroupLink l = groupLink();
        if (l == null) return out;
        synchronized (l) {
            de.droiddrone.pc.air.GroupController g = l.controller();
            double[] c = l.centreNow();
            if (g == null || c == null || g.centre() == null) return out;
            de.droiddrone.pc.air.V2 centre = g.centre();
            for (String id : g.members().keySet()) {
                int n = g.placeOf(id);
                double[] at = n > 0 ? g.cellPlace(id) : null;
                if (at == null) continue;
                double[] ll = de.droiddrone.common.group.GeoLocal.offset(c[0], c[1], at[0] - centre.e(), at[1] - centre.n());
                out.put(id, new Place(n, de.droiddrone.pc.air.Wedge.rank(n), ll[0], ll[1], at[2]));
            }
        }
        return out;
    }

    /** The wedge's heading: compass degrees its point faces (Q-45); NaN without a group. */
    public double headingDeg() {
        de.droiddrone.pc.air.GroupLink l = groupLink();
        if (l == null) return Double.NaN;
        synchronized (l) {
            de.droiddrone.pc.air.GroupController g = l.controller();
            return g == null ? Double.NaN : g.headingDeg();
        }
    }

    /** The ground the group's heights stand on (AMSL); NaN without a group. */
    public double groundAmsl() {
        de.droiddrone.pc.air.GroupLink l = groupLink();
        return l == null ? Double.NaN : l.groundAmsl();
    }

    /** FleetOps' group link (its own, private: read here for the SITL gates only, no window code changed); null: none yet. */
    private de.droiddrone.pc.air.GroupLink groupLink() {
        try {
            java.lang.reflect.Field f = FleetOps.class.getDeclaredField("link");
            f.setAccessible(true);
            return (de.droiddrone.pc.air.GroupLink) f.get(ops);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("FleetOps.link: " + e, e);
        }
    }

    /** Presses the right-click item of this drone that starts with the text. */
    public void click(String drone, String startsWith) throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.allItems(drone).stream().filter(i -> i.getText().startsWith(startsWith))
                .findFirst().orElseThrow(() -> new AssertionError("no item '" + startsWith + "' for " + drone + ": "
                        + ops.allItems(drone).stream().map(javax.swing.JMenuItem::getText).toList())).doClick());
    }

    public boolean grouped() {
        return ops.picture() != null;
    }

    /** The group's lead as the map shows it, or null. */
    public String groupLead() {
        de.droiddrone.pc.air.GroupLink.Picture p = ops.picture();
        return p == null ? null : p.lead();
    }

    /** The drone this PC flies now (the window's flownPhone; a hand-over changes it). */
    public String flown() {
        return flown;
    }

    public void setFlown(String drone) {
        flown = drone;
    }

    /** The drone's launch as its phone last said it: state (reason), height; "-" for none. */
    public String launchOf(String drone) throws Exception {
        String[] s = new String[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            de.droiddrone.common.launch.LaunchWire.Status l = ops.launchStatus(drone);
            s[0] = l == null ? "-" : de.droiddrone.common.launch.LaunchSequence.stateWord(l.state) + " ("
                    + de.droiddrone.common.launch.LaunchSequence.reasonWord(l.reason) + "), " + Math.round(l.heightM) + " m";
        });
        return s[0];
    }

    /** FLEET's word for a drone. */
    public String stateOf(String drone) throws Exception {
        String[] s = new String[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> s[0] = ops.stateOf(drone));
        return s[0];
    }

    public de.droiddrone.pc.air.GroupController.State memberState(String drone) {
        return ops.memberStateForTests(drone);
    }

    public void callReserve() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(ops::callReserve);
    }

    /** FOLLOW GROUP: end (all hold). */
    public void end() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(ops::end);
    }

    /** DISPATCH the marked drones to a place (the map's right-click). */
    public void dispatch(double lat, double lon) throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.dispatch(lat, lon));
    }

    public void tick() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves);
    }

    // ---- the pilot's radio: DISCARD LEAD on AUX5, CALL RESERVE on AUX6, through the stick gate (RcSession)

    private de.droiddrone.pc.ControlLink radioLink;
    private de.droiddrone.pc.RcSession radio;
    private final float[] axes = new float[10];

    /** Flips a fleet switch on the radio (5: DISCARD LEAD, 6: CALL RESERVE): down a while, up, as the pilot does. */
    public void flip(int aux) throws Exception {
        if (radio == null) {
            radioLink = new de.droiddrone.pc.ControlLink(de.droiddrone.pc.PcConfig.defaults(), java.net.InetAddress.getLoopbackAddress(), 9, 0);
            String[] specs = new String[10];
            for (int i = 0; i < specs.length; i++) specs[i] = "axis" + i;
            radio = new de.droiddrone.pc.RcSession(radioLink, new de.droiddrone.pc.RcMapper(specs), e -> { }, null);
            radio.setFleetSwitches(new de.droiddrone.pc.FleetSwitches(5, 6), ops::onSwitch);
        }
        int ch = 3 + aux;
        axes[ch] = -1;
        for (int i = 0; i < 20; i++) { // down 400 ms
            radio.onInput(new de.droiddrone.pc.Joystick.State(axes.clone(), new boolean[0]));
            Thread.sleep(20);
        }
        axes[ch] = 1;
        // the radio's frames keep coming, as a real radio's do: CALL RESERVE's presses go out PRESS_WINDOW_MS after the
        // last (2026-11-24, pressed n times = n reserves) - with 100 ms of frames, as before, the call never went out
        for (int i = 0; i < 45; i++) {
            radio.onInput(new de.droiddrone.pc.Joystick.State(axes.clone(), new boolean[0]));
            Thread.sleep(20);
        }
        javax.swing.SwingUtilities.invokeAndWait(() -> { }); // its action ran on Swing's thread
    }

    /** RT-9 / FD-6: the RTL height planned for a drone out alone (m above home), NaN none. */
    public double returnHeightOf(String drone) {
        return ops.returnHeightOf(drone);
    }

    public boolean returnOnDrone(String drone) {
        return ops.returnOnDrone(drone);
    }

    public void close() {
        ops.close();
        if (radioLink != null) radioLink.close();
    }
}
