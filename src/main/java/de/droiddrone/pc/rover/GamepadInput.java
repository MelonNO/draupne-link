package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import org.lwjgl.glfw.GLFWGamepadState;

import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.glfw.GLFW.*;

/**
 * The Xbox-style pad through GLFW's gamepad API (glfwJoystickIsGamepad / glfwGetGamepadState): GLFW's own mapping
 * gives every such pad the same layout. Called on the joystick thread only (GLFW's rule), each poll of JoystickService.
 * <p>
 * Once a pad is in use only that device is read again (as JoystickService keeps to its radio): gone, there is no
 * reading until it (or one of the same kind) is back. The mapping itself is PadMapper's, without GLFW.
 */
public final class GamepadInput {
    /** Where pads come from: GLFW, or made-up ones in tests. */
    public interface Source {
        /** The devices GLFW calls gamepads now. */
        List<Joystick.Info> pads();

        /** This pad's state wherever it is now; null when it is gone or unreadable. */
        PadState read(Joystick.Info pad);

        /** This device is a gamepad (not a radio). */
        boolean isPad(Joystick.Info device);
    }

    /** The pad list is read this often while a pad is in use, and this often while none is. */
    static final long LIST_EVERY_MS = 1000, LIST_LOST_MS = 250;

    private final Source source;
    private final PadMapper mapper = new PadMapper();
    private List<Joystick.Info> pads = List.of();
    private long nextList;
    private Joystick.Info pad;
    private volatile boolean present;
    private volatile String name;
    /** The pad's state at the last poll (null: none) - the camera's buttons are read from it (RoverCamPad). */
    private volatile PadState lastState;

    public GamepadInput(Source source) {
        this.source = source;
    }

    /** The test bench's made-up pads (null: none - GLFW's, as in the app). Set before a connection is made. */
    private static volatile Source standIn;

    /** The test bench only: pads from here instead of GLFW (null: GLFW's again). The app itself never calls it. */
    public static void use(Source pads) {
        standIn = pads;
    }

    /** GLFW's pads - the bench's made-up ones when it set some (use), none when its devices aren't GLFW's (Joystick.use). */
    public static GamepadInput glfw() {
        Source bench = standIn;
        if (bench != null) return new GamepadInput(bench);
        return new GamepadInput(Joystick.isGlfw() ? new Glfw() : new None());
    }

    /**
     * One poll: the reading, or null when no pad is there.
     * @param radio the device JoystickService has selected (null: none): if it is a pad, that is the pad
     */
    public PadReading poll(Joystick.Info radio, long now) {
        if (now >= nextList) {
            pads = source.pads();
            nextList = now + (present ? LIST_EVERY_MS : LIST_LOST_MS);
        }
        if (pad == null) {
            if (radio != null && contains(pads, radio)) pad = radio;
            else if (!pads.isEmpty()) pad = pads.get(0);
        }
        PadState s = pad == null ? null : source.read(pad);
        lastState = s;
        if (s == null) {
            if (present) {
                mapper.lost();
                nextList = Math.min(nextList, now + LIST_LOST_MS);
            }
            present = false;
            pad = null; // A2: that joystick id is gone - the next pad found is taken anew (its triggers trusted afresh)
            return null;
        }
        present = true;
        name = pad.name();
        device = pad;
        // round 10: the pad's own layout - at the connection's first reading, later only when a change may be made now
        java.util.function.Function<Joystick.Info, PadLayout> f = layoutFor;
        if (f != null && (!layoutTaken || layoutMayChange)) {
            mapper.layout(f.apply(pad));
            layoutTaken = true;
        }
        return mapper.next(s, now);
    }

    /** The pilot's trigger curve and steering expo for the pad's mapping (null: straight). */
    public void curves(PadMapper.Curves c) {
        mapper.curves(c);
    }

    private java.util.function.Function<Joystick.Info, PadLayout> layoutFor;
    private boolean layoutMayChange, layoutTaken;
    private volatile Joystick.Info device;

    /**
     * Round 10: where the pad's layout comes from (RoverDriving: this PC's saved one for that pad, the default when none),
     * and whether another layout than the one in use may be taken at the next poll (the rover known disarmed). The first
     * reading of this connection always takes its pad's layout. Joystick thread, before {@link #poll}.
     */
    public void layouts(java.util.function.Function<Joystick.Info, PadLayout> layoutFor, boolean mayChange) {
        this.layoutFor = layoutFor;
        this.layoutMayChange = mayChange;
    }

    /** Round 10: the layout the pad is read by now (the default until one is given). */
    public PadLayout layout() {
        return mapper.layout();
    }

    /** Round 10: the pad read last (null: none yet) - its layout is kept under its name and id. */
    public Joystick.Info device() {
        return device;
    }

    /** The pad's state at the last poll, null when none was read. */
    public PadState lastState() {
        return lastState;
    }

    /** A pad is there and read now. */
    public boolean present() {
        return present;
    }

    /** The pad's name (GLFW's), or null. */
    public String name() {
        return name;
    }

    /** This device (the radio JoystickService chose, say) is a pad. */
    public boolean isPad(Joystick.Info device) {
        return device != null && source.isPad(device);
    }

    private static boolean contains(List<Joystick.Info> list, Joystick.Info d) {
        for (Joystick.Info i : list) if (i.sameDevice(d)) return true;
        return false;
    }

    /** No pads (the test bench's devices are not GLFW's). */
    static final class None implements Source {
        @Override
        public List<Joystick.Info> pads() {
            return List.of();
        }

        @Override
        public PadState read(Joystick.Info pad) {
            return null;
        }

        @Override
        public boolean isPad(Joystick.Info device) {
            return false;
        }
    }

    /** The real thing; GLFW is initialised by Joystick.init on this same thread. */
    static final class Glfw implements Source {
        /** Made on first read, on the joystick thread: nothing of LWJGL is touched before a ground vehicle polls. */
        private GLFWGamepadState buf;

        @Override
        public List<Joystick.Info> pads() {
            List<Joystick.Info> found = new ArrayList<>();
            for (int jid = GLFW_JOYSTICK_1; jid <= GLFW_JOYSTICK_LAST; jid++) {
                if (glfwJoystickPresent(jid) && glfwJoystickIsGamepad(jid)) found.add(info(jid));
            }
            return found;
        }

        private static Joystick.Info info(int jid) {
            return new Joystick.Info(jid, glfwGetJoystickName(jid), glfwGetJoystickGUID(jid));
        }

        @Override
        public PadState read(Joystick.Info pad) {
            // A2: this joystick id only, while it is there - a second pad of the same kind (same GUID and name) is never
            // read as this one
            int jid = pad.id();
            if (!(glfwJoystickPresent(jid) && glfwJoystickIsGamepad(jid) && pad.sameDevice(info(jid)))) return null;
            if (buf == null) buf = GLFWGamepadState.create();
            if (!glfwGetGamepadState(jid, buf)) return null;
            float[] axes = new float[PadState.AXES];
            for (int i = 0; i < axes.length; i++) axes[i] = buf.axes(i);
            boolean[] buttons = new boolean[PadState.BUTTONS];
            for (int i = 0; i < buttons.length; i++) buttons[i] = buf.buttons(i) == GLFW_PRESS;
            return new PadState(axes, buttons);
        }

        @Override
        public boolean isPad(Joystick.Info device) {
            int jid = device.id();
            return glfwJoystickPresent(jid) && glfwJoystickIsGamepad(jid) && device.sameDevice(info(jid));
        }
    }
}
