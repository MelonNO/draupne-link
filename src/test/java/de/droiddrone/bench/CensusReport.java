package de.droiddrone.bench;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * P1 (2026-11-25, SITL flights pressing the buttons): {@code gradlew benchCensus -Pruns=<run folders>} - which of the
 * flight controls (src/test/resources/bench/flight-controls.tsv) the runs' scenes pressed: in a SITL flight in the air,
 * in a SITL flight on the ground, only with made-up drones, or never. Writes flight-census.html and flight-census.tsv
 * into the first run's folder. At the top the controls never pressed in a SITL flight (the safety ones first, each
 * with the scene expected to press it or why none does), then the drift: census keys pressed that the inventory does
 * not know, inventory rows no census has seen. Reads only the runs' census folders (census/&lt;scene&gt;-&lt;pid&gt;.tsv,
 * {@link Census}): no app, no lab.
 * <p>
 * A scene is in a SITL flight when one of its JUnit tags is a SITL lab's ({@link #SITL_TAGS}, or -Dcensus.sitlTags);
 * its presses are in the air or on the ground as its census marked them (no mark: on the ground, "air not known"). A
 * census file without a first line (the bench before P1) is left out and counted.
 */
public final class CensusReport {
    /** The tags of the scenes that fly SITL: the lab's (bench/ui/Lab*), Betaflight SITL's, ArduPilot SITL's. */
    static final Set<String> SITL_TAGS = Set.of("lab", "sitl", "ardusitl");

    static final String SITL_AIR = "SITL air", SITL_GROUND = "SITL ground", MADE_UP = "made-up only", NEVER = "never";

    private CensusReport() {
    }

    public static void main(String[] args) throws IOException {
        List<Path> runs = runs(String.join(",", args));
        if (runs.isEmpty()) {
            System.err.println("benchCensus: no run folder - gradlew benchCensus -Pruns=<folder>[,<folder>...]");
            System.exit(2);
        }
        for (Path r : runs) if (!Files.isDirectory(r)) System.err.println("benchCensus: no such run folder: " + r);
        Report report = build(runs, CensusCanon.inventory(), sitlTags());
        Path out = runs.get(0);
        Files.createDirectories(out);
        Files.writeString(out.resolve("flight-census.html"), report.html(), StandardCharsets.UTF_8);
        Files.writeString(out.resolve("flight-census.tsv"), report.tsv(), StandardCharsets.UTF_8);
        System.out.println("Flight census: " + out.resolve("flight-census.html"));
        System.out.println(report.summary());
    }

    /**
     * The run folders: separated by , or ; - a name that is no folder here is looked for among the bench's runs
     * (%LOCALAPPDATA%\DraupneBench\runs).
     */
    static List<Path> runs(String given) {
        List<Path> out = new ArrayList<>();
        String local = System.getenv("LOCALAPPDATA");
        for (String s : given.split("[,;]")) {
            String t = s.trim();
            if (t.isEmpty()) continue;
            Path p = Path.of(t);
            if (!Files.isDirectory(p) && !p.isAbsolute() && local != null) {
                Path inRuns = Path.of(local, "DraupneBench", "runs", t);
                if (Files.isDirectory(inRuns)) p = inRuns;
            }
            out.add(p.toAbsolutePath().normalize());
        }
        return out;
    }

    static Set<String> sitlTags() {
        String s = System.getProperty("census.sitlTags", "");
        if (s.isBlank()) return SITL_TAGS;
        Set<String> out = new TreeSet<>();
        for (String t : s.split(",")) if (!t.isBlank()) out.add(t.trim());
        return out;
    }

    // ------------------------------------------------------------------ the counting

    /** One inventory row and the scenes that pressed it (labels, sorted). */
    static final class Tally {
        final CensusCanon.Row row;
        final Set<String> air = new TreeSet<>(), ground = new TreeSet<>(), madeUp = new TreeSet<>();
        boolean seen;

