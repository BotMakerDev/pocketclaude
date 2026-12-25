// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import com.botmaker.remote.PrivateFile;

/**
 * What is kept of the lanes: a folder for each under {@code ~/.local/state/botmaker/lanes}. Each file has one writer
 * (the lane's loop, a hook of its session, or a command) and is replaced whole, so a reader never sees half of one.
 */
public final class LaneFiles {

    private static final ObjectMapper JSON =
            new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** What a session's hooks and commands leave for the loop. */
    enum Signal {
        STARTED("started.json"), STOP("stop.json"), FAILURE("failure.json"), PROMPT("prompt.json"),
        NOTICE("notice.json"), IDLE("idle.json"), COMPACTIONS("compactions"), QUESTION("question.json"), DONE("done.json");

        private final String file;

        Signal(String file) {
            this.file = file;
        }

        String file() {
            return file;
        }
    }

    interface Locked<T> {
        T run() throws IOException;
    }

    private final Path root;
    private final Path settings;

    LaneFiles(Path root, Path settings) {
        this.root = root;
        this.settings = settings;
    }

    static LaneFiles ofUser() {
        return new LaneFiles(xdg("XDG_STATE_HOME", ".local/state").resolve("botmaker").resolve("lanes"),
                xdg("XDG_CONFIG_HOME", ".config").resolve("botmaker").resolve("lanes.json"));
    }

    private static Path xdg(String variable, String otherwise) {
        String set = System.getenv(variable);
        return set == null || set.isBlank() ? Path.of(System.getProperty("user.home")).resolve(otherwise) : Path.of(set);
    }

    Path dir(int lane) {
        return root.resolve(String.valueOf(lane));
    }

    Settings settings() throws IOException {
        return read(settings, Settings.class).orElse(Settings.DEFAULTS);
    }

    List<Lane> lanes() throws IOException {
        if (!Files.isDirectory(root)) return List.of();
        List<Integer> numbers;
        try (Stream<Path> inside = Files.list(root)) {
            numbers = inside.map(p -> p.getFileName().toString()).filter(n -> n.matches("\\d{1,4}"))
                    .map(Integer::valueOf).sorted().toList();
        }
        List<Lane> lanes = new ArrayList<>();
        for (int number : numbers) lane(number).ifPresent(lanes::add);
        return lanes;
    }

    Optional<Lane> lane(int number) throws IOException {
        return read(dir(number).resolve("lane.json"), Lane.class);
    }

    void save(Lane lane) throws IOException {
        write(dir(lane.number()).resolve("lane.json"), lane);
    }

    /** Forgets a lane; its handoff note, in the project, stays. */
    void remove(int number) throws IOException {
        try (Stream<Path> inside = Files.list(dir(number))) {
            for (Path file : inside.toList()) Files.delete(file);
        }
        Files.delete(dir(number));
    }

    Run run(int lane) throws IOException {
        return read(dir(lane).resolve("run.json"), Run.class).orElse(Run.NONE);
    }

    void save(int lane, Run run) throws IOException {
        write(dir(lane).resolve("run.json"), run);
    }

    Optional<Question> question(int lane) throws IOException {
        return read(path(lane, Signal.QUESTION), Question.class);
    }

    void save(int lane, Question question) throws IOException {
        write(path(lane, Signal.QUESTION), question);
    }

    Optional<Done> done(int lane) throws IOException {
        return read(path(lane, Signal.DONE), Done.class);
    }

    void save(int lane, Done done) throws IOException {
        write(path(lane, Signal.DONE), done);
    }

    Path path(int lane, Signal signal) {
        return dir(lane).resolve(signal.file());
    }

    /** When a signal was left, in epoch milliseconds; 0 when it is not there. */
    long at(int lane, Signal signal) throws IOException {
        try {
            return Files.getLastModifiedTime(path(lane, signal)).toMillis();
        } catch (NoSuchFileException e) {
            return 0;
        }
    }

    /** What a hook was given; an empty object when there is none. */
    JsonNode input(int lane, Signal signal) throws IOException {
        return read(path(lane, signal), JsonNode.class).orElseGet(JSON::createObjectNode);
    }

    int compactions(int lane) throws IOException {
        Path file = path(lane, Signal.COMPACTIONS);
        return Files.exists(file) ? (int) Files.readString(file).lines().count() : 0;
    }

    void clear(int lane, Signal signal) throws IOException {
        Files.deleteIfExists(path(lane, signal));
    }

    boolean stopAsked(int lane) {
        return Files.exists(dir(lane).resolve("stop"));
    }

    void askStop(int lane, boolean stop) throws IOException {
        Path file = dir(lane).resolve("stop");
        if (stop) Files.writeString(file, "");
        else Files.deleteIfExists(file);
    }

    void log(int lane, String line) throws IOException {
        Files.writeString(dir(lane).resolve("log"), LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS) + "  "
                + line.replace('\n', ' ') + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    /** Runs {@code body} while no other lane or command does: two lanes must not take one account's last room. */
    <T> T locked(Locked<T> body) throws IOException {
        Files.createDirectories(root);
        try (FileChannel lock = FileChannel.open(root.resolve("lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE)) {
            lock.lock();
            return body.run();
        }
    }

    private static void write(Path file, Object value) throws IOException {
        PrivateFile.write(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value) + "\n");
    }

    private static <T> Optional<T> read(Path file, Class<T> type) throws IOException {
        String text;
        try {
            text = Files.readString(file);
        } catch (NoSuchFileException e) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(JSON.readValue(text, type));
        } catch (JacksonException e) {
            throw new IOException(file + " cannot be read: " + e.getOriginalMessage(), e);
        }
    }
}
