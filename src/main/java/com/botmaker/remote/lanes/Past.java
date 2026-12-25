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
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The conversations the user had with an AI in any folder, whoever started them, read from the logs each program keeps
 * under home. Those a program held with itself (a {@code claude -p}, a subagent) are left out.
 */
final class Past {

    /** How long an ended Claude may take to go before it is stopped for good. */
    private static final Duration ENDING = Duration.ofSeconds(10);

    enum Ai {
        CLAUDE("Claude"), CODEX("Codex");

        private final String displayName;

        Ai(String displayName) {
            this.displayName = displayName;
        }

        String displayName() {
            return displayName;
        }
    }

    /**
     * One conversation.
     *
     * @param title what its program calls it; empty when it has no name
     * @param last  what the user wrote last; empty when the log does not say
     * @param at    when it was last written to, in epoch milliseconds
     * @param open  whether a program has it open now, in a terminal or in a lane; known for Claude only
     */
    record Talk(Ai ai, String id, String title, String last, String dir, long at, boolean open, String log) {

        private Talk opened() {
            return new Talk(ai, id, title, last, dir, at, true, log);
        }

        private Talk titled(String name) {
            return new Talk(ai, id, name, last, dir, at, open, log);
        }
    }

    /** A log as it was when read; {@code talk} is empty for one that is not the user's conversation. */
    private record Known(long at, long size, Optional<Talk> talk) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    /** The folder is near a log's beginning, its name and the last prompt near its end. */
    private static final int HEAD = 64 * 1024;
    private static final int TAIL = 128 * 1024;
    private static final int WORDS = 200;

    private final Path home;
    private final Map<Path, Known> known = new ConcurrentHashMap<>();

    Past(Path home) {
        this.home = home;
    }

    /** Every conversation whose folder is still there, the newest first. */
    List<Talk> talks() throws IOException {
        List<Talk> talks = new ArrayList<>();
        Set<String> open = open();
        for (Path project : inside(home.resolve(".claude/projects"), "*")) {
            for (Path log : inside(project, "*.jsonl")) {
                read(log, Ai.CLAUDE).ifPresent(t -> talks.add(open.contains(t.id()) ? t.opened() : t));
            }
        }
        Map<String, String> names = codexNames();
        for (Path log : under(home.resolve(".codex/sessions"))) {
            read(log, Ai.CODEX).ifPresent(t -> talks.add(t.titled(names.getOrDefault(t.id(), ""))));
        }
        return talks.stream().filter(t -> Files.isDirectory(Path.of(t.dir())))
                .sorted(Comparator.comparingLong(Talk::at).reversed()).toList();
    }

