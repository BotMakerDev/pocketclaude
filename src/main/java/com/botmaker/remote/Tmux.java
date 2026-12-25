// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The tmux session the phone attaches to — {@code claude} — and its windows, one per Claude account.
 *
 * <p>tmux is the whole persistence story: a Claude session lives in a tmux window, the phone attaches to
 * that window and detaches when the app sleeps, and nothing about the conversation is held here. That is
 * also why an account is a <em>window name</em>: {@code cswap run <slot> -- claude} is what the window runs,
 * and the slot is the one fact the phone needs to tell two windows apart.
 *
 * <p>Every call is a fresh {@code tmux} process. The list is asked for when a screen is drawn; nothing is
 * cached, because tmux is the truth and a cached list would go on showing a window the user closed from
 * the desktop.
 */
public final class Tmux {

    /** The session every window lives in. */
    public static final String SESSION = "claude";

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    /** The format {@link #list()} asks for; {@link #parse(String)} reads exactly this. */
    static final String FORMAT = "#{pid}\t#{window_id}\t#{window_index}\t#{window_name}\t#{pane_current_command}\t"
            + "#{window_active}\t#{@slot}";

    /**
     * What names one window for as long as it is open, and no other after it: its index goes to the next window.
     *
     * @param server the process id of the tmux server, since a new server numbers its windows from {@code @0} again
     * @param window tmux's own id, {@code @3}
     */
    public record WindowId(long server, String window) {
    }

    /**
     * One window.
     *
     * @param id      what tells it from the windows that had its index before
     * @param index   the tmux window index, which every route takes
     * @param name    the window name — the cswap slot it was created for, or whatever the user renamed it
     * @param command the foreground command in the active pane ({@code node} while Claude runs, a shell when
     *                it has exited)
     * @param active  tmux's own current window, which the phone does not care about but a test can assert
     * @param slot    the cswap slot the window was opened for, kept in the window's {@code @slot} option so a
     *                rename does not lose it; empty for a window this server did not open
     */
    public record Window(WindowId id, int index, String name, String command, boolean active, String slot) {

        /** Whether Claude is still running in this window: it is a node program, and a shell means it quit. */
        public boolean claudeRunning() {
            return "node".equals(command) || "claude".equals(command);
        }
    }

    private Tmux() {
    }

    /** The windows of the session, in index order; an absent session is an empty list, not a failure. */
    public static List<Window> list() {
        Proc listed = Proc.run(TIMEOUT, "tmux", "list-windows", "-t", SESSION, "-F", FORMAT);
        return listed.ok() ? parse(listed.out()) : List.of();
    }

    /** The window at {@code index} now, or empty when there is none. */
    public static Optional<Window> window(int index) {
        return list().stream().filter(w -> w.index() == index).findFirst();
    }

    static List<Window> parse(String text) {
        List<Window> windows = new ArrayList<>();
        for (String line : text.lines().toList()) {
            String[] parts = line.split("\t", -1);
            if (parts.length < 6) continue;
            try {
                windows.add(new Window(new WindowId(Long.parseLong(parts[0].trim()), parts[1]),
                        Integer.parseInt(parts[2].trim()), parts[3], parts[4], "1".equals(parts[5].trim()),
                        parts.length > 6 ? parts[6].trim() : ""));
            } catch (NumberFormatException e) {
                // A line that is not a window; tmux prints none, but a stray message must not empty the list.
            }
        }
        return List.copyOf(windows);
    }

    /** Whether the session exists at all. */
    public static boolean sessionExists() {
        return Proc.run(TIMEOUT, "tmux", "has-session", "-t", SESSION).ok();
    }

    /**
     * Opens a window running Claude under {@code slot}, creating the session when there is none.
     *
     * <p>The window's name is the slot's label so two accounts read apart in the list. {@code -d} keeps
     * tmux's own current window where it was: somebody typing at the desktop must not have their window
     * swapped under them because a phone opened another.
     */
    public static Optional<Window> create(String slot, String name, Path cwd) {
        return create(slot, name, cwd, false);
    }

