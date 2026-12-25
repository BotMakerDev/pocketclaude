// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import com.botmaker.remote.lanes.Chat.Line;
import com.botmaker.remote.lanes.Chat.Who;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatTest {

    private static final String HELLO = "{\"type\":\"user\",\"message\":{\"content\":\"hello é\"}}\n";
    private static final String ANSWER = """
            {"type":"assistant","message":{"content":[{"type":"thinking","thinking":"hm"},{"type":"text","text":"Hi."}]}}
            """;

    @TempDir
    Path dir;

    private Path log(String text) throws IOException {
        return Files.writeString(dir.resolve("log.jsonl"), text);
    }

    @Test
    void onlyWhatWasSaidAndDoneIsShown() throws IOException {
        Path log = log(HELLO + ANSWER + """
                {"type":"assistant","message":{"content":[{"type":"tool_use","name":"Bash","input":{"command":"ls\\nx"}}]}}
                {"type":"user","message":{"content":[{"type":"tool_result","content":"a file"}]}}
                {"type":"user","isMeta":true,"message":{"content":"not said"}}
                {"type":"user","isCompactSummary":true,"message":{"content":"not said"}}
                {"type":"user","origin":{"kind":"task-notification"},"message":{"content":"not said"}}
                {"type":"assistant","isSidechain":true,"message":{"content":[{"type":"text","text":"not said"}]}}
                {"type":"user","message":{"content":[{"type":"text","text":"<system-reminder>not said</system-reminder>"}]}}
                {"type":"attachment","attachment":{"type":"queued_command","origin":{"kind":"human"},"prompt":"and this"}}
                {"type":"mode"}
                """ + "{\"type\":\"user\",\"message\":{\"content\":\"" + Brief.CONTINUE + "\"}}\n");
        assertEquals(List.of(new Line(Who.USER, "", "hello é"), new Line(Who.CLAUDE, "", "Hi."),
                new Line(Who.DID, "Bash", "ls"), new Line(Who.USER, "", "and this"),
                new Line(Who.LANES, "", Brief.CONTINUE)), Chat.last(log).lines());
    }

    @Test
    void aLineStillBeingWrittenIsReadOnceItIsWhole() throws IOException {
        Path log = log(HELLO + ANSWER.substring(0, 20));
        Chat.Part first = Chat.last(log);
        assertEquals(1, first.lines().size());
        assertEquals(0, first.first());
        assertTrue(Chat.since(log, first.next()).lines().isEmpty());
        Files.writeString(log, ANSWER.substring(20), StandardOpenOption.APPEND);
        Chat.Part more = Chat.since(log, first.next());
        assertEquals(List.of(new Line(Who.CLAUDE, "", "Hi.")), more.lines());
        assertEquals(Files.size(log), more.next());
    }

    @Test
    void aLongLogIsReadBackwardsWithNothingLostOrTwice() throws IOException {
        String filler = "{\"type\":\"mode\",\"x\":\"" + "y".repeat(100_000) + "\"}\n";
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 60; i++) text.append(HELLO.replace("hello é", "line " + i)).append(filler);
        text.append(filler.replace("y", "yyyyyyyyyyyyyyyyyyyyyyyyyyyyyy"));   // larger than what is read at once
        Path log = log(text.toString());
        Chat.Part part = Chat.last(log);
        int line = 60;
        for (int reads = 0; ; reads++) {
            assertTrue(reads < 20, "never came to the beginning");
            for (Line said : part.lines().reversed()) assertEquals("line " + --line, said.text());
            if (part.first() == 0) break;
            part = Chat.before(log, part.first());
        }
        assertEquals(0, line);
        long next = 0;
        int seen = 0;
        while (next < Files.size(log)) {
            part = Chat.since(log, next);
            for (Line said : part.lines()) assertEquals("line " + seen++, said.text());
            assertTrue(part.next() > next);
            next = part.next();
        }
        assertEquals(60, seen);
    }
}
