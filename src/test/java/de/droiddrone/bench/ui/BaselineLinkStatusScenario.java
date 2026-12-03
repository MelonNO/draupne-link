package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.fleet.BaselineWindowDroneAccess;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.gui.BaselineWindowAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.text.JTextComponent;
import java.awt.Color;
import java.awt.Component;
import java.awt.Window;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static de.droiddrone.bench.ui.BaselineWindowKit.*;

/**
 * 2026-11-30 baseline (area A, after main's 1.0.73 was merged with the fleet work): the pilot's own window says what the
 * drone is, everywhere it says it, at each stage of an everyday flight - nothing connected, PILOT UAV, connected on the
 * ground, armed, flying, landed, STANDBY MODE. Each display is held against the made-up drone's own state, not against
 * another display: the header's state pill (its words and colour), the LINK card (the drone's name, FLIGHT CONTROLLER,
 * PHONE APP, PHONE BATTERY, which buttons can be pressed), the PHONE list, the controller card's lines, and the OSD as
 * it is painted (ARMED / DISARMED and their colours, the flight mode, the pack voltage, the height, the phone's battery,
 * the video line), MUTE going on at the arming and off at the disarm. The second scene proves the arming rule a pilot
 * meets first: the throttle up at PILOT UAV holds the sticks (said on the card and the OSD) until it is down.
 */
@Tag("ui")
class BaselineLinkStatusScenario {
    private static final Pattern NUMBER = Pattern.compile("(-?\\d+(?:\\.\\d+)?)");

    /** The first number in a text; NaN: none. */
    static double number(String s) {
        if (s == null) return Double.NaN;
        Matcher m = NUMBER.matcher(s);
        return m.find() ? Double.parseDouble(m.group(1)) : Double.NaN;
    }

    /** A controller card line (a field you can copy: found by its words, not by what is beside it). */
    static JTextComponent line(Ui ui, String start) {
        for (Component c : ui.components()) {
            if (c instanceof JTextComponent t && Ui.edt(() -> Ui.norm(t.getText())).startsWith(start)) return t;
        }
        return null;
    }

    static String lineText(Ui ui, String start) {
        JTextComponent t = line(ui, start);
        return t == null ? null : Ui.edt(() -> Ui.norm(t.getText()));
    }

    /** A LINK card figure with nothing to say: "-", or folded away with the card's details (null). */
    static boolean idleFigure(String t) {
        return t == null || "-".equals(t);
    }

    /** The word the OSD paints that is exactly this (ARMED, not DISARMED); null: none. */
    static PaintedWords.Word exactly(PaintedWords.Painted p, String text) {
        for (PaintedWords.Word w : p.words()) if (w.text().equals(text)) return w;
        return null;
    }

