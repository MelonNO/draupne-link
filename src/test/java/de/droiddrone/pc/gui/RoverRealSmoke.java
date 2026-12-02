package de.droiddrone.pc.gui;

import de.droiddrone.pc.AppLog;
import de.droiddrone.pc.AppPaths;
import de.droiddrone.pc.Connection;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.JoystickService;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.video.VideoPipeline;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Smoke against the REAL rover, read-only for the vehicle: the app started as {@code runRover} starts it (its own
 * settings folder, -Ddraupne.appData; the real GLFW, so the real Xbox pad - nobody touches it, its sticks rest), the
 * rover found by the real name service on the tailnet, PILOT UAV, link READY, the video's pictures counted, the rover's
 * panel, mode bar, position and battery read - then a clean disconnect and the app closed. It never presses UNLOCK,
 * ARM, GO, MAN, an output, LOOK FORWARD or the limit, and writes no virtual-fleet file. Two pictures of the window and
 * a step log go to the report folder.
 * <p>
 * Never in {@code test}, benchUi or benchRover: {@code gradlew benchRoverReal} only (its own tag). Parameters: the
 * system properties / environment rover.name / ROVER_NAME (name start, default "Rover"), rover.waitS / ROVER_WAIT_S
 * (default 60), rover.report / ROVER_REPORT (the report folder); the settings folder is the task's -Ddraupne.appData.
 */
@Tag("roverreal")
class RoverRealSmoke {
    private final List<String> steps = new ArrayList<>();
    private final long t0 = System.currentTimeMillis();

    private static String param(String property, String env, String fallback) {
        String v = System.getProperty(property);
        if (v == null || v.isBlank()) v = System.getenv(env);
        return v == null || v.isBlank() ? fallback : v.trim();
    }

    private void say(String text) {
        String line = String.format(Locale.ROOT, "%6.1f s  %s", (System.currentTimeMillis() - t0) / 1000.0, text);
        steps.add(line);
        System.out.println("roverReal: " + line);
    }

