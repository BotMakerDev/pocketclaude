// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import com.pty4j.PtyProcess;
import com.pty4j.PtyProcessBuilder;
import com.pty4j.WinSize;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * One pseudo-terminal running {@code tmux attach} on a private view of the session, for one WebSocket.
 *
 * <p>Bytes in, bytes out, and a size. The phone's xterm.js is the terminal; this is the wire between it and
 * the PTY, and it interprets nothing — every escape sequence tmux draws crosses untouched, which is what
 * makes the phone show exactly what a desktop terminal would.
 *
 * <p>The reader is one daemon thread per attached terminal, blocked on the PTY. A phone that drops the
 * socket closes the PTY, {@code tmux attach} exits, and tmux destroys the view (see {@link Tmux#openView}).
 */
public final class Terminal implements AutoCloseable {

    /** Why an attach ended. */
    public enum Ending {
        /** The window is still open: the phone went away, or somebody detached it. */
        DETACHED,
        /** The window is gone, and attaching to its index again would show another one or none. */
        WINDOW_CLOSED
    }

    private final Tmux.View view;
    private final PtyProcess process;
    private final OutputStream input;

    private Terminal(Tmux.View view, PtyProcess process) {
        this.view = view;
        this.process = process;
        this.input = process.getOutputStream();
    }

    /**
     * Attaches to window {@code index} at {@code cols}×{@code rows}, delivering output to {@code sink} and
     * telling {@code ended} why once the attach ends. Empty when there is no such window.
     */
    public static Optional<Terminal> attach(int index, int cols, int rows, Consumer<byte[]> sink,
            Consumer<Ending> ended) throws IOException {
        Optional<Tmux.View> opened = Tmux.openView(index);
        if (opened.isEmpty()) return Optional.empty();
        Tmux.View view = opened.get();
        Map<String, String> env = new HashMap<>(System.getenv());
        env.put("TERM", "xterm-256color");
        env.put("COLORTERM", "truecolor");
        env.put("LANG", env.getOrDefault("LANG", "C.UTF-8"));
        PtyProcess process;
        try {
            process = new PtyProcessBuilder(Tmux.attachCommand(view.session()))
                    .setEnvironment(env)
                    .setInitialColumns(Math.max(cols, 20))
                    .setInitialRows(Math.max(rows, 5))
                    .setRedirectErrorStream(true)
                    .start();
        } catch (IOException e) {
            Tmux.closeView(view.session());
            throw e;
        }
        Terminal terminal = new Terminal(view, process);
        Thread reader = new Thread(() -> terminal.pump(sink, ended), "pty-" + view.session());
        reader.setDaemon(true);
        reader.start();
        return Optional.of(terminal);
    }

    private void pump(Consumer<byte[]> sink, Consumer<Ending> ended) {
        byte[] buffer = new byte[8192];
        try (InputStream out = process.getInputStream()) {
            int n;
            while ((n = out.read(buffer)) >= 0) {
                if (n > 0) {
                    byte[] chunk = new byte[n];
                    System.arraycopy(buffer, 0, chunk, 0, n);
                    sink.accept(chunk);
                }
            }
        } catch (IOException e) {
            // The PTY closed under us — the same as EOF.
        } finally {
            ended.accept(view.windowOpen() ? Ending.DETACHED : Ending.WINDOW_CLOSED);
        }
    }

    /** Keystrokes from the phone, raw. */
    public void write(byte[] bytes) throws IOException {
        input.write(bytes);
        input.flush();
    }

    public void resize(int cols, int rows) {
        if (cols < 20 || rows < 5) return;
        process.setWinSize(new WinSize(cols, rows));
    }

    /** The window it shows, or empty once it closed. */
    public Optional<Tmux.Window> window() {
        return view.window();
    }

    public boolean alive() {
        return process.isAlive();
    }

    @Override
    public void close() {
        try {
            input.close();
        } catch (IOException e) {
            // Closing anyway.
        }
        process.destroy();
        Tmux.closeView(view.session());
    }
}