        Tally(CensusCanon.Row row) {
            this.row = row;
        }

        String status() {
            return !air.isEmpty() ? SITL_AIR : !ground.isEmpty() ? SITL_GROUND : !madeUp.isEmpty() ? MADE_UP : NEVER;
        }

        boolean inSitl() {
            return !air.isEmpty() || !ground.isEmpty();
        }
    }

    static final class Report {
        final List<Path> runs;
        final List<Tally> rows = new ArrayList<>();
        /** Canonical keys pressed that no row is -> the scenes; in SITL flights, with made-up drones. */
        final Map<String, Set<String>> driftSitl = new TreeMap<>(), driftMadeUp = new TreeMap<>();
        int sheets, sitlSheets, older;

        Report(List<Path> runs) {
            this.runs = runs;
        }

        Tally row(String id) {
            for (Tally t : rows) if (t.row.id.equals(id)) return t;
            return null;
        }

        List<Tally> neverSeen() {
            return rows.stream().filter(t -> !t.seen).toList();
        }

        int count(String status) {
            return (int) rows.stream().filter(t -> t.status().equals(status)).count();
        }

        String summary() {
            return rows.size() + " flight controls: " + count(SITL_AIR) + " pressed in a SITL flight in the air, " + count(SITL_GROUND)
                    + " only on the ground, " + count(MADE_UP) + " only with made-up drones, " + count(NEVER) + " never. "
                    + sheets + " scene censuses (" + sitlSheets + " SITL)" + (older > 0 ? ", " + older + " older files without a first line left out" : "")
                    + ". Drift: " + driftSitl.size() + " keys pressed in SITL not in the inventory, " + neverSeen().size() + " rows never seen.";
        }

        String tsv() {
            StringBuilder s = new StringBuilder("# DRAUPNE flight census (bench/CensusReport, P1 2026-11-25): " + summary() + "\n");
            s.append("# runs: ").append(String.join(", ", runs.stream().map(Path::toString).toList())).append('\n');
            s.append("id\twindow\twords\tsafety\tstatus\tin the air\ton the ground\tmade-up only\texpected scene\n");
            for (Tally t : rows) {
                s.append(t.row.id).append('\t').append(t.row.window).append('\t').append(t.row.words).append('\t').append(t.row.safety ? "S" : "-")
                        .append('\t').append(t.status()).append('\t').append(String.join(", ", t.air)).append('\t').append(String.join(", ", t.ground))
                        .append('\t').append(String.join(", ", t.madeUp)).append('\t').append(t.row.expected).append('\n');
            }
            driftSitl.forEach((k, scenes) -> s.append("-\t").append(k.replace('\t', ' ')).append("\t\t\tnot in the inventory (SITL)\t\t\t\t")
                    .append(String.join(", ", scenes)).append('\n'));
            return s.toString();
        }