    private static <T> T edt(Callable<T> c) throws Exception {
        Object[] out = new Object[1];
        Exception[] err = new Exception[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                out[0] = c.call();
            } catch (Exception e) {
                err[0] = e;
            }
        });
        if (err[0] != null) throw err[0];
        @SuppressWarnings("unchecked") T t = (T) out[0];
        return t;
    }

    /** Waits until ok or ms are over; true when ok. */
    private static boolean within(long ms, BooleanSupplier ok) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (ok.getAsBoolean()) return true;
            Thread.sleep(200);
        }
        return ok.getAsBoolean();
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) {
        try {
            java.lang.reflect.Field f = MainWindow.class.getDeclaredField(name);
            f.setAccessible(true);
            return (T) f.get(o);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("no field " + name, e);
        }
    }

    private static MainWindow findMain() {
        for (Window w : Window.getWindows()) if (w instanceof MainWindow m && m.isShowing()) return m;
        return null;
    }

    @Test
    void connectWatchAndLeave() throws Exception {
        String pattern = param("rover.name", "ROVER_NAME", "Rover");
        long waitMs = Long.parseLong(param("rover.waitS", "ROVER_WAIT_S", "60")) * 1000;
        Path report = Path.of(param("rover.report", "ROVER_REPORT", "build/rover-real"));
        Files.createDirectories(report);
        Path configFile = AppPaths.configFile();
        say("settings " + configFile + (Files.exists(configFile) ? "" : " - none there (an empty folder)") + "; rover name starts \""
                + pattern + "\", wait " + waitMs / 1000 + " s");
        AppLog.start(AppPaths.dataDir().resolve("logs"));
        PcConfig config = PcConfig.load(configFile);
        int rcRate;
        try {
            rcRate = config.getRcRate();
        } catch (IllegalArgumentException e) {
            rcRate = ControlLink.DEFAULT_RC_RATE;
        }
        JoystickService service = new JoystickService(config.getJoystickFilter(), rcRate);
        Thread sticks = new Thread(() -> { // as Main: GLFW initialised and polled on one thread (the real pad, untouched)
            if (!Joystick.init()) return;
            try {
                service.run();
            } finally {
                Joystick.terminate();
            }
        }, "roverRealJoystick");
        sticks.setDaemon(true);
        MainWindow[] main = {null};
        try {
            SwingUtilities.invokeLater(() -> MainWindow.open(config, configFile, service)); // as Main: a first-start question may wait in it
            sticks.start();
            if (!within(20_000, () -> findMain() != null)) fail("the main window did not open");
            main[0] = findMain();
            MainWindow w = main[0];
            within(30_000, () -> {
                try {
                    return !edt(() -> w.getGlassPane().isVisible());
                } catch (Exception e) {
                    return false;
                }
            });
            say("app up: " + edt(w::getTitle));

            // 1. a rover in the PHONE list, by the real name service
            JComboBox<String> phones = field(w, "phoneCombo");
            String[] found = {null};
            long lookFrom = System.currentTimeMillis();
            within(waitMs, () -> {
                try {
                    found[0] = edt(() -> {
                        for (int i = 0; i < phones.getItemCount(); i++) {
                            String s = String.valueOf(phones.getItemAt(i));
                            if (s.trim().toLowerCase(Locale.ROOT).startsWith(pattern.toLowerCase(Locale.ROOT))) return s;
                        }
                        return null;
                    });
                } catch (Exception e) {
                    found[0] = null;
                }
                return found[0] != null;
            });
            if (found[0] == null) {
                Names names = field(w, "names");
                List<String> known = new ArrayList<>();
                for (Names.Entry e : names.all()) known.add(e.name() + " " + e.kind() + " " + e.ip() + (e.online() ? " online" : " offline"));
                de.droiddrone.pc.setup.Tailscale.Status ts = de.droiddrone.pc.setup.Tailscale.status();
                List<String> peers = new ArrayList<>();
                if (ts != null && ts.peers() != null) for (var p : ts.peers()) peers.add(p.hostName() + " " + p.ip() + (p.online() ? " online" : ""));
                say("no rover found in " + waitMs / 1000 + " s. Name map: " + known + ". Tailscale: "
                        + (ts == null ? "no status" : (ts.signedIn() ? "signed in" : "not signed in (" + ts.backendState() + ")") + ", peers " + peers)
                        + ". Asked at port " + config.getPort() + ".");
                fail("no rover found");
            }
            say("rover found after " + (System.currentTimeMillis() - lookFrom) / 1000.0 + " s: " + found[0]);

            // 2. PILOT UAV on it, link READY
            edt(() -> {
                phones.setSelectedItem(found[0]);
                return null;
            });
            JButton connect = field(w, "connectButton");
            String pressed = edt(connect::getText);
            if (!"CONTROL ROVER".equalsIgnoreCase(pressed)) fail("the connect button says \"" + pressed + "\", not CONTROL ROVER");
            edt(() -> {
                connect.doClick();
                return null;
            });
            long connectAt = System.currentTimeMillis();
            boolean ready = within(20_000, () -> {
                Connection c = field(w, "connection");
                return c != null && c.getLink().getState() == ControlLink.State.READY;
            });
            if (!ready) fail("the link did not come up READY in 20 s");
            say("PILOT UAV -> link READY after " + (System.currentTimeMillis() - connectAt) / 1000.0 + " s");
            shot(w, report.resolve("rover-real-connected.png"));

            // 3. pictures: the app's own video statistics
            long videoFrom = System.currentTimeMillis();
            long[] firstAt = {-1};
            within(15_000, () -> {
                VideoPipeline v = field(w, "video");
                VideoPipeline.Stats s = v == null ? null : v.stats();
                if (s != null && s.width() > 0 && s.shownFps() > 0) firstAt[0] = System.currentTimeMillis();
                return firstAt[0] > 0;
            });
            if (firstAt[0] < 0) {
                say("no decoded picture in 15 s");
            } else {
                say("first picture after " + (firstAt[0] - videoFrom) / 1000.0 + " s");
                int samples = 0;
                long fpsSum = 0;
                VideoPipeline.Stats last = null;
                for (int i = 0; i < 10; i++) {
                    Thread.sleep(1000);
                    VideoPipeline v = field(w, "video");
                    last = v == null ? null : v.stats();
                    if (last != null) {
                        fpsSum += last.shownFps();
                        samples++;
                    }
                }
                if (last != null) say(String.format(Locale.ROOT, "video 10 s: %dx%d %s, %.1f pictures/s shown (received %d/s), %.2f Mbit/s, damaged %d, lost %d%s",
                        last.width(), last.height(), last.hevc() ? "H.265" : "H.264", samples == 0 ? 0.0 : fpsSum / (double) samples,
                        last.receivedFps(), last.megabitsPerSecond(), last.damaged(), last.lost(), last.error() == null ? "" : ", error " + last.error()));
            }
            shot(w, report.resolve("rover-real-video.png"));

            // 4. what the screen says of the rover (read only)
            boolean panel = within(10_000, () -> {
                try {
                    String st = edt(() -> RoverWalkAccess.state(w));
                    return "LOCKED".equals(st) || "DISARMED".equals(st);
                } catch (Exception e) {
                    return false;
                }
            });
            String state = edt(() -> RoverWalkAccess.state(w));
            say("rover panel: " + (edt(() -> RoverWalkAccess.panelShown(w)) ? "shown" : "NOT shown") + ", state " + state
                    + (panel ? "" : "  <- expected LOCKED or DISARMED"));
            List<String> bar = new ArrayList<>();
            within(5000, () -> {
                try {
                    bar.clear();
                    bar.addAll(edt(() -> RoverWalkAccess.modeButtons(w)));
                } catch (Exception e) {
                    return false;
                }
                return bar.equals(List.of("MAN", "STP"));
            });
            say("mode bar " + bar + (bar.equals(List.of("MAN", "STP")) ? "" : "  <- expected [MAN, STP]"));
            Connection c = field(w, "connection");
            FcTelemetry t = c.getLink().getTelemetry();
            FcTelemetry.Gps gps = t.getGps();
            say(gps == null || gps.fix() < 2 ? "position: none (no GPS fix" + (gps == null ? "" : ", " + gps.sats() + " satellites") + ")"
                    : "position: fix " + gps.fix() + ", " + gps.sats() + " satellites");
            OsdRenderer.Data osd = edt(() -> ((VideoView) field(w, "videoView")).lastOsdData());
            FcTelemetry.Battery b = osd == null || osd.telemetry() == null ? null : osd.telemetry().getBattery();
            say("battery (OSD): " + (b == null ? "none" : String.format(Locale.ROOT, "%.2f V", b.volts()))
                    + (osd == null ? "" : ", sticks age on the OSD " + osd.sticksAgeMs() + " ms"));
            List<String> problems = new ArrayList<>();
            if (!panel) problems.add("rover panel state " + state);
            if (!bar.equals(List.of("MAN", "STP"))) problems.add("mode bar " + bar);
            if (firstAt[0] < 0) problems.add("no video picture in 15 s");
            if (!problems.isEmpty()) fail("read-only smoke: " + problems);
        } finally {
            MainWindow w = main[0];
            if (w != null) {
                try {
                    edt(() -> { // a clean disconnect (as STANDBY MODE / DISCONNECT ends the link), then every window
                        java.lang.reflect.Method d = MainWindow.class.getDeclaredMethod("disconnect");
                        d.setAccessible(true);
                        if (field(w, "connection") != null) d.invoke(w);
                        return null;
                    });
                    say("disconnected");
                } catch (Exception e) {
                    say("disconnect: " + e);
                }
            }
            service.stop();
            sticks.join(3000);
            try {
                edt(() -> {
                    for (Window x : Window.getWindows()) x.dispose();
                    return null;
                });
            } catch (Exception ignored) {
                // closing anyway
            }
            say("app closed");
            Files.write(report.resolve("rover-real-steps.txt"), steps, StandardCharsets.UTF_8);
        }
    }

    private void shot(MainWindow w, Path file) throws Exception {
        BufferedImage img = edt(() -> {
            BufferedImage i = new BufferedImage(Math.max(1, w.getWidth()), Math.max(1, w.getHeight()), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = i.createGraphics();
            try {
                w.paint(g);
            } finally {
                g.dispose();
            }
            return i;
        });
        javax.imageio.ImageIO.write(img, "png", file.toFile());
        say("picture " + file.getFileName());
    }
}
