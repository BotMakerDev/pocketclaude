// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import io.javalin.Javalin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which bytes of a phone's terminal answer Claude ({@link TmuxTest} holds the same over a socket), and how often the
 * accounts are read.
 */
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

    @Test
    void theAccountsAreReadOnceForAWhile(@TempDir Path home) throws Exception {
        AtomicInteger reads = new AtomicInteger();
        Cswap.Cached accounts = new Cswap.Cached(() -> {
            reads.incrementAndGet();
            return List.of(new Cswap.Account("7", "me", 10, 20, true));
        }, Duration.ofMinutes(5), System::nanoTime);
        Javalin app = Javalin.create(config -> config.showJavalinBanner = false);
        new Routes(Token.of("t"), new Activity(), new Ntfy(Optional.empty()), new Dirs(home, home.resolve("recent")),
                "test", accounts).install(app);
        app.start("127.0.0.1", 0);
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest ask = HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + app.port() + "/api/accounts?token=t")).build();
            for (int i = 0; i < 2; i++) {
                String answer = client.send(ask, HttpResponse.BodyHandlers.ofString()).body();
                assertTrue(answer.contains("\"slot\":\"7\""), answer);
            }
            assertEquals(1, reads.get());
        } finally {
            app.stop();
        }
    }
}
