package de.droiddrone.pc.air.virt;

import de.droiddrone.common.group.FleetIntent;
import de.droiddrone.common.group.FleetSpeeds;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.air.V2;

/**
 * A kinematic ArduPilot copter for the fleet's virtual flights (no flight controller code, no physics beyond a point
 * mass): it flies what a {@link FleetIntent} asks the way ArduPilot Copter's modes do, within speed, climb, descent
 * and acceleration limits. GUIDED: to the target, braking in time. LOITER: holds the place it had when it got there.
 * ALT_HOLD: holds its height, drifts with the wind (no position hold - what a drone without GNSS does with centred
 * sticks). RTL: climbs to max(its height, home + RTL_ALT) where it is, flies to its rally point at that height, comes
 * down and lands. LAND: straight down (drifting without GNSS). PILOT: the lead, flown to a point the test's pilot
 * gives each tick. Without GNSS every position mode becomes ALT_HOLD (ArduPilot's EKF failsafe would do no better).
 * <p>
 * Positions are metres east / north of the airspace's reference place; u is the height above sea level.
 */
public final class VirtualCopter {
    public enum Mode { GUIDED, LOITER, ALT_HOLD, RTL, LAND, PILOT }

    public final String id;
    public double e, n, u, ve, vn, vu;
    public double homeE, homeN, homeAmsl;
    public double rallyE, rallyN;
    public double battery = 100, drainPerS = 0;
    public boolean gnssOk = true, landed;
    /**
     * Its limits as Drone setup sets them on the drones (FleetSpeeds, 2026-11-24): top speed WPNAV_SPEED, climb and
     * descent WPNAV_SPEED_UP / _DN. Before, 15 / 2.5 / 1.5 m/s - ArduPilot's numbers until that day's speed raise, which
     * changed the drones and not this model: plans proven here were not the ones flown. 2026-11-26 (Q-98): descent 3.
     */
    public double maxSpeed = FleetSpeeds.FOLLOWER_TOP_MS, climb = FleetSpeeds.CLIMB_MS, descent = FleetSpeeds.DESCENT_MS,
            landSpeed = 1.5, accel = 3;
    /** GUIDED's speed when the intent names none (ArduPilot's WPNAV_SPEED). */
    public double guidedSpeed = FleetSpeeds.FOLLOWER_TOP_MS;
    /** The pilot's lead in LOITER / POS HOLD: LOIT_SPEED. */
    public double pilotSpeed = FleetSpeeds.LEAD_TOP_MS;
    /** RTL's way home: RTL_SPEED. */
    public double rtlSpeed = FleetSpeeds.RTL_MS;
    /**
     * 2026-11-26 (F-194, lab-wedge-discard): ArduPilot's braking as the lab's SITL flies a GUIDED target - its acceleration
     * reached and left at its jerk (PSC_NE_JERK, 5 m/s^3; SITL's own targets in its logs: 0.5 m/s^2 more each 0.1 s, at
     * most WP_ACC's 4) and its height changed at WP_ACC_Z (1 m/s^2: a step of 10 m down in 6 - 6.5 s). NaN, the model's
     * way before: a point mass at accel, every change of it at once, its height too - in the wave it stopped on its new
     * place and was down at its height long before ArduPilot is (SITL ran 2 - 4 m past the place, still coming down), so
     * what the lab measured at the moves' ends never showed here. {@link #brakingAsArduPilot}.
     */
    public double jerk = Double.NaN, accelU = Double.NaN;
    /** Its horizontal acceleration now (east, north): kept only with a {@link #jerk}. */
    private double ae, an;

    /**
     * 2026-11-26 (F-194): braking as the lab's SITL drones do - WP_ACC 4 m/s^2, PSC_NE_JERK 5 m/s^3, and their height
     * changes at WP_ACC_Z: Drone setup's {@link FleetSpeeds#VERT_ACCEL_MS2} since Q-98 (2.5 m/s^2; ArduPilot's own 1 before,
     * {@link #ARDUPILOT_ACCEL_Z_MS2}).
     */
    public VirtualCopter brakingAsArduPilot() {
        accel = 4;
        jerk = 5;
        accelU = FleetSpeeds.VERT_ACCEL_MS2;
        return this;
    }

    /** ArduPilot's own WP_ACC_Z (WPNAV_ACCEL_Z 100 cm/s^2), m/s^2: the lab's drones before Q-98 (2026-11-26). */
    public static final double ARDUPILOT_ACCEL_Z_MS2 = 1;

