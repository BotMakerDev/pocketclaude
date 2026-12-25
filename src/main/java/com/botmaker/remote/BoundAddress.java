// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The {@code host:port} a running server bound, in the file {@code address} beside its token: only the server knows
 * what {@code --bind}, {@code --lan} and {@code --port} gave, and {@code tools/claude-hook.sh} posts there.
 *
 * <p>Of two servers with one token file, the last to start is the one the hook reaches.
 */
record BoundAddress(Path file, String text) {

    /** Writes the address of a server that has started. */
    static BoundAddress write(Path tokenFile, String host, int port) throws IOException {
        String urlHost = host.contains(":") ? "[" + host + "]" : host;
        BoundAddress bound = new BoundAddress(tokenFile.resolveSibling("address"), urlHost + ":" + port + "\n");
        Files.writeString(bound.file, bound.text);
        return bound;
    }

    /** Removes the file as the server ends, unless another server has written its own since. */
    void remove() {
        try {
            if (Files.readString(file).equals(text)) Files.delete(file);
        } catch (IOException e) {
            // Gone already, or it stays: the hook then posts to a server that does not answer, which it allows for.
        }
    }
}
