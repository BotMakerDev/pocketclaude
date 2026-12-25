// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which bytes of a phone's terminal answer Claude; {@link TmuxTest} holds the same over a socket. */
class RoutesTest {

    @ParameterizedTest
    @ValueSource(strings = {"\r", "yes\r", "/clear\r"})
    void aCarriageReturnAnswers(String input) {
        assertTrue(Routes.answers(input.getBytes(StandardCharsets.UTF_8)));
    }

    /** Nothing, a wheel report, three replies to a query, a focus report, an arrow and a letter. */
    @ParameterizedTest
    @ValueSource(strings = {"", "\u001b[<64;10;10M", "\u001b[?1;2c", "\u001b[>0;276;0c", "\u001b[12;40R", "\u001b[I",
            "\u001b[A", "y"})
    void anythingElseDoesNot(String input) {
        assertFalse(Routes.answers(input.getBytes(StandardCharsets.UTF_8)));
    }
}
