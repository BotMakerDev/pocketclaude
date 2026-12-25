// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A phone's view of one window, on a real tmux server of the test's own: the pom gives the tests a
 * {@code TMUX_TMPDIR} under {@code target} and no {@code TMUX}. Without both, nothing here runs, so the operator's
 * {@code claude} session is never reached.
 */
class TmuxTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path home;

    private boolean started;

    @BeforeEach
    void start() throws Exception {
        String sockets = System.getenv("TMUX_TMPDIR");
        assumeTrue(sockets != null && Path.of(sockets).endsWith(Path.of("target", "tmux")), "no tmux folder of its own");
        assumeTrue(System.getenv("TMUX") == null, "inside a tmux session");
        assumeTrue(Proc.run(TIMEOUT, "tmux", "-V").ok(), "no tmux here");
        Files.createDirectories(Path.of(sockets));
        started = true;
        tmux("-f", "/dev/null", "new-session", "-d", "-s", Tmux.SESSION, "-n", "first", "sleep 300");
        tmux("new-window", "-d", "-t", "claude:1", "-n", "second", "sleep 300");
        tmux("new-window", "-d", "-t", "claude:2", "-n", "third", "sleep 300");
    }

    @AfterEach
    void stop() throws Exception {
        if (!started) return;
        // tmux answers before its server has gone, and the next test starts one on the same socket.
        Optional<ProcessHandle> server =
                ProcessHandle.of(Long.parseLong(tmux("display-message", "-p", "#{pid}").getFirst()));
        tmux("kill-server");
        if (server.isPresent()) server.get().onExit().get(10, TimeUnit.SECONDS);
    }

    @Test
    void aViewShowsItsWindowAtTheSameIndexAndNoOther() throws Exception {
        String view = Tmux.openView(1).orElseThrow().session();
        assertEquals(List.of("1 second"), windows(view));
        assertEquals(List.of("0 first", "1 second", "2 third"), windows(Tmux.SESSION));
    }

    @Test
    void aWindowThatWasClosedHasNoView() throws Exception {
        assertTrue(Tmux.kill(1));
        assertEquals(Optional.empty(), Tmux.openView(1));
        assertEquals(List.of(Tmux.SESSION), sessions());
    }

    @Test
    void anIndexIsNotReadAsAWindowName() throws Exception {
        tmux("rename-window", "-t", "claude:2", "7");
        assertEquals(Optional.empty(), Tmux.openView(7));
    }

    @Test
    void closingTheWindowEndsItsViewAndLeavesTheOthers() throws Exception {
        Tmux.openView(1).orElseThrow();
        String other = Tmux.openView(2).orElseThrow().session();
        assertTrue(Tmux.kill(1));
        assertEquals(List.of(Tmux.SESSION, other), sessions());
        assertEquals(List.of("2 third"), windows(other));
    }

    @Test
    void aViewKeepsItsWindowWhenTheDesktopSwapsTwo() throws Exception {
        String view = Tmux.openView(1).orElseThrow().session();
        tmux("swap-window", "-d", "-s", "claude:1", "-t", "claude:2");
        assertEquals(List.of("1 second"), windows(view));
    }

    @Test
    void aTerminalSaysThatItsWindowWasClosed() throws Exception {
        CompletableFuture<Terminal.Ending> ending = new CompletableFuture<>();
        try (Terminal terminal = attached(ending)) {
            assertTrue(terminal.alive());
            assertTrue(Tmux.kill(1));
            assertEquals(Terminal.Ending.WINDOW_CLOSED, ending.get(10, TimeUnit.SECONDS));
        }
        assertEquals(List.of(Tmux.SESSION), sessions());
    }

    @Test
    void aTerminalDetachedFromTheDesktopSaysOnlyThat() throws Exception {
        CompletableFuture<Terminal.Ending> ending = new CompletableFuture<>();
        try (Terminal ignored = attached(ending)) {
            tmux("detach-client", "-s", sessions().getLast());
            assertEquals(Terminal.Ending.DETACHED, ending.get(10, TimeUnit.SECONDS));
        }
        assertEquals(List.of("0 first", "1 second", "2 third"), windows(Tmux.SESSION));
    }

    @Test
    void aWindowIsKnownFromTheNextOneAtItsIndex() throws Exception {
        Tmux.Window before = Tmux.window(1).orElseThrow();
        assertTrue(Tmux.kill(1));
        tmux("new-window", "-d", "-t", "claude:1", "-n", "second", "sleep 300");
        assertNotEquals(before.id(), Tmux.window(1).orElseThrow().id());
        assertEquals(Optional.empty(), Tmux.window(7));
    }

    /** The routes over a real server on the loopback: what the hook reports, and what a phone's terminal then sends. */
    @Test
    void onlyEnterInTheTerminalAnswersAWaitingWindow() throws Exception {
        Activity activity = new Activity();
        Javalin app = Javalin.create(config -> config.showJavalinBanner = false);
        new Routes(Token.of("t"), activity, new Ntfy(Optional.empty()), new Dirs(home, home.resolve("recent")), "test")
                .install(app);
        app.start("127.0.0.1", 0);
        try (HttpClient client = HttpClient.newHttpClient()) {
            String at = "127.0.0.1:" + app.port();
            assertEquals(204, hook(client, at, 1));
            assertEquals(404, hook(client, at, 7), "no such window");
            Tmux.Window window = Tmux.window(1).orElseThrow();
            assertEquals(Activity.State.WAITING, activity.of(window).orElseThrow().state());

            CompletableFuture<Void> drawn = new CompletableFuture<>();
            WebSocket socket = client.newWebSocketBuilder()
                    .buildAsync(URI.create("ws://" + at + "/ws/term/1?token=t"), new WebSocket.Listener() {
                        @Override
                        public CompletionStage<?> onBinary(WebSocket from, ByteBuffer data, boolean last) {
                            drawn.complete(null);
                            return WebSocket.Listener.super.onBinary(from, data, last);
                        }
                    }).join();
            // The client's close waits for an open socket, so a failure must abort it too.
            try (AutoCloseable ignored = socket::abort) {
                drawn.get(10, TimeUnit.SECONDS);
                CompletableFuture<Activity.Event> heard = new CompletableFuture<>();
                activity.listen(heard::complete);
                // The desktop moves the window: the terminal still shows it, and answers for it.
                tmux("move-window", "-d", "-s", "claude:1", "-t", "claude:5");
                for (String input : List.of("\u001b[<64;10;10M", "\u001b[?1;2c")) {
                    socket.sendBinary(ByteBuffer.wrap(input.getBytes(StandardCharsets.UTF_8)), true).join();
                }
                assertThrows(TimeoutException.class, () -> heard.get(500, TimeUnit.MILLISECONDS));
                assertEquals(Activity.State.WAITING, activity.of(window).orElseThrow().state());

                socket.sendBinary(ByteBuffer.wrap("\r".getBytes(StandardCharsets.UTF_8)), true).join();
                Activity.Event answered = heard.get(10, TimeUnit.SECONDS);
                assertEquals(Activity.State.RUNNING, answered.state());
                assertEquals(5, answered.window());
            }
        } finally {
            app.stop();
        }
    }

    private static int hook(HttpClient client, String at, int window) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + at + "/api/hook"))
                .header("X-Botmaker-Token", "t")
                .POST(HttpRequest.BodyPublishers.ofString("{\"event\":\"Stop\",\"window\":" + window + "}"))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    /** A terminal on window 1, once tmux has drawn on it. */
    private static Terminal attached(CompletableFuture<Terminal.Ending> ending) throws Exception {
        CompletableFuture<Void> drawn = new CompletableFuture<>();
        Terminal terminal = Terminal.attach(1, 80, 24, bytes -> drawn.complete(null), ending::complete).orElseThrow();
        drawn.get(10, TimeUnit.SECONDS);
        assertFalse(ending.isDone());
        return terminal;
    }

    private static List<String> windows(String session) {
        return tmux("list-windows", "-t", "=" + session, "-F", "#{window_index} #{window_name}");
    }

    /** The sessions, {@code claude} first. */
    private static List<String> sessions() {
        return tmux("list-sessions", "-F", "#{session_name}").stream().sorted().toList();
    }

    private static List<String> tmux(String... arguments) {
        String[] command = new String[arguments.length + 1];
        command[0] = "tmux";
        System.arraycopy(arguments, 0, command, 1, arguments.length);
        Proc ran = Proc.run(TIMEOUT, command);
        assertTrue(ran.ok(), ran.out());
        return ran.out().lines().toList();
    }
}