    /**
     * 2026-11-26 (Q-99 flyable demo): which way it points, compass degrees - the pilot's yaw stick turns it ({@link #sticks});
     * in the other modes it turns to where it flies, as ArduPilot's WP_YAW_BEHAVIOR does, so the OSD's heading and the
     * map's arrow look right. Its lean ({@link #rollDeg}, {@link #pitchDeg}) from its acceleration and speed, for the OSD's
     * horizon and the camera.
     */
    public double headingDeg;
    private double rollDeg, pitchDeg;
    /** Q-99: the pilot's yaw at full stick (deg/s), a turn to the course's rate (deg/s), the lean per m/s of speed (deg). */
    public static final double STICK_YAW_DEGS = 90, COURSE_TURN_DEGS = 90, LEAN_PER_MS = 1.2;
    /** Q-99: the sticks never take it higher than this over its home (m): a demo drone stays in sight. */
    public static final double STICKS_MAX_AGL = 300;
    /** Q-99: the sticks were out of the middle at the last {@link #sticks} (its stop point is set as they come back). */
    private boolean sticksMoving, climbMoving;

    private Mode mode = Mode.LOITER;
    private double tgtE, tgtN, tgtU, tgtSpeed, tgtVe, tgtVn;
    private double rtlAltRel;
    private int rtlPhase;
    private FleetIntent last = FleetIntent.NOTHING;
    /** The PC's view without GNSS: a dead-reckoning estimate drifting off, and how sure it is. */
    private double biasE, biasN, gnssLostAtS = -1;
    private final double biasDirDeg;

    public VirtualCopter(String id, double e, double n, double u, double groundAmsl, long seed) {
        this.id = id;
        this.e = e;
        this.n = n;
        this.u = u;
        homeE = e;
        homeN = n;
        homeAmsl = groundAmsl;
        rallyE = e;
        rallyN = n;
        landed = u <= groundAmsl + 0.01;
        tgtE = e;
        tgtN = n;
        tgtU = u;
        biasDirDeg = new java.util.Random(seed ^ id.hashCode()).nextDouble() * 360;
    }

    public Mode mode() {
        return mode;
    }

    public V2 pos() {
        return new V2(e, n);
    }

    /** The pilot flies the lead: to this point at this height (each tick), at up to maxSpeed. */
    public void pilot(double toE, double toN, double toU) {
        mode = Mode.PILOT;
        last = FleetIntent.NOTHING;
        tgtE = toE;
        tgtN = toN;
        tgtU = toU;
        tgtVe = 0;
        tgtVn = 0;
        tgtSpeed = Math.min(maxSpeed, pilotSpeed);
        if (landed && toU > u + 0.5) landed = false;
    }

    /**
     * 2026-11-26 (Q-99 flyable demo): one step (dt s) of the pilot's sticks as ArduPilot's LOITER / POS HOLD fly them.
     * fwd / right (-1..1, along its heading): a velocity up to pilotSpeed (the lead's top speed, FleetSpeeds), braked once
     * centred and held where it stopped. climb (-1..1): a climb or descent at its limits, the height held at the middle,
     * never over {@link #STICKS_MAX_AGL}; down to the ground it lands. yaw (-1..1): turns it. Landed: only a climb takes
     * it off. Called before {@link #step}; the caller says whether the sticks may fly it (armed, a stick mode).
     */
    public void sticks(double fwd, double right, double climbStick, double yaw, double dt) {
        if (landed && climbStick <= 0) return;
        if (mode != Mode.PILOT) { // into the sticks where it is: it holds its place and height until they move
            mode = Mode.PILOT;
            last = FleetIntent.NOTHING;
            tgtE = e;
            tgtN = n;
            tgtU = u;
            tgtVe = 0;
            tgtVn = 0;
            sticksMoving = climbMoving = false;
        }
        tgtSpeed = Math.min(maxSpeed, pilotSpeed);
        if (landed) landed = false; // the throttle up: off the ground
        headingDeg = norm360(headingDeg + Math.max(-1, Math.min(1, yaw)) * STICK_YAW_DEGS * dt);
        double h = Math.toRadians(headingDeg);
        double we = (Math.sin(h) * fwd + Math.cos(h) * right) * tgtSpeed, wn = (Math.cos(h) * fwd - Math.sin(h) * right) * tgtSpeed;
        double w = Math.hypot(we, wn);
        if (w > 1e-6) {
            // a point ahead at the speed wanted: far enough that the braking curve (horizontal) lets it fly that fast
            double ahead = Math.max(w / 1.2, w * w / (2 * accel * 0.8)) + 0.5;
            tgtE = e + we / w * ahead;
            tgtN = n + wn / w * ahead;
            sticksMoving = true;
        } else if (sticksMoving) { // back in the middle: it brakes, and holds where it stops
            tgtE = e + ve * Math.abs(ve) / (2 * accel);
            tgtN = n + vn * Math.abs(vn) / (2 * accel);
            sticksMoving = false;
        }
        double au = Double.isNaN(accelU) ? accel : accelU;
        if (Math.abs(climbStick) > 1e-6) {
            tgtU = u + climbStick * (climbStick > 0 ? climb : descent);
            climbMoving = true;
        } else if (climbMoving) {
            tgtU = u + vu * Math.abs(vu) / (2 * au);
            climbMoving = false;
        }
        tgtU = Math.min(tgtU, homeAmsl + STICKS_MAX_AGL);
    }

