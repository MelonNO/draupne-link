package de.droiddrone.pc;

/** Tests in other packages: RcSession's mode switch watch (F-114). */
public final class RcSessionAccess {
    private RcSessionAccess() {
    }

    /** F-118: RcSession.pilotAskedModeSince's rule. */
    public static boolean pilotAskedModeSince(long modeMovedAt, long rescueMovedAt, long since) {
        return RcSession.pilotAskedModeSince(modeMovedAt, rescueMovedAt, since);
    }

    /**
     * Q-37: a pilot session as MainWindow wires an ArduPilot drone's GPS RESCUE and mode switch - on no link (nothing goes
     * out), MonoClock's time, the FC's armed state not known (a new lead: its group's word). Frames: {@link #radio}.
     */
    public static RcSession arduSession(java.util.function.IntConsumer modes) {
        RcSession s = new RcSession(new RcSessionTest.NoLink().link,
                new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4", "axis5", "axis6", "axis7"}), e -> { },
                new RcSession.Inputs(MonoClock::ms, () -> true, () -> false, () -> false, null));
        s.setArduArmGate(4, () -> true);
        s.setModeSwitchIndex(5);
        s.setArduRescue(7, 5, modes);
        return s;
    }

    /** The radio's frame for {@link #arduSession}: ARM on (AUX1), the mode switch (AUX2, -1 .. 1), GPS RESCUE (AUX4). */
    public static Joystick.State radio(float modeSwitch, boolean rescue) {
        return new Joystick.State(new float[]{0, 0, 0, 0f, 1f, modeSwitch, -1f, rescue ? 1f : -1f}, new boolean[0]);
    }

    public static final class Watch {
        private final RcSession.ModeSwitchWatch w = new RcSession.ModeSwitchWatch();

        public void frame(short[] ch, int index, long now) {
            w.frame(ch, index, now);
        }

        public long movedAt() {
            return w.movedAt();
        }

        public int mode() {
            return w.mode();
        }
    }
}
