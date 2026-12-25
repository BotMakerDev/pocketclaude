// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A session as a chat, read from the log Claude Code keeps of it: one JSON object a line, only ever added to. A log can
 * hold tens of megabytes, so it is read in pieces, by the place in the file.
 */
final class Chat {

    /** How much is read at once. */
    static final int WINDOW = 2 * 1024 * 1024;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int DETAIL = 300;
    /** What Claude Code puts into a prompt itself begins with a tag. */
    private static final Pattern TAG = Pattern.compile("^\\s*<[a-z][a-z_-]*[ >].*", Pattern.DOTALL);

    enum Who { USER, CLAUDE, LANES, DID }

    /** @param tool for {@link Who#DID}, the tool used; {@code text} is then what on */
    record Line(Who who, String tool, String text) {
    }

    /**
     * A part of the log.
     *
     * @param first where it begins; 0 when nothing is before it
     * @param next  where to read on
     */
    record Part(long first, long next, List<Line> lines) {
    }

    private Chat() {
    }

    /** The end of the log. */
    static Part last(Path log) throws IOException {
        return before(log, Files.size(log));
    }

    /** What comes before {@code end}. */
    static Part before(Path log, long end) throws IOException {
        long until = Math.clamp(end, 0, Files.size(log));
        long from = Math.max(0, until - WINDOW);
        byte[] bytes = read(log, from, (int) (until - from));
        // The first line is cut, unless the file begins with it.
        int start = from == 0 ? 0 : lineEnd(bytes);
        // One line larger than the window: passed over, or what is before it would never be reached.
        long first = start == bytes.length ? from : from + start;
        return new Part(first, from + wholeLines(bytes), lines(bytes, start));
    }

    /** What was added since {@code from}, the {@code next} of an earlier part. */
    static Part since(Path log, long from) throws IOException {
        long size = Files.size(log);
        if (from < 0 || from > size) return last(log);
        byte[] bytes = read(log, from, (int) Math.min(WINDOW, size - from));
        int whole = wholeLines(bytes);
        // A line larger than the window is passed over: it is some tool's output, never a message.
        long next = whole == 0 && bytes.length == WINDOW ? from + WINDOW : from + whole;
        return new Part(from, next, lines(bytes, 0));
    }

    private static byte[] read(Path log, long from, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        try (SeekableByteChannel file = Files.newByteChannel(log)) {
            file.position(from);
            while (buffer.hasRemaining() && file.read(buffer) >= 0) { }
        }
        byte[] bytes = new byte[buffer.position()];
        buffer.get(0, bytes);
        return bytes;
    }

    /** Where the second line begins; the length when there is only one. */
    private static int lineEnd(byte[] bytes) {
        for (int i = 0; i < bytes.length; i++) if (bytes[i] == '\n') return i + 1;
        return bytes.length;
    }

    /** Up to where the bytes are whole lines: the last one may still be being written. */
    private static int wholeLines(byte[] bytes) {
        for (int i = bytes.length; i > 0; i--) if (bytes[i - 1] == '\n') return i;
        return 0;
    }

    private static List<Line> lines(byte[] bytes, int start) {
        List<Line> lines = new ArrayList<>();
        int whole = wholeLines(bytes);
        for (int from = start; from < whole; ) {
            int to = from;
            while (bytes[to] != '\n') to++;
            String line = new String(bytes, from, to - from, StandardCharsets.UTF_8);
            from = to + 1;
            try {
                add(lines, JSON.readTree(line));
            } catch (JacksonException e) {
                // The rest of a line that was passed over, or a kind of line this version does not know.
            }
        }
        return lines;
    }

    static void add(List<Line> lines, JsonNode entry) {
        if (entry.path("isMeta").asBoolean() || entry.path("isCompactSummary").asBoolean()
                || entry.path("isSidechain").asBoolean()) return;
        switch (entry.path("type").asText()) {
            case "user" -> {
                if (byUser(entry)) said(lines, entry.path("message").path("content"));
            }
            case "assistant" -> {
                for (JsonNode block : entry.path("message").path("content")) {
                    switch (block.path("type").asText()) {
                        case "text" -> {
                            String text = block.path("text").asText().strip();
                            if (!text.isEmpty()) lines.add(new Line(Who.CLAUDE, "", text));
                        }
                        case "tool_use" -> lines.add(new Line(Who.DID, block.path("name").asText(),
                                detail(block.path("input"))));
                        default -> { }
                    }
                }
            }
            case "attachment" -> {   // sent while Claude worked
                JsonNode sent = entry.path("attachment");
                if (sent.path("type").asText().equals("queued_command") && byUser(sent)) said(lines, sent.path("prompt"));
            }
            default -> { }
        }
    }

    private static boolean byUser(JsonNode entry) {
        return entry.path("origin").path("kind").asText("human").equals("human");
    }

    private static void said(List<Line> lines, JsonNode content) {
        if (content.isTextual()) {
            said(lines, content.asText());
            return;
        }
        for (JsonNode block : content) {
            if (block.path("type").asText().equals("text")) said(lines, block.path("text").asText());
        }
    }

    private static void said(List<Line> lines, String text) {
        if (text.isBlank() || TAG.matcher(text).matches()) return;
        lines.add(new Line(Brief.typed(text) ? Who.LANES : Who.USER, "", text.strip()));
    }

    /** What a tool was used on, in one line: the words Claude gave for it before the command itself. */
    private static String detail(JsonNode input) {
        for (String field : List.of("description", "file_path", "path", "pattern", "url", "query", "skill", "command")) {
            String text = input.path(field).asText("").strip();
            if (text.isEmpty()) continue;
            String line = text.lines().findFirst().orElse("");
            return line.length() > DETAIL ? line.substring(0, DETAIL) + "…" : line;
        }
        return "";
    }
}
