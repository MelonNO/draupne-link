package de.droiddrone.rover.pi.outputs;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

/**
 * Where the rover's four switched outputs live and how they are pressed. The defaults are the real rover's:
 * front diff RC3 / output 3, rear diff RC4 / output 4, lights RC5 / output 5 (no gear since round 4: output 6 and
 * RC6 are not driven at all; RoverWire.GEAR's slot stays empty), every output
 * 1100 us at its "off" end (diff open, low gear, lights off) and 1900 us at its "on" end (SERVOn_MIN / SERVOn_MAX,
 * SERVOn_REVERSED = 0).
 *
 * <p>Diffs and gear are toggled by the pilot's Lua script on the Pixhawk (a channel above 1800 for 60 ms flips the
 * output once, then the channel has to drop below 1600 before the next flip). Lights are a plain pass-through of their
 * RC channel. Plain fields so the Pi program can fill them from its settings file; {@link #validate()} before use.
 */
public final class OutputsConfig {

    /** One switched output. Channel and output numbers are 1-based, as on the Pixhawk. */
    public static final class Output {
        /** The RC channel the Pi drives in RC_CHANNELS_OVERRIDE. */
        public int rcChannel;
        /** The Pixhawk output read back from SERVO_OUTPUT_RAW (1 = servo1_raw). */
        public int servoOutput;
        /** The output's "off" end, us (SERVOn_MIN with SERVOn_REVERSED = 0). For lights: also what RC is sent. */
        public int offUs;
        /** The output's "on" end, us (SERVOn_MAX). For lights: also what RC is sent. */
        public int onUs;

        public Output(int rcChannel, int servoOutput, int offUs, int onUs) {
            this.rcChannel = rcChannel;
            this.servoOutput = servoOutput;
            this.offUs = offUs;
            this.onUs = onUs;
        }
    }

    /** Indexed by RoverWire.FRONT_DIFF, REAR_DIFF, GEAR, LIGHTS. */
    public final Output[] outputs = new Output[RoverWire.AUX_COUNT];

    /** What a toggled channel is held at while pressed: well above the script's 1800. */
    public int pressUs = 1900;
    /**
     * What a toggled channel carries when not pressed. 0 = released to the Pixhawk's own RC input (none on the rover:
     * the script reads that as below 1600). An explicit low value (e.g. 1000) makes the script's re-arm independent of
     * what the Pixhawk does with a released channel; either way it is sent in every frame.
     */
    public int idleUs = 0;
    /** Shortest press, ms, as the Pixhawk sees it (first high frame to the release frame). The script needs 60. */
    public int pressMs = 200;
    /** ...and at least this many high frames: 4 frames at 20 Hz = 200 ms, so a lost first frame still leaves 150 ms. */
    public int pressFrames = 4;
    /** A press ends at this age whatever the frame count, so a stalled sender never holds a channel up. */
    public int pressMaxMs = 500;
    /**
     * No press before the throttle SENT has been neutral this long (the gate holds it neutral from the request on), so
     * a diff or the gear never engages under drive torque. ArduRover slews its throttle output down (MOT_SLEWRATE;
     * measured on the rover: at rest 290-420 ms after the stick was let go).
     */
    public int pressLeadMs = 600;
    /** The same when the throttle output's read-back is unknown (no {@link #throttleOutputs} or no fresh reading). */
    public int pressLeadUnknownMs = 1000;
    /**
     * The Pixhawk outputs that drive (SERVOn_FUNCTION throttle, or throttle left/right), 1-based, read back from
     * SERVO_OUTPUT_RAW. Empty = unknown: the time rule alone, with {@link #pressLeadUnknownMs}.
     */
    public int[] throttleOutputs = {};
    /** Their rest value (SERVOn_TRIM). */
    public int throttleTrimUs = 1500;
    /** A press also waits for every throttle output within this of trim... */
    public int throttleRestBandUs = 15;
    /** ...for this long, between two readings. */
    public int throttleRestMs = 150;
    /**
     * A throttle output still read beyond this of trim {@link #throttleReturnMs} after the job's turn came (the gate
     * closed then or earlier): REFUSED_SPEED - the Pixhawk drives by itself, e.g. stuck with the wheels spinning while
     * GPS reads 0. The time is the lead (600) plus the read-back's own lag (4 Hz and its delay: up to about 400 ms).
     */
    public int throttleDriveBandUs = 60;
    public int throttleReturnMs = 1000;
    /** A sent throttle within this of 1500 counts as neutral: 0 = exactly 1500 (the stick sender sends exactly 1500 at rest). */
    public int throttleNeutralBandUs = 0;
    /** A channel is released this long (and {@link #releaseFrames} frames) before it is pressed again: the re-arm. */
    public int releaseGapMs = 300;
    public int releaseFrames = 4;
    /** After the release, how long the read-back has to show the wanted end. */
    public int verifyMs = 1000;
    /** Presses per request: the second only after the first provably changed nothing (reads the old end). */
    public int maxPresses = 2;
    /** SERVO_OUTPUT_RAW older than this = unknown. */
    public int staleMs = 2000;
    /** A request whose press never started this long after its turn came (no frames asked for) ends as RESULT_NO_FC. */
    public int startTimeoutMs = 3000;
    /** Lights: how long the read-back of the pass-through may take to show the new value. */
    public int lightsVerifyMs = 1500;
    /**
     * Lights: true = the lights channel carries the off value from the very first frame, so the pass-through output
     * reads "off" at once (measured: output 5 stays 0 until RC5 is first sent, and an output reading unknown is never
     * toggled from the PC). False = released (0) until the first request.
     */
    public boolean lightsStartOff = true;
    /** A reading within this of an end counts as that end. */
    public int endBandUs = RoverRules.AUX_END_BAND_US;

