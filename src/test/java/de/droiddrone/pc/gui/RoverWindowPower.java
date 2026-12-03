package de.droiddrone.pc.gui;

import de.droiddrone.common.SleepCheck;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;

import javax.swing.JComponent;
import java.security.SecureRandom;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Round 11 (O1): the window's power steps for a rover, line by line as MainWindow has them, without a window - its
 * connect (the sleeper's record found: PILOT UAV wakes it), askPower after the rover's question (a token, OVERWATCH
 * wanted), refreshPower (the rover's word, keepsWatch, the drone's "link gone" and "awake" branches through
 * {@link RoverWatchSetup}'s rules, the asks) and the autoDisconnect / disconnect that file the sleeper. A real
 * ControlLink to a virtual rover, the window's own RoverWatchSetup and PowerController. One PC each.
 */
final class RoverWindowPower implements AutoCloseable {
    final List<String> log = new CopyOnWriteArrayList<>();
    final PowerController power = new PowerController(new PowerController.Host() {
        @Override public String nameAt(String ip) { return null; }
        @Override public boolean observed(String name) { return false; }
        @Override public void observedCheckIn(String ip, String name) { }
        @Override public void logLater(String line) { log.add(line); }
        @Override public void saveAsleep(String saved) { }
    }, System::currentTimeMillis);
    private final PcConfig config;
    private final VirtualRover rover;
    private final int pcPort;
    final String name, ip;
    volatile ControlLink link;
    volatile RoverDriving driving;
    private volatile boolean on;
    private Thread joystick;
    int token;
    /** autoDisconnect asked by this refresh (the window does it later on its thread). */
    private boolean disconnectAsked;
    int connects, disconnects, starts;
    /** The map window's hub (MainWindow's overwatch): told the token (prepareOverwatch), handed the link's datagrams (connect). */
    volatile de.droiddrone.pc.overwatch.OverwatchHub hub;
    /** A pad is there (SWEEP: A takes each zone). */
    volatile boolean pad;

    final RoverWatchSetup watch = new RoverWatchSetup(new RoverWatchSetup.Host() {
        public RoverDriving driving() { return driving; }
        public boolean padThere() { return pad; }
        public void start() { starts++; askOverwatch(); }
        public void stop() { wakePhone(); }
        public void log(String line) { log.add(line); }
        public void refused(JComponent near, String title, String text) { log.add("refused " + title + " - " + text); }
    });

    RoverWindowPower(PcConfig config, VirtualRover rover, int pcPort) {
        this.config = config;
        this.rover = rover;
        this.pcPort = pcPort;
        this.name = rover.name();
        this.ip = rover.address().getHostAddress();
    }

    /** MainWindow.connect, the parts that matter here: a new link, NORMAL wanted, a sleeper's record -> PILOT UAV wakes it. */
    void connect() throws Exception {
        connects++;
        ControlLink l = new ControlLink(config, rover.address(), rover.port(), pcPort);
        power.linkStarted();
        PowerController.Asleep sleeping = power.asleep(ip);
        if (sleeping != null) { // MainWindow.connect: "the phone sleeps: PILOT UAV wakes it"
            power.phoneAsleep = true;
            power.awaitingWake = true;
            power.phoneOverwatching = sleeping.overwatch();
            power.sleepStartAt = MonoClock.ms() - (System.currentTimeMillis() - sleeping.since());
            power.awaitedIp = sleeping.ip();
            power.sentIntervalMin = sleeping.intervalMin();
            log.add(sleeping.name() + (sleeping.listening() ? " is listening: wakes now." : " wakes at its next check."));
        }
        RoverLinkPort port = new RoverLinkPort() {
            public boolean send(byte id, byte[] p) { return l.sendRover(id, p); }
            public boolean stop() { return true; }
            public boolean go() { return true; }
            public int mode() { return -1; }
            public boolean isGroundVehicle() { return l.isGroundVehicle(); }
        };
        DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, MonoClock::ms, l::nextRoverSeq);
        l.setRoverStateSink(drive::onRoverState);
        driving = new RoverDriving(port, drive, new GamepadInput(new GamepadInput.Source() {
            public List<de.droiddrone.pc.Joystick.Info> pads() { return List.of(); }
            public de.droiddrone.pc.rover.PadState read(de.droiddrone.pc.Joystick.Info pad) { return null; }
            public boolean isPad(de.droiddrone.pc.Joystick.Info info) { return false; }
        }), () -> RoverDriving.Pick.AUTO, MonoClock::ms);
        link = l;
        if (hub != null) l.setOverwatchSink(hub::offer); // MainWindow.connect: the link holds the link port now
        l.start();
        on = true;
        joystick = new Thread(() -> { // the window's joystick thread: the requests' repeats
            while (on) {
                drive.service();
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testJoystick");
        joystick.start();
    }

    /** Connected and the rover's state with its park entry here. */
    void waitReady() throws Exception {
        Waits.waitFor(() -> {
            refreshOnSwing();
            ControlLink l = link;
            RoverDriving d = driving;
            return l != null && l.getState() == ControlLink.State.READY && l.isGroundVehicle() && d != null && d.drive().freshState() != null;
        }, 10_000, "the rover's link READY", log);
    }

    /** askPower(OVERWATCH) past the rover's question (answered): prepareOverwatch's token, then OVERWATCH wanted. */
    void askOverwatch() {
        int t;
        do {
            t = new SecureRandom().nextInt();
        } while (t == 0);
        token = t;
        power.wanted = ControlLink.POWER_OVERWATCH;
        power.askedAt = MonoClock.ms();
        power.notSent();
        power.sentIntervalMin = MainWindow.sentInterval(5, -1, true);
        if (hub != null) hub.watch(name, token, null); // prepareOverwatch: the hub knows its token
        log.add("OVERWATCH asked");
    }

    /** MainWindow.wakePhone. */
    void wakePhone() {
        power.wanted = ControlLink.POWER_NORMAL;
        power.askedAt = MonoClock.ms();
        power.notSent();
        ControlLink l = link;
        if (l != null && power.phoneAsleep) l.setDormant(false);
    }

    /** One window refresh on the window's thread (keepsWatch's start comes there by invokeLater). */
    void refreshOnSwing() {
        try {
            javax.swing.SwingUtilities.invokeAndWait(this::refresh);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** One window refresh: refreshPower's lines for a rover (MainWindow.refreshPower), then a pending autoDisconnect. */
    void refresh() {
        ControlLink l = link;
        if (l == null) return;
        RoverDriving d = driving;
        if (d != null) d.zones().tick(pad); // the joystick thread's poll (RoverDriving): the zones' choosing
        refreshPower(l);
        if (l.getState() == ControlLink.State.READY && !power.phoneAsleep) power.awaitingWake = false; // the refresh's, after refreshPower
        if (disconnectAsked) { // the window's autoDisconnect: later on its thread, only for this same link
            disconnectAsked = false;
            log.add("Disconnected: the rover overwatches.");
            disconnect();
        }
    }

    private void refreshPower(ControlLink l) {
        long now = MonoClock.ms();
        FcTelemetry.PhonePower pp = l.getTelemetry().getPhonePower();
        int reported = pp == null ? -1 : pp.mode();
        boolean ready = l.getState() == ControlLink.State.READY;
        if (ready && watch.keepsWatch(true, power.wanted, power.awaitingWake, now)) return;
        boolean sleepMode = power.wanted == ControlLink.POWER_DEEP_SLEEP || power.wanted == ControlLink.POWER_OVERWATCH;
        if (sleepMode && reported == power.wanted && !power.phoneAsleep && RoverWatchSetup.linkGone(l.isConnected(), l.isGroundVehicle())) {
            power.phoneAsleep = true;
            power.awaitingWake = true;
            power.phoneOverwatching = power.wanted == ControlLink.POWER_OVERWATCH;
            power.sleepStartAt = pp.receivedAt() + pp.sleepInS() * 1000L;
            power.awaitedIp = ip;
            l.setDormant(true, power.phoneOverwatching);
            log.add("overwatches: link ends");
            disconnectAsked = true;
        }
        if (power.phoneAsleep) {
            if (RoverWatchSetup.awake(l.isConnected(), l.isGroundVehicle(), l.isDormant())) {
                power.phoneAsleep = false;
                power.phoneOverwatching = false;
                power.wanted = ControlLink.POWER_NORMAL;
                power.notSent();
                l.setDormant(false);
                l.setHoldConnects(false);
                log.add("awake");
                power.clear(ip);
            }
            return;
        }
        if (ready && power.wanted != reported && now - power.sentAt >= 200) {
            if (power.wanted == ControlLink.POWER_OVERWATCH) l.sendOverwatch(power.sentIntervalMin, 2, 0, token);
            else l.sendPowerMode(power.wanted, power.wanted == ControlLink.POWER_NORMAL ? power.checkIntervalMin : power.sentIntervalMin);
            power.sent(now);
        }
    }

    /** MainWindow.disconnect: a sleeper is filed (it overwatches on), NORMAL wanted, the link closed. */
    void disconnect() {
        ControlLink l = link;
        if (l == null) return;
        disconnects++;
        if (power.phoneAsleep) {
            long since = System.currentTimeMillis() - (MonoClock.ms() - power.sleepStartAt);
            power.remember(new PowerController.Asleep(name, ip, since, power.sentIntervalMin, power.phoneOverwatching));
            log.add(name + (power.phoneOverwatching ? " overwatches on" : " sleeps on"));
        }
        power.wanted = ControlLink.POWER_NORMAL;
        power.phoneAsleep = false;
        power.awaitingWake = false;
        power.phoneOverwatching = false;
        on = false;
        try {
            if (joystick != null) joystick.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        link = null;
        driving = null;
        l.close();
    }

    /** Listed as overwatching (the PHONE list, FLEET, the map read this record). */
    boolean listedOverwatching() {
        PowerController.Asleep a = power.asleep(ip);
        return a != null && a.overwatch() && SleepCheck.isAlways(a.intervalMin());
    }

    @Override
    public void close() {
        disconnect();
    }
}