        String html() {
            StringBuilder h = new StringBuilder(head("DRAUPNE flight census"));
            h.append("<h1>Flight controls pressed in SITL flights</h1>");
            h.append("<p class=\"n\">").append(Film.esc(String.join(" | ", runs.stream().map(Path::toString).toList()))).append("</p>");
            h.append("<p>").append(Film.esc(summary())).append("</p>");

            List<Tally> notSitl = rows.stream().filter(t -> !t.inSitl()).toList();
            h.append("<h2>Never pressed in a SITL flight: safety-critical (").append(notSitl.stream().filter(t -> t.row.safety).count()).append(")</h2>");
            gapTable(h, notSitl.stream().filter(t -> t.row.safety).toList());
            h.append("<h2>Never pressed in a SITL flight: the rest (").append(notSitl.stream().filter(t -> !t.row.safety).count()).append(")</h2>");
            gapTable(h, notSitl.stream().filter(t -> !t.row.safety).toList());

            List<Tally> groundOnly = rows.stream().filter(t -> t.row.safety && t.air.isEmpty() && !t.ground.isEmpty()).toList();
            h.append("<h2>Safety-critical, pressed in SITL only on the ground (").append(groundOnly.size()).append(")</h2>");
            if (groundOnly.isEmpty()) h.append("<p class=\"n\">None.</p>");
            else {
                h.append("<table><tr><th>id</th><th>window</th><th>words</th><th>on the ground</th><th>expected scene</th></tr>");
                for (Tally t : groundOnly) {
                    h.append("<tr><td>").append(Film.esc(t.row.id)).append("</td><td>").append(Film.esc(t.row.window)).append("</td><td>")
                            .append(Film.esc(t.row.words)).append("</td><td>").append(Film.esc(String.join(", ", t.ground))).append("</td><td>")
                            .append(Film.esc(t.row.expected)).append("</td></tr>");
                }
                h.append("</table>");
            }

            h.append("<h2>Drift</h2>");
            h.append("<h3>Pressed in a SITL flight, not in the inventory (").append(driftSitl.size()).append(")</h3>");
            driftTable(h, driftSitl);
            List<Tally> unseen = neverSeen();
            h.append("<h3>Inventory rows no census has seen (").append(unseen.size()).append(")</h3>");
            h.append("<p class=\"n\">Never on a showing window in any scene of these runs: never brought up - or the app's words changed and the row no longer fits.</p>");
            if (unseen.isEmpty()) h.append("<p class=\"n\">None.</p>");
            else {
                h.append("<table><tr><th>id</th><th>S</th><th>window</th><th>words</th><th>expected scene</th></tr>");
                for (Tally t : unseen) {
                    h.append("<tr><td>").append(Film.esc(t.row.id)).append("</td><td>").append(t.row.safety ? "S" : "").append("</td><td>")
                            .append(Film.esc(t.row.window)).append("</td><td>").append(Film.esc(t.row.words)).append("</td><td>")
                            .append(Film.esc(t.row.expected)).append("</td></tr>");
                }
                h.append("</table>");
            }
            h.append("<details><summary>Pressed with made-up drones only, not in the inventory (").append(driftMadeUp.size()).append(")</summary>");
            driftTable(h, driftMadeUp);
            h.append("</details>");

            h.append("<h2>Every flight control (").append(rows.size()).append(")</h2>");
            h.append("<table><tr><th>id</th><th>S</th><th>window</th><th>words</th><th>status</th><th>in the air</th><th>on the ground</th>")
                    .append("<th>made-up only</th><th>expected scene</th></tr>");
            for (Tally t : rows) {
                String cls = t.status().equals(SITL_AIR) ? "ok" : t.status().equals(SITL_GROUND) ? "note" : "bad";
                h.append("<tr><td>").append(Film.esc(t.row.id)).append("</td><td>").append(t.row.safety ? "S" : "").append("</td><td>")
                        .append(Film.esc(t.row.window)).append("</td><td>").append(Film.esc(t.row.words)).append("</td><td class=\"").append(cls).append("\">")
                        .append(t.status()).append("</td><td>").append(Film.esc(String.join(", ", t.air))).append("</td><td>")
                        .append(Film.esc(String.join(", ", t.ground))).append("</td><td>").append(Film.esc(String.join(", ", t.madeUp)))
                        .append("</td><td>").append(Film.esc(t.row.expected)).append("</td></tr>");
            }
            h.append("</table></body></html>");
            return h.toString();
        }

        private static void gapTable(StringBuilder h, List<Tally> ts) {
            if (ts.isEmpty()) {
                h.append("<p class=\"n\">None.</p>");
                return;
            }
            h.append("<table><tr><th>id</th><th>window</th><th>words</th><th>status</th><th>made-up scenes</th><th>expected scene / why not</th></tr>");
            for (Tally t : ts) {
                h.append("<tr><td>").append(Film.esc(t.row.id)).append("</td><td>").append(Film.esc(t.row.window)).append("</td><td>")
                        .append(Film.esc(t.row.words)).append("</td><td class=\"").append(t.status().equals(NEVER) ? "bad" : "note").append("\">")
                        .append(t.status()).append("</td><td>").append(Film.esc(String.join(", ", t.madeUp))).append("</td><td>")
                        .append(Film.esc(t.row.expected)).append("</td></tr>");
            }
            h.append("</table>");
        }

