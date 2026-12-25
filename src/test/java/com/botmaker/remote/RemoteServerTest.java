// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import io.javalin.Javalin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The address a started server leaves beside its token, which Claude Code's hook posts to. */
class RemoteServerTest {

    @TempDir
    Path dir;

    @Test
    void aStartedServerWritesTheAddressItBound() throws IOException {
        Routes routes = new Routes(Token.of("t"), new Activity(), new Ntfy(Optional.empty()),
                new Dirs(dir, dir.resolve("recent")), "test");
        RemoteServer.Options options = RemoteServer.Options.parse(
                new String[] {"--port", "0", "--token-file", dir.resolve("token").toString()});
        Javalin app = RemoteServer.start(options, "127.0.0.1", routes);
        try {
            assertEquals("127.0.0.1:" + app.port() + "\n", written());
        } finally {
            app.stop();
        }
    }

    @Test
    void anIpv6AddressIsWrittenAsAUrlTakesIt() throws IOException {
        BoundAddress.write(dir.resolve("token"), "::1", 7799);
        assertEquals("[::1]:7799\n", written());
    }

    @Test
    void aServerThatEndsRemovesOnlyItsOwnAddress() throws IOException {
        BoundAddress first = BoundAddress.write(dir.resolve("token"), "127.0.0.1", 7788);
        BoundAddress second = BoundAddress.write(dir.resolve("token"), "127.0.0.1", 7799);
        first.remove();
        assertEquals("127.0.0.1:7799\n", written());
        second.remove();
        assertFalse(Files.exists(dir.resolve("address")));
    }

    private String written() throws IOException {
        return Files.readString(dir.resolve("address"));
    }
}
