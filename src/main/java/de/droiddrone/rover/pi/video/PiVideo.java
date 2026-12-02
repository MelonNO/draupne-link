package de.droiddrone.rover.pi.video;

/**
 * The Pi's whole video side in one piece, for the Pi program to wire: the camera's RTSP stream (RtspSource) into the
 * phone-format sender (PiVideoSender) to the PC. Wiring:
 * <ul>
 * <li>{@code new PiVideo(options, link::sendPacket)} - the packets go out as the phone's do (UdpSender.sendPacket:
 * VideoInitialFrame is numbered and resent until acknowledged, the fragments are not);</li>
 * <li>{@link #handle} with every packet from the PC (StartVideo, GetVideoConfig, KEY_FRAME_REQUEST, VIDEO_PROFILE,
 * VIDEO_FEC, SET_BITRATE, ChangeBitRate, Disconnect); {@link #sessionEnded} when the pilot's session ends;</li>
 * <li>{@link #cameraStreaming} for ROVER_STATE's FLAG_CAMERA, {@link #describe} for the log.</li>
 * </ul>
 * The camera's stream runs from {@link #start} on (so the first picture is ready when the PC asks); nothing is sent
 * before the PC's StartVideo.
 */
public final class PiVideo implements AutoCloseable {
    private final PiVideoSender sender;
    private final RtspSource source;

    /** ROVER_STATE's FLAG_CAMERA: a picture from the camera came within this long. */
    public static final long CAMERA_FRESH_MS = 2000;

    public PiVideo(RtspSource.Options options, PiVideoSender.PacketOut out) {
        sender = new PiVideoSender(out);
        source = new RtspSource(options, sender::accessUnit, sender::sourceRestarted);
    }

    /** Tests: ffmpeg made up. */
    PiVideo(RtspSource.Options options, PiVideoSender.PacketOut out, RtspSource.Starter starter) {
        sender = new PiVideoSender(out);
        source = new RtspSource(options, sender::accessUnit, sender::sourceRestarted, starter);
    }

    public void start() {
        source.start();
    }

    /** A packet from the PC, whole (with its number if numbered); true if it was a video one. */
    public boolean handle(byte[] d, int len) {
        return sender.handle(d, len);
    }

    /** The pilot's session ended (link lost, another PC): no more pictures until the next StartVideo. */
    public void sessionEnded() {
        sender.stop();
    }

    /**
     * A picture from the camera came within {@link #CAMERA_FRESH_MS} (2 s). Not "ffmpeg runs": with the camera off
     * ffmpeg starts again and again and delivers nothing.
     */
    public boolean cameraStreaming() {
        return source.pictureWithin(CAMERA_FRESH_MS);
    }

    /**
     * ROVER_STATE's FLAG_CAMERA, set or CLEARED here: the video part has the last word (the gimbal's part may have set
     * it for a zoom the Pixhawk once took, which says nothing about pictures). Wired after the gimbal's filler.
     */
    public void fill(de.droiddrone.rover.RoverWire.State s) {
        if (cameraStreaming()) s.flags |= de.droiddrone.rover.RoverWire.FLAG_CAMERA;
        else s.flags &= ~de.droiddrone.rover.RoverWire.FLAG_CAMERA;
    }

    public RtspSource source() {
        return source;
    }

    public PiVideoSender sender() {
        return sender;
    }

    /** "camera: streaming H.265 1280x720 30 fps 1500 kbit/s; to the PC: streaming ..., key frame every 2000 ms". */
    public String describe() {
        long k = sender.keyFrameIntervalMs();
        return "camera: " + source.describe() + "; to the PC: " + sender.state() + (k > 0 ? ", key frame every " + k + " ms" : "")
                + (sender.keyFrameAwaited() ? ", waiting for the camera's key frame" : "");
    }

    @Override
    public void close() {
        source.close();
        sender.close();
    }
}
