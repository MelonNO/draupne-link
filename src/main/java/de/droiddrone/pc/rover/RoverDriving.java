package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;

import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Which controller drives a rover - the pad or the radio - and the pad's part of each poll of JoystickService. One per
 * connection; nothing at all for a vehicle that flies (the radio's input goes on exactly as before).
 * <p>
 * The choice ({@link #PICK_KEY}): AUTO (the default) - the pad when one is there, also with a radio plugged in (the
 * pilot drives with the pad); else the radio. A pad that drove and is lost stays the choice (no sticks) until the next
 * connect: never the radio by itself. PAD - the pad, never the radio (the pad gone: no sticks). RADIO - the radio as for a drone (a pad
 * selected as the radio sends nothing: its raw axes are no radio's).
 * A change of controller while sticks go out leaves {@link #SWITCH_GAP_MS} without frames first, so the RC session
 * takes the new one only by its start rule (sticks at rest), never as a quick resume.
 */
public final class RoverDriving {
    public static final String PICK_KEY = "rover.input";

    public enum Pick {
        AUTO, PAD, RADIO;

        /** The saved choice; AUTO when missing or unknown. */
        public static Pick parse(String saved) {
            if (saved != null) for (Pick p : values()) if (p.name().equalsIgnoreCase(saved.trim())) return p;
            return AUTO;
        }
    }

    /** Which controller drives. */
    public enum Use { PAD, RADIO, KEYS }

    /** No frames this long when the controller changes: longer than the RC session's quick resume (2 s). */
    public static final long SWITCH_GAP_MS = 2500;

    /** What a poll gives the RC session when the pad's side decides: a frame, or none (frame null). */
    public record Out(short[] frame) {}

    private static final Out NO_FRAME = new Out(null);

    private final RoverLinkPort port;
    private final DriveInput drive;
    private final GamepadInput pad;
    private final Supplier<Pick> pick;
    private final LongSupplier clock;
    private volatile Use using;
    private long gapUntil;

    public RoverDriving(RoverLinkPort port, DriveInput drive, GamepadInput pad, Supplier<Pick> pick, LongSupplier clock) {
        this.port = port;
        this.drive = drive;
        this.pad = pad;
        this.pick = pick == null ? () -> Pick.AUTO : pick;
        this.clock = clock;
        this.cam = new de.droiddrone.pc.rover.cam.RoverCamControl(port, drive.sets(), clock);
        this.driveSettings = new DriveSettings(drive);
        this.zones = new de.droiddrone.pc.rover.park.RoverZones(drive::freshState, (i, v) -> drive.sets().request(i, v, clock.getAsLong()), clock);
    }

    /** Round 9 (R3): this connection's choosing of a sweep's zones (A takes a zone while the rover asks one). */
    public de.droiddrone.pc.rover.park.RoverZones zones() {
        return zones;
    }

    private final de.droiddrone.pc.rover.park.RoverZones zones;

    /** This connection's driving settings (the speed limits, DRIVE BACK with its confirm). */
    public DriveSettings driveSettings() {
        return driveSettings;
    }

    private final DriveSettings driveSettings;

    /** This connection's warnings (battery LOW / CRITICAL by its pack's count, TILT, NO GPS) - warn only. */
    public RoverWarnings warnings() {
        warnings.tilt(settings.tilt());
        warnings.cellCount(cells()); // round 7: the rover's own count, as set now (never a guess)
        return warnings;
    }

    private final RoverWarnings warnings = new RoverWarnings();

    /** Round 7: the connected vehicle's name (the window's, at connect); null: not known. */
    private volatile String name;

    public void name(String n) {
        name = n == null || n.isBlank() ? null : n;
    }

    public String name() {
        return name;
    }

    /** Round 7: this rover's battery cells, as set for it by its name in this PC's settings (1 - 14; 4 when not set). */
    public int cells() {
        RoverSettings s = settings;
        return RoverBattery.cells(s::other, name);
    }

    /** The camera's control of this connection (PHOTO, LOOK BACK, REC): the pad's buttons and the camera row share it. */
    public de.droiddrone.pc.rover.cam.RoverCamControl cam() {
        return cam;
    }

    /**
     * Pure: who drives, with the keys. The keys only in AUTO, only while KEYS is on and no pad and no radio is there (one
     * source at a time); and only when KEYS was switched on after the last pad or radio was seen - never handed to by
     * itself when one goes away.
     * @param keysUsable KEYS is on, switched on since the last pad or radio was seen
     */
    public static Use decide(Pick pick, boolean padPresent, boolean radioPresent, boolean keysUsable) {
        Use u = decide(pick, padPresent, radioPresent);
        return keysUsable && (pick == null || pick == Pick.AUTO) && !padPresent && !radioPresent ? Use.KEYS : u;
    }

    /** Pure: who drives, by the choice and what is plugged in. */
    public static Use decide(Pick pick, boolean padPresent, boolean radioPresent) {
        return switch (pick == null ? Pick.AUTO : pick) {
            case PAD -> Use.PAD;
            case RADIO -> Use.RADIO;
            case AUTO -> padPresent ? Use.PAD : Use.RADIO;
        };
    }

    /**
     * Each poll, on the joystick thread. Null: not the pad's - the radio's state goes to the RC session as before. Else
     * the pad's frame for the session, or none (Out.frame null: the session hears "no input" and stops the sticks).
     * @param radioState JoystickService's reading of its selected device (null: none)
     * @param selected   JoystickService's selected device (null: none)
     */
    public Out poll(Joystick.State radioState, Joystick.Info selected) {
        long now = clock.getAsLong();
        if (finishing) { // A5: the link ends (DISCONNECT): one centred frame, then none
            if (finished) return port.isGroundVehicle() ? NO_FRAME : null;
            finished = true;
            return port.isGroundVehicle() ? new Out(drive.centredFrame()) : null;
        }
        if (!port.isGroundVehicle()) {
            drive.service();
            using = null;
            return null;
        }
        RoverSettings st = settings;
        pad.curves(st.curves());
        pad.layouts(this::savedLayout, knownDisarmed(now));
        PadReading r = pad.poll(selected, now);
        sayLayout(now);
        zones.tick(pad.present()); // round 9 (R3): the pad gone gives a zones' choosing up; its end said, the last zone starts the watch
        boolean selectedIsPad = selected != null && pad.isPad(selected);
        boolean radioPresent = radioState != null && selected != null && !selectedIsPad;
        lastRadio = radioPresent ? radioState : null;
        lastSelected = radioPresent ? selected : null;
        if (learning) { // CONTROLS learning the radio: its sticks drive nothing (the rover is disarmed for it)
            short[] last = drive.tick(null);
            // R4-5: the sticks' last word is a centred frame (ARM as it went), never their last throttle held by the Pi
            short[] first = last != null ? last : hadInput ? drive.centredFrame() : null;
            hadInput = false;
            drive.service();
            radioMapper.lost();
            drive.radioReset(); // R4-1: after the learning every control must be seen safe first (a switch left on is no flip)
            guardArmWas = guardStopWas = -1;
            java.util.Arrays.fill(guardAuxWas, -1);
            return first != null ? new Out(first) : NO_FRAME;
        }
        Pick p = pick.get();
        // AUTO keeps the pad once it drove: its loss is the pad's (no frames), never the radio's turn
        boolean padThere = pad.present() || using == Use.PAD && p == Pick.AUTO;
        if (padThere || radioPresent) otherSeenAt = now;
        radioThere = radioPresent;
        boolean keysUsable = keys.on() && keys.onAt() > otherSeenAt;
        if (!keysUsable && using == Use.KEYS) keys.clear(null); // not driving: nothing held over for later
        Use want = decide(p, padThere, radioPresent, keysUsable);
        short[] centredFirst = null;
        if (want != using) {
            if (using != null && hadInput) {
                gapUntil = now + SWITCH_GAP_MS; // the old one may have had sticks going out
                // A5: and its last word is a centred frame (ARM as it went) - the rover never keeps its last throttle
                centredFirst = drive.centredFrame();
            }
            drive.cancelAfterArm(); // a controller change is no time for the ARM's own mode ask
            using = want;
        }
        RadioControls controls = st.radio();
        if (!controls.equals(radioControlsUsed)) { // R4-1: SAVE (another assignment): every control seen safe first
            radioControlsUsed = controls;
            radioMapper.lost();
            drive.radioReset();
            guardArmWas = guardStopWas = -1;
            java.util.Arrays.fill(guardAuxWas, -1);
        }
        boolean radioMappedNow = radioPresent && controls.complete() && controls.matches(selected);
        // R4-10: the radio's STOP control (round 4: the self-driving's cancel) and its ARM switch turned OFF work whoever
        // drives (the pad, the keys, the radio itself)
        radioGuard(controls, radioMappedNow ? radioState : null, want == Use.RADIO);
        // round 4: Space cancels a self-driving action whenever KEYS is on - also while the pad or the radio drives (at
        // this poll: no delay added)
        if (want != Use.KEYS && keys.on() && keys.takeCancel()) drive.cancelSelfDriving("Keys");
        if (want == Use.KEYS) {
            hadInput = true;
            drive.source("Keys");
            short[] frame = drive.tick(keys.reading(now));
            if (centredFirst != null) return new Out(centredFirst);
            return now < gapUntil ? NO_FRAME : new Out(frame);
        }
        if (want == Use.RADIO && controls.complete() && !selectedIsPad && (radioPresent ? controls.matches(selected) : hadInput && radioMapped)) {
            // the radio by the pilot's assignment (CONTROLS): the rover's own reading, through DriveInput's rules
            boolean radioWas = hadInput;
            hadInput = radioPresent;
            radioMapped = radioPresent;
            drive.source("Radio");
            if (!radioPresent) radioMapper.lost();
            short[] f = radioPresent || radioWas ? drive.radioTick(radioPresent ? radioMapper.next(radioState, controls) : null) : null;
            if (!radioPresent) {
                drive.service();
                return f != null ? new Out(f) : NO_FRAME; // gone: one centred frame, then none - the rover's link-loss rule stops it
            }
            if (centredFirst != null) return new Out(centredFirst);
            if (frozenHolds(radioState, now, st.frozenStopMs())) return NO_FRAME; // R4-7: the rover holds by its link-loss rule
            return now < gapUntil ? NO_FRAME : new Out(f);
        }
        if (want == Use.RADIO) {
            boolean radioWas = hadInput;
            hadInput = radioPresent;
            short[] last = drive.tick(null); // the pad not driving: its last aim stops, its sticks centred once if it was
            drive.service();
            if (last != null) return new Out(last);
            if (centredFirst != null) return new Out(centredFirst);
            // A5: the radio unplugged while it drove: one centred frame (its ARM as it went) before the sticks stop
            if (radioWas && !radioPresent && using == Use.RADIO) return new Out(drive.centredFrame());
            // a pad selected as the radio is never read as one for a rover: its raw axes through a radio's mapping
            return now < gapUntil || selectedIsPad ? NO_FRAME : null;
        }
        hadInput = r != null;
        drive.source("Pad");
        short[] frame = drive.tick(r);
        if (r != null) camera(r); // round 5: D-pad down LOOK BACK, A TRACK, right-stick click autofocus (PadButtons)
        if (frame != null && r == null) return new Out(frame); // the pad gone: the centred frame goes, gap or not
        if (centredFirst != null) return new Out(centredFirst);
        return now < gapUntil ? NO_FRAME : new Out(frame);
    }

    /** The controller in use had input at the last poll. */
    private boolean hadInput;
    /** The keyboard as a controller (KEYS); when a pad or a radio was last there (the keys never take over from one). */
    private final KeyDrive keys = new KeyDrive();
    private final de.droiddrone.pc.rover.cam.RoverCamControl cam;

    /**
     * Round 5: the pad's camera presses (PadButtons' table): LOOK BACK to this connection's camera control (builder L's);
     * A to the tracking (builder T's call, given here by {@link #trackAction}; until then A does nothing); the right-stick
     * click to the autofocus (builder L's call, given by {@link #focusAction}). No photo, no record button any more.
     */
    private void camera(PadReading r) {
        if (r.pressed(PadButtons.Act.CAM_BACK)) { // LOOK BACK lets go of a tracked target at once (builder T)
            de.droiddrone.pc.rover.track.RoverTracking.of(drive).release("LOOK BACK");
            cam.lookBack();
        }
        Runnable t = track, f = focus;
        boolean zone = zones.takesA(); // round 9 (R3): a sweep's zone asked - A takes it (never TRACK then), View's tap gives up
        if (zone && r.pressed(PadButtons.Act.TRACK)) zones.take();
        if (zone && r.viewPressed()) zones.giveUp("VIEW");
        if (!zone && r.pressed(PadButtons.Act.TRACK) && t != null) t.run();
        if (r.pressed(PadButtons.Act.AUTOFOCUS) && f != null) f.run();
    }

    private volatile Runnable track, focus;

    /** Round 5: what A does - lock onto the picture's centre / let go (builder T's tracking); null: nothing. */
    public void trackAction(Runnable r) {
        track = r;
    }

    /** Round 5: what the right-stick click does - autofocus at the picture's centre (builder L's); null: nothing. */
    public void focusAction(Runnable r) {
        focus = r;
    }
    private long otherSeenAt = Long.MIN_VALUE + 1;
    private volatile boolean radioThere;
    /** This PC's rover settings (the radio's assignment, the pad's curves); none until the window gives them. */
    private volatile RoverSettings settings = RoverSettings.inMemory();
    private final RadioMapper radioMapper = new RadioMapper();
    private volatile Joystick.State lastRadio;
    private volatile Joystick.Info lastSelected;
    private volatile boolean learning;
    /** R4-7: the radio's raw state when it last changed by a bit, and whether its frames are held back now. */
    private float[] frozenAxes;
    private boolean[] frozenButtons;
    private long frozenSince;
    private boolean frozenStopped;

    /**
     * R4-7: an armed rover whose radio input has not changed by a single bit for the limit (radio.frozenStopS; 0: off)
     * gets no frames - its link-loss rule holds it - until the input moves again; said once each way. A live radio's
     * gimbals always jitter; a hung USB repeats the same state forever.
     */
    private boolean frozenHolds(Joystick.State s, long now, long limitMs) {
        boolean changed = frozenAxes == null || !java.util.Arrays.equals(s.axes(), frozenAxes)
                || !java.util.Arrays.equals(s.buttons(), frozenButtons);
        if (changed) {
            frozenAxes = s.axes() == null ? null : s.axes().clone();
            frozenButtons = s.buttons() == null ? null : s.buttons().clone();
            frozenSince = now;
        }
        de.droiddrone.rover.RoverWire.State rs = drive.freshState(now);
        boolean armed = rs != null && rs.has(de.droiddrone.rover.RoverWire.FLAG_ARMED);
        boolean frozen = limitMs > 0 && armed && now - frozenSince > limitMs;
        if (frozen && !frozenStopped) port.event("RADIO FROZEN " + limitMs / 1000 + " s while armed - sticks stopped, the rover holds until the radio moves.");
        else if (!frozen && frozenStopped) port.event("Radio moves again - sticks resumed.");
        frozenStopped = frozen;
        return frozen;
    }

    /** R4-7: the radio's frames are held back now (frozen). */
    public boolean radioFrozen() {
        return frozenStopped;
    }

    /** R4-10: the radio's STOP and ARM switch at the last poll (1 on, 0 off, -1 not seen yet: a first look only notes). */
    private int guardArmWas = -1, guardStopWas = -1;

    /**
     * R4-10: whoever drives, the radio's STOP control turned on cancels a self-driving action (round 4: HOLD only then)
     * and its ARM switch turned OFF is DISARM -
     * ARM OFF from any source always works. Edges only (a radio plugged in with its switch off disarms nothing); while
     * the radio itself drives its ARM is DriveInput's (radioTick), its STOP still here.
     */
    private void radioGuard(RadioControls c, Joystick.State s, boolean radioDrives) {
        if (s == null || !c.complete()) {
            guardArmWas = guardStopWas = -1;
            java.util.Arrays.fill(guardAuxWas, -1);
            return;
        }
        if (c.stop() != null) { // round 4: the radio's STOP control cancels a self-driving action (nothing else)
            int on = c.stop().on(s) ? 1 : 0;
            if (guardStopWas == 0 && on == 1) drive.cancelSelfDriving("Radio");
            guardStopWas = on;
        }
        int arm = c.arm().on(s) ? 1 : 0;
        if (guardArmWas == 1 && arm == 0 && !radioDrives) drive.disarm("Radio ARM off");
        guardArmWas = arm;
        // round 3: the radio's switches (front diff, rear diff, lights; round 4: no gear) ask their position on a change,
        // as the pad's X / B / A ask theirs - a first look (after a learning, a SAVE, the radio's return) only notes
        for (int i = 0; i < guardAuxWas.length; i++) {
            RadioControls.Binding b = c.aux(i);
            if (b == null) {
                guardAuxWas[i] = -1;
                continue;
            }
            int on = b.on(s) ? 1 : 0;
            if (guardAuxWas[i] >= 0 && on != guardAuxWas[i]) drive.askAux(i, on == 1);
            guardAuxWas[i] = on;
        }
    }

    /** Round 3: the radio's four switches at the last poll (1 on, 0 off, -1 not seen yet: a first look only notes). */
    private final int[] guardAuxWas = {-1, -1, -1, -1};

    /** The radio drove by the pilot's assignment at the last poll (its loss is then this path's: centred once, then none). */
    private boolean radioMapped;
    /** The assignment the radio was last read by (R4-1: another one starts over: every control seen safe first). */
    private RadioControls radioControlsUsed;
    /** A5: the link is being closed: one centred frame, then none (finish). */
    private volatile boolean finishing, finished;

    /**
     * A5: the link is about to be closed (DISCONNECT): the next poll sends one centred frame (ARM as it went), then none;
     * no GO by itself any more. Returns at once; finished() says when the frame has gone.
     */
    public void finish() {
        drive.cancelAfterArm();
        finishing = true;
    }

    /** The centred frame asked by finish has gone to the RC session. */
    public boolean finished() {
        return finished;
    }

    /** The keys (the window feeds them, the pilot switches them on). */
    public KeyDrive keys() {
        return keys;
    }

    /** KEYS is on but a pad or a radio is there (or was, since it was switched on): the keys do not drive. */
    public boolean keysBlocked() {
        return keys.on() && using != Use.KEYS;
    }

    /** This PC's rover settings (the window's, at connect). */
    public void settings(RoverSettings s) {
        if (s != null) settings = s;
    }

    public RoverSettings settings() {
        return settings;
    }

    /** The radio's state at the last poll and its device (null: no radio) - for CONTROLS. */
    public Joystick.State radioState() {
        return lastRadio;
    }

    /** Round 3: the pad's state at its last poll (null: none read) - the rover calibration's pad picture. */
    public PadState padState() {
        return pad == null ? null : pad.lastState();
    }

    /** Round 10: the pad read last (its layout is kept under its name and id); null: none yet. */
    public Joystick.Info padDevice() {
        return pad.device();
    }

    /** Round 10: the layout the pad drives by now (the OSD's words name its controls). */
    public PadLayout padLayout() {
        return pad.layout();
    }

    /**
     * Round 10: another pad layout may take effect now - the rover KNOWN disarmed: a fresh state that says so and no ARM
     * asked (never under a driving pilot; with no word from the rover, the layout in use stays).
     */
    private boolean knownDisarmed(long now) {
        de.droiddrone.rover.RoverWire.State s = drive.freshState(now);
        return !drive.armOn() && s != null && !s.has(de.droiddrone.rover.RoverWire.FLAG_ARMED);
    }

    /** The saved line last read for a pad, that pad, and what it gave (read again only when the line changes). */
    private String layoutLine;
    private Joystick.Info layoutPad;
    private PadLayout layoutRead = PadLayout.DEFAULT;
    /** What the log was told last: the layout in use, and the newer one waiting for a disarmed rover. */
    private PadLayout layoutSaid = PadLayout.DEFAULT, waitingSaid;

    /** Round 10: this PC's saved layout for that pad; none: the default; one not usable: the default, said once in the log. */
    private PadLayout savedLayout(Joystick.Info p) {
        String line = settings.other(PadLayout.key(p));
        if (java.util.Objects.equals(line, layoutLine) && p.sameDevice(layoutPad)) return layoutRead;
        layoutLine = line;
        layoutPad = p;
        PadLayout.Parsed parsed = PadLayout.parse(line, p);
        layoutRead = parsed.layout();
        if (parsed.problem() != null) port.event("Pad: its saved layout is not used (" + parsed.problem() + ") - the default layout drives.");
        return layoutRead;
    }

    /** The log hears when another layout drives, and once when a newer one waits for the rover to be disarmed. */
    private void sayLayout(long now) {
        PadLayout inUse = pad.layout();
        if (!inUse.equals(layoutSaid)) {
            layoutSaid = inUse;
            port.event(inUse.equals(PadLayout.DEFAULT) ? "Pad: the default layout drives." : "Pad: its saved layout drives (the calibration's).");
        }
        PadLayout waiting = layoutPad != null && !layoutRead.equals(inUse) ? layoutRead : null;
        if (waiting != null && !waiting.equals(waitingSaid)) port.event("Pad: a new layout - it drives once the rover is disarmed.");
        waitingSaid = waiting;
    }

    public Joystick.Info radioDevice() {
        return lastSelected;
    }

    /**
     * CONTROLS is learning the radio's controls: no frames from any controller meanwhile (an armed rover would hold by its
     * link-loss rule; CONTROLS opens only on a disarmed one).
     */
    public void learning(boolean on) {
        learning = on;
    }

    public boolean learning() {
        return learning;
    }

    /** R4-5: LEARN may start only on a rover KNOWN disarmed now (a fresh ROVER_STATE that says so); null: it may, else why not. */
    public String learnRefused() {
        de.droiddrone.rover.RoverWire.State s = drive.freshState();
        if (s == null) return "no word from the rover";
        if (s.has(de.droiddrone.rover.RoverWire.FLAG_ARMED)) return "disarm the rover first";
        return null;
    }

    /** A radio (a joystick that is not a pad) was there at the last poll. */
    public boolean radioPresent() {
        return radioThere;
    }

    /** Who drives now (null: not a rover, or not decided yet). */
    public Use using() {
        return using;
    }

    public DriveInput drive() {
        return drive;
    }

    /** A pad is there now, and its name. */
    public boolean padPresent() {
        return pad.present();
    }

    public String padName() {
        return pad.name();
    }

    /** The link to this rover (the screen asks it whether the vehicle drives). */
    public RoverLinkPort port() {
        return port;
    }
}
