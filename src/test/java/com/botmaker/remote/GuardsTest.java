// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import io.javalin.http.HandlerType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The token and the activity state: the two things a wrong answer from would be a security or a UX bug. */
class GuardsTest {

    @TempDir
    Path dir;

    @Test
    void tokenIsCreatedOnceAndKeptPrivate() throws IOException {
        Path file = dir.resolve("remote").resolve("token");
        Token first = Token.load(file);
        Token again = Token.load(file);
        assertEquals(first.value(), again.value(), "a restart must hand the phone the same URL");
        assertTrue(first.value().length() >= 43, "256 bits of url-safe base64");
        assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                Files.getPosixFilePermissions(file));
    }

    @Test
    void tokenMatchesItselfAndNothingElse() {
        Token token = Token.of("abc123");
        assertTrue(token.matches("abc123"));
        assertFalse(token.matches("abc12"));
        assertFalse(token.matches("abc1234"));
        assertFalse(token.matches(""));
        assertFalse(token.matches(null));
    }

    @Test
    void onlyThePreflightGoesWithoutTheToken() {
        for (HandlerType method : HandlerType.values()) {
            assertEquals(method != HandlerType.OPTIONS, Routes.needsToken(method), method.name());
        }
    }

    @Test
    void hooksTurnAWindowWaitingAndTypingTurnsItBack() {
        Activity activity = new Activity();
        List<Activity.Event> heard = new ArrayList<>();
        activity.listen(heard::add);
        Tmux.Window running = new Tmux.Window(2, "x", "node", false, "");

        assertEquals(Activity.State.RUNNING, activity.stateOf(running), "nothing heard yet");
        assertTrue(activity.hook(2, "Stop", "done").isPresent());
        assertEquals(Activity.State.WAITING, activity.stateOf(running));
        activity.typed(2);
        assertEquals(Activity.State.RUNNING, activity.stateOf(running));
        assertTrue(activity.hook(2, "SomethingNew", "").isEmpty(), "an unknown hook is ignored, not refused");
        assertEquals(2, heard.size());
    }

    @Test
    void aWindowWithoutClaudeIsIdleWhateverTheHooksSaid() {
        Activity activity = new Activity();
        activity.hook(1, "Notification", "permission?");
        assertEquals(Activity.State.IDLE, activity.stateOf(new Tmux.Window(1, "x", "bash", false, "")));
    }

    @Test
    void aKeyIsOnlyPressedWhenItIsOneTheKeyBarOffers() {
        for (String id : List.of("Escape", "Tab", "BTab", "Enter", "Up", "Down", "Left", "Right", "PageUp",
                "PageDown", "C-c", "C-d")) {
            assertEquals(id, PhoneKey.fromId(id).id());
        }
        // The prefix, and what a prefix would do, must never be a key a request can press.
        for (String id : List.of("C-b", "C-b n", "C-b d", "M-x", "Space", "", "escape", "Enter ; kill-server")) {
            assertEquals(PhoneKey.UNKNOWN, PhoneKey.fromId(id), id);
        }
        assertEquals(PhoneKey.UNKNOWN, PhoneKey.fromId(null));
    }

    @Test
    void thePhonesViewHasNoPrefixAndNoStatusLine() {
        String joined = String.join(" ", Tmux.attachCommand("v"));
        for (String option : List.of("prefix None", "prefix2 None", "status off", "mouse on",
                "destroy-unattached on")) {
            assertTrue(joined.contains("set-option " + option), option);
        }
        assertFalse(joined.contains("-g"), "a global option would lock the desktop's terminal too");
    }

    @Test
    void cswapUsageIsReadOncePerTtlAndAFailedReadKeepsTheLastGoodList() {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<List<Cswap.Account>> next =
                new java.util.concurrent.atomic.AtomicReference<>(List.of(new Cswap.Account("1", "me", 10, 20, true)));
        Cswap.Cached cached = new Cswap.Cached(() -> {
            reads.incrementAndGet();
            return next.get();
        }, java.time.Duration.ofSeconds(30), clock::get);

        assertEquals(1, cached.get().size());
        cached.get();
        assertEquals(1, reads.get(), "a second ask inside the ttl is served from memory");

        clock.addAndGet(java.time.Duration.ofSeconds(31).toNanos());
        next.set(List.of());
        assertEquals(1, cached.get().size(), "cswap failing must not blank every header");
        assertEquals(2, reads.get());
    }

    @Test
    void aWindowIndexIsANonNegativeInteger() {
        assertEquals(java.util.OptionalInt.of(0), Routes.windowIndex("0"));
        assertEquals(java.util.OptionalInt.of(12), Routes.windowIndex("12"));
        for (String bad : new String[] {"", "x", "-1", "1.5", "1 2", "99999999999", null}) {
            assertEquals(java.util.OptionalInt.empty(), Routes.windowIndex(bad), String.valueOf(bad));
        }
    }

    @Test
    void qrRendersHalfBlockRows() {
        String qr = Qr.render("http://100.75.38.1:7788/?token=abc");
        assertTrue(qr.lines().count() > 10);
        assertTrue(qr.contains("█"));
    }
}