    /** The real rover's settings (2026-12). */
    public static OutputsConfig defaults() {
        OutputsConfig c = new OutputsConfig();
        c.outputs[RoverWire.FRONT_DIFF] = new Output(3, 3, 1100, 1900);
        c.outputs[RoverWire.REAR_DIFF] = new Output(4, 4, 1100, 1900);
        c.outputs[RoverWire.GEAR] = null; // the gear servo is removed (round 4)
        c.outputs[RoverWire.LIGHTS] = new Output(5, 5, 1100, 1900);
        // Measured on the real rover (ArduRover 4.7.3, no receiver, 2 Dec): a channel "released" with 0 keeps reading
        // its last override (1900), so the script never re-arms and the next press is ignored. An explicit 1000 works.
        c.idleUs = 1000;
        return c;
    }

    /** A deep copy: what SwitchedOutputs keeps, so later changes to the settings object do not reach it unchecked. */
    public OutputsConfig copy() {
        OutputsConfig c = new OutputsConfig();
        for (int i = 0; i < outputs.length; i++) {
            Output o = outputs[i];
            c.outputs[i] = o == null ? null : new Output(o.rcChannel, o.servoOutput, o.offUs, o.onUs);
        }
        c.pressUs = pressUs;
        c.idleUs = idleUs;
        c.pressMs = pressMs;
        c.pressFrames = pressFrames;
        c.pressMaxMs = pressMaxMs;
        c.releaseGapMs = releaseGapMs;
        c.releaseFrames = releaseFrames;
        c.verifyMs = verifyMs;
        c.maxPresses = maxPresses;
        c.staleMs = staleMs;
        c.startTimeoutMs = startTimeoutMs;
        c.lightsVerifyMs = lightsVerifyMs;
        c.lightsStartOff = lightsStartOff;
        c.pressLeadMs = pressLeadMs;
        c.pressLeadUnknownMs = pressLeadUnknownMs;
        c.throttleOutputs = throttleOutputs == null ? null : throttleOutputs.clone();
        c.throttleTrimUs = throttleTrimUs;
        c.throttleRestBandUs = throttleRestBandUs;
        c.throttleRestMs = throttleRestMs;
        c.throttleDriveBandUs = throttleDriveBandUs;
        c.throttleReturnMs = throttleReturnMs;
        c.throttleNeutralBandUs = throttleNeutralBandUs;
        c.endBandUs = endBandUs;
        return c;
    }