    /**
     * As {@link #create(String, String, Path)}; with {@code continueSession} Claude starts as {@code claude
     * --continue}, which resumes the directory's latest conversation. {@code cswap run} shares every account's
     * {@code projects/} by default, so the conversation of another account's window is found.
     */
    public static Optional<Window> create(String slot, String name, Path cwd, boolean continueSession) {
        Proc made = Proc.run(TIMEOUT,
                createCommand(sessionExists(), slot, name, cwd, continueSession).toArray(String[]::new));
        if (!made.ok()) return Optional.empty();
        String printed = made.out().trim();
        try {
            int index = Integer.parseInt(printed);
            Proc.run(TIMEOUT, "tmux", "set-option", "-w", "-t", target(index), "@slot", slot);
            return window(index);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /**
     * The tmux command {@link #create} runs: a new window in the session, or the session itself when there is
     * none. {@code -c} is where Claude starts — the directory the phone picked, already checked by {@link Dirs}.
     */
    static List<String> createCommand(boolean sessionExists, String slot, String name, Path cwd) {
        return createCommand(sessionExists, slot, name, cwd, false);
    }

    static List<String> createCommand(boolean sessionExists, String slot, String name, Path cwd,
            boolean continueSession) {
        String windowName = name == null || name.isBlank() ? "account " + slot : name;
        List<String> command = new ArrayList<>(sessionExists
                ? List.of("tmux", "new-window", "-d", "-P", "-F", "#{window_index}", "-t", SESSION)
                : List.of("tmux", "new-session", "-d", "-P", "-F", "#{window_index}", "-s", SESSION));
        command.addAll(List.of("-c", cwd.toString(), "-n", windowName, "--", "cswap", "run", slot, "--", "claude"));
        if (continueSession) command.add("--continue");
        return command;
    }

    /** The directory a window's pane is in, or empty when tmux has no such window. */
    public static Optional<Path> paneDir(int index) {
        Proc asked = Proc.run(TIMEOUT, "tmux", "display-message", "-p", "-t", target(index), "#{pane_current_path}");
        String out = asked.out().trim();
        return asked.ok() && !out.isEmpty() ? Optional.of(Path.of(out)) : Optional.empty();
    }

    /** Closes a window; whatever ran in it is gone. False when tmux refused (no such window). */
    public static boolean kill(int index) {
        return Proc.run(TIMEOUT, "tmux", "kill-window", "-t", target(index)).ok();
    }

    /**
     * Types {@code text} into a window as if at its keyboard, then presses Enter when {@code enter}.
     *
     * <p>{@code -l} sends the text literally, so {@code /clear} is not read as a key name. The specials a
     * quick-reply bar needs ({@code Escape}, {@code C-c}) go through {@link #key(int, String)} instead.
     *
     * <p>A window scrolled back returns to the live screen first: copy-mode reads what is typed as its own commands.
     */
    public static boolean type(int index, String text, boolean enter) {
        for (List<String> command : typeCommands(index, text, enter)) {
            if (!Proc.run(TIMEOUT, command).ok()) return false;
        }
        return true;
    }

    /** What {@link #type} runs, in order; the first that fails ends it. */
    static List<List<String>> typeCommands(int index, String text, boolean enter) {
        List<List<String>> commands = new ArrayList<>();
        commands.add(leaveScrollCommand(index));
        if (!text.isEmpty()) commands.add(List.of("tmux", "send-keys", "-t", target(index), "-l", "--", text));
        if (enter) commands.add(List.of("tmux", "send-keys", "-t", target(index), "Enter"));
        return commands;
    }

    /**
     * Leaves copy-mode (the scrolled-back view) when the window's pane is in it, and does nothing otherwise.
     *
     * <p>Not a key: {@code Escape} or {@code q} sent to a pane that is not in copy-mode land in Claude. The
     * {@code if-shell -F} asks tmux first, so a pane at the live screen is left alone, and {@code copy-mode -q} ends
     * whatever mode the pane is in, the clock and the tree too. The pane is shared by every view of the window, the
     * phone's included.
     */
    public static boolean leaveScroll(int index) {
        return Proc.run(TIMEOUT, leaveScrollCommand(index)).ok();
    }

    private static List<String> leaveScrollCommand(int index) {
        return List.of("tmux", "if-shell", "-F", "-t", target(index), "#{pane_in_mode}",
                "copy-mode -q -t " + target(index));
    }

    /** Presses one tmux key name — {@code Escape}, {@code C-c}, {@code Enter}, {@code Up}. */
    public static boolean key(int index, String keyName) {
        return Proc.run(TIMEOUT, "tmux", "send-keys", "-t", target(index), keyName).ok();
    }

    /**
     * A private view of window {@code index} for one phone; empty when there is no such window.
     *
     * <p><b>Not {@code tmux attach -t claude}.</b> Every client attached to one session shares its current
     * window, so a phone opening window 2 would swap the desktop terminal to window 2 as well. The view is a
     * session of its own that holds that one window, linked by its id: when the window closes, the view has none
     * left and ends with it. A <em>grouped</em> session ({@code new-session -t claude}) holds them all, and tmux
     * moves it to another window when its own one closes. {@code destroy-unattached} lets tmux remove the view the
     * moment the phone detaches, so a phone that vanishes mid-session leaves nothing behind. The attach command
     * for the PTY is {@code tmux attach -t <the view>}.
     *
     * @throws IOException when tmux could not make the view although the window is there
     */
    public static Optional<View> openView(int index) throws IOException {
        Optional<String> window = windowId(index);
        if (window.isEmpty()) return Optional.empty();
        View view = new View(SESSION + "-view-" + Long.toUnsignedString(System.nanoTime(), 36), window.get());
        // The same index in both sessions, so tmux names the window alike whichever one it is asked through.
        String place = view.session() + ":" + index;
        List<List<String>> steps = List.of(
                // tmux makes no session without a window: this one runs nothing of the user's, and goes below.
                List.of("tmux", "new-session", "-d", "-s", view.session(), "sleep 60"),
                List.of("tmux", "link-window", "-k", "-s", view.windowId(), "-t", place),
                List.of("tmux", "kill-window", "-a", "-t", place));
        for (List<String> step : steps) {
            Proc ran = Proc.run(TIMEOUT, step);
            if (ran.ok()) continue;
            closeView(view.session());
            if (!view.windowOpen()) return Optional.empty();
            throw new IOException("tmux could not show window " + index + ": " + ran.out().trim());
        }
        return Optional.of(view);
    }

    /**
     * A view {@link #openView} made.
     *
     * @param session  the view's own tmux session
     * @param windowId tmux's id of the window it shows ({@code @3}), which no other window ever takes
     */
    public record View(String session, String windowId) {

        /** Whether the window it shows is still open; a tmux that does not answer has not said it closed. */
        public boolean windowOpen() {
            return !Proc.run(TIMEOUT, "tmux", "list-panes", "-t", windowId).refused();
        }

        /** The window it shows, at the index it has now; empty once it closed. */
        public Optional<Window> window() {
            return list().stream().filter(w -> w.id().window().equals(windowId)).findFirst();
        }
    }

    /**
     * tmux's id of the window at {@code index}, or empty when there is none. Asked of the list, not of a target:
     * tmux reads {@code claude:7} as a window named 7 when no window has that index.
     *
     * @throws IOException when tmux did not answer; no session at all is an answer, and an empty one
     */
    private static Optional<String> windowId(int index) throws IOException {
        Proc listed = Proc.run(TIMEOUT, "tmux", "list-windows", "-t", SESSION,
                "-f", "#{==:#{window_index}," + index + "}", "-F", "#{window_id}");
        if (!listed.ok() && !listed.refused()) throw new IOException(listed.out());
        String id = listed.out().trim();
        return listed.ok() && !id.isEmpty() ? Optional.of(id) : Optional.empty();
    }

    /** Removes a view {@link #openView} made; harmless when tmux already destroyed it. */
    public static void closeView(String view) {
        Proc.run(TIMEOUT, "tmux", "kill-session", "-t", view);
    }

    /**
     * The command a terminal attaches a view with.
     *
     * <p>{@code destroy-unattached} is set <em>after</em> attaching, in the same command chain: set on the
     * detached session {@link #openView} just made, tmux destroys it on the spot, before anything attaches
     * (found the hard way — the first attach ended with "detached" a millisecond in).
     *
     * <p>{@code mouse on} is set on the view the same way, and so only on the phone's view: {@code mouse} is a
     * session option, and each session keeps its own. It makes tmux ask the phone's terminal for mouse
     * reports, so a wheel report (the app turns a finger drag into one) scrolls the pane's history in
     * copy-mode. Without it Claude Code's output could not be scrolled at all: tmux draws on the alternate
     * screen, which has no scrollback of its own. A desktop client on {@code claude} keeps its own setting.
     */
    public static String[] attachCommand(String view) {
        return new String[] {"tmux", "attach-session", "-t", view,
                ";", "set-option", "destroy-unattached", "on",
                ";", "set-option", "mouse", "on",
                // The lock (2026-11-27, tools/lab.sh): with no prefix, a phone keystroke is never a tmux command,
                // so it cannot change window, open one, detach or enter the command prompt; with no status line
                // there is nothing to tap to change window. Both are session options, so only this view is locked.
                ";", "set-option", "prefix", "None",
                ";", "set-option", "prefix2", "None",
                ";", "set-option", "status", "off"};
    }

    static String target(int index) {
        return SESSION + ":" + index;
    }
}
