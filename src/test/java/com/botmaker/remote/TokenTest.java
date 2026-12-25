// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The token: kept across restarts, in a file only its owner reads, and compared whole. */
class TokenTest {

    private static final Set<PosixFilePermission> OWNER_ONLY = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> OPEN = PosixFilePermissions.fromString("rw-r--r--");

    @TempDir
    Path dir;

    @Test
    void tokenIsCreatedOnceAndKeptPrivate() throws IOException {
        Path file = dir.resolve("remote").resolve("token");
        Token first = Token.load(file);
        Token again = Token.load(file);
        assertEquals(first.value(), again.value(), "a restart must hand the phone the same URL");
        assertTrue(first.value().length() >= 43, "256 bits of url-safe base64");
        assertEquals(OWNER_ONLY, Files.getPosixFilePermissions(file));
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList(), "nothing is left beside it");
        }
    }

    @Test
    void aTokenFileOthersCouldReadIsRestricted() throws IOException {
        Path file = Files.writeString(dir.resolve("token"), "kept\n");
        Files.setPosixFilePermissions(file, OPEN);
        assertEquals("kept", Token.load(file).value());
        assertEquals(OWNER_ONLY, Files.getPosixFilePermissions(file));
    }

    /** The token goes into a file that was never open to others, so a reader of the old one gets nothing. */
    @Test
    void anEmptyTokenFileIsReplacedByAPrivateOne() throws IOException {
        Path file = Files.writeString(dir.resolve("token"), "");
        Files.setPosixFilePermissions(file, OPEN);
        try (InputStream heldOpen = Files.newInputStream(file)) {
            Token.load(file);
            assertEquals(0, heldOpen.readAllBytes().length);
        }
        assertEquals(OWNER_ONLY, Files.getPosixFilePermissions(file));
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
}
