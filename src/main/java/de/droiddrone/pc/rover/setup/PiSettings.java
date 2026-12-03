package de.droiddrone.pc.rover.setup;

/**
 * Rover round 8: the settings the Pi install writes into the rover's conf (install.sh --name / --port / --camera / --fc):
 * its name, the link's UDP port ("" = the program's own, as this PC's), the camera ffmpeg reads, and how the Pi talks to
 * the Pixhawk (USB by default: it needs no fixed address - round 8, C).
 */
public record PiSettings(String name, String port, String cameraUrl, String fc) {
    /** The SIYI ZR10 at its factory address. */
    public static final String CAMERA = "rtsp://" + PiCard.CAMERA + ":8554/main.264";
    /** The Pixhawk's first USB interface by its stable name (a pattern: its first match, else /dev/ttyACM0). */
    public static final String FC_USB = "serial:/dev/serial/by-id/usb-ArduPilot_*-if00";

    public PiSettings {
        name = name == null ? "" : name.trim();
        port = port == null ? "" : port.trim();
        cameraUrl = cameraUrl == null || cameraUrl.isBlank() ? CAMERA : cameraUrl.trim();
        fc = fc == null || fc.isBlank() ? FC_USB : fc.trim();
    }

    /** A rover's settings with the camera at its factory address and the Pixhawk on USB. */
    public static PiSettings of(String name, String port) {
        return new PiSettings(name, port, CAMERA, FC_USB);
    }

    /**
     * The PORT for the rover: empty when this PC's link port is the program's own (6286), else this PC's - the rover
     * listens where this PC sends.
     */
    public static String portFor(int pcLinkPort) {
        return pcLinkPort == de.droiddrone.rover.pi.PiLink.DEFAULT_PORT || pcLinkPort <= 0 ? "" : Integer.toString(pcLinkPort);
    }
}