    public double rollDeg() {
        return rollDeg;
    }

    /** Nose up positive (MAVLink's sign). */
    public double pitchDeg() {
        return pitchDeg;
    }

    private static double norm360(double deg) {
        double d = deg % 360;
        return d < 0 ? d + 360 : d;
    }

    /** Take off straight up to this height (a reserve's launch climb, in its cleared column). */
    public void climbTo(double toU) {
        mode = Mode.GUIDED;
        last = FleetIntent.NOTHING;
        tgtE = e;
        tgtN = n;
        tgtVe = 0;
        tgtVn = 0;
        tgtU = toU;
        tgtSpeed = guidedSpeed;
        landed = false;
    }

    /** What the phone asked; only a change does anything (the phone commands on change, as the real one does). */
    public void apply(FleetIntent i, double refLat, double refLon) {
        if (i == null || i.kind == FleetIntent.NONE || landed) return;
        if (sameAs(i)) return;
        last = i;
        switch (i.kind) {
            case FleetIntent.LOITER:
                mode = Mode.LOITER;
                tgtVe = 0;
                tgtVn = 0;
                tgtE = e + ve * Math.abs(ve) / (2 * accel);
                tgtN = n + vn * Math.abs(vn) / (2 * accel);
                tgtU = u;
                break;
            case FleetIntent.GUIDED:
                mode = Mode.GUIDED;
                tgtE = GeoLocal.east(refLat, refLon, i.lat, i.lon);
                tgtN = GeoLocal.north(refLat, refLon, i.lat, i.lon);
                tgtU = i.altAmsl;
                tgtSpeed = Double.isNaN(i.speedMs) || i.speedMs <= 0 ? guidedSpeed : Math.min(maxSpeed, i.speedMs);
                tgtVe = Double.isNaN(i.velE) ? 0 : i.velE;
                tgtVn = Double.isNaN(i.velN) ? 0 : i.velN;
                break;
            case FleetIntent.ALT_HOLD:
                mode = Mode.ALT_HOLD;
                tgtU = u;
                break;
            case FleetIntent.RTL:
                mode = Mode.RTL;
                rtlAltRel = i.rtlAltRelM;
                rtlPhase = 0;
                break;
            case FleetIntent.LAND:
                mode = Mode.LAND;
                tgtE = e;
                tgtN = n;
                break;
            default:
                break; // SMART_RTL / RESUME: not used by followers
        }
    }

    private boolean sameAs(FleetIntent i) {
        if (i.kind != last.kind) return false;
        if (i.kind != FleetIntent.GUIDED) return i.kind != FleetIntent.RTL || i.rtlAltRelM == last.rtlAltRelM;
        return i.lat == last.lat && i.lon == last.lon && i.altAmsl == last.altAmsl && i.speedMs == last.speedMs
                && Double.compare(i.velE, last.velE) == 0 && Double.compare(i.velN, last.velN) == 0;
    }

    /** The PC's estimate of where it is: the truth with GNSS, a drifting dead-reckoning guess without. */
    public V2 estimate() {
        return gnssOk ? pos() : new V2(e + biasE, n + biasN);
    }

    /** How sure the estimate is, metres (0 with GNSS): grows by 0.5 m/s from 2 m. */
    public double errorM(double nowS) {
        return gnssOk || gnssLostAtS < 0 ? 0 : 2 + 0.5 * (nowS - gnssLostAtS);
    }

    public void setGnss(boolean ok, double nowS) {
        if (ok == gnssOk) return;
        gnssOk = ok;
        gnssLostAtS = ok ? -1 : nowS;
        biasE = 0;
        biasN = 0;
    }

