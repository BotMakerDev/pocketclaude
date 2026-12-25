// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HandlerType;
import io.javalin.http.HttpStatus;
import io.javalin.http.UnauthorizedResponse;
import io.javalin.websocket.WsContext;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * The HTTP and WebSocket surface, in one place so the whole of what a phone can do is readable top to bottom.
 *
 * <pre>
 *   GET    /api/status                    who am I, tmux present, cswap present, ntfy configured
 *   GET    /api/accounts                  the cswap slots
 *   GET    /api/sessions                  the tmux windows with their activity state
 *   POST   /api/sessions {slot,name,cwd}  open a window running Claude under that account, in cwd (home when blank)
 *   DELETE /api/sessions/{i}              kill a window
 *   GET    /api/dirs?path=                a directory's sub-directories, under home only
 *   GET    /api/dirs/recent               the directories sessions started in, newest first
 *   POST   /api/sessions/{i}/send {text,enter} | {key}   type into it without attaching
 *   POST   /api/sessions/{i}/live                        leave copy-mode (scrolled back), if in it
 *   POST   /api/hook          {event,window,message}    Claude Code's hooks report here
 *   WS     /ws/events                     every activity change, as JSON
 *   WS     /ws/term/{i}?cols=&rows=       the terminal: binary both ways, JSON control frames
 * </pre>
 *
 * <p>Every route wants the token — {@code X-Botmaker-Token} header, {@code Authorization: Bearer}, or
 * {@code ?token=} for the WebSocket handshakes a browser cannot add a header to — and answers 401 without
 * it. The hook route is the one exception in <em>where the token comes from</em>, not in whether: the hook
 * script reads it off the same file this server does. A CORS preflight ({@code OPTIONS}) is let through
 * without it, because it cannot carry one; it reaches no route.
 */
public final class Routes {

    /**
     * The phone app's WebView origin (Capacitor's {@code androidScheme: "https"}), the only one granted CORS.
     * The app's fetches are cross-origin to this server, and a missing grant reads as "Failed to fetch".
     */
    static final String APP_ORIGIN = "https://localhost";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Token token;
    private final Activity activity;
    private final Ntfy ntfy;
    private final Dirs dirs;
    private final String version;
    private final Cswap.Cached accounts;
    private final Map<WsContext, Terminal> terminals = new ConcurrentHashMap<>();
    private final List<WsContext> eventSockets = new ArrayList<>();

    public Routes(Token token, Activity activity, Ntfy ntfy, Dirs dirs, String version) {
        this(token, activity, ntfy, dirs, version,
                new Cswap.Cached(Cswap::list, java.time.Duration.ofSeconds(30), System::nanoTime));
    }

    /** For a test that must not run {@code cswap}. */
    Routes(Token token, Activity activity, Ntfy ntfy, Dirs dirs, String version, Cswap.Cached accounts) {
        this.token = token;
        this.accounts = accounts;
        this.dirs = dirs;
        this.activity = activity;
        this.ntfy = ntfy;
        this.version = version;
        activity.listen(this::broadcast);
    }