        private static void driftTable(StringBuilder h, Map<String, Set<String>> drift) {
            if (drift.isEmpty()) {
                h.append("<p class=\"n\">None.</p>");
                return;
            }
            h.append("<table><tr><th>window</th><th>kind</th><th>words</th><th>scenes</th></tr>");
            drift.forEach((k, scenes) -> h.append("<tr><td>").append(Film.esc(k).replace("\t", "</td><td>")).append("</td><td>")
                    .append(Film.esc(String.join(", ", scenes))).append("</td></tr>"));
            h.append("</table>");
        }
    }

    /** The runs' census files held against the inventory. */
    static Report build(List<Path> runs, List<CensusCanon.Row> inventory, Set<String> sitlTags) throws IOException {
        Report r = new Report(runs);
        for (CensusCanon.Row row : inventory) r.rows.add(new Tally(row));
        for (Path run : runs) {
            Path dir = run.resolve("census");
            if (!Files.isDirectory(dir)) continue;
            List<Path> files;
            try (Stream<Path> s = Files.list(dir)) {
                files = s.filter(p -> p.getFileName().toString().endsWith(".tsv")).sorted().toList();
            }
            for (Path f : files) {
                Census.Sheet sheet = Census.read(f);
                if (!sheet.header()) {
                    r.older++;
                    continue;
                }
                count(r, sheet, sitlTags);
            }
        }
        return r;
    }

    private static void count(Report r, Census.Sheet sheet, Set<String> sitlTags) {
        r.sheets++;
        boolean sitl = false;
        for (String t : sheet.tagSet()) if (sitlTags.contains(t.toLowerCase(Locale.ROOT))) sitl = true;
        if (sitl) r.sitlSheets++;
        String label = sheet.label() + (sheet.result().isBlank() || sheet.passed() ? "" : " (" + sheet.result() + ")");
        for (Map.Entry<String, Integer> line : sheet.lines().entrySet()) {
            String key = CensusCanon.key(line.getKey());
            int how = line.getValue();
            Set<Tally> hit = new LinkedHashSet<>();
            for (Tally t : r.rows) if (t.row.matches(key)) hit.add(t);
            for (Tally t : hit) {
                t.seen = true;
                if (how == 0) continue;
                if (!sitl) t.madeUp.add(label);
                else {
                    if ((how & Census.AIR) != 0) t.air.add(label);
                    if ((how & Census.GROUND) != 0) t.ground.add(label);
                    if ((how & Census.USED) != 0) t.ground.add(label + " (air not known)");
                }
            }
            if (hit.isEmpty() && how != 0) (sitl ? r.driftSitl : r.driftMadeUp).computeIfAbsent(key, k -> new TreeSet<>()).add(label);
        }
    }

    private static String head(String title) {
        return "<!doctype html><html><head><meta charset=\"utf-8\"><title>" + Film.esc(title) + "</title><style>"
                + "body{font:14px Segoe UI,sans-serif;background:#14181c;color:#d8dee4;margin:24px}h1{font-size:22px}h2{font-size:17px;margin-top:28px}"
                + "h3{font-size:15px;margin-top:20px}.ok{color:#7bd88f}.bad{color:#ff7b72}.n{color:#8b949e}.note{color:#e3b341}"
                + "table{border-collapse:collapse}td,th{border:1px solid #30363d;padding:4px 9px;text-align:left;vertical-align:top}"
                + "th{color:#8b949e;font-weight:600}summary{cursor:pointer;margin:8px 0}"
                + "</style></head><body>";
    }
}
