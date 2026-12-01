package de.droiddrone.pc.gui;

import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.air.GroupLink;
import de.droiddrone.pc.air.V2;
import de.droiddrone.pc.air.Wedge;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.WedgeDrones;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * DEMO mode's wedge (2026-11-26, Q-99 flyable demo; the pilot: "The demo must make it possible to fly with all the drones
 * and seem like it is the correct stuff its just all the background emulation is not a requirement", and "Movement
 * detection also needs to be possible to demonstrate, and all the other features": the wedge runs inside DEMO mode).
 * Virtual ArduPilot drones ({@link WedgeDrones}) in DEMO's own virtual fleet, found by the name service as any phone -
 * and flown by this window's own CONNECT, radio and fleet logic (FleetOps: CALL RESERVE, FOLLOW GROUP, DISCARD LEAD,
 * SAFE TO AUTOLAUNCH), nothing faked on the PC's side.
 * <p>
 * 2026-11-27 Q-99 demo, shared world (the pilot: "Remove the already spawned wedge, keep the moving envoirments and let
 * other drones be called to demonstrate the wedge", "keep all drones around the airport"): the start picture is every
 * one of them on the ground in a row by DEMO's launch point ({@link Host#place}), beside DEMO's six and the scenario, and
 * marked SAFE TO AUTOLAUNCH (the item the pilot presses). Nothing is connected or formed here: the pilot flies one
 * (PILOT UAV, ARM, up), and each CALL RESERVE launches the nearest marked one - the first forms the wedge round the
 * drone flown here, the next join it from below (the product's own rules). A small card on the map says what to do,
 * with RESTART (all of them back on the ground, marked) and END (DEMO ends). Under the map the side view
 * ({@link WedgeSideView}): the real group's picture and the drones' heights, once there is a group.
 * <p>
 * RESTART and the end take everything it put on off again: the group, its drones' marks and calls (FleetOps.forgetDrones),
 * a link to one of them, their names, rows and signs (TourHost, as DEMO's own drones'); DEMO's clean-up does the rest.
 */
final class WedgeDemo implements AutoCloseable {
    static final String PREFIX = "Wedge: ";
    static final int TICK_MS = 500;
    /** A step of the start not done this long: tried again (and said on the card). */
    static final long RETRY_MS = 10_000;

    /**
     * Where the start picture is: drones up, being marked, ready, or held (a real link, the fleet logic busy). 2026-11-27
     * Q-99 demo, shared world: no CONNECT and no FORM any more - the pilot flies and calls.
     */
    enum Stage { NAMES, MARK, READY, HELD }

    /** What the wedge needs from the window. */
    interface Host {
        /** DEMO's virtual fleet (its key, names and announcement); null: none. */
        Fleet fleet();

        /** The radio's ARM and mode switch channels as this PC sends them (frame indexes, 4 = AUX1; -1: none). */
        int armIndex();

        int modeIndex();

        /** The map window's map (opened if it isn't); null: none. */
        MapView map();

        /**
         * 2026-11-27 Q-99 demo, shared world: where the row stands {lat, lon} - by DEMO's launch point, with its six and
         * the scenario (WedgeDrones.rowPlace); null: round the map's centre (as before).
         */
        default double[] place() {
            return null;
        }

        /** Where the card floats (the map window's layered pane); null: no card. */
        JLayeredPane cardLayer();

        /** The side view into its slot under the map; null takes it out. */
        void sideView(JComponent view);

        /** These drones' traces are taken off at DEMO's end (TourHost, as DEMO's own drones'). */
        void noteDrones(List<String> names);

        /** These drones off this PC now: a link to one ends; the fleet logic, the name map and the lists forget them. */
        void forgetDrones(List<String> names);

        /** The name service asks the network now. */
        void scanNames();

        boolean namesKnown(List<String> names);

        /** The ArduPilot drone this PC flies now (FleetOps' lead to be), or null. */
        String flown();

        /** A drone's right-click and GROUP FLIGHT items (FleetOps.allItems). */
        List<JMenuItem> items(String phone);

        /** The group the window's fleet logic flies (null: none). */
        GroupLink.Picture picture();

        boolean isFollower(String phone);

        boolean isMarked(String phone);

        /** 2026-12-01 (Q-101): a reserve on its way into the group now (FleetOps.joining) - DEMO flies it twice as fast. */
        default boolean joining(String phone) {
            return false;
        }

        void log(String line);

        /** END on the card: DEMO ends. */
        void endAsked();

        /** The windows whose keys stand in for the sticks while no radio is there (their root panes); none: no keys. */
        default List<javax.swing.JRootPane> keyPanes() {
            return List.of();
        }

        /** A radio is there now: the keys stand in only without one. */
        default boolean radioPresent() {
            return true;
        }

        /** PREARM's channel as this PC sends it (frame index; -1: none): the keys hold it on, as ARM. */
        default int prearmIndex() {
            return -1;
        }

        /** DISCARD LEAD (L) or CALL RESERVE (C) from the keys: the radio switches' event (FleetSwitches). */
        default void fleetSwitch(int event) {
        }

        /**
         * 2026-11-26 (Q-99, safety): a link to a real (not loopback) drone or pilot PC is open: the wedge doesn't come up -
         * its fleet logic would stand on made-up ground while a real drone is in reach (DemoGate).
         */
        default boolean realLinked() {
            return false;
        }

        /** Q-99 (safety): the window's fleet logic has drones out (FleetOps.busy): the wedge doesn't come up either. */
        default boolean fleetBusy() {
            return false;
        }

        /**
         * 2026-11-27 B13a (Q-99 demo): the window's LOG lately, oldest first ("HH:mm:ss  text") - DEMO CONTROLS shows the
         * lines that name the drone picked, as it shows a fleet drone's own.
         */
        default List<String> logLines() {
            return List.of();
        }
    }

    /** Q-99 (safety): why the wedge may not come up now (a real link, the fleet logic busy), or null. */
    private String heldWhy() {
        if (host.realLinked()) return DemoGate.REAL_LINKED;
        if (host.fleetBusy()) return DemoGate.FLEET_BUSY;
        return null;
    }

    private final Host host;
    private final Timer tick = new Timer(TICK_MS, e -> tick());
    private final Card card = new Card();
    private final WedgeSideView side = new WedgeSideView();
    /** Its ten, or null (volatile: the radio's thread reads it for the keys). */
    private volatile WedgeDrones drones;
    private double[] place;
    private Stage stage = Stage.NAMES;
    private long stageAt, triedAt;
    private String note;
    private JLayeredPane cardLayer;
    private MapView map;
    java.util.function.LongSupplier clock = MonoClock::ms;

    WedgeDemo(Host host) {
        this.host = host;
    }

    /** Up at its place (the host's, else round the map's centre; Swing thread); false (logged why) when it can't. */
    boolean start() {
        if (drones != null) return true;
        map = host.map();
        double[] c = map == null ? null : new double[]{map.projection().centerLat(), map.projection().centerLon()};
        if (c == null) return false;
        double[] at = host.place(); // 2026-11-27 Q-99 demo, shared world: by DEMO's launch point, not where the map was
        if (at != null) c = at.clone();
        place = c;
        String held = heldWhy(); // Q-99 (safety): not up while a real link is open, or the fleet logic has drones out
        if (held != null) stage(Stage.HELD, held);
        else if (!up()) return false;
        // 2026-11-27 B13e (Q-99 demo; the DEMO bench scene: a 200 km scale for the first second): the map opens at the
        // group's zoom round its place, as the lead's first fix would have it - not a country, then a jump. 2026-11-27
        // Q-99 demo, shared world: by DEMO's launch point, where the six and the scenario are too (held back: the map
        // stays on the real drone linked)
        else map.lookAt(c[0], c[1]);
        cardLayer = host.cardLayer();
        if (cardLayer != null) cardLayer.add(card, JLayeredPane.PALETTE_LAYER);
        host.sideView(side);
        keys.bind(host.keyPanes());
        tick.start();
        card.refresh();
        return true;
    }

    // ------------------------------------------------------------------ the keys: stand-in sticks with no radio

    /**
     * The keys that stand in for the sticks: W S pitch, A D yaw, Q E roll, R F throttle; L DISCARD LEAD, C CALL RESERVE.
     * 2026-11-27 Q-99 demo, shared world: X ARM (see {@link #armKey}).
     */
    static final int[] FLY_KEYS = {java.awt.event.KeyEvent.VK_W, java.awt.event.KeyEvent.VK_S, java.awt.event.KeyEvent.VK_A,
            java.awt.event.KeyEvent.VK_D, java.awt.event.KeyEvent.VK_Q, java.awt.event.KeyEvent.VK_E,
            java.awt.event.KeyEvent.VK_R, java.awt.event.KeyEvent.VK_F};
    /** A key held is this much of a full stick. */
    static final double KEY_STICK = 0.7;
    private final Keys keys = new Keys();
    /** The channels the keys hold on (frame indexes, -1 none): ARM, PREARM, the mode switch at POS HOLD. */
    private volatile int armAt = -1, prearmAt = -1, modeAt = -1;

    /**
     * The keys as a radio's frame (AETR, then AUX: ARM as the keys have it, PREARM on, the mode switch at POS HOLD, every
     * other AUX off), to fly the drone in session while no radio is there; null while nothing runs. The radio's thread
     * asks it, each tick.
     * <p>
     * 2026-11-27 Q-99 demo, shared world (every wedge drone starts on the ground, disarmed): ARM is the keys' own switch
     * now (X), taken as the drone has it whenever another drone comes into session - off for one on the ground, on for an
     * armed one in the air (DISCARD LEAD's new lead: an ARM off there would land it). On the ground the throttle rests at
     * the bottom: the session's sticks go live only with the throttle down and ARM off (RcSession), and ArduPilot arms
     * from the radio only with the throttle down (the ARM gate) - as a pilot holds the radio. In the air it rests in the
     * middle, POS HOLD's hold. R climbs (also off the ground), F comes down. Before, ARM was held on and the throttle in
     * the middle: a drone on the ground could never be armed by the keys.
     */
    short[] keySticks(String flown) {
        WedgeDrones d = drones;
        VirtualFleetPhone p = d == null || flown == null ? null : d.phone(flown);
        if (p == null) return null; // only a wedge drone, never one of the others
        if (!flown.equalsIgnoreCase(keysFor)) { // another drone in session: ARM as it has it
            keysFor = flown;
            keysArm = p.armed();
        }
        boolean ground;
        synchronized (p.copter) {
            ground = p.copter.landed;
        }
        int arm = armAt, prearm = prearmAt, mode = modeAt;
        short[] ch = new short[Math.max(8, Math.max(arm, Math.max(prearm, mode)) + 1)];
        java.util.Arrays.fill(ch, (short) 1000);
        ch[0] = us(keys.axis(java.awt.event.KeyEvent.VK_E, java.awt.event.KeyEvent.VK_Q));
        ch[1] = us(keys.axis(java.awt.event.KeyEvent.VK_W, java.awt.event.KeyEvent.VK_S));
        ch[2] = us(keys.axis(java.awt.event.KeyEvent.VK_D, java.awt.event.KeyEvent.VK_A));
        double climb = keys.axis(java.awt.event.KeyEvent.VK_R, java.awt.event.KeyEvent.VK_F);
        ch[3] = ground && climb <= 0 ? THROTTLE_DOWN_US : us(climb);
        if (arm >= 4) ch[arm] = (short) (keysArm ? 2000 : 1000);
        if (prearm >= 4) ch[prearm] = 2000;
        if (mode >= 4) ch[mode] = modeOther ? MODE_KEY_OTHER_US : 2000;
        return ch;
    }

    /** 2026-11-27 Q-99 demo, shared world: the throttle at the bottom - the keys' rest on the ground. */
    static final short THROTTLE_DOWN_US = 1000;
    /** 2026-11-27 Q-99 demo, shared world: the keys' ARM switch now, and the drone it was last taken from. */
    private volatile boolean keysArm;
    private volatile String keysFor;

    /**
     * 2026-11-27 Q-99 demo, shared world: X - the keys' ARM switch flipped. On the ground with the throttle down ArduPilot
     * arms (the PC's ARM gate checks the throttle as for a radio); off in the air the drone lands where it is, as
     * ArduPilot does with the radio's switch off.
     */
    void armKey() {
        keysArm = !keysArm;
    }

    /** The keys' ARM switch is on (tests). */
    boolean keysArmOn() {
        return keysArm;
    }

    /**
     * 2026-11-27 Q-99 demo (the 01:00 suite's reds, WedgeDemoLoopbackTest: with the keys a mode kept after a take-over in
     * the air could never end - F-215 ends it only when the mode switch moves and settles at POS HOLD or LOITER, and the
     * keys' switch never moved): M moves the keys' mode switch between POS HOLD's two positions (FLTMODE6's band and
     * FLTMODE5's, both POS HOLD in Drone setup's map, ArduPlan.DEFAULT_MODES) - a move, so a wedge drone taken over in
     * GUIDED (a follower, a reserve on its way) ends its hold at POS HOLD 0.4 s later, as the radio's switch would. It never
     * passes another mode: both positions are POS HOLD.
     */
    static final short MODE_KEY_OTHER_US = 1700;
    private volatile boolean modeOther;

    /** M pressed: the keys' mode switch to POS HOLD's other position. */
    void modeKey() {
        modeOther = !modeOther;
    }

    private static short us(double v) {
        return (short) Math.round(1500 + 500 * KEY_STICK * v);
    }

    /** The keys bound on the windows while the wedge runs, what was bound to them put back at its end. */
    private final class Keys {
        private final Set<Integer> down = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final List<Object[]> before = new ArrayList<>(); // {pane, keystroke, what it had}
        private final List<Object[]> actions = new ArrayList<>(); // {pane, action name}
        private final List<java.awt.Window> windows = new ArrayList<>();
        private final java.awt.event.WindowAdapter focus = new java.awt.event.WindowAdapter() {
            @Override
            public void windowLostFocus(java.awt.event.WindowEvent e) {
                down.clear(); // a key let go in another window never comes here: it would fly on
            }
        };

        /** -1..1 from the keys held: plus, minus. */
        double axis(int plus, int minus) {
            return (down.contains(plus) ? 1 : 0) - (down.contains(minus) ? 1 : 0);
        }

        void bind(List<javax.swing.JRootPane> panes) {
            for (javax.swing.JRootPane p : panes) {
                if (p == null) continue;
                for (int k : FLY_KEYS) {
                    bind(p, javax.swing.KeyStroke.getKeyStroke(k, 0, false), "wedge.key" + k, () -> {
                        if (!host.radioPresent()) down.add(k);
                    });
                    bind(p, javax.swing.KeyStroke.getKeyStroke(k, 0, true), "wedge.key" + k + ".up", () -> down.remove(k));
                }
                // 2026-11-27 Q-99 demo (the DEMO bench scene): once per press, as the radio's switches (FleetSwitches) - Windows
                // repeats a held key's press (after half a second, then ~30 a second), and every repeat was a press: a C held
                // a moment long called every reserve, an L held said "wait - the new lead is still being taken over" again
                // and again. Down until let go (or the window loses the focus: down is cleared there)
                bind(p, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_L, 0, false), "wedge.discard", () -> {
                    if (down.add(java.awt.event.KeyEvent.VK_L) && !host.radioPresent()) host.fleetSwitch(de.droiddrone.pc.FleetSwitches.DISCARD_LEAD);
                });
                bind(p, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_L, 0, true), "wedge.discard.up",
                        () -> down.remove(java.awt.event.KeyEvent.VK_L));
                bind(p, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_C, 0, false), "wedge.reserve", () -> {
                    if (down.add(java.awt.event.KeyEvent.VK_C) && !host.radioPresent())
                        host.fleetSwitch(de.droiddrone.pc.FleetSwitches.CALL_RESERVE | 1 << 8);
                });
                bind(p, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_C, 0, true), "wedge.reserve.up",
                        () -> down.remove(java.awt.event.KeyEvent.VK_C));
                // 2026-11-27 Q-99 demo, shared world: X, the keys' ARM switch (see armKey), once per press as L and C
                bind(p, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_X, 0, false), "wedge.arm", () -> {
                    if (down.add(java.awt.event.KeyEvent.VK_X) && !host.radioPresent()) armKey();
                });
                bind(p, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_X, 0, true), "wedge.arm.up",
                        () -> down.remove(java.awt.event.KeyEvent.VK_X));
                // 2026-11-27 Q-99 demo: M, the keys' mode switch to POS HOLD (see modeKey), once per press as L and C
                bind(p, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_M, 0, false), "wedge.mode", () -> {
                    if (down.add(java.awt.event.KeyEvent.VK_M) && !host.radioPresent()) modeKey();
                });
                bind(p, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_M, 0, true), "wedge.mode.up",
                        () -> down.remove(java.awt.event.KeyEvent.VK_M));
                java.awt.Window w = SwingUtilities.getWindowAncestor(p);
                if (w != null) {
                    w.addWindowFocusListener(focus);
                    windows.add(w);
                }
            }
        }

        private void bind(javax.swing.JRootPane pane, javax.swing.KeyStroke ks, String name, Runnable r) {
            javax.swing.InputMap in = pane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
            before.add(new Object[]{pane, ks, in.get(ks)});
            in.put(ks, name);
            pane.getActionMap().put(name, new javax.swing.AbstractAction() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                    // typing in a field (GO TO, a pin's name, the log's filter) is not flying
                    Component f = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
                    if (f instanceof javax.swing.text.JTextComponent t && t.isEditable() && !name.endsWith(".up")) return;
                    r.run();
                }
            });
            actions.add(new Object[]{pane, name});
        }

        void unbind() {
            for (Object[] b : before) {
                javax.swing.InputMap in = ((javax.swing.JRootPane) b[0]).getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
                if (b[2] == null) in.remove((javax.swing.KeyStroke) b[1]);
                else in.put((javax.swing.KeyStroke) b[1], b[2]);
            }
            for (Object[] a : actions) ((javax.swing.JRootPane) a[0]).getActionMap().remove(a[1]);
            for (java.awt.Window w : windows) w.removeWindowFocusListener(focus);
            before.clear();
            actions.clear();
            windows.clear();
            down.clear();
        }

        int bound() {
            return actions.size();
        }
    }

    /** As a key pressed (true) or let go (tests). */
    void keyForTests(int key, boolean pressed) {
        if (pressed) keys.down.add(key);
        else keys.down.remove(key);
    }

    /**
     * 2026-11-27 Q-99 demo, shared world (tests: WedgeDemoLoopbackTest flies its own drones with these keys): its keys over
     * these drones, as up() leaves them - nothing pressed, no card, no tick.
     */
    void useForTests(WedgeDrones d, int arm, int prearm, int mode) {
        drones = d;
        armAt = arm;
        prearmAt = prearm;
        modeAt = mode;
    }

    /** The key actions bound now (tests: none after the end). */
    int keysBound() {
        return keys.bound();
    }

    /** All of them up on the ground at the place, the start picture under way. */
    private boolean up() {
        Fleet f = host.fleet();
        if (f == null) return false;
        armAt = host.armIndex();
        prearmAt = host.prearmIndex();
        modeAt = host.modeIndex();
        try {
            drones = new WedgeDrones(f, place[0], place[1], armAt, modeAt, host::log);
        } catch (java.io.IOException | RuntimeException e) {
            host.log(PREFIX + "not started - " + e.getMessage());
            drones = null;
            return false;
        }
        host.noteDrones(drones.names());
        host.scanNames();
        stage(Stage.NAMES, null);
        return true;
    }

    /** Its drones off this PC and closed. */
    private void down() {
        WedgeDrones d = drones;
        drones = null;
        keysFor = null; // 2026-11-27 Q-99 demo, shared world: the keys' ARM taken anew from the next drone in session
        if (d == null) return;
        host.forgetDrones(d.names());
        d.close();
    }

    /** RESTART: the start picture again, at the same place - 2026-11-27 Q-99 demo, shared world: all on the ground, marked. */
    void restart() {
        if (place == null) return; // never started
        down();
        // Q-99 (safety): held back while a real link is open or real drones are out (its card says so); up once over
        String held = heldWhy();
        if (held != null) stage(Stage.HELD, held);
        else if (up()) host.log(PREFIX + "restarted.");
        card.refresh();
    }

    @Override
    public void close() {
        tick.stop();
        keys.unbind();
        down();
        Container p = card.getParent();
        if (p != null) {
            p.remove(card);
            p.repaint();
        }
        host.sideView(null);
        side.show(null, List.of(), 0);
    }

    boolean running() {
        return drones != null;
    }

    WedgeDrones drones() {
        return drones;
    }

    Stage stage() {
        return stage;
    }

    private void stage(Stage s, String why) {
        stage = s;
        stageAt = clock.getAsLong();
        triedAt = 0;
        note = why;
    }

    // ------------------------------------------------------------------ the start picture, step by step

    /** Twice a second: the start's next step, the side view, the card. */
    void tick() {
        WedgeDrones d = drones;
        if (d == null) return;
        long now = clock.getAsLong();
        switch (stage) {
            case NAMES -> {
                if (host.namesKnown(d.names())) {
                    stage(Stage.MARK, null);
                    mark(d);
                } else if (now - stageAt > RETRY_MS) {
                    host.scanNames();
                    stageAt = now;
                }
            }
            case MARK -> {
                // 2026-11-27 Q-99 demo, shared world: no CONNECT, no FOLLOW GROUP - only the marks, the pilot's own item
                if (unmarked(d).isEmpty()) stage(Stage.READY, null);
                else if (now - triedAt > RETRY_MS) mark(d);
            }
            default -> {
            }
        }
        speedReserves(d, host::joining); // 2026-12-01 (Q-101): a reserve on its way in, twice as fast
        sideView(d, now);
        card.refresh();
    }

    /**
     * 2026-12-01 (Q-101; the pilot: "fast" - "In DEMO only, the reserves fly twice as fast (the rest as real)"): each of
     * them on its way in as a reserve (joining: its call's launch, its join) flies twice as fast - its FC's own limits
     * (VirtualFleetPhone.reserveSpeed) as the PC's orders for it (GroupController.DEMO_JOIN_SPEED); every other as real.
     */
    static void speedReserves(WedgeDrones d, java.util.function.Predicate<String> joining) {
        for (String n : d.names()) {
            VirtualFleetPhone p = d.phone(n);
            if (p != null) p.reserveSpeed(joining.test(n) ? de.droiddrone.pc.air.GroupController.DEMO_JOIN_SPEED : 1);
        }
    }

    /**
     * 2026-11-27 Q-99 demo, shared world: SAFE TO AUTOLAUNCH on each one still unmarked - the item the pilot presses
     * (FleetOps marks it: landed, a fix, its phone's word). Before, FOLLOW GROUP with the followers came first.
     */
    private void mark(WedgeDrones d) {
        triedAt = clock.getAsLong();
        for (String r : unmarked(d)) press(r, "SAFE TO AUTOLAUNCH, ADD TO RESERVE");
    }

    /** Those of them not marked yet, on the ground, not flown here (the pilot took that one: never marked by the start). */
    private List<String> unmarked(WedgeDrones d) {
        List<String> out = new ArrayList<>();
        for (String n : d.names()) {
            VirtualFleetPhone p = d.phone(n);
            if (p == null || p.armed() || host.isMarked(n) || n.equalsIgnoreCase(String.valueOf(host.flown()))) continue;
            out.add(n);
        }
        return out;
    }

    /** Presses this drone's enabled item that starts with this text; false: none. */
    private boolean press(String drone, String startsWith) {
        for (JMenuItem i : host.items(drone)) {
            if (i.isEnabled() && i.getText().startsWith(startsWith)) {
                // 2026-11-27 Q-99 demo (the DEMO bench scene: "window frozen 658 ms" at every start and RESTART): doClick()
                // holds the press 68 ms on this thread to show it, and the start picture presses ten items
                i.doClick(0);
                return true;
            }
        }
        return false;
    }

    private boolean isOurs(String drone) {
        WedgeDrones d = drones;
        return d != null && drone != null && d.phone(drone) != null;
    }

    /** The card's line: what it waits for, or what to do. */
    String line() {
        WedgeDrones d = drones;
        if (note != null) return note; // Q-99 (safety): REAL_LINKED while held back, its drones not up
        if (d == null) return "Not running.";
        // 2026-11-27 B13c (Q-99 demo; the DEMO bench scene: "Fly MobileSierra." here, Sierra in FLEET): the drone's name as
        // FLEET and GROUP FLIGHT beside it show it (DroneNames.list). 2026-11-27 Q-99 demo, shared world: the pilot flies
        // one and calls the others - the card says so, short
        return switch (stage) {
            case NAMES -> "Starting the wedge..."; // 2026-11-27: up to WedgeDrones.COUNT, as many as names are free
            case MARK -> "Marking them SAFE TO AUTOLAUNCH...";
            case HELD -> "Waiting.";
            case READY -> {
                String f = host.flown();
                int left = 0;
                for (String n : d.names()) if (host.isMarked(n) && !n.equalsIgnoreCase(String.valueOf(f))) left++; // never the one flown
                String call = left == 0 ? "None left: RESTART." : "C calls one. " + left + " left.";
                if (isOurs(f)) yield "Fly " + DroneNames.list(f) + ". " + call;
                // a group flies (built round one of them), the pilot on another drone - one of DEMO's six: C calls into it
                if (host.picture() != null) yield "The wedge flies. " + call;
                yield left + " on the ground, marked. PILOT UAV on one.";
            }
        };
    }

    // ------------------------------------------------------------------ the side view

    /** The group's picture and the drones along its heading, for the strip under the map. */
    private void sideView(WedgeDrones d, long now) {
        GroupLink.Picture p = host.picture();
        if (p == null || !isOurs(p.lead())) {
            side.show(null, List.of(), now);
            side.repaint();
            return;
        }
        List<WedgeSideView.Dot> dots = new ArrayList<>();
        for (String n : d.names()) {
            VirtualFleetPhone ph = d.phone(n);
            double[] ll = ph.latLon();
            double h;
            synchronized (ph.copter) {
                h = ph.copter.u - WedgeDrones.GROUND;
            }
            V2 off = new V2(GeoLocal.east(p.lat(), p.lon(), ll[0], ll[1]), GeoLocal.north(p.lat(), p.lon(), ll[0], ll[1]));
            double along = Wedge.toLocal(off, p.headingDeg()).n();
            boolean lead = n.equalsIgnoreCase(p.lead());
            WedgeSideView.Role role = lead ? WedgeSideView.Role.LEAD : host.isFollower(n) ? WedgeSideView.Role.FOLLOWER
                    : host.isMarked(n) ? WedgeSideView.Role.MARKED : WedgeSideView.Role.OTHER;
            dots.add(new WedgeSideView.Dot(n, along, h, role));
        }
        side.show(p, dots, now);
        side.repaint();
    }

    // ------------------------------------------------------------------ the card

    /** 2026-11-27 Q-99 demo: the card's hint with a radio, and without one: the keys that fly here. */
    static final String RADIO_HINT = "Radio: DISCARD LEAD, CALL RESERVE. Right-click a drone for more.",
            // 2026-11-27 Q-99 demo, shared world: X arms (every one starts on the ground)
            KEYS_HINT = "Keys here: X ARM. W S A D Q E R F fly. M POS HOLD. L DISCARD LEAD, C CALL RESERVE.";

    /** 2026-11-27 Q-99 demo: the card's hint now (tests). */
    String hintText() {
        return card.hint.getText();
    }

    /** The small card over the map's corner: WEDGE, its one line, RESTART and END. */
    private final class Card extends JPanel {
        private final JLabel line = Theme.label(" ", Theme.font(Font.PLAIN, 12.5f), Theme.TEXT);
        // 2026-11-27 Q-99 demo (the DEMO bench scene): with no radio it named the radio's buttons, and nothing said the keys
        private final JLabel hint = Theme.label(RADIO_HINT, Theme.font(Font.PLAIN, 11f), Theme.MUTED);
        private final JButton restart = button("Restart"), end = button("End");

        Card() {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setBackground(Theme.PANEL_2);
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.WARN, 1),
                    BorderFactory.createEmptyBorder(8, 10, 8, 10)));
            JPanel head = new JPanel(new BorderLayout(10, 0));
            head.setOpaque(false);
            head.add(Theme.label("DEMO - WEDGE", Theme.headingFont(11f), Theme.WARN), BorderLayout.WEST);
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            buttons.setOpaque(false);
            buttons.add(restart);
            buttons.add(end);
            head.add(buttons, BorderLayout.EAST);
            for (JComponent c : new JComponent[]{head, line, hint}) {
                c.setAlignmentX(Component.LEFT_ALIGNMENT);
                add(c);
                if (c == head) add(javax.swing.Box.createVerticalStrut(6));
            }
            restart.setToolTipText("All back on the ground, marked");
            end.setToolTipText("End the demo: all its drones go");
            restart.addActionListener(e -> restart());
            end.addActionListener(e -> host.endAsked());
        }

        private static JButton button(String text) {
            JButton b = Theme.secondaryButton(text);
            b.setFont(Theme.headingFont(11f));
            b.setFocusable(false);
            b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.ACCENT, 1),
                    BorderFactory.createEmptyBorder(4, 10, 4, 10)));
            return b;
        }

        void refresh() {
            String t = line();
            if (!t.equals(line.getText())) line.setText(t);
            String h = host.radioPresent() ? RADIO_HINT : KEYS_HINT; // 2026-11-27 Q-99 demo: the keys while no radio is there
            if (!h.equals(hint.getText())) hint.setText(h);
            place();
        }

        /** At the map's top left corner, over it. */
        private void place() {
            if (cardLayer == null || getParent() != cardLayer || map == null || !map.isShowing()) return;
            Dimension d = getPreferredSize();
            Point at = SwingUtilities.convertPoint(map, 12, 12, cardLayer);
            Rectangle r = new Rectangle(at.x, at.y, Math.max(320, d.width), d.height);
            if (!r.equals(getBounds())) {
                setBounds(r);
                revalidate();
                repaint();
            }
        }
    }

    // ------------------------------------------------------------------ DEMO CONTROLS

    /** A follower's battery after DEMO CONTROLS' LOW BATTERY (%): under the launch's 40, HOME NOW's warning soon. */
    static final double LOW_BATTERY = 20;
    /** DEMO CONTROLS' wind (m/s, from the west): felt by a drone whose GNSS is lost (it drifts with it). */
    static final double WIND_MS = 6;

    /**
     * 2026-11-26 (Q-99 flyable demo): DEMO CONTROLS' way in for the wedge's drones ({@link DemoControls.Extra}) - their
     * names in its list, and for the one picked: its mobile network link cut or back, its GNSS lost or back, its battery low or full, a
     * wind. Each shows what the group does about it (LINK LOST and the exit plan, a drone with no fix, the battery order).
     * The drone is looked up at each press: after RESTART the same name is the new drone.
     */
    static DemoControls.Extra controls(java.util.function.Supplier<WedgeDemo> wedge) {
        return new DemoControls.Extra() {
            public List<String> drones() {
                WedgeDemo w = wedge.get();
                WedgeDrones d = w == null ? null : w.drones();
                return d == null ? List.of() : d.names();
            }

            public JComponent controls(String drone) {
                return new Controls(wedge, drone);
            }

            // 2026-11-27 B13a (Q-99 demo; the DEMO bench scene: a wedge drone picked left DEMO CONTROLS' three lines and
            // its log box empty - its lines went to the main LOG only): its own, as a fleet drone's
            public String[] readout(String drone) {
                WedgeDemo w = wedge.get();
                WedgeDrones d = w == null ? null : w.drones();
                VirtualFleetPhone p = d == null ? null : d.phone(drone);
                return p == null ? null : readoutOf(p);
            }

            public List<String> lines(String drone) {
                WedgeDemo w = wedge.get();
                return w == null ? List.of() : linesOf(w.host.logLines(), drone, DemoControls.LOG_LINES);
            }

            public java.awt.Rectangle keepClear() { // the wedge's card on the map: the window opens clear of it
                WedgeDemo w = wedge.get();
                JComponent c = w == null ? null : w.card;
                if (c == null || !c.isShowing()) return null;
                Point at = c.getLocationOnScreen();
                return new Rectangle(at.x, at.y, c.getWidth(), c.getHeight());
            }
        };
    }

    /**
     * 2026-11-27 B13a (Q-99 demo): a wedge drone's readout in DEMO CONTROLS, as a fleet drone's three lines - {armed, its
     * ArduPilot mode, its pack's volts, height; its link; its power mode, battery, and what DEMO CONTROLS put on it}.
     */
    static String[] readoutOf(VirtualFleetPhone p) {
        double h, battery;
        boolean fix, landed;
        synchronized (p.copter) {
            h = p.copter.u - WedgeDrones.GROUND;
            battery = p.copter.battery;
            fix = p.copter.gnssOk;
            landed = p.copter.landed;
        }
        boolean armed = p.armed();
        String state = (armed ? "ARMED" : "DISARMED") + "   " + de.droiddrone.pc.ArduModes.name(p.fcMode(), 2)
                + String.format(java.util.Locale.ROOT, "   %.1f V   %.0f m", VirtualFleetPhone.packVolts(battery, armed && !landed), h);
        String link = "link   " + (!p.linkUp() ? "CUT" : p.inSession() ? "SESSION" : p.isFollower() ? "GROUP" : "IDLE")
                + (fix ? "" : "   NO GNSS");
        String power = "power  NORMAL" + String.format(java.util.Locale.ROOT, "   battery %.0f %%", battery)
                + (p.batteryLow ? "   LOW" : "") + (p.wind()[0] != 0 || p.wind()[1] != 0 ? "   WIND" : "");
        return new String[]{state, link, power};
    }

    /** 2026-11-27 B13a: the last {@code max} of these lines that name this drone (as a word, any case). */
    static List<String> linesOf(List<String> log, String drone, int max) {
        List<String> out = new ArrayList<>();
        if (drone == null || drone.isEmpty() || log == null) return out;
        for (String l : log) if (names(l, drone)) out.add(l);
        return out.size() <= max ? out : new ArrayList<>(out.subList(out.size() - max, out.size()));
    }

    private static boolean names(String line, String drone) {
        int n = drone.length();
        for (int i = 0; i + n <= line.length(); i++) {
            if (!line.regionMatches(true, i, drone, 0, n)) continue;
            boolean before = i == 0 || !Character.isLetterOrDigit(line.charAt(i - 1));
            boolean after = i + n == line.length() || !Character.isLetterOrDigit(line.charAt(i + n));
            if (before && after) return true;
        }
        return false;
    }

    /**
     * One wedge drone's buttons. 2026-11-27 B13a (Q-99 demo): its state line went up into DEMO CONTROLS' readout (with
     * its link and power lines, as a fleet drone's) - not said twice in the one window.
     */
    static final class Controls extends JPanel {
        private final java.util.function.Supplier<WedgeDemo> wedge;
        private final String name;

        Controls(java.util.function.Supplier<WedgeDemo> wedge, String name) {
            super(new BorderLayout());
            this.wedge = wedge;
            this.name = name;
            JPanel actions = new JPanel(new java.awt.GridLayout(0, 1, 0, 4));
            actions.setOpaque(false);
            actions.add(FleetPanel.section("ARDUPILOT DRONE IN THE WEDGE"));
            actions.add(FleetPanel.row(
                    FleetPanel.button("Link cut", "Its mobile network gone both ways (the group: LINK LOST, its exit plan)", () -> on("LINK CUT", p -> p.setLink(false))),
                    FleetPanel.button("Link back", "Its mobile network back", () -> on("LINK BACK", p -> p.setLink(true)))));
            actions.add(FleetPanel.row(
                    FleetPanel.button("GNSS lost", "No GPS fix: it holds only its height, drifts with the wind", () -> on("GNSS LOST", p -> p.setGnss(false))),
                    FleetPanel.button("GNSS back", "Its fix back", () -> on("GNSS BACK", p -> p.setGnss(true)))));
            actions.add(FleetPanel.row(
                    FleetPanel.button("Low battery", "Its pack at " + Math.round(LOW_BATTERY) + " % and its FC's warning on", () -> on("LOW BATTERY", p -> {
                        synchronized (p.copter) {
                            p.copter.battery = Math.min(p.copter.battery, LOW_BATTERY);
                        }
                        p.batteryLow = true;
                    })),
                    FleetPanel.button("Full battery", "A full pack again", () -> on("FULL BATTERY", p -> {
                        synchronized (p.copter) {
                            p.copter.battery = 100;
                        }
                        p.batteryLow = false;
                    }))));
            actions.add(FleetPanel.row(
                    FleetPanel.button("Wind", WIND_MS + " m/s from the west (felt with no GNSS)", () -> on("WIND " + Math.round(WIND_MS) + " M/S", p -> p.wind(WIND_MS, 0))),
                    FleetPanel.button("No wind", "Still air again", () -> on("NO WIND", p -> p.wind(0, 0)))));
            JPanel card = Theme.card(new BorderLayout());
            card.add(actions, BorderLayout.CENTER);
            add(card, BorderLayout.CENTER);
            setOpaque(false);
        }

        /** The picked drone now (null: the wedge isn't up, or it has no drone of that name). */
        private VirtualFleetPhone phone() {
            WedgeDemo w = wedge.get();
            WedgeDrones d = w == null ? null : w.drones();
            return d == null ? null : d.phone(name);
        }

        private void on(String what, java.util.function.Consumer<VirtualFleetPhone> act) {
            VirtualFleetPhone p = phone();
            if (p == null) return;
            act.accept(p);
            WedgeDemo w = wedge.get();
            if (w != null) w.host.log(name + ": " + what + " (demo)");
        }

        /** Its readout's lines as DEMO CONTROLS shows them (tests): armed, mode, volts, height; link; power. */
        String stateText() {
            VirtualFleetPhone p = phone();
            return p == null ? "Not up now." : String.join("   ", readoutOf(p));
        }
    }

    // ------------------------------------------------------------------ for the tests

    JComponent cardComponent() {
        return card;
    }

    WedgeSideView sideViewComponent() {
        return side;
    }

    boolean ticking() {
        return tick.isRunning();
    }
}
