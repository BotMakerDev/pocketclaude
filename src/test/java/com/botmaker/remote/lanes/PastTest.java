// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;

import com.botmaker.remote.lanes.Past.Ai;
import com.botmaker.remote.lanes.Past.Talk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PastTest {

    @TempDir
    Path home;
    private Path project;

    @BeforeEach
    void project() throws IOException {
        project = Files.createDirectories(home.resolve("code/my.app"));
    }

    private Path file(String path, long at, String... lines) throws IOException {
        Path file = home.resolve(path);
        Files.createDirectories(file.getParent());
        Files.write(file, List.of(lines));
        return Files.setLastModifiedTime(file, FileTime.fromMillis(at));
    }

    /** A log of Claude Code's, kept under the folder's name as Claude Code writes it. */
    private Path claude(String id, long at, String... lines) throws IOException {
        return file(".claude/projects/" + project.toString().replaceAll("[^A-Za-z0-9]", "-") + "/" + id + ".jsonl", at, lines);
    }

    private static String cwd(Path dir, String entrypoint) {
        return "{\"type\":\"user\",\"cwd\":\"" + dir + "\",\"entrypoint\":\"" + entrypoint + "\"}";
    }

    @Test
    void conversationsOfEveryAiAreFoundTheNewestFirst() throws IOException {
        claude("one", 1000, cwd(home, "cli"), cwd(project, "cli"), "{\"type\":\"ai-title\",\"aiTitle\":\"Fix it\"}",
                "{\"type\":\"last-prompt\",\"lastPrompt\":\"go\\n on\"}", "{\"cut");
        file(".codex/sessions/2026/12/a.jsonl", 2000,
                "{\"type\":\"session_meta\",\"payload\":{\"id\":\"two\",\"cwd\":\"" + project + "\",\"source\":\"cli\"}}",
                "{\"type\":\"response_item\",\"payload\":{\"type\":\"message\",\"role\":\"user\",\"content\":[{\"text\":\"hi\"}]}}",
                "{\"type\":\"response_item\",\"payload\":{\"type\":\"message\",\"role\":\"user\",\"content\":[{\"text\":\"<env>\"}]}}");
        file(".codex/session_index.jsonl", 0, "{\"id\":\"two\",\"thread_name\":\"Old\"}", "{\"id\":\"two\",\"thread_name\":\"New\"}");

        List<Talk> talks = new Past(home).talks();
        assertEquals(List.of("two", "one"), talks.stream().map(Talk::id).toList());
        assertEquals(List.of(Ai.CODEX, Ai.CLAUDE), talks.stream().map(Talk::ai).toList());
        assertEquals(List.of("New", "Fix it"), talks.stream().map(Talk::title).toList());
        assertEquals(List.of("hi", "go on"), talks.stream().map(Talk::last).toList());
        // Not the folder it was in for a while: Claude Code finds the log only from this one.
        assertEquals(project.toString(), talks.get(1).dir());
    }

    @Test
    void whatNoUserHeldOrCanGoOnWithIsLeftOut() throws IOException {
        claude("program", 1, cwd(project, "sdk-cli"));
        claude("gone", 1, cwd(home.resolve("deleted"), "cli"));
        claude("empty", 1);
        String meta = "{\"type\":\"session_meta\",\"payload\":{\"id\":\"x\",\"cwd\":\"" + project + "\",\"source\":";
        file(".codex/sessions/a.jsonl", 1, meta + "\"exec\"}}");
        file(".codex/sessions/b.jsonl", 1, meta + "{\"subagent\":\"review\"}}}");
        assertEquals(List.of(), new Past(home).talks());
    }

    @Test
    void theNameOfALongLogIsReadFromItsEndAndAgainOnceItChanges() throws IOException {
        String filler = "{\"type\":\"assistant\",\"text\":\"" + "x".repeat(400_000) + "\"}";
        claude("long", 1, cwd(project, "cli"), filler, "{\"customTitle\":\"Mine\"}", "{\"aiTitle\":\"Its own\"}");
        Past past = new Past(home);
        assertEquals("Mine", past.talks().getFirst().title());
        claude("long", 2, cwd(project, "cli"), "{\"customTitle\":\"Renamed\"}");
        assertEquals("Renamed", past.talks().getFirst().title());
    }

    @Test
    void whatCannotBeReadHidesNothingElse() throws IOException {
        claude("good", 1, cwd(project, "cli"), "{\"lastPrompt\":\"a \\u001b]0;b\"}");
        Path log = claude("bad", 1, cwd(project, "cli"));
        Path day = file(".codex/sessions/closed/a.jsonl", 1).getParent();
        Files.write(home.resolve(".codex/session_index.jsonl"), new byte[]{(byte) 0xC3});
        Files.setPosixFilePermissions(log, Set.of());
        Files.setPosixFilePermissions(day, Set.of());
        try {
            List<Talk> talks = new Past(home).talks();
            assertEquals("good", talks.getFirst().id());
            assertEquals("a ]0;b", talks.getFirst().last());
        } finally {
            Files.setPosixFilePermissions(day, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void oneARunningClaudeHasIsOpen() throws IOException {
        claude("here", 1, cwd(project, "cli"));
        assertFalse(new Past(home).talks().getFirst().open());
        // On another account, whose profile has notes of its own.
        String note = ".local/share/claude-swap/sessions/3-x/sessions/1.json";
        long self = ProcessHandle.current().pid();
        file(note, 1, "{\"pid\":" + self + ",\"sessionId\":\"here\"}");
        assertTrue(new Past(home).talks().getFirst().open());
        file(note, 1, "{\"pid\":" + self + ",\"procStart\":\"1\",\"sessionId\":\"here\"}");
        assertEquals(!Files.exists(Path.of("/proc/self/stat")), new Past(home).talks().getFirst().open());
    }

    @Test
    void aFolderIsFoundByWordsOfItsPath() throws IOException {
        Files.createDirectories(home.resolve("code/app"));
        Files.createDirectories(home.resolve("code/app-tests/node_modules/app"));
        Files.createDirectories(home.resolve(".cache/app"));
        Files.createDirectories(home.resolve("notes/apples/.git"));
        FolderSearch search = new FolderSearch(home);
        assertEquals(List.of("code/app", "notes/apples", "code/app-tests", "code/my.app"), under(search.find("APP")));
        assertEquals(List.of("code/my.app"), under(search.find("code my")));
        assertEquals(List.of(), search.find(" "));
    }

    private List<String> under(List<String> paths) {
        return paths.stream().map(p -> home.relativize(Path.of(p)).toString()).toList();
    }
}
