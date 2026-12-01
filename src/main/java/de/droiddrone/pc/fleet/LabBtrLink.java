package de.droiddrone.pc.fleet;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The SITL lab's BTR scenario (2026-11-25, the pilot: "a scenario to replace the BTR crash ... around the airport and
 * the BTR should drive in the [SITL lab]"): what the lab (its own process, test sources) and DRAUPNE Link say to each
 * other, through two small files in DRAUPNE Link's data folder. The lab writes {@link #stateFile()} twice a second -
 * the vehicle's place and phase, the hits, the drones it chose and the ones it broke; DRAUPNE Link writes
 * {@link #commandFile()} - START (the vehicle drives) and RESET - each with a number that only grows, so a command is
 * taken once. Plain "key=value" lines; every write goes to a file beside it and is moved over, so a reader never sees
 * half a file. A state older than {@link #ALIVE_MS} means no lab is there.
 */
public final class LabBtrLink {
    /** The vehicle's phases: out of sight until START, driving its patrol, stopped by the first hit, burning after the second. */
    public enum Phase { WAITING, DRIVING, STOPPED, BURNING }

    public static final long ALIVE_MS = 3000;
    public static final String START = "START", RESET = "RESET";

    /**
     * What the lab says: when, the phase, the hits so far, where the vehicle is (lat, lon, heading), the watcher (the
     * overwatch post that sees its road) and the two reserves by their phones' addresses, and the addresses of the drones
     * it broke (flew into the vehicle), the last one first. F-214 (2026-11-26): reason - why the lab waits, in its own
     * short words, the phones by their addresses ("127.0.0.100 is landed 938 m from its post: fly it there"); "" none.
     */
    public record State(long atMs, Phase phase, int hits, double lat, double lon, double headingDeg, String watcher,
                        List<String> reserves, List<String> broken, List<Away> away, String reason) {
        /** As before F-158: none of the three said away from its post. */
        public State(long atMs, Phase phase, int hits, double lat, double lon, double headingDeg, String watcher,
                     List<String> reserves, List<String> broken) {
            this(atMs, phase, hits, lat, lon, headingDeg, watcher, reserves, broken, List.of());
        }

        /** As before F-214: no reason of its own said. */
        public State(long atMs, Phase phase, int hits, double lat, double lon, double headingDeg, String watcher,
                     List<String> reserves, List<String> broken, List<Away> away) {
            this(atMs, phase, hits, lat, lon, headingDeg, watcher, reserves, broken, away, "");
        }

        public State {
            reason = reason == null ? "" : reason.replaceAll("\\R", " ").trim();
        }

        public boolean alive(long nowMs) {
            return Math.abs(nowMs - atMs) <= ALIVE_MS;
        }
    }

    /**
     * F-158 (2026-11-25, the pilot: "the BTR setup did not work"): one of the scenario's three not ready on its post -
     * flying (armed), or on the ground this far from it (m). Its phone's address.
     */
    public record Away(String ip, int metres, boolean flying) {
    }

    /** DRAUPNE Link's word to the lab: the command and its number. */
    public record Command(long seq, String command) {}

    /**
     * F-214 (2026-11-26, the pilot's SITL session: the BTR setup stuck - the lab's own console said "drone 1 is on the
     * ground 938 m from its post", the window's card never said why it waited): the lab's reason for its state file, from
     * the scenario's three (roles, by address) - broken, flying home, or landed away from its post; "" when none is.
     */
    public static String reason(List<String> roles, List<Away> away, List<String> broken) {
        List<String> out = new ArrayList<>();
        for (String ip : roles) {
            if (broken.contains(ip)) {
                out.add(ip + " is broken: restart the lab");
                continue;
            }
            for (Away a : away) {
                if (!a.ip().equals(ip)) continue;
                out.add(a.flying() ? ip + " flies home to its post" : ip + " is landed " + a.metres() + " m from its post: fly it there");
            }
        }
        return String.join("; ", out);
    }

    /** F-214: a reason with the phones' names for their addresses (nameAt null or unknown: the address stays). */
    public static String named(String reason, java.util.function.Function<String, String> nameAt, List<String> ips) {
        if (reason == null || reason.isBlank() || nameAt == null) return reason;
        String out = reason;
        for (String ip : ips) {
            String n = ip == null ? null : nameAt.apply(ip);
            if (n == null || n.isBlank()) continue;
            // the whole address only: 127.0.0.10 is no part of 127.0.0.100
            out = out.replaceAll("(?<![\\d.])" + java.util.regex.Pattern.quote(ip) + "(?![\\d])",
                    java.util.regex.Matcher.quoteReplacement(n));
        }
        return out;
    }

    private LabBtrLink() {
    }

    public static Path stateFile() {
        return de.droiddrone.pc.AppPaths.dataDir().resolve("lab-btr-state.txt");
    }

    public static Path commandFile() {
        return de.droiddrone.pc.AppPaths.dataDir().resolve("lab-btr-command.txt");
    }

    public static String format(State s) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("at", Long.toString(s.atMs()));
        m.put("phase", s.phase().name());
        m.put("hits", Integer.toString(s.hits()));
        m.put("lat", String.format(Locale.ROOT, "%.7f", s.lat()));
        m.put("lon", String.format(Locale.ROOT, "%.7f", s.lon()));
        m.put("heading", String.format(Locale.ROOT, "%.1f", s.headingDeg()));
        m.put("watcher", s.watcher() == null ? "" : s.watcher());
        m.put("reserves", String.join(",", s.reserves()));
        m.put("broken", String.join(",", s.broken()));
        List<String> away = new ArrayList<>();
        for (Away a : s.away()) away.add(a.ip() + ":" + a.metres() + ":" + (a.flying() ? 1 : 0));
        m.put("away", String.join(",", away));
        m.put("reason", s.reason()); // F-214
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        return sb.toString();
    }

    /** The state in text; null when it isn't one (cut short, another program's file). */
    public static State parse(String text) {
        if (text == null) return null;
        Map<String, String> m = fields(text);
        try {
            return new State(Long.parseLong(m.get("at")), Phase.valueOf(m.get("phase")), Integer.parseInt(m.get("hits")),
                    Double.parseDouble(m.get("lat")), Double.parseDouble(m.get("lon")), Double.parseDouble(m.get("heading")),
                    blankToNull(m.get("watcher")), list(m.get("reserves")), list(m.get("broken")), away(m.get("away")),
                    m.getOrDefault("reason", "")); // F-214: none in an older lab's state
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static Command parseCommand(String text) {
        if (text == null) return null;
        Map<String, String> m = fields(text);
        try {
            String c = m.get("command");
            return c == null || c.isBlank() ? null : new Command(Long.parseLong(m.get("seq")), c.trim());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The lab's state now; null: none, or not readable. */
    public static State read() {
        return parse(readQuietly(stateFile()));
    }

    /** A lab with its BTR controller is there now. */
    public static boolean labAlive(long nowMs) {
        State s = read();
        return s != null && s.alive(nowMs);
    }

    public static void write(State s) throws IOException {
        writeAtomically(stateFile(), format(s));
    }

    /** A command to the lab; its number is the time now (it only grows). */
    public static void send(String command) throws IOException {
        writeAtomically(commandFile(), "seq=" + System.currentTimeMillis() + "\ncommand=" + command + "\n");
    }

    public static Command readCommand() {
        return parseCommand(readQuietly(commandFile()));
    }

    static void writeAtomically(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String readQuietly(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static Map<String, String> fields(String text) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : text.split("\\R")) {
            int i = line.indexOf('=');
            if (i > 0) m.put(line.substring(0, i).trim(), line.substring(i + 1).trim());
        }
        return m;
    }

    private static List<String> list(String s) {
        List<String> out = new ArrayList<>();
        if (s == null || s.isBlank()) return out;
        for (String p : s.split(",")) if (!p.isBlank()) out.add(p.trim());
        return out;
    }

    /** F-158: "ip:metres:flying,..." (none in an older lab's state). */
    private static List<Away> away(String s) {
        List<Away> out = new ArrayList<>();
        for (String p : list(s)) {
            String[] f = p.split(":");
            if (f.length == 3) out.add(new Away(f[0], Integer.parseInt(f[1]), "1".equals(f[2])));
        }
        return out;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