    @Test
    void theHeaderTheLinkCardAndTheOsdSayWhatTheDroneIsAtEachStage() throws Exception {
        AppRig.scenario("baseline-link-status").drones(2).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            Window main = rig.main();
            JLabel pill = pill(rig);

            // ---- 1 nothing connected
            ui.until("both made-up drones online in the PHONE list", 30_000,
                    () -> phoneList(ui).stream().filter(l -> l.contains("VIRTUAL") && l.contains("online")).count() == 2);
            List<String> lines = phoneList(ui);
            rig.film.remark("PHONE list: " + lines);
            for (VirtualDrone d : rig.fleet.drones()) {
                rig.check(lines.stream().anyMatch(l -> l.startsWith(d.name()) && l.contains("VIRTUAL") && l.endsWith("online")),
                        "the PHONE list has " + d.name() + " as VIRTUAL, online: " + lines);
            }
            Pill idle = pillNow(pill);
            rig.check(idle.says("OFFLINE", "PANEL_2") && same(idle.foreground(), BaselineWindowAccess.theme("MUTED")),
                    "the header says OFFLINE, grey on dark: " + idle);
            rig.check(ui.sees("PILOT MODE"), "the LINK card's title says PILOT MODE");
            @SuppressWarnings("rawtypes")
            JComboBox phones = phoneCombo(ui), role = ui.all(JComboBox.class).get(1);
            rig.check(String.valueOf(Ui.edt(role::getSelectedItem)).startsWith("Pilot"), "CONNECT AS says Pilot: " + Ui.edt(role::getSelectedItem));
            rig.check(pressable(ui, main, "PILOT UAV"), "PILOT UAV can be pressed");
            rig.check(pressable(ui, main, "CALIBRATE"), "CALIBRATE can be pressed while nothing is connected");
            rig.check("RC OUTPUT: NOT CONNECTED".equals(lineText(ui, "RC OUTPUT")), "the controller card says RC OUTPUT: NOT CONNECTED: " + lineText(ui, "RC OUTPUT"));
            rig.check(idleFigure(figureText(ui, main, "DEVICE BATTERY")) && idleFigure(figureText(ui, main, "FLIGHT CONTROLLER")),
                    "PHONE BATTERY and FLIGHT CONTROLLER say - (or are folded away): " + figureText(ui, main, "DEVICE BATTERY") + ", " + figureText(ui, main, "FLIGHT CONTROLLER"));
            PaintedWords.Painted idleVideo = osd(ui);
            rig.check(idleVideo.texts().stream().anyMatch(t -> t.toLowerCase(Locale.ROOT).contains("not connected")),
                    "the video says it is not connected: " + idleVideo.texts());
            rig.check(!idleVideo.has("DISARMED") && !idleVideo.has("ARMED"), "no OSD while nothing is connected: " + idleVideo.texts());
            ui.shot("1 nothing connected: OFFLINE, the PHONE list, PILOT UAV");

            // ---- 2 the other drone chosen in the PHONE list
            String first = chosen(ui);
            VirtualDrone drone = rig.fleet.drones().stream().filter(d -> !d.name().equalsIgnoreCase(first)).findFirst().orElseThrow();
            choosePhone(ui, drone.name());
            ui.until("the PHONE list to show " + drone.name(), 5000, () -> chosen(ui).equalsIgnoreCase(drone.name()));
            pilot.until("the choice in the settings file", 5000, () -> {
                try {
                    return drone.name().equalsIgnoreCase(rig.settingsOnDisk().get("phoneName"));
                } catch (java.io.IOException e) {
                    return false;
                }
            });
            ui.shot("2 " + drone.name() + " chosen in the PHONE list");

            // ---- 3 PILOT UAV: the pill and the card's top button watched as it connects
            List<String> seen = Collections.synchronizedList(new ArrayList<>());
            boolean[] watching = {true};
            Thread watch = new Thread(() -> {
                String last = "";
                while (watching[0]) {
                    try {
                        Pill p = pillNow(pill);
                        String button = Pilot.showsStop(ui) ? "STOP" : ui.has("STANDBY MODE") ? "STANDBY MODE" : ui.has("PILOT UAV") ? "PILOT UAV" : "?";
                        String now = p.text() + " " + hex(p.background()) + " / " + button;
                        if (!now.equals(last)) seen.add(now);
                        last = now;
                    } catch (RuntimeException ignored) {
                    }
                    Ui.pause(40);
                }
            }, "baselinePillWatch");
            watch.setDaemon(true);
            watch.start();
            long t0 = System.currentTimeMillis();
            pilot.connect();
            long ready = System.currentTimeMillis() - t0;
            pilot.waitForVideo();
            ui.until("RC OUTPUT: LIVE", 10_000, () -> de.droiddrone.pc.gui.StickState.live(rig.main())); // round 10: the card that said it is gone
            watching[0] = false;
            watch.join(2000);
            rig.film.remark("PILOT UAV to LINK READY in " + ready + " ms. The pill / the card's top button as it connected: " + seen);
            Color green = BaselineWindowAccess.theme("OK"), red = BaselineWindowAccess.theme("BAD");
            rig.check(seen.stream().noneMatch(s -> s.contains(hex(red))), "a clean connect shows no red state on the way: " + seen);
            Pill up = pillNow(pill);
            rig.check(up.says("LINK READY", "OK"), "the header says LINK READY in green: " + up);
            rig.check(seen.stream().anyMatch(s -> s.endsWith("/ STOP") || s.contains("CONNECTING") || s.contains("WAITING")) || ready < 300,
                    "the card said STOP (or the header CONNECTING) while it connected: " + seen);

            // ---- 4 connected on the ground: the LINK card against the drone
            ui.until("the flight controller named on the card", 10_000, () -> !idleFigure(figureText(ui, main, "FLIGHT CONTROLLER")));
            ui.until("the phone's battery on the card", 10_000, () -> !idleFigure(figureText(ui, main, "DEVICE BATTERY")));
            // 2026-12-01 (fin-ui): the drone's name as the card's own label says it - ui.sees also read the LOG, which says
            // "Connecting to X (VIRTUAL)" and kept saying it after STANDBY MODE
            String named = drone.name() + " (VIRTUAL)";
            rig.check(label(ui, main, named) != null, "the LINK card names the drone flown, VIRTUAL: " + named);
            rig.check(!Ui.edt(phones::isShowing), "the PHONE list is put away while connected");
            String fc = figureText(ui, main, "FLIGHT CONTROLLER");
            rig.check("Betaflight 4.4.1".equals(fc), "FLIGHT CONTROLLER says what the drone's board answered (Betaflight 4.4.1): " + fc);
            // 2026-12-01 (fin-ui): the phone's version comes a moment after its battery - read once it is there
            long appIn = firstTrue(10_000, 100, () -> !idleFigure(figureText(ui, main, "DEVICE APP")));
            rig.film.remark("PHONE APP filled " + appIn + " ms after the phone's battery.");
            String app = figureText(ui, main, "DEVICE APP");
            rig.check(VirtualDrone.VERSION.equals(app) && same(figureColour(ui, main, "DEVICE APP"), green),
                    "PHONE APP says the phone's version " + VirtualDrone.VERSION + " in green: " + app + " " + hex(figureColour(ui, main, "DEVICE APP")));
            int phonePercent = BaselineWindowDroneAccess.phonePercent(drone);
            String battery = figureText(ui, main, "DEVICE BATTERY");
            Color batteryShould = BaselineWindowAccess.theme(phonePercent < 20 ? "BAD" : phonePercent < 40 ? "WARN" : "OK");
            rig.check(Math.abs(number(battery) - phonePercent) <= 1 && same(figureColour(ui, main, "DEVICE BATTERY"), batteryShould),
                    "PHONE BATTERY says the phone's " + phonePercent + " % in its level's colour: " + battery + " " + hex(figureColour(ui, main, "DEVICE BATTERY")));
            Component calibrate = in(ui, main, "CALIBRATE");
            rig.check(calibrate != null && "it is greyed".equals(ui.whyNotPressable(calibrate, null)) && tip(calibrate).contains("Locked while connected"),
                    "CALIBRATE is greyed while connected, its tip says why: " + (calibrate == null ? "none" : tip(calibrate)));
            for (String b : List.of("STANDBY MODE", "DEEP SLEEP", "OVERWATCH")) rig.check(pressable(ui, main, b), b + " can be pressed while connected");
            rig.check(!pressable(ui, main, "LOST DRONE") && !pressable(ui, main, "IT'S DOWN - RESUME"), "LOST DRONE and IT'S DOWN - RESUME are not offered on a good link");
            // 2026-12-01 (fin-ui): in the link's first second Betaflight still blocks arming for RXLOSS (no sticks yet), and
            // the card says so (FC: ARMING BLOCKED BY RXLOSS) - read once the sticks have reached it
            List<String> fcLines = timeline(1500, 100, () -> lineText(ui, "FC:"));
            ui.until("the FC line to say the drone is ready", 8000, () -> {
                String l = lineText(ui, "FC:");
                return l != null && (l.startsWith("FC: DISARMED") || l.startsWith("FC: READY TO ARM"));
            });
            String fcLine = lineText(ui, "FC:");
            rig.film.remark("The controller card's FC line after the connect: " + fcLines + " ... " + fcLine);
            rig.check(fcLine.startsWith("FC: DISARMED") || fcLine.startsWith("FC: READY TO ARM"), "the controller card says the FC is disarmed: " + fcLine);

            // ---- 5 the OSD on the ground, against the drone
            ui.front(main);
            pilot.until("the picture shown", 20_000, () -> Ui.edt(() -> BaselineWindowAccess.hasPicture(video(ui))));
            PaintedWords.Painted ground = osd(ui);
            rig.film.remark("The OSD on the ground: " + ground.texts());
            PaintedWords.Word disarmed = exactly(ground, "DISARMED");
            rig.check(disarmed != null && disarmed.is(BaselineWindowAccess.theme("WARN")), "the OSD says DISARMED in yellow: " + disarmed);
            rig.check(exactly(ground, "ARMED") == null, "and not ARMED");
            String mode = drone.readout().flightMode();
            rig.check(exactly(ground, mode) != null, "the OSD's flight mode is the drone's " + mode + ": " + ground.texts());
            PaintedWords.Word pack = ground.words().stream().filter(w -> w.text().matches("\\d+\\.\\d\\dV  \\d+mAh .*")).findFirst().orElse(null);
            double volts = BaselineWindowDroneAccess.volts(drone);
            rig.check(pack != null && Math.abs(number(pack.text()) - volts) < 0.15, "the OSD's pack line has the drone's " + String.format(Locale.ROOT, "%.2f", volts)
                    + " V: " + (pack == null ? "none" : pack.text()));
            PaintedWords.Word phone = ground.startingWith("DEVICE ").stream().findFirst().orElse(null);
            rig.check(phone != null && Math.abs(number(phone.text()) - BaselineWindowDroneAccess.phonePercent(drone)) <= 1,
                    "the OSD's PHONE has the phone's battery: " + (phone == null ? "none" : phone.text()));
            rig.check(ground.startingWith("VID ").stream().anyMatch(w -> number(w.text()) > 0), "the OSD's video line counts frames: " + ground.startingWith("VID "));
            rig.check(!ground.startingWith("SAT ").isEmpty(), "the OSD shows the GPS satellites: " + ground.startingWith("SAT "));
            ui.shot("5 connected on the ground: LINK READY, the card and the OSD");
            // the angle switch (AUX2 on the made-up drone, as Betaflight's ANGLE mode range has it): the OSD's mode follows.
            // 2026-12-01 (fin-ui): in ACRO the forward stick below rolled the drone over and it crashed - the height and
            // speed then read 0 and 0
            rig.radio.aux(2, 1);
            long angle = firstTrue(5000, 60, () -> "ANGLE".equals(drone.readout().flightMode()) && exactly(osd(ui), "ANGLE") != null);
            rig.check(angle >= 0, "the angle switch up: the drone and the OSD say ANGLE (" + angle + " ms)");

            // ---- 6 armed: ARMED in green, the card's FC line, MUTE on by itself
            Component mute = in(ui, main, "Mute");
            rig.check(mute != null && "SOUND".equals(Ui.edt(() -> BaselineWindowAccess.glyph(mute))), "MUTE shows the sound on before the arming: "
                    + (mute == null ? "none" : Ui.edt(() -> BaselineWindowAccess.glyph(mute))));
            int logAt = rig.log().size();
            pilot.arm(drone);
            long armedOsd = firstTrue(5000, 50, () -> {
                PaintedWords.Word w = exactly(osd(ui), "ARMED");
                return w != null && w.is(green);
            });
            rig.check(armedOsd >= 0, "the OSD says ARMED in green " + armedOsd + " ms after the drone armed");
            ui.until("FC: ARMED on the controller card", 5000, () -> String.valueOf(lineText(ui, "FC:")).startsWith("FC: ARMED"));
            rig.check(same(Ui.edt(line(ui, "FC:")::getForeground), red), "the card's FC: ARMED is red");
            long muted = firstTrue(6000, 100, () -> "MUTED".equals(Ui.edt(() -> BaselineWindowAccess.glyph(mute))));
            rig.check(muted >= 0 && tip(mute).startsWith("SOUND MUTED"), "arming mutes the sound by itself (MUTE's glyph and tip) " + muted + " ms after: " + tip(mute));
            rig.check(!logSince(rig, logAt, "Armed: sound muted").isEmpty(), "the log says the arming muted the sound");

            // ---- 7 flying: the OSD's height and speed follow the drone
            pilot.throttle(0.15);
            pilot.until("the drone to climb past 8 m", 20_000, () -> drone.readout().altM() > 8);
            rig.radio.sticks(0, 0.5, 0, 0.0); // nose down: forward, about its height
            Ui.pause(2500);
            List<String> pairs = new ArrayList<>();
            int altOk = 0, spdOk = 0, n = 0;
            for (int i = 0; i < 8; i++) {
                double alt = BaselineWindowDroneAccess.altitudeM(drone), spd = BaselineWindowDroneAccess.speedKmh(drone);
                PaintedWords.Painted p = osd(ui);
                double osdAlt = p.startingWith("ALT").stream().mapToDouble(w -> number(w.text())).findFirst().orElse(Double.NaN);
                double osdSpd = p.startingWith("SPD").stream().mapToDouble(w -> number(w.text())).findFirst().orElse(Double.NaN);
                pairs.add(String.format(Locale.ROOT, "alt %.1f/%.0f spd %.1f/%.0f", alt, osdAlt, spd, osdSpd));
                n++;
                if (Math.abs(alt - osdAlt) <= 3) altOk++;
                if (Math.abs(spd - osdSpd) <= Math.max(4, spd * 0.2)) spdOk++;
                Ui.pause(300);
            }
            rig.film.remark("Height and speed, the drone's / the OSD's: " + pairs + "; the drone: " + drone.readout());
            rig.check(drone.readout().armed() && BaselineWindowDroneAccess.altitudeM(drone) > 3 && BaselineWindowDroneAccess.speedKmh(drone) > 5,
                    "the drone flies forward, armed (the scene's own flight: else the figures below say nothing)");
            rig.check(altOk >= n - 2, "the OSD's ALT follows the drone's height within 3 m: " + altOk + " of " + n);
            rig.check(spdOk >= n - 2, "the OSD's SPD follows the drone's speed: " + spdOk + " of " + n);
            ui.shot("7 armed and flying: ARMED, ALT and SPD");

            // ---- 8 landed and disarmed: DISARMED again, the sound back
            pilot.throttle(-1);
            rig.radio.sticks(0, 0, 0, -1);
            pilot.until("the drone to come down", 40_000, () -> drone.readout().altM() < 0.5);
            int disarmAt = rig.log().size();
            pilot.disarm(drone);
            long disarmedOsd = firstTrue(5000, 50, () -> exactly(osd(ui), "DISARMED") != null);
            rig.check(disarmedOsd >= 0, "the OSD says DISARMED again " + disarmedOsd + " ms after the disarm");
            long unmuted = firstTrue(6000, 100, () -> "SOUND".equals(Ui.edt(() -> BaselineWindowAccess.glyph(mute))));
            rig.check(unmuted >= 0 && !logSince(rig, logAt, "Disarmed: sound on").isEmpty(), "the disarm brings the sound back (muted by the arming alone): " + unmuted
                    + " ms" + (logSince(rig, disarmAt, "Disarmed: sound on").isEmpty() ? " (said before the switch went off: the drone had disarmed itself)" : ""));
            ui.shot("8 landed and disarmed");

            // ---- 9 STANDBY MODE: everything says nothing is connected again
            pilot.standby();
            ui.until("OFFLINE again", 10_000, () -> pillNow(pill).text().equals("OFFLINE"));
            Pill off = pillNow(pill);
            rig.check(off.says("OFFLINE", "PANEL_2"), "the header says OFFLINE, grey again: " + off);
            ui.until("the PHONE list back", 5000, () -> Ui.edt(phones::isShowing));
            long unnamed = firstTrue(3000, 60, () -> label(ui, main, named) == null); // its line folds away (animated)
            rig.check(unnamed >= 0, "the LINK card no longer names the drone (its line folded away " + unnamed + " ms after)");
            rig.check(pressable(ui, main, "CALIBRATE") && pressable(ui, main, "PILOT UAV"), "CALIBRATE and PILOT UAV can be pressed again");
            rig.check(idleFigure(figureText(ui, main, "FLIGHT CONTROLLER")) && idleFigure(figureText(ui, main, "DEVICE BATTERY")),
                    "FLIGHT CONTROLLER and PHONE BATTERY say - again (or are folded away)");
            rig.check("RC OUTPUT: NOT CONNECTED".equals(lineText(ui, "RC OUTPUT")), "the controller card says RC OUTPUT: NOT CONNECTED again");
            rig.check(chosen(ui).equalsIgnoreCase(drone.name()), "the PHONE list still has the drone flown chosen: " + chosen(ui));
            ui.shot("9 STANDBY MODE: nothing connected");
        });
    }

    /**
     * The two waits before a link: a phone that does not answer PILOT UAV (CONNECTING, the card's STOP - which ends the
     * try - and no alarm: no link was ever up), and a phone asleep (WAKING until its check-in, the video saying so, no
     * LINK LOST and no red frame; the check-in brings the link up by itself).
     */
    @Test
    void aPhoneThatDoesNotAnswerAndASleepingOneAreWaitedForQuietly() throws Exception {
        AppRig.scenario("baseline-link-waits").drones(1).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            Window main = rig.main();
            JLabel pill = pill(rig);
            VirtualDrone drone = rig.drone(chosen(ui));
            Component video = video(ui);

            // ---- no answer: CONNECTING and STOP
            drone.link().silence(System.currentTimeMillis(), 60_000);
            int beeps0 = beeps();
            ui.click("PILOT UAV");
            ui.until("STOP on the LINK card", 10_000, () -> Pilot.showsStop(ui));
            Ui.pause(4000);
            Pill waiting = pillNow(pill);
            rig.check((waiting.text().equals("CONNECTING") || waiting.text().equals("WAITING FOR DEVICE")) && waiting.says(waiting.text(), "WARN"),
                    "the header says it is still connecting, in yellow, not lost: " + waiting);
            java.util.Map<String, Integer> seen = new java.util.LinkedHashMap<>();
            List<String> words = osdOver(ui, 1200, 60, seen);
            rig.film.remark("The OSD while PILOT UAV is not answered: " + seen);
            rig.check(words.contains("CONNECTING") && !words.contains("LINK LOST"), "the OSD says CONNECTING where LINK LOST would be (F-019): " + seen.keySet());
            rig.check(!redFrame(video), "no red frame: no link was lost");
            rig.check(beeps() == beeps0, "no warning beep before the first link: " + (beeps() - beeps0));
            ui.shot("PILOT UAV not answered: CONNECTING, STOP");
            ui.click(Pilot.STOP);
            ui.until("PILOT UAV again", 10_000, () -> pressable(ui, main, "PILOT UAV"));
            rig.check(pillNow(pill).says("OFFLINE", "PANEL_2"), "STOP ends the try: OFFLINE: " + pillNow(pill));
            drone.link().clear();

            // ---- asleep: WAKING until its check-in
            pilot.connect();
            Ui.pause(2500);
            ui.click("DEEP SLEEP");
            pilot.until("the phone asleep", 40_000, () -> String.valueOf(drone.readout().power()).toUpperCase(Locale.ROOT).contains("SLEEP"));
            ui.until("PILOT UAV again", 30_000, () -> ui.has("PILOT UAV"));
            Ui.pause(1500);
            int beeps1 = beeps();
            ui.click("PILOT UAV");
            long waking = firstTrue(8000, 60, () -> pillNow(pill).text().startsWith("WAKING"));
            rig.check(waking >= 0 && pillNow(pill).says("WAKING", "WARN"), "PILOT UAV on a sleeping phone: the header says WAKING in yellow: " + pillNow(pill));
            Ui.pause(1500);
            java.util.Map<String, Integer> asleep = new java.util.LinkedHashMap<>();
            List<String> wakingWords = osdOver(ui, 1200, 60, asleep);
            rig.film.remark("The video while the phone is woken: " + asleep);
            rig.check(wakingWords.stream().anyMatch(w -> w.startsWith("WAKING") || w.toLowerCase(Locale.ROOT).contains("waking")),
                    "the video says it is waking the phone: " + asleep.keySet());
            rig.check(!wakingWords.contains("LINK LOST") && !redFrame(video(ui)), "and no LINK LOST, no red frame: a phone asleep as asked is not lost");
            rig.check(beeps() == beeps1, "and no warning beep: " + (beeps() - beeps1));
            ui.shot("WAKING: the phone woken at its check-in");
            drone.checkNow(); // the phone's next check-in, now
            long ready = firstTrue(30_000, 100, () -> pillNow(pill).says("LINK READY", "OK"));
            rig.check(ready >= 0, "at its check-in the link comes up by itself: LINK READY " + ready + " ms after");
            pilot.waitForVideo();
            ui.shot("woken: LINK READY");
            pilot.standby();
        });
    }

    /** The OSD's red frame (sticks not reaching the drone) round the picture now. */
    static boolean redFrame(Component video) {
        return BaselineLinkTroubleScenario.redFrame(PaintedWords.of(video), video);
    }
}
