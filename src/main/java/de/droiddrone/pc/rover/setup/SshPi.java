package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.Names;
import de.droiddrone.pc.setup.Tailscale;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Rover round 8: the app's own Pi part of "Set up a new rover" - the PI list from this PC's Tailscale (its Linux
 * devices, online first), the next free rover name from the app's name map, CHECK and INSTALL by {@link PiInstaller}
 * over {@link SshShell} with this PC's known_hosts and SSH key, the bundle from {@link RoverBundle#places()}, the link
 * key and port from this PC's settings, and "found by its name" through the name map (the name service, asked to scan
 * at once) and a direct {@link NameProbe} to the Pi's Tailscale address.
 */
public final class SshPi implements RoverSetupSteps.Pi {
    private final PiInstaller installer;
    private final Supplier<List<RoverSetupSteps.PiDevice>> devices;
    private final Supplier<String> nextName;

    SshPi(PiInstaller installer, Supplier<List<RoverSetupSteps.PiDevice>> devices, Supplier<String> nextName) {
        this.installer = installer;
        this.devices = devices;
        this.nextName = nextName;
    }

    /**
     * @param linkKey  this PC's link key (its settings' key=), read when a step runs
     * @param linkPort this PC's link port: the rover's PORT, and where it is asked for its name
     * @param names    the app's name map
     * @param scanSoon asks the name service for a scan now
     */
    public static SshPi forApp(Supplier<String> linkKey, IntSupplier linkPort, Names names, Runnable scanSoon) {
        Path known = Path.of(System.getProperty("user.home"), ".ssh", "known_hosts");
        PiInstaller.Finder finder = finder(linkKey, linkPort, names, scanSoon);
        PiInstaller installer = new PiInstaller(login -> SshShell.open(login, known), () -> RoverBundle.find(RoverBundle.places()),
                linkKey, PcSshKey.ofThisPc(), finder);
        return new SshPi(installer, SshPi::tailnet, () -> {
            String free = names == null ? null : names.firstFree(Names.Kind.ROVER, List.of());
            return free == null ? "RoverAlpha" : free;
        });
    }

    /**
     * The app's discovery for "found by its name": the name map (the name service asked to scan at once) when it filed
     * the name since this finder was made, at the Pi's address; else one NAME_QUERY to the Pi itself on the link port.
     * Another device online under the name: {@link PiInstaller.Finder#elsewhere}.
     */
    static PiInstaller.Finder finder(Supplier<String> linkKey, IntSupplier linkPort, Names names, Runnable scanSoon) {
        return new PiInstaller.Finder() {
            private final long since = System.currentTimeMillis();

            @Override
            public String answers(String name, String piAddress) {
                if (scanSoon != null) scanSoon.run();
                Names.Entry e = names == null ? null : names.get(name);
                if (e != null && e.online() && e.lastSeen() >= since && (piAddress == null || piAddress.equals(e.ip()))) return e.ip();
                return NameProbe.ask(linkKey.get(), piAddress, linkPort.getAsInt(), name, 1500);
            }

            @Override
            public String elsewhere(String name, String piAddress) {
                Names.Entry e = names == null ? null : names.get(name);
                return e != null && e.online() && e.ip() != null && !e.ip().equals(piAddress) ? e.ip() : null;
            }
        };
    }

    /** This PC's tailnet's Linux devices (a Pi says linux), online first, then by name. */
    static List<RoverSetupSteps.PiDevice> tailnet() {
        return linuxDevices(Tailscale.status());
    }

    static List<RoverSetupSteps.PiDevice> linuxDevices(Tailscale.Status s) {
        List<RoverSetupSteps.PiDevice> out = new ArrayList<>();
        if (s == null || !s.signedIn()) return out;
        for (Tailscale.Peer p : s.peers()) {
            if (!"linux".equalsIgnoreCase(p.os()) || p.ip() == null || p.ip().isEmpty()) continue;
            out.add(new RoverSetupSteps.PiDevice(p.hostName(), p.ip(), p.online()));
        }
        out.sort(Comparator.comparing((RoverSetupSteps.PiDevice d) -> !d.online()).thenComparing(d -> d.name().toLowerCase(Locale.ROOT)));
        return out;
    }

    @Override
    public String publicKey() {
        return PiCard.publicKey(Path.of(System.getProperty("user.home"), ".ssh"));
    }

    @Override
    public RoverSetupSteps.Outcome find() {
        return RoverSetupSteps.Outcome.no("CHECK logs in to the Pi with its user and password.");
    }

    @Override
    public RoverSetupSteps.Outcome install(String roverName, Consumer<String> log) {
        return RoverSetupSteps.Outcome.no("PASSWORD: the Pi user's password.");
    }

    @Override
    public List<RoverSetupSteps.PiDevice> devices() {
        try {
            return devices.get();
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    @Override
    public String nextName() {
        return nextName.get();
    }

    @Override
    public RoverSetupSteps.Outcome check(PiLogin login, Consumer<String> log) {
        return installer.check(login, log);
    }

    @Override
    public RoverSetupSteps.Outcome install(PiLogin login, PiSettings settings, Consumer<String> log) {
        return installer.install(login, settings, log);
    }
}