    /** One step of dt seconds in this wind (m/s east / north), over ground at groundAmsl. */
    public void step(double dt, double windE, double windN, double groundAmsl) {
        double ve0 = ve, vn0 = vn;
        fly(dt, windE, windN, groundAmsl);
        pose(dt, ve0, vn0);
    }

    /**
     * 2026-11-26 (Q-99 flyable demo): its heading and lean after a step - outside the sticks' mode it turns to its course
     * once it flies faster than 1 m/s; it leans into its acceleration and, a little, into its speed (nose down forward).
     */
    private void pose(double dt, double ve0, double vn0) {
        if (dt <= 0) return;
        double speed = Math.hypot(ve, vn);
        if (mode != Mode.PILOT && !landed && speed > 1) {
            double course = norm360(Math.toDegrees(Math.atan2(ve, vn)));
            double turn = ((course - headingDeg) % 360 + 540) % 360 - 180;
            double most = COURSE_TURN_DEGS * dt;
            headingDeg = norm360(headingDeg + Math.max(-most, Math.min(most, turn)));
        }
        double h = Math.toRadians(headingDeg);
        double aE = (ve - ve0) / dt, aN = (vn - vn0) / dt;
        double aFwd = aE * Math.sin(h) + aN * Math.cos(h), aRight = aE * Math.cos(h) - aN * Math.sin(h);
        double vFwd = ve * Math.sin(h) + vn * Math.cos(h), vRight = ve * Math.cos(h) - vn * Math.sin(h);
        double wantPitch = landed ? 0 : -(Math.toDegrees(Math.atan(aFwd / 9.81)) + LEAN_PER_MS * vFwd);
        double wantRoll = landed ? 0 : Math.toDegrees(Math.atan(aRight / 9.81)) + LEAN_PER_MS * vRight;
        double k = Math.min(1, dt / 0.25); // smoothed over a quarter second, as a frame's attitude settles
        pitchDeg += (Math.max(-40, Math.min(40, wantPitch)) - pitchDeg) * k;
        rollDeg += (Math.max(-40, Math.min(40, wantRoll)) - rollDeg) * k;
    }

    private void fly(double dt, double windE, double windN, double groundAmsl) {
        if (drainPerS > 0 && !landed) battery = Math.max(0, battery - drainPerS * dt);
        if (!gnssOk) {
            biasE += Math.cos(Math.toRadians(biasDirDeg)) * 0.3 * dt;
            biasN += Math.sin(Math.toRadians(biasDirDeg)) * 0.3 * dt;
        }
        if (landed) {
            ve = vn = vu = 0;
            ae = an = 0;
            return;
        }
        Mode m = mode;
        if (!gnssOk && (m == Mode.GUIDED || m == Mode.LOITER || m == Mode.RTL)) m = Mode.ALT_HOLD;
        double wantU = tgtU, speed = tgtSpeed;
        boolean drift = false;
        switch (m) {
            case RTL: {
                if (rtlPhase == 0) { // climb where it is first (ArduPilot's RTL, RTL_CONE_SLOPE 0)
                    tgtE = e + ve * Math.abs(ve) / (2 * accel);
                    tgtN = n + vn * Math.abs(vn) / (2 * accel);
                    tgtU = Math.max(u, homeAmsl + rtlAltRel);
                    rtlPhase = 1;
                }
                if (rtlPhase == 1) {
                    if (u >= tgtU - 0.3) rtlPhase = 2;
                    double[] v = horizontal(tgtE - e, tgtN - n, maxSpeed);
                    move(v[0], v[1], tgtU, dt, groundAmsl, false);
                    return;
                }
                if (rtlPhase == 2) {
                    double[] v = horizontal(rallyE - e, rallyN - n, Math.min(maxSpeed, rtlSpeed));
                    if (Math.hypot(rallyE - e, rallyN - n) < 1 && Math.hypot(ve, vn) < 0.5) rtlPhase = 3;
                    move(v[0], v[1], tgtU, dt, groundAmsl, false);
                    return;
                }
                double[] v = horizontal(rallyE - e, rallyN - n, 2);
                move(v[0], v[1], Double.NEGATIVE_INFINITY, dt, groundAmsl, true);
                return;
            }
            case LAND: {
                double[] v = gnssOk ? horizontal(tgtE - e, tgtN - n, 2) : new double[]{windE, windN};
                move(v[0], v[1], Double.NEGATIVE_INFINITY, dt, groundAmsl, true);
                return;
            }
            case ALT_HOLD:
                drift = true;
                break;
            default:
                break;
        }
        if (drift) {
            move(windE, windN, tgtU, dt, groundAmsl, false);
            return;
        }
        double ffE = m == Mode.GUIDED ? tgtVe : 0, ffN = m == Mode.GUIDED ? tgtVn : 0;
        // 2026-11-30 (Q-98 follow-up, moves at 12 m/s): the place error now - the target where it is now against the drone
        // where it is now - and only then the target moved on at its velocity for the step. Before, the target was moved
        // a whole step (0.1 s) ahead first and set against the drone from before the step: every step it saw v x 0.1 s of
        // error that isn't there, and its P term (1.2 /s) flew it 12 % over the velocity asked (ArduPilot moves its
        // target on in its own loop, 400 Hz on Copter: nothing to speak of). A mover the PC asked to fall back on the
        // group by 1.2 m/s at 12 m/s flew level with it and hung 2.0 - 2.4 m short of its point (the controller's 'there'
        // is 2 m): the wave after a drone's own way home never ended (OwnWayHomeTest), a reserve never reached its place
        // (SeparationSuiteTest). At 10 m/s the excess was 1.1 m/s - just inside the 2 m; why the moves were held at 10
        double[] v = horizontal(tgtE - e, tgtN - n, m == Mode.LOITER ? maxSpeed : speed);
        if (m == Mode.GUIDED) { // position + velocity target: the target moves on at its velocity
            tgtE += tgtVe * dt;
            tgtN += tgtVn * dt;
        }
        double we = ffE + v[0], wn = ffN + v[1], ws = Math.hypot(we, wn);
        if (ws > maxSpeed) {
            we *= maxSpeed / ws;
            wn *= maxSpeed / ws;
        }
        move(we, wn, wantU, dt, groundAmsl, false);
    }