    /** Every log in a folder and in those inside it; one that cannot be read is passed over. */
    private static List<Path> under(Path dir) throws IOException {
        List<Path> logs = new ArrayList<>();
        if (!Files.isDirectory(dir)) return logs;
        Files.walkFileTree(dir.toRealPath(), new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (file.toString().endsWith(".jsonl")) logs.add(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path folder, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        return logs;
    }

    /** Empty for a log that is gone meanwhile or cannot be read: one bad file does not hide the others. */
    private Optional<Talk> read(Path log, Ai ai) {
        try {
            long at = Files.getLastModifiedTime(log).toMillis();
            long size = Files.size(log);
            Known before = known.get(log);
            if (before != null && before.at() == at && before.size() == size) return before.talk();
            Optional<Talk> talk = ai == Ai.CLAUDE ? claude(log, at, size) : codex(log, at, size);
            known.put(log, new Known(at, size, talk));
            return talk;
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static Optional<Talk> claude(Path log, long at, long size) throws IOException {
        String folder = log.getParent().getFileName().toString();
        String dir = "";
        String given = "";
        String made = "";
        String last = "";
        for (JsonNode entry : entries(log, size)) {
            if (entry.path("entrypoint").asText().startsWith("sdk")) return Optional.empty();
            String cwd = entry.path("cwd").asText("");
            // It may have moved to another folder since, but is gone on with from the one its log is kept under.
            if (!cwd.isEmpty() && (dir.isEmpty() || !kept(dir).equals(folder) && kept(cwd).equals(folder))) dir = cwd;
            given = entry.path("customTitle").asText(given);
            made = entry.path("aiTitle").asText(made);
            last = entry.path("lastPrompt").asText(last);
        }
        if (dir.isEmpty()) return Optional.empty();
        String id = log.getFileName().toString().replace(".jsonl", "");
        return Optional.of(new Talk(Ai.CLAUDE, id, line(given.isEmpty() ? made : given), line(last), dir, at, false,
                log.toString()));
    }

    /** The name of the folder Claude Code keeps a project's logs in. */
    private static String kept(String dir) {
        return dir.replaceAll("[^A-Za-z0-9]", "-");
    }

    private static Optional<Talk> codex(Path log, long at, long size) throws IOException {
        String id = "";
        String dir = "";
        String last = "";
        for (JsonNode entry : entries(log, size)) {
            JsonNode payload = entry.path("payload");
            if (entry.path("type").asText().equals("session_meta") && id.isEmpty()) {
                // A text for a program (`exec` runs with nobody there), an object for a subagent.
                String source = payload.path("source").asText("");
                if (source.isEmpty() || source.equals("exec")) return Optional.empty();
                id = payload.path("id").asText();
                dir = payload.path("cwd").asText();
            } else if (payload.path("type").asText().equals("message") && payload.path("role").asText().equals("user")) {
                for (JsonNode block : payload.path("content")) {
                    String text = block.path("text").asText("").strip();
                    // What Codex puts into a prompt itself.
                    if (!text.isEmpty() && !text.startsWith("<") && !text.startsWith("# AGENTS.md")) last = text;
                }
            }
        }
        return id.isEmpty() || dir.isEmpty() ? Optional.empty()
                : Optional.of(new Talk(Ai.CODEX, id, "", line(last), dir, at, false, log.toString()));
    }

    /** The names Codex gave, by conversation; the last one counts. */
    private Map<String, String> codexNames() throws IOException {
        Map<String, String> names = new HashMap<>();
        Path index = home.resolve(".codex/session_index.jsonl");
        if (!Files.isReadable(index)) return names;
        // Not readAllLines: it fails on a character that is still being written.
        new String(Files.readAllBytes(index), StandardCharsets.UTF_8).lines().forEach(entry -> parsed(entry)
                .ifPresent(e -> names.put(e.path("id").asText(), line(e.path("thread_name").asText("")))));
        return names;
    }

    /** The conversations a running Claude Code has open, on any account: each notes its own beside its settings. */
    Set<String> open() throws IOException {
        return running().keySet();
    }

    /** Ends the Claude Code that has a conversation open, if one does. The conversation stays, and can be gone on with. */
    void end(String conversation) throws IOException {
        Long process = running().get(conversation);
        ProcessHandle claude = process == null ? null : ProcessHandle.of(process).orElse(null);
        if (claude == null) return;
        claude.destroy();
        try {
            claude.onExit().get(ENDING.toSeconds(), TimeUnit.SECONDS);   // a message sent meanwhile would be lost with it
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            claude.destroyForcibly();
        }
    }

    /** The conversations that are open, each with the process that has it. */
    private Map<String, Long> running() throws IOException {
        List<Path> places = new ArrayList<>(List.of(home.resolve(".claude/sessions")));
        for (Path profile : inside(home.resolve(".local/share/claude-swap/sessions"), "*")) {
            places.add(profile.resolve("sessions"));
        }
        Map<String, Long> open = new HashMap<>();
        for (Path place : places) {
            for (Path file : inside(place, "*.json")) {
                try {
                    parsed(Files.readString(file)).filter(Past::runs)
                            .ifPresent(e -> open.put(e.path("sessionId").asText(), e.path("pid").asLong()));
                } catch (NoSuchFileException e) {
                    // It ended meanwhile.
                }
            }
        }
        return open;
    }

    /** One that crashed leaves its note, and its process number goes to another program: the start tells them apart. */
    private static boolean runs(JsonNode note) {
        long process = note.path("pid").asLong();
        if (ProcessHandle.of(process).isEmpty()) return false;
        String started = note.path("procStart").asText("");
        try {
            String stat = Files.readString(Path.of("/proc", String.valueOf(process), "stat"));
            // Counted after the name, which may hold spaces.
            return started.isEmpty() || stat.substring(stat.lastIndexOf(')') + 2).split(" ")[19].equals(started);
        } catch (IOException e) {
            return ProcessHandle.of(process).isPresent();   // ended meanwhile, or no /proc here
        }
    }

    /** The entries at the beginning and at the end of a log. */
    private static List<JsonNode> entries(Path log, long size) throws IOException {
        List<JsonNode> entries = new ArrayList<>();
        try (SeekableByteChannel file = Files.newByteChannel(log)) {
            boolean whole = size <= HEAD + TAIL;
            add(entries, part(file, 0, whole ? HEAD + TAIL : HEAD));
            if (!whole) add(entries, part(file, size - TAIL, TAIL));
        }
        return entries;
    }

    private static void add(List<JsonNode> entries, String part) {
        part.lines().forEach(entry -> parsed(entry).ifPresent(entries::add));
    }

    private static String part(SeekableByteChannel file, long from, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        file.position(from);
        while (buffer.hasRemaining() && file.read(buffer) >= 0) { }
        return new String(buffer.array(), 0, buffer.position(), StandardCharsets.UTF_8);
    }

    /** Empty for a line that is cut, or still being written. */
    private static Optional<JsonNode> parsed(String entry) {
        try {
            return Optional.ofNullable(JSON.readTree(entry)).filter(JsonNode::isObject);
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }

    private static List<Path> inside(Path dir, String names) throws IOException {
        List<Path> files = new ArrayList<>();
        if (!Files.isDirectory(dir) || !Files.isReadable(dir)) return files;
        try (DirectoryStream<Path> found = Files.newDirectoryStream(dir, names)) {
            found.forEach(files::add);
        }
        return files;
    }

    private static String line(String text) {
        // Control characters too: a terminal would obey those pasted into a prompt.
        String line = text.replaceAll("[\\s\\p{Cntrl}]+", " ").strip();
        return line.length() > WORDS ? line.substring(0, WORDS) + "…" : line;
    }
}
