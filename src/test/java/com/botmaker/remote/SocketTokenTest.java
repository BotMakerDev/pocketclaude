// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The token on the WebSocket routes, over a real server on the loopback. The terminal's window is never a number
 * here, so no test reaches tmux.
 */
class SocketTokenTest {

    private static final String TOKEN = "the-test-token";

    @TempDir
    Path home;

    private final HttpClient client = HttpClient.newHttpClient();
    private Javalin app;

    @BeforeEach
    void start() throws Exception {
        app = Javalin.create(config -> config.showJavalinBanner = false);
        new Routes(Token.of(TOKEN), new Activity(), new Ntfy(Optional.empty()), new Dirs(home, home.resolve("recent")),
                "test").install(app);
        app.start("127.0.0.1", 0);
    }

    @AfterEach
    void stop() {
        app.stop();
        client.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/ws/events", "/ws/events?token=", "/ws/events?token=wrong", "/ws/term/none",
            "/ws/term/none?token=wrong", "/ws/term/none/?token=wrong"})
    void aSocketWithoutTheTokenIsNeverOpened(String path) {
        CompletionException failed = assertThrows(CompletionException.class, () -> open(path));
        WebSocketHandshakeException refused = assertInstanceOf(WebSocketHandshakeException.class, failed.getCause());
        assertEquals(401, refused.getResponse().statusCode());
    }

    @Test
    void aSocketWithTheTokenOpens() {
        WebSocket socket = open("/ws/events?token=" + TOKEN);
        assertFalse(socket.isInputClosed());
        socket.abort();
    }

    private WebSocket open(String path) {
        return client.newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + app.port() + path), new WebSocket.Listener() {})
                .join();
    }
}
