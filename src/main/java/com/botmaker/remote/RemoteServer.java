// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import io.javalin.Javalin;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import com.botmaker.remote.lanes.LanesMain;

/**
 * {@code java -jar pocketclaude-all.jar [--pair] [--doctor] [--port 7788] [--bind <ip> | --lan]
 * [--token-file <path>] [--ntfy <topic url>] [--big-qr] [--quiet]}
 *
 * <p>{@code --lan} binds the local network address ({@link Lan}), with a warning on every start; {@code --doctor}
 * prints why a phone cannot reach the server ({@link Doctor}) and binds nothing. There is no public-tunnel
 * option, by rule: this serves a shell.
 *
 * <p>{@code lanes ...} as the first word is another program in the same jar ({@link LanesMain}): it serves nothing.
 *
 * <p>Starts, prints the pairing URL and its QR code, serves until killed. Meant to run as a systemd user
 * unit ({@code tools/botmaker-remote.service}); started by hand it prints the same and the QR is what the
 * phone scans.
 *
 * <p><b>Binds the Tailscale address and refuses to start without one</b> — see {@link Tailnet}. {@code --bind}
 * is the override, and it is deliberately a full address rather than a flag: typing {@code 0.0.0.0} is a
 * decision, and the decision should be typed.
 *
 * <p><b>{@code --pair} prints the pairing block and binds nothing</b> (2026-09-17). The QR is a function of
 * the address, the port and the token file — never of a socket — so the one question a running server makes
 * impossible to ask is the one it is least able to refuse. The unit runs {@code --quiet}, which suppresses
 * the QR block and nothing else: the {@code pair:} URL stays one line in the journal, so
 * {@code journalctl --user -u botmaker-remote} is the second way to pair again.
 */
public final class RemoteServer {

    static final int DEFAULT_PORT = 7788;

    /** Where the token lives: the XDG config dir, under this program's own name. */
    static Path defaultTokenFile() {
        String xdg = System.getenv("XDG_CONFIG_HOME");
        Path config = xdg == null || xdg.isBlank()
                ? Path.of(System.getProperty("user.home"), ".config") : Path.of(xdg);
        return config.resolve("botmaker").resolve("remote").resolve("token");
    }

