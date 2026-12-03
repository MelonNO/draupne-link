package de.droiddrone.pc.rover.setup;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * Rover round 8: the rover's Pi program the Pi install sends - draupne-rover-&lt;version&gt;.tar.gz as `gradlew
 * roverBundle` makes it (with bundle.properties beside it), and the bundled Java runtime when it is there too (`gradlew
 * roverJre`). Looked for in order: the folder named by the property draupne.roverBundle; "rover" beside the app's own
 * jar (where an installed app would carry it); the source build's build/rover, found by walking up from where the app's
 * classes are; %LOCALAPPDATA%\DraupneRover\bundle. None: {@link #MISSING}, said plainly.
 */
public record RoverBundle(Path program, Path jre, String build) {
    public static final String MISSING = "No rover program on this PC to send. In a source build: gradlew roverBundle (it makes "
            + "build\\rover). An installed app does not carry it yet.";

    /** The archive's top folder (draupne-rover-1.0.74 of draupne-rover-1.0.74.tar.gz), where install.sh is. */
    public String top() {
        String n = program.getFileName().toString();
        return n.endsWith(".tar.gz") ? n.substring(0, n.length() - ".tar.gz".length()) : n;
    }

    /** The first place with a program archive, or null. */
    public static RoverBundle find(List<Path> places) {
        for (Path dir : places) {
            if (dir == null || !Files.isDirectory(dir)) continue;
            RoverBundle b = in(dir);
            if (b != null) return b;
        }
        return null;
    }

    /** The program in one folder: as bundle.properties says, else the newest draupne-rover-*.tar.gz (not the runtime). */
    static RoverBundle in(Path dir) {
        Properties p = new Properties();
        Path props = dir.resolve("bundle.properties");
        if (Files.isRegularFile(props)) {
            try (InputStream in = Files.newInputStream(props)) {
                p.load(in);
            } catch (IOException ignored) {
                // the newest archive then
            }
        }
        Path program = name(dir, p.getProperty("program"));
        if (program == null) {
            try (Stream<Path> files = Files.list(dir)) {
                program = files.filter(f -> {
                    String n = f.getFileName().toString();
                    return n.startsWith("draupne-rover-") && n.endsWith(".tar.gz") && !n.startsWith("draupne-rover-jre-") && Files.isRegularFile(f);
                }).max((a, b) -> {
                    try {
                        return Files.getLastModifiedTime(a).compareTo(Files.getLastModifiedTime(b));
                    } catch (IOException e) {
                        return 0;
                    }
                }).orElse(null);
            } catch (IOException e) {
                return null;
            }
            p.clear(); // its build and runtime belong to another archive
        }
        if (program == null) return null;
        Path jre = name(dir, p.getProperty("jre"));
        if (jre == null) {
            try (Stream<Path> files = Files.list(dir)) {
                jre = files.filter(f -> f.getFileName().toString().startsWith("draupne-rover-jre-") && f.getFileName().toString().endsWith(".tar.gz"))
                        .findFirst().orElse(null);
            } catch (IOException ignored) {
                // none
            }
        }
        String build = p.getProperty("build", "");
        return new RoverBundle(program, jre, build.isBlank() ? program.getFileName().toString() : build.trim());
    }

    private static Path name(Path dir, String file) {
        if (file == null || file.isBlank() || file.contains("/") || file.contains("\\")) return null;
        Path f = dir.resolve(file.trim());
        return Files.isRegularFile(f) ? f : null;
    }

    /** Where the app looks (see the class). */
    public static List<Path> places() {
        List<Path> out = new ArrayList<>();
        String set = System.getProperty("draupne.roverBundle");
        if (set != null && !set.isBlank()) out.add(Path.of(set));
        try {
            Path code = Path.of(RoverBundle.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path start = Files.isRegularFile(code) ? code.getParent() : code;
            if (Files.isRegularFile(code)) out.add(start.resolve("rover")); // an installed app: rover\ beside its jar
            for (Path d = start; d != null; d = d.getParent()) { // a source build: <repo>\build\rover
                if (Files.isRegularFile(d.resolve("build.gradle"))) {
                    out.add(d.resolve("build").resolve("rover"));
                    break;
                }
            }
        } catch (Exception ignored) {
            // no code source: the other places
        }
        String local = System.getenv("LOCALAPPDATA");
        if (local != null) out.add(Path.of(local, "DraupneRover", "bundle"));
        return out;
    }

    /** A file's SHA-256, hex. */
    static String sha256(Path f) throws IOException {
        try (InputStream in = Files.newInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            return HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
