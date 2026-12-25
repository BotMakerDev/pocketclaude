// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One external command, run to completion or stopped at its timeout — {@code tmux}, {@code cswap}, {@code ip}.
 *
 * <p>Stderr is merged into stdout: every caller wants the text either way, and a command that failed
 * says why in the same stream a human would read.
 */
public record Proc(int exit, String out) {

    public boolean ok() {
        return exit == 0;
    }

    /** Whether the command itself answered no. False when it worked, and when it never started or never finished. */
    public boolean refused() {
        return exit > 0;
    }

    public static Proc run(Duration timeout, String... command) {
        return run(timeout, List.of(command));
    }

    public static Proc run(Duration timeout, List<String> command) {
        long deadline = System.nanoTime() + timeout.toNanos();
        Process process;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            return new Proc(-1, command.getFirst() + ": " + e.getMessage());
        }
        try {
            process.getOutputStream().close();
            // Read before waiting: a command that fills the pipe never exits otherwise. On a thread of its own, since
            // the read ends only when nothing holds the output open any more.
            FutureTask<byte[]> output = new FutureTask<>(() -> process.getInputStream().readAllBytes());
            Thread.ofPlatform().daemon().name("output of " + command.getFirst()).start(output);
            byte[] bytes = output.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (!process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) throw new TimeoutException();
            return new Proc(process.exitValue(), new String(bytes, StandardCharsets.UTF_8));
        } catch (TimeoutException e) {
            return new Proc(-1, command.getFirst() + " did not finish within " + timeout.toSeconds() + "s");
        } catch (IOException e) {
            return new Proc(-1, command.getFirst() + ": " + e.getMessage());
        } catch (ExecutionException e) {
            return new Proc(-1, command.getFirst() + ": " + e.getCause().getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Proc(-1, command.getFirst() + ": interrupted");
        } finally {
            stop(process);
        }
    }

    /** Ends a command that is still running, and what it started. */
    private static void stop(Process process) {
        if (!process.isAlive()) return;
        List<ProcessHandle> started = process.descendants().toList();
        process.destroyForcibly();
        started.forEach(ProcessHandle::destroyForcibly);
    }
}
