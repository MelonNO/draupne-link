package de.droiddrone.pc.rover.setup;

import java.util.function.Consumer;

/**
 * Round 8: the setup's camera checks (step 9) over the setup's link to the rover ({@link RoverBench}): PICTURE (the
 * rover's video arrives here: frames counted, the size and the rate said), AIM (a small move and back, read from the
 * rover's state), ZOOM (in and back) - the camera stick and LB / RB as the pad does it. Nothing needs the rover armed.
 */
public final class RoverCameraCheck implements RoverSetupSteps.Camera {
    private final RoverBench bench;

    public RoverCameraCheck(RoverBench bench) {
        this.bench = bench;
    }

    @Override
    public RoverSetupSteps.Outcome check(RoverSetupSteps.CameraCheck what, Consumer<String> log) {
        return RoverSetupSteps.Outcome.no(RoverSetupSteps.LATER);
    }
}
