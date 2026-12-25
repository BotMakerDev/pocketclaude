// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import com.botmaker.remote.Proc;

/**
 * The tmux sessions the lanes live in, {@code lane-1} and so on, on a tmux server of their own ({@code -L lanes}): the
 * {@code claude} session the phone shows, and whatever is done to its server, never touch them.
 */
final class LaneTmux {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final List<String> TMUX = List.of("tmux", "-L", "lanes");

    private LaneTmux() {
    }

    static String session(int lane) {
        return "lane-" + lane;
    }

    /** {@code =} for this name and no other it begins, and {@code :} for the session's own window. */
    private static String target(int lane) {
        return "=" + session(lane) + ":";
    }

    static boolean alive(int lane) {
        return tmux("has-session", "-t", "=" + session(lane)).ok();
    }

    /** Whether somebody has the lane open. */
    static boolean watched(int lane) {
        Proc clients = tmux("list-clients", "-t", "=" + session(lane));
        return clients.ok() && !clients.out().isBlank();
    }

    /**
     * Starts {@code command} in the lane's session. The first lane starts the server, in a systemd scope of its own:
     * otherwise it ends with the program whose terminal the command was typed in.
     */
    static void start(int lane, String dir, List<String> command) throws IOException {
        List<String> start = new ArrayList<>(TMUX);
        start.addAll(List.of("new-session", "-d", "-s", session(lane), "-x", "160", "-y", "48", "-c", dir, "--"));
        start.addAll(command);
        Proc started = null;
        if (!tmux("list-sessions").ok()) {
            List<String> scoped = new ArrayList<>(List.of("systemd-run", "--user", "--scope", "--quiet", "--collect",
                    "--"));
            scoped.addAll(start);
            started = Proc.run(TIMEOUT, scoped);
        }
        // No systemd here, or a server already: tmux alone.
        if (started == null || !started.ok()) started = Proc.run(TIMEOUT, start);
        if (!started.ok()) throw new IOException("tmux could not start " + session(lane) + ": " + started.out().strip());
        tmux("set-option", "-t", target(lane), "status-right-length", "60");
        tmux("set-option", "-t", target(lane), "status-right", "Ctrl-b then d: leave, the lane goes on ");
    }

    /** Looks once more before the Enter, and throws to hold it back. */
    interface Check {
        void run() throws IOException;
    }

    /** Pastes {@code text} at the session's prompt and presses Enter. */
    static boolean type(int lane, String text) {
        return paste(lane, text) && enter(lane);
    }

    /** The same, with {@code check} between the paste and the Enter. */
    static boolean type(int lane, String text, Check check) throws IOException {
        if (!paste(lane, text)) return false;
        check.run();
        return enter(lane);
    }

    private static boolean enter(int lane) {
        return tmux("send-keys", "-t", target(lane), "Enter").ok();
    }

    private static boolean paste(int lane, String text) {
        String buffer = session(lane);
        boolean typed = tmux("if-shell", "-F", "-t", target(lane), "#{pane_in_mode}",
                "copy-mode -q -t " + target(lane)).ok()
                && tmux("set-buffer", "-b", buffer, "--", text).ok()
                && tmux("paste-buffer", "-p", "-d", "-b", buffer, "-t", target(lane)).ok();
        if (!typed) return false;
        try {
            Thread.sleep(400);   // Claude takes an Enter that comes with the paste for a line break
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return true;
    }

    /** Closes a menu Claude may show; at its prompt it does nothing. */
    static void escape(int lane) {
        tmux("send-keys", "-t", target(lane), "Escape");
        try {
            Thread.sleep(400);   // an Escape followed at once by a key is read as Alt
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static boolean kill(int lane) {
        return tmux("kill-session", "-t", "=" + session(lane)).ok();
    }

    /** Shows the lane in this terminal until the user leaves it. */
    static int open(int lane) throws IOException, InterruptedException {
        List<String> attach = new ArrayList<>(TMUX);
        attach.addAll(List.of("attach-session", "-t", "=" + session(lane)));
        ProcessBuilder shown = new ProcessBuilder(attach).inheritIO();
        shown.environment().remove("TMUX");   // from inside another tmux, which would refuse
        return shown.start().waitFor();
    }

    private static Proc tmux(String... arguments) {
        List<String> command = new ArrayList<>(TMUX);
        command.addAll(List.of(arguments));
        return Proc.run(TIMEOUT, command);
    }
}
