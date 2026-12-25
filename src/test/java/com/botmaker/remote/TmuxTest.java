// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A phone's view of one window, on a real tmux server of the test's own: the pom gives the tests a
 * {@code TMUX_TMPDIR} under {@code target} and no {@code TMUX}. Without both, nothing here runs, so the operator's
 * {@code claude} session is never reached.
 */
class TmuxTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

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