    /** Throws IllegalArgumentException naming the first bad value; returns this. */
    public OutputsConfig validate() {
        for (int i = 0; i < outputs.length; i++) {
            Output o = outputs[i];
            if (i == RoverWire.GEAR) {
                if (o != null) throw new IllegalArgumentException("no gear output (removed in round 4)");
                continue;
            }
            if (o == null) throw new IllegalArgumentException("output " + i + " missing");
            // 1..8 only: in RC_CHANNELS_OVERRIDE a 0 releases channels 1-8, but on 9-18 it means "ignore" (keep the last
            // value), so a release there would leave a pressed channel high
            if (o.rcChannel < 1 || o.rcChannel > 8) throw new IllegalArgumentException("output " + i + ": RC channel " + o.rcChannel);
            if (o.servoOutput < 1 || o.servoOutput > 16) throw new IllegalArgumentException("output " + i + ": servo output " + o.servoOutput);
            if (o.offUs < 800 || o.offUs > 2200 || o.onUs < 800 || o.onUs > 2200)
                throw new IllegalArgumentException("output " + i + ": ends " + o.offUs + "/" + o.onUs);
            if (Math.abs(o.onUs - o.offUs) <= 2 * endBandUs)
                throw new IllegalArgumentException("output " + i + ": ends too close " + o.offUs + "/" + o.onUs);
            for (int j = 0; j < i; j++) {
                if (outputs[j] == null) continue;
                if (outputs[j].rcChannel == o.rcChannel) throw new IllegalArgumentException("RC channel " + o.rcChannel + " twice");
                if (outputs[j].servoOutput == o.servoOutput) throw new IllegalArgumentException("servo output " + o.servoOutput + " twice");
            }
        }
        if (pressUs <= 1850 || pressUs > 2200) throw new IllegalArgumentException("pressUs " + pressUs);
        if (idleUs != 0 && (idleUs < 800 || idleUs > 1500)) throw new IllegalArgumentException("idleUs " + idleUs + " (0, or below the script's 1600)");
        if (pressMs < 120) throw new IllegalArgumentException("pressMs " + pressMs + " (the script needs 60, keep a margin)");
        if (pressFrames < 2) throw new IllegalArgumentException("pressFrames " + pressFrames);
        if (pressMaxMs < pressMs) throw new IllegalArgumentException("pressMaxMs " + pressMaxMs);
        if (releaseGapMs < 100 || releaseFrames < 2) throw new IllegalArgumentException("release gap " + releaseGapMs + "/" + releaseFrames);
        if (verifyMs < 600) throw new IllegalArgumentException("verifyMs " + verifyMs + " (SERVO_OUTPUT_RAW may come at 4 Hz)");
        if (maxPresses < 1 || maxPresses > 2) throw new IllegalArgumentException("maxPresses " + maxPresses);
        if (staleMs < 500) throw new IllegalArgumentException("staleMs " + staleMs);
        if (startTimeoutMs < releaseGapMs + 500) throw new IllegalArgumentException("startTimeoutMs " + startTimeoutMs);
        if (lightsVerifyMs < 600) throw new IllegalArgumentException("lightsVerifyMs " + lightsVerifyMs);
        if (endBandUs < 1 || endBandUs > 100) throw new IllegalArgumentException("endBandUs " + endBandUs);
        if (pressLeadMs < 300 || pressLeadUnknownMs < pressLeadMs) throw new IllegalArgumentException("press lead " + pressLeadMs + "/" + pressLeadUnknownMs);
        if (throttleOutputs == null) throw new IllegalArgumentException("throttleOutputs null (empty = unknown)");
        for (int o : throttleOutputs) {
            if (o < 1 || o > 16) throw new IllegalArgumentException("throttle output " + o);
            for (Output x : outputs) if (x != null && x.servoOutput == o) throw new IllegalArgumentException("throttle output " + o + " is a switched output");
        }
        if (throttleTrimUs < 800 || throttleTrimUs > 2200) throw new IllegalArgumentException("throttleTrimUs " + throttleTrimUs);
        if (throttleRestBandUs < 1 || throttleDriveBandUs < throttleRestBandUs || throttleRestMs < 0 || throttleReturnMs < pressLeadMs)
            throw new IllegalArgumentException("throttle rest " + throttleRestBandUs + "/" + throttleRestMs + "/" + throttleDriveBandUs + "/" + throttleReturnMs);
        if (throttleNeutralBandUs < 0 || throttleNeutralBandUs > 50) throw new IllegalArgumentException("throttleNeutralBandUs " + throttleNeutralBandUs);
        return this;
    }
}
