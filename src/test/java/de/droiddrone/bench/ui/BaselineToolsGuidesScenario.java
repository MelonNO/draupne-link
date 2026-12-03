package de.droiddrone.bench.ui;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BaselineToolsAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * 2026-11-30 baseline (AREA C, the tools): the guides proven still to work after main's 1.0.73 was merged with the
 * fleet work, as far as the sealed bench allows (no real phone, Windows left as it is: the bench's doors answer). PC
 * setup on a set-up PC is walked to THE PC IS READY (that it may first show a done step: BaselineToolsFindingsScenario,
 * F-C2); CONTINUE WITH DEVICE SETUP keeps setup.pcDone and opens the phone
 * guide: its QR code on the screen reads as Tailscale's Play page, this PC is on Tailscale, the phone row waits and
 * turns when the made-up Tailscale names an Android phone; its settings page's rows tick and untick and are kept; Esc
 * asks first, No keeps it open, Yes closes it. The first-time setup counts its steps with their section, NEXT and BACK
 * move the count, and Esc asks the same.
 */
@Tag("ui")
class BaselineToolsGuidesScenario {
    /** The words a QR code on the screen says, read from the component's own picture; null: none readable. */
    static String qrSays(Component qr) {
        BufferedImage img = Ui.paint(qr);
        int w = img.getWidth(), h = img.getHeight();
        int[] px = img.getRGB(0, 0, w, h, null, 0, w);
        try {
            return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w, h, px)))).getText();
        } catch (Exception e) {
            return null;
        }
    }

    private static List<Component> rows(Window w) {
        return Ui.edt(() -> {
            List<Component> out = new ArrayList<>();
            collect(w, out);
            return out;
        });
    }

    private static void collect(Component c, List<Component> out) {
        if (BaselineToolsAccess.rowState(c) != null && c.isShowing()) out.add(c);
        if (c instanceof java.awt.Container k) for (Component x : k.getComponents()) collect(x, out);
    }

    /** "STEP 2 OF 7   ·   DRONE" of a guide; "" while none shows. */
    private static String counter(Ui ui, Window w) {
        for (JLabel l : ui.all(JLabel.class)) {
            String t = Ui.edt(() -> SwingUtilities.getWindowAncestor(l) == w ? Ui.textOf(l) : null);
            if (t != null && t.startsWith("STEP ")) return t;
        }
        return "";
    }

    private static final String PHONE_ON_TAILSCALE = "{\"BackendState\":\"Running\",\"Self\":{\"HostName\":\"bench-pc\",\"DNSName\":\"bench-pc.bench.ts.net.\","
            + "\"TailscaleIPs\":[\"127.0.0.1\"],\"Online\":true},\"Peer\":{\"nodekey:bench\":{\"HostName\":\"bench-phone\",\"DNSName\":\"bench-phone.bench.ts.net.\","
            + "\"TailscaleIPs\":[\"127.0.0.2\"],\"Online\":true,\"OS\":\"android\"}}}";

    @Test
    void pcSetupLeadsToThePhoneGuideItsQrRowsAndTicksWork() throws Exception {
        AppRig.scenario("baseline-tools-guides-phone").drones(0).setting("advanced", "true").run(rig -> {
            Ui ui = rig.ui;
            MenusScenario.open(ui, "SETUP");
            ui.click("PC SETUP");
            ui.until("the PC setup window", 10_000, () -> ui.window("PC setup") != null);
            Window pc = ui.window("PC setup");
            // a set-up PC: every step done. 2026-12-01 (fin-ui): it may open on TAILSCALE ON THIS PC, done and green, before
            // THE PC IS READY - BaselineToolsFindingsScenario's F-C2; here NEXT walks on to the ready page as a pilot does
            rig.check(within(10_000, () -> counter(ui, pc).contains(" OF ")), "PC setup counts its steps: " + counter(ui, pc));
            ui.shot("PC setup as it opens on a set-up PC");
            for (int i = 0; i < 5 && !ui.sees("THE PC IS READY"); i++) {
                rig.film.remark("PC setup on " + counter(ui, pc) + ": " + LabMoreScenario.saysIn(ui, pc));
                ui.click(in(ui, pc, "NEXT"));
                within(3000, () -> ui.sees("THE PC IS READY"));
            }
            // round 3 (the pilot: "phone" becomes "drone", "device" for what sits on the drone): the phone's guide is the
            // drone's device's (c3a73c3c: Device setup, TAILSCALE ON THE DEVICE, SETTINGS ON THE DEVICE)
            rig.check(ui.sees("THE PC IS READY") && has(ui, pc, "CONTINUE WITH DEVICE SETUP"), "PC setup reaches THE PC IS READY with CONTINUE WITH DEVICE SETUP");
            ui.shot("PC setup: THE PC IS READY");
            int from = rig.log().size();
            ui.click(in(ui, pc, "CONTINUE WITH DEVICE SETUP"));
            ui.until("the phone guide", 10_000, () -> ui.window("Device setup") != null);
            rig.check(within(3000, () -> !logSince(rig, from, "PC setup finished.").isEmpty()), "the log says: PC setup finished.");
            rig.check(within(3000, () -> "true".equals(setting(rig, "setup.pcDone"))), "setup.pcDone=true is kept");
            Window phone = ui.window("Device setup");
            rig.check(within(10_000, () -> ui.sees("TAILSCALE ON THE DEVICE")), "the phone guide opens on TAILSCALE ON THE DEVICE");

            Component qr = ui.first(Component.class, c -> c.getClass().getSimpleName().equals("QrView") && SwingUtilities.getWindowAncestor(c) == phone);
            String says = qrSays(qr);
            rig.film.extra("qr", Ui.paint(qr));
            rig.check("https://play.google.com/store/apps/details?id=com.tailscale.ipn".equals(says), "its QR code on the screen reads as Tailscale's Play page: " + says);
            Component pcRow = Ui.edt(() -> BaselineToolsAccess.checkRow(phone, "This PC on Tailscale"));
            Component phoneRow = Ui.edt(() -> BaselineToolsAccess.checkRow(phone, "Device on Tailscale"));
            rig.check(pcRow != null && within(10_000, () -> "OK".equals(BaselineToolsAccess.rowState(pcRow)) && BaselineToolsAccess.rowDetail(pcRow).contains("bench-pc")),
                    "This PC on Tailscale: OK, bench-pc: " + (pcRow == null ? "" : Ui.edt(() -> BaselineToolsAccess.rowDetail(pcRow))));
            rig.check(phoneRow != null && "PENDING".equals(Ui.edt(() -> BaselineToolsAccess.rowState(phoneRow))), "Device on Tailscale waits (no phone yet)");
            ui.shot("TAILSCALE ON THE DEVICE: waiting for the phone");
            rig.doors.tailscaleStatus(PHONE_ON_TAILSCALE);
            rig.check(phoneRow != null && within(10_000, () -> !"PENDING".equals(BaselineToolsAccess.rowState(phoneRow))),
                    "an Android phone on the made-up Tailscale: the row turns (" + (phoneRow == null ? "" : Ui.edt(() -> BaselineToolsAccess.rowState(phoneRow)) + " \""
                            + Ui.edt(() -> BaselineToolsAccess.rowDetail(phoneRow)) + "\")"));
            ui.shot("the phone seen on Tailscale");

            // on to SETTINGS ON THE DEVICE: the rows tick and untick, kept
            for (int i = 0; i < 3 && !ui.sees("SETTINGS ON THE DEVICE"); i++) {
                ui.click(in(ui, phone, "NEXT"));
                Ui.pause(1200);
            }
            rig.check(ui.sees("SETTINGS ON THE DEVICE"), "NEXT leads to SETTINGS ON THE DEVICE");
            Component yellow = Ui.edt(() -> BaselineToolsAccess.checkRow(phone, "No yellow lines left in DRAUPNE Flight"));
            rig.check(yellow != null && "TODO".equals(Ui.edt(() -> BaselineToolsAccess.rowState(yellow))), "its first row waits for a tick (TODO)");
            if (yellow != null) {
                ui.click(yellow);
                rig.check(within(2000, () -> "OK".equals(BaselineToolsAccess.rowState(yellow))), "a click ticks it (OK)");
                rig.check(within(3000, () -> "true".equals(setting(rig, "setup.phoneSetting.yellow"))), "kept: setup.phoneSetting.yellow=true");
                ui.shot("a phone setting ticked");
                ui.click(yellow);
                rig.check(within(2000, () -> "TODO".equals(BaselineToolsAccess.rowState(yellow))), "a second click unticks it");
                rig.check(within(3000, () -> "false".equals(setting(rig, "setup.phoneSetting.yellow"))), "kept: setup.phoneSetting.yellow=false");
            }

            // Esc asks: No keeps it, Yes closes it
            ui.front(phone);
            keyLater(ui, phone, KeyEvent.VK_ESCAPE, "key Esc in the phone guide");
            Window ask = waitDialog(ui, "Close setup", 5000);
            rig.check(ui.sees("Close the setup? What's done stays done."), "Esc asks: Close the setup? What's done stays done.");
            ui.shot("Esc asks first");
            ui.click(in(ui, ask, "No"));
            Ui.pause(500);
            rig.check(phone.isShowing(), "No: the guide stays open");
            int from2 = rig.log().size();
            ui.front(phone);
            keyLater(ui, phone, KeyEvent.VK_ESCAPE, "key Esc in the phone guide again");
            ask = waitDialog(ui, "Close setup", 5000);
            ui.click(in(ui, ask, "Yes"));
            ui.until("the phone guide closed", 5000, () -> !phone.isShowing());
            rig.check(within(3000, () -> logSince(rig, from2, "closed").stream().anyMatch(l -> l.contains("(Esc)"))), "Yes: closed, the log says by Esc");
            rig.film.remark("setup.phoneDone after the guide was closed by Esc: " + setting(rig, "setup.phoneDone") + " (AppRig's pilot start has it true).");
        });
    }

    @Test
    void theFirstTimeSetupCountsItsStepsAndSectionsAndEscAsks() throws Exception {
        AppRig.scenario("baseline-tools-guides-first").firstStart().run(rig -> {
            Ui ui = rig.ui;
            ui.until("the vehicle choice opens by itself", 15_000, () -> ui.window("Set up a new vehicle") != null); // round 6: ROVER or DRONE first
            ui.click("DRONE");
            ui.click("BETAFLIGHT");
            ui.until("the setup guide opens", 15_000, () -> ui.window("DRAUPNE Link setup") != null);
            Window w = ui.window("DRAUPNE Link setup");
            rig.check(within(10_000, () -> counter(ui, w).matches("STEP 1 OF \\d+.*")), "the count: " + counter(ui, w));
            String c1 = counter(ui, w);
            ui.click(in(ui, w, "NEXT"));
            rig.check(within(5000, () -> counter(ui, w).startsWith("STEP 2 OF")), "NEXT: STEP 2 (" + counter(ui, w) + ")");
            rig.check(counter(ui, w).contains("·"), "the count names the step's section: " + counter(ui, w));
            ui.shot("the setup guide's step 2 with its section");
            ui.click(in(ui, w, "BACK"));
            rig.check(within(5000, () -> counter(ui, w).equals(c1)), "BACK: step 1 again (" + counter(ui, w) + ")");
            keyLater(ui, w, KeyEvent.VK_ESCAPE, "key Esc in the setup guide");
            Window ask = waitDialog(ui, "Close setup", 5000);
            rig.check(ui.sees("Close the setup? What's done stays done."), "Esc asks: Close the setup? What's done stays done.");
            ui.click(in(ui, ask, "No"));
            Ui.pause(500);
            rig.check(w.isShowing(), "Esc, No: the guide stays open");
            ui.front(w);
            keyLater(ui, w, KeyEvent.VK_ESCAPE, "key Esc in the setup guide again");
            ask = waitDialog(ui, "Close setup", 5000);
            ui.click(in(ui, ask, "Yes"));
            ui.until("the setup guide closed", 5000, () -> !w.isShowing());
            rig.check(!"true".equals(setting(rig, "setup.done")), "closed before FINISH: setup.done is not set");
            ui.shot("the main window after the guide closed by Esc");
        });
    }

    private static String setting(AppRig rig, String key) {
        try {
            return rig.settingsOnDisk().get(key);
        } catch (java.io.IOException e) {
            return null;
        }
    }
}
