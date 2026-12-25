// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An external command ends by its timeout at the latest, whatever it does with its output. */
@Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ProcTest {

    private static final Duration SHORT = Duration.ofSeconds(1);

    @TempDir
    Path dir;

    @Test
    void aCommandThatHangsEndsAtItsTimeout() {
        Proc hung = Proc.run(SHORT, "sleep", "60");
        assertFalse(hung.ok());
        assertFalse(hung.refused(), "it answered nothing");
        assertEquals("sleep did not finish within 1s", hung.out());
    }

    @Test
    void aCommandThatHangsIsStoppedWithWhatItStarted() throws Exception {
        Path pids = dir.resolve("pids");
        Proc.run(SHORT, "sh", "-c", "sleep 60 & echo $$ $! > '" + pids + "'; wait");
        String[] started = Files.readString(pids).trim().split(" ");
        assertEquals(2, started.length);
        for (String pid : started) {
            Optional<ProcessHandle> left = ProcessHandle.of(Long.parseLong(pid));
            if (left.isPresent()) left.get().onExit().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void anOutputHeldOpenAfterTheCommandEndedIsNotWaitedFor() {
        assertFalse(Proc.run(SHORT, "sh", "-c", "sleep 15 & echo done").ok());
    }

    @Test
    void aCommandThatClosesItsOutputAndGoesOnEndsAtItsTimeout() {
        assertFalse(Proc.run(SHORT, "sh", "-c", "exec >&- 2>&-; exec sleep 60").ok());
    }

    @Test
    void moreOutputThanAPipeHoldsIsReadWhole() {
        Proc read = Proc.run(Duration.ofSeconds(8), "sh", "-c", "head -c 300000 /dev/zero; exit 3");
        assertEquals(300_000, read.out().length());
        assertEquals(3, read.exit());
        assertTrue(read.refused());
    }

    @Test
    void aCommandThatIsNotThereSaysSo() {
        Proc missing = Proc.run(SHORT, "no-such-command-here");
        assertEquals(-1, missing.exit());
        assertTrue(missing.out().startsWith("no-such-command-here: "), missing.out());
    }
}