    /** The velocity that gets to (dE, dN) at up to max, braking in time (a P-controller under the braking curve). */
    private double[] horizontal(double dE, double dN, double max) {
        double d = Math.hypot(dE, dN);
        if (d < 1e-6) return new double[]{0, 0};
        double s = Math.min(max, Math.min(Math.sqrt(2 * accel * 0.8 * d), 1.2 * d));
        return new double[]{dE / d * s, dN / d * s};
    }

    private void move(double wantVe, double wantVn, double wantU, double dt, double groundAmsl, boolean landing) {
        double de, dn;
        if (Double.isNaN(jerk)) {
            double dve = wantVe - ve, dvn = wantVn - vn;
            double dv = Math.hypot(dve, dvn), cap = accel * dt;
            if (dv > cap) {
                dve *= cap / dv;
                dvn *= cap / dv;
            }
            ve += dve;
            vn += dvn;
            de = ve * dt;
            dn = vn * dt;
        } else { // as ArduPilot's shape_vel_accel: the acceleration toward the velocity wanted, changed at most at the jerk
            double we = wantVe - ve, wn = wantVn - vn, w = Math.hypot(we, wn);
            double want = Math.min(accel, jerk / accel * w);
            double te = w < 1e-9 ? 0 : we / w * want, tn = w < 1e-9 ? 0 : wn / w * want;
            double dae = te - ae, dan = tn - an, da = Math.hypot(dae, dan), cap = jerk * dt;
            if (da > cap) {
                dae *= cap / da;
                dan *= cap / da;
            }
            ae += dae;
            an += dan;
            de = ve * dt + ae * dt * dt / 2;
            dn = vn * dt + an * dt * dt / 2;
            ve += ae * dt;
            vn += an * dt;
        }
        double au = Double.isNaN(accelU) ? accel : accelU;
        double toU = wantU - u; // with accelU: braked in time for its height (a square root controller, as ArduPilot's)
        double shaped = Double.isNaN(accelU) ? 1.0 * toU : Math.signum(toU) * Math.min(2.5 * Math.abs(toU), Math.sqrt(2 * au * Math.abs(toU)));
        double wantVu = landing ? -landSpeed : Math.max(-descent, Math.min(climb, shaped));
        double dvu = Math.max(-au * dt, Math.min(au * dt, wantVu - vu));
        vu += dvu;
        e += de;
        n += dn;
        u += vu * dt;
        if (u <= groundAmsl) {
            u = groundAmsl;
            if (landing || vu < 0) {
                landed = true;
                ve = vn = vu = 0;
                ae = an = 0;
            }
        }
    }
}