    public void install(Javalin app) {
        app.before("/api/*", ctx -> {
            if (!needsToken(ctx.method())) return;
            if (!token.matches(tokenOf(ctx))) throw new UnauthorizedResponse("bad or missing token");
        });
        // Before the upgrade, so a route's handlers only ever see a socket that gave the token.
        app.wsBeforeUpgrade(ctx -> {
            if (!token.matches(ctx.queryParam("token"))) throw new UnauthorizedResponse("bad or missing token");
        });

        app.get("/api/status", ctx -> ctx.json(Map.of(
                "version", version,
                "tmux", Tmux.sessionExists(),
                "cswap", Cswap.available(),
                "ntfy", ntfy.configured())));

        app.get("/api/accounts", ctx -> ctx.json(accounts.get()));

        app.get("/api/sessions", ctx -> ctx.json(sessions()));

        app.post("/api/sessions", ctx -> {
            JsonNode body = JSON.readTree(ctx.body());
            String slot = body.path("slot").asText("").trim();
            if (slot.isEmpty()) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "slot is required"));
                return;
            }
            // "continue" + "from": the same conversation under another account, in the directory window `from`
            // is in. cwd, when given, wins; either way the directory must be under home.
            boolean continued = body.path("continue").asBoolean(false);
            String requested = body.path("cwd").asText("");
            if (continued && requested.isBlank() && body.hasNonNull("from")) {
                OptionalInt from = windowIndex(body.get("from").asText());
                if (from.isEmpty()) {
                    ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "from is not a window index"));
                    return;
                }
                requested = Tmux.paneDir(from.getAsInt()).map(java.nio.file.Path::toString).orElse("");
            }
            Optional<java.nio.file.Path> cwd = dirs.resolve(requested);
            if (cwd.isEmpty()) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "cwd is not a directory under " + dirs.home()));
                return;
            }
            Optional<Tmux.Window> made = Tmux.create(slot, body.path("name").asText(""), cwd.get(), continued);
            if (made.isEmpty()) {
                ctx.status(HttpStatus.BAD_GATEWAY).json(Map.of("error", "tmux could not open a window"));
                return;
            }
            dirs.used(cwd.get());
            ctx.status(HttpStatus.CREATED).json(session(made.get()));
        });

        app.get("/api/dirs", ctx -> {
            Optional<Dirs.Listing> listing = dirs.list(ctx.queryParam("path"));
            if (listing.isEmpty()) {
                ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "not a directory under " + dirs.home()));
                return;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("path", listing.get().path());
            out.put("parent", listing.get().parent().orElse(null));
            out.put("home", dirs.home().toString());
            out.put("dirs", listing.get().dirs());
            ctx.json(out);
        });

        app.get("/api/dirs/recent", ctx -> ctx.json(dirs.recent()));

        app.delete("/api/sessions/{i}", ctx -> {
            OptionalInt parsed = windowIndex(ctx.pathParam("i"));
            if (parsed.isEmpty()) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "not a window index"));
                return;
            }
            int index = parsed.getAsInt();
            if (!Tmux.kill(index)) {
                ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "no window " + index));
                return;
            }
            ctx.status(HttpStatus.NO_CONTENT);
        });

        app.post("/api/sessions/{i}/send", ctx -> {
            OptionalInt parsed = windowIndex(ctx.pathParam("i"));
            if (parsed.isEmpty()) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "not a window index"));
                return;
            }
            int index = parsed.getAsInt();
            JsonNode body = JSON.readTree(ctx.body());
            boolean ok;
            boolean entered;
            if (body.hasNonNull("key")) {
                PhoneKey key = PhoneKey.fromId(body.get("key").asText());
                if (key == PhoneKey.UNKNOWN) {
                    ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "key is not one of " + allowedKeys()));
                    return;
                }
                entered = key == PhoneKey.ENTER;
                ok = Tmux.key(index, key.id());
            } else {
                entered = body.path("enter").asBoolean(true);
                ok = Tmux.type(index, body.path("text").asText(""), entered);
            }
            if (!ok) {
                ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "no window " + index));
                return;
            }
            if (entered) Tmux.window(index).ifPresent(activity::answered);
            ctx.status(HttpStatus.NO_CONTENT);
        });

        app.post("/api/sessions/{i}/live", ctx -> {
            OptionalInt parsed = windowIndex(ctx.pathParam("i"));
            if (parsed.isEmpty()) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "not a window index"));
                return;
            }
            if (!Tmux.leaveScroll(parsed.getAsInt())) {
                ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "no window " + parsed.getAsInt()));
                return;
            }
            ctx.status(HttpStatus.NO_CONTENT);
        });

        app.post("/api/hook", ctx -> {
            JsonNode body = JSON.readTree(ctx.body());
            int index = body.path("window").asInt(-1);
            if (index < 0) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "window is required"));
                return;
            }
            Optional<Tmux.Window> window = Tmux.window(index);
            if (window.isEmpty()) {
                ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "no window " + index));
                return;
            }
            Optional<Activity.Event> fired = activity.hook(window.get(),
                    body.path("event").asText(""), body.path("message").asText(""));
            fired.filter(e -> e.state() == Activity.State.WAITING).ifPresent(e ->
                    ntfy.send("Claude is waiting (window " + e.window() + ")",
                            e.message().isBlank() ? "Turn finished." : e.message()));
            ctx.status(HttpStatus.NO_CONTENT);
        });

        app.ws("/ws/events", ws -> {
            ws.onConnect(ctx -> {
                ctx.enableAutomaticPings();
                synchronized (eventSockets) {
                    eventSockets.add(ctx);
                }
            });
            ws.onClose(ctx -> {
                synchronized (eventSockets) {
                    eventSockets.remove(ctx);
                }
            });
        });

        app.ws("/ws/term/{i}", ws -> {
            ws.onConnect(ctx -> {
                ctx.enableAutomaticPings();
                OptionalInt parsed = windowIndex(ctx.pathParam("i"));
                if (parsed.isEmpty()) {
                    ctx.closeSession(4400, "not a window index");
                    return;
                }
                int index = parsed.getAsInt();
                int cols = intParam(ctx.queryParam("cols"), 80);
                int rows = intParam(ctx.queryParam("rows"), 24);
                try {
                    Optional<Terminal> terminal = Terminal.attach(index, cols, rows,
                            bytes -> {
                                if (ctx.session.isOpen()) ctx.send(ByteBuffer.wrap(bytes));
                            },
                            ending -> {
                                if (!ctx.session.isOpen()) return;
                                switch (ending) {
                                    case DETACHED -> ctx.closeSession(1000, "detached");
                                    case WINDOW_CLOSED -> ctx.closeSession(4404, "window " + index + " was closed");
                                }
                            });
                    if (terminal.isEmpty()) {
                        ctx.closeSession(4404, "no window " + index);
                        return;
                    }
                    terminals.put(ctx, terminal.get());
                } catch (IOException e) {
                    // The window may well be there, so not 4404: the app connects again.
                    ctx.send(event("error", Map.of("message", e.getMessage())));
                    ctx.closeSession(1011, "could not attach");
                }
            });
            ws.onBinaryMessage(ctx -> {
                Terminal terminal = terminals.get(ctx);
                if (terminal == null) return;
                byte[] bytes = ctx.data();
                try {
                    terminal.write(bytes);
                    if (answers(bytes)) terminal.window().ifPresent(activity::answered);
                } catch (IOException e) {
                    ctx.closeSession(1011, "pty write failed");
                }
            });
            ws.onMessage(ctx -> {
                Terminal terminal = terminals.get(ctx);
                if (terminal == null) return;
                JsonNode control = JSON.readTree(ctx.message());
                if ("resize".equals(control.path("type").asText())) {
                    terminal.resize(control.path("cols").asInt(0), control.path("rows").asInt(0));
                }
            });
            ws.onClose(ctx -> {
                Terminal terminal = terminals.remove(ctx);
                if (terminal != null) terminal.close();
            });
            ws.onError(ctx -> {
                Terminal terminal = terminals.remove(ctx);
                if (terminal != null) terminal.close();
            });
        });
    }

    // --- shapes ------------------------------------------------------------------------------------------

    private List<Map<String, Object>> sessions() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Tmux.Window window : Tmux.list()) out.add(session(window));
        return out;
    }

    private Map<String, Object> session(Tmux.Window window) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("index", window.index());
        row.put("name", window.name());
        row.put("command", window.command());
        row.put("slot", window.slot());
        if (!window.slot().isEmpty()) {
            accounts.get().stream().filter(a -> a.slot().equals(window.slot())).findFirst().ifPresent(a -> {
                Map<String, Object> account = new LinkedHashMap<>();
                account.put("label", a.label());
                account.put("fiveHour", a.fiveHour());
                account.put("sevenDay", a.sevenDay());
                row.put("account", account);
            });
        }
        row.put("state", activity.stateOf(window).id());
        activity.of(window).ifPresent(e -> {
            row.put("message", e.message());
            row.put("at", e.at().toString());
        });
        return row;
    }

    private void broadcast(Activity.Event fired) {
        String text = event("activity", Map.of(
                "window", fired.window(),
                "state", fired.state().id(),
                "message", fired.message(),
                "at", fired.at().toString()));
        List<WsContext> targets;
        synchronized (eventSockets) {
            targets = new ArrayList<>(eventSockets);
        }
        targets.addAll(terminals.keySet());
        for (WsContext ctx : targets) {
            if (ctx.session.isOpen()) ctx.send(text);
        }
    }

    private static String event(String type, Map<String, Object> fields) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", type);
        out.putAll(fields);
        try {
            return JSON.writeValueAsString(out);
        } catch (IOException e) {
            return "{\"type\":\"" + type + "\"}";
        }
    }

    /**
     * A CORS preflight is the one request that cannot carry the token: the WebView sends it before the real
     * request, stripped of every custom header. It runs no route; the CORS plugin answers it.
     */
    static boolean needsToken(HandlerType method) {
        return method != HandlerType.OPTIONS;
    }

    static String tokenOf(Context ctx) {
        String header = ctx.header("X-Botmaker-Token");
        if (header != null) return header;
        String auth = ctx.header("Authorization");
        if (auth != null && auth.startsWith("Bearer ")) return auth.substring("Bearer ".length());
        return ctx.queryParam("token");
    }

    /**
     * Whether a terminal's input gives Claude something to do: only Enter, a carriage return, does. A terminal also
     * sends what nobody typed, a scroll by finger and its replies to a program's questions, and none of those has one.
     */
    static boolean answers(byte[] input) {
        for (byte b : input) {
            if (b == '\r') return true;
        }
        return false;
    }

    /** A tmux window index from a path segment; empty for anything but a non-negative integer. */
    static OptionalInt windowIndex(String text) {
        try {
            int index = Integer.parseInt(text);
            return index < 0 ? OptionalInt.empty() : OptionalInt.of(index);
        } catch (NumberFormatException e) {
            return OptionalInt.empty();
        }
    }

    private static String allowedKeys() {
        return Arrays.stream(PhoneKey.values()).filter(k -> k != PhoneKey.UNKNOWN)
                .map(PhoneKey::id).collect(Collectors.joining(", "));
    }

    private static int intParam(String value, int fallback) {
        try {
            return value == null ? fallback : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
