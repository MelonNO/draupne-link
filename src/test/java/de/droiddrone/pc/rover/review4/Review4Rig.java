package de.droiddrone.pc.rover.review4;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RadioControls;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.RoverSets;
import de.droiddrone.pc.rover.RoverSettings;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.util.ArrayList;
import java.util.List;

/**
 * Review R4 (2026-12-02): one connection's driving as the window has it - RoverDriving with its DriveInput, made-up pads,
 * a TX16S assigned through CONTROLS (RoverSettings), and a rover that says its state five times a second. No link, no
 * socket, no window: the frames RoverDriving gives the RC session are looked at directly.
 */
final class Review4Rig {
    static final Joystick.Info TX16S = new Joystick.Info(2, "EdgeTX Radiomaster TX16S Joystick", "tx-guid");
    static final Joystick.Info PAD = new Joystick.Info(0, "Xbox Controller", "pad-guid");
    /** The assignment: steering axis 0, throttle axis 2, ARM switch axis 4, MANUAL / SPEED button 3. */
    static final RadioControls ASSIGNED = RadioControls.parse("steer=a0+;throttle=a2+;arm=a4+;speed=b3+;device=" + TX16S.name());
    /** Index of the ARM channel in the frame (Layout.DEFAULT: AUX1), and of the throttle. */
    static final int ARM_CH = 4, THROTTLE_CH = 3;

    /** What the rover is asked over its link. */
    static final class Port implements RoverLinkPort {
        final List<RoverWire.Set> sets = new ArrayList<>();
        final List<Integer> asked = new ArrayList<>();
        int mode = RoverRules.MODE_HOLD, gos, stops;

        @Override
        public boolean send(byte packetId, byte[] payload) {
            if (packetId == RoverWire.ROVER_SET) sets.add(RoverWire.Set.decode(payload, 0, payload.length));
            return true;
        }

        @Override
        public boolean stop() {
            stops++;
            return true;
        }

        @Override
        public boolean go() {
            gos++;
            return true;
        }

        @Override
        public boolean stickMode(int m) {
            asked.add(m);
            return true;
        }

        @Override
        public int mode() {
            return mode;
        }

        @Override
        public boolean isGroundVehicle() {
            return true;
        }

        boolean disarmAsked() {
            return sets.stream().anyMatch(s -> s != null && s.item == RoverWire.SET_DISARM);
        }
    }

    /** One pad that is there or not. */
    static final class Pads implements GamepadInput.Source {
        boolean there;
        PadState state = PadState.rest();

        @Override
        public List<Joystick.Info> pads() {
            return there ? List.of(PAD) : List.of();
        }

        @Override
        public PadState read(Joystick.Info pad) {
            return there && pad.sameDevice(PAD) ? state : null;
        }

        @Override
        public boolean isPad(Joystick.Info device) {
            return device.sameDevice(PAD);
        }
    }

    final Port port = new Port();
    final Pads pads = new Pads();
    final RoverSettings settings = RoverSettings.inMemory();
    long now = 70_000;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, RoverSets.counter(21)),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
    /** The radio as the joystick service reads it (null: unplugged). At rest: centred, ARM off, MANUAL. */
    Joystick.State radio = tx16s(0, 0, 0, 0, -1f, -1f);
    RoverWire.State roverSays = state(false);
    long saidAt;

    Review4Rig() {
        settings.radio(ASSIGNED);
        driving.settings(settings);
        says(roverSays);
    }

    void says(RoverWire.State s) {
        roverSays = s;
        driving.drive().onRoverState(s);
        saidAt = now;
    }

    /** One poll of the joystick thread (4 ms on); the rover's state comes again every 200 ms. */
    RoverDriving.Out poll() {
        now += 4;
        if (now - saidAt >= 200) says(roverSays);
        return driving.poll(radio, radio == null ? null : TX16S);
    }

    RoverDriving.Out pollFor(long ms) {
        RoverDriving.Out o = null;
        for (long end = now + ms; now < end; ) o = poll();
        return o;
    }

    /** Unlocked, disarmed or armed, with the Pi's driving entry and a GPS position. */
    static RoverWire.State state(boolean armed) {
        RoverWire.State s = new RoverWire.State();
        s.flags = (armed ? RoverWire.FLAG_ARMED : 0) | RoverWire.FLAG_FC_LINK;
        s.throttleLimitPct = 40;
        for (int i = 0; i < RoverWire.AUX_COUNT; i++) s.aux[i] = RoverWire.POS_OFF;
        RoverDriveWire.State d = new RoverDriveWire.State();
        d.flags = RoverDriveWire.FLAG_POSITION_OK;
        s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        return s;
    }

    /** A TX16S as EdgeTX shows it: 8 axes, 24 buttons. */
    static Joystick.State tx16s(float... axes) {
        float[] a = new float[8];
        System.arraycopy(axes, 0, a, 0, Math.min(axes.length, 8));
        return new Joystick.State(a, new boolean[24]);
    }

    static Joystick.State with(Joystick.State s, int axis, float v) {
        float[] a = s.axes().clone();
        a[axis] = v;
        return new Joystick.State(a, s.buttons().clone());
    }

    static Joystick.State button(Joystick.State s, int b, boolean down) {
        boolean[] x = s.buttons().clone();
        x[b] = down;
        return new Joystick.State(s.axes().clone(), x);
    }
}