    /**
     * {@code bigQr}: one row per module, for consoles that pad lines (IDE run windows).
     *
     * @param pair print the pairing block for what is already running and bind nothing
     */
    record Options(int port, Optional<String> bind, Path tokenFile, Optional<URI> ntfy, boolean bigQr,
                   boolean quiet, boolean pair, boolean lan, boolean doctor) {

        static Options parse(String[] args) {
            int port = DEFAULT_PORT;
            Optional<String> bind = Optional.empty();
            Path tokenFile = defaultTokenFile();
            Optional<URI> ntfy = Optional.empty();
            boolean bigQr = false;
            boolean quiet = false;
            boolean pair = false;
            boolean lan = false;
            boolean doctor = false;
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--port" -> port = Integer.parseInt(valueOf(args, i++));
                    case "--bind" -> bind = Optional.of(valueOf(args, i++));
                    case "--token-file" -> tokenFile = Path.of(valueOf(args, i++));
                    case "--ntfy" -> ntfy = Optional.of(URI.create(valueOf(args, i++)));
                    case "--big-qr" -> bigQr = true;
                    case "--quiet" -> quiet = true;
                    case "--pair" -> pair = true;
                    case "--lan" -> lan = true;
                    case "--doctor" -> doctor = true;
                    default -> throw new IllegalArgumentException("unknown option " + args[i]);
                }
            }
            if (lan && bind.isPresent()) throw new IllegalArgumentException("--lan and --bind both name the address");
            return new Options(port, bind, tokenFile, ntfy, bigQr, quiet, pair, lan, doctor);
        }

        /** What follows the option at {@code option}; another option there is a value left out. */
        private static String valueOf(String[] args, int option) {
            if (option + 1 == args.length || args[option + 1].startsWith("--")) {
                throw new IllegalArgumentException(args[option] + " needs a value");
            }
            return args[option + 1];
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length > 0 && args[0].equals("lanes")) {
            System.exit(LanesMain.run(List.of(args).subList(1, args.length)));
            return;
        }
        Options options;
        try {
            options = Options.parse(args);
        } catch (RuntimeException e) {
            System.err.println("pocketclaude: " + e.getMessage());
            System.err.println("usage: --pair  --doctor  --port N  --bind IP | --lan  --token-file PATH  --ntfy URL"
                    + "  --big-qr  --quiet");
            System.exit(2);
            return;
        }
        if (options.doctor()) {
            System.exit(Doctor.run(options));
            return;
        }

        String host = options.lan() ? Lan.address().orElse(null) : options.bind().or(Tailnet::address).orElse(null);
        if (host == null && options.lan()) {
            System.err.println("--lan: this machine has no local network address.");
            System.exit(1);
            return;
        }
        if (options.lan()) {
            System.err.println("WARNING: --lan binds " + host + ". Anyone on this network can reach the server, "
                    + "and the token is the only lock on a shell. Use it on a network you trust, and prefer "
                    + "Tailscale (see --doctor for why the phone cannot reach it).");
        }
        if (host == null) {
            System.err.println("No tailscale0 address found and no --bind given. This server hands out a "
                    + "shell; it binds the tailnet or nothing. Run --doctor to see why.");
            Tailnet.reported().ifPresent(ip -> System.err.println("tailscale reports " + ip + " but tailscale0 "
                    + "carries no address: tailscaled lost its interface configuration (often after starting "
                    + "offline). Run: sudo systemctl restart tailscaled"));
            System.exit(1);
            return;
        }
        // Before the tmux check: printing the code for a server that is already serving needs nothing but
        // the token file, and refusing to print it because this process cannot see tmux would be absurd.
        if (options.pair()) {
            pairing(options, host, Token.load(options.tokenFile()));
            return;
        }

        if (Proc.run(java.time.Duration.ofSeconds(5), "tmux", "-V").exit() == -1) {
            System.err.println("tmux is not on PATH; nothing here works without it.");
            System.exit(1);
            return;
        }

        Token token = Token.load(options.tokenFile());
        Activity activity = new Activity();
        Ntfy ntfy = new Ntfy(options.ntfy());
        Dirs dirs = new Dirs(Path.of(System.getProperty("user.home")),
                options.tokenFile().resolveSibling("recent-dirs"));
        Routes routes = new Routes(token, activity, ntfy, dirs, version());

        try {
            start(options, host, routes);
        } catch (RuntimeException e) {
            taken(options, host, e);
            System.exit(1);
            return;
        }

        pairing(options, host, token);
        if (!Cswap.available()) System.out.println("note: cswap is not on PATH — new sessions cannot pick an account");
        if (!ntfy.configured()) System.out.println("note: no --ntfy topic — no background notifications");
    }

    /**
     * Serves {@code routes} on {@code host} and leaves the address for Claude Code's hook ({@link BoundAddress}).
     *
     * @throws RuntimeException when the address cannot be bound
     */
    static Javalin start(Options options, String host, Routes routes) {
        Javalin app = Javalin.create(config -> {
            config.showJavalinBanner = false;
            config.bundledPlugins.enableCors(cors -> cors.addRule(rule -> rule.allowHost(Routes.APP_ORIGIN)));
            config.jetty.modifyWebSocketServletFactory(factory ->
                    factory.setIdleTimeout(java.time.Duration.ofHours(12)));
        });
        routes.install(app);
        app.start(host, options.port());
        try {
            BoundAddress bound = BoundAddress.write(options.tokenFile(), host, app.port());
            Runtime.getRuntime().addShutdownHook(new Thread(bound::remove));
        } catch (IOException e) {
            System.err.println("note: could not write the address beside the token (" + e.getMessage()
                    + ") — Claude Code's hook guesses it");
        }
        return app;
    }

    /**
     * The pairing block: the QR, the URL, the token file. Printed by a server that has just started and by
     * {@code --pair} for one that started hours ago — the same three lines, because they describe the same
     * pairing.
     *
     * <p>{@code --quiet} drops the QR block and keeps the {@code pair:} line: the unit runs quiet so the
     * journal is readable, and a journal without the URL would leave no way to pair at all.
     */
    private static void pairing(Options options, String host, Token token) {
        String url = "http://" + host + ":" + options.port() + "/?token=" + token.value();
        if (!options.quiet()) {
            System.out.println();
            System.out.println(Qr.render(url, options.bigQr()));
        }
        System.out.println("pocketclaude " + version() + " on " + host + ":" + options.port());
        System.out.println("pair: " + url);
        System.out.println("token file: " + options.tokenFile());
    }

    /**
     * What a refused bind says instead of Jetty's stack trace: the address, who holds it, and the three ways
     * out — stop the service, pick another port, or ask for nothing but the code.
     */
    private static void taken(Options options, String host, RuntimeException failure) {
        String where = host + ":" + options.port();
        System.err.println("Could not bind " + where + ": " + rootCause(failure).getMessage());
        Ports.holder(options.port()).ifPresent(who -> System.err.println("Held by " + who + "."));
        System.err.println("  systemctl --user stop botmaker-remote.service   # if that is the packaged server");
        System.err.println("  --port N                                        # serve somewhere else");
        System.err.println("  --pair                                          # just print the pairing QR"
                + " of what is already running");
    }

    private static Throwable rootCause(Throwable thrown) {
        Throwable cause = thrown;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    static String version() {
        String v = RemoteServer.class.getPackage().getImplementationVersion();
        return v == null ? "dev" : v;
    }
}
