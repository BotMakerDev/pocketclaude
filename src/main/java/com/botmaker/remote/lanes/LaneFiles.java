// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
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

    /**
     * What a session's hooks and commands leave for the loop. {@code ASKING} is there from the moment a permission dialog
     * opens until its {@link Request} is, which takes a JVM's start.
     */
    enum Signal {
        STARTED("started.json"), STOP("stop.json"), FAILURE("failure.json"), PROMPT("prompt.json"),
        ASKING("asking"), NOTICE("notice.json"), IDLE("idle.json"), COMPACTIONS("compactions"), QUESTION("question.json"), DONE("done.json");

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

    /** The page's own token, beside the settings. */
    Path tokenFile() {
        return settings.resolveSibling("lanes-token");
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
        try (Stream<Path> inside = Files.walk(dir(number))) {
            for (Path file : inside.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }

    /** The conversations other programs started, each on the account it had last. */
    List<ChatStart> chats() throws IOException {
        return List.of(read(root.resolve("chats.json"), ChatStart[].class).orElse(new ChatStart[0]));
    }

    /** Keeps {@code chat} in place of its conversation's last start, and forgets those older than {@code since}. */
    void save(ChatStart chat, long since) throws IOException {
        List<ChatStart> kept = new ArrayList<>(chats());
        kept.removeIf(c -> c.session().equals(chat.session()) || c.at() < since);
        kept.add(chat);
        write(root.resolve("chats.json"), kept);
    }

    /** The slot a conversation another program started had last; empty when it is not known. */
    String slotOf(String conversation) throws IOException {
        return chats().stream().filter(c -> c.session().equals(conversation)).map(ChatStart::slot).findFirst().orElse("");
    }

    /** The chat in Orca that builds the lane's phase; empty when its phases are built in a terminal, or none is. */
    Optional<OrcaChat> chat(int lane) throws IOException {
        return read(dir(lane).resolve("orca.json"), OrcaChat.class);
    }

    void save(int lane, OrcaChat chat) throws IOException {
        write(dir(lane).resolve("orca.json"), chat);
    }

    void clearChat(int lane) throws IOException {
        Files.deleteIfExists(dir(lane).resolve("orca.json"));
    }

    /** The Claude Code plugin that holds the hooks of the lane's chat. */
    Path plugin(int lane) {
        return dir(lane).resolve("plugin");
    }

    Run run(int lane) throws IOException {
        return read(dir(lane).resolve("run.json"), Run.class).orElse(Run.NONE);
    }

    void save(int lane, Run run) throws IOException {
        write(dir(lane).resolve("run.json"), run);
    }

    /** The conversation a free session was made to go on with; empty for one of its own. */
    Optional<Resumed> resumed(int lane) throws IOException {
        return read(dir(lane).resolve("resumed.json"), Resumed.class);
    }

    void save(int lane, Resumed resumed) throws IOException {
        write(dir(lane).resolve("resumed.json"), resumed);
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

    /** What Claude waits for a yes or an answer to, the oldest first; one whose hook has ended is not there any more. */
    List<Request> requests(int lane) throws IOException {
        List<Request> open = new ArrayList<>();
        for (Path file : inside(lane, "request-*.json")) read(file, Request.class).ifPresent(open::add);
        return open.stream().filter(r -> ProcessHandle.of(r.process()).isPresent())
                .sorted(Comparator.comparingLong(Request::asked)).toList();
    }

    void save(int lane, Request request) throws IOException {
        write(dir(lane).resolve("request-" + request.process() + ".json"), request);
    }

    /** Forgets a request that is over, the reply to it, and Claude Code's notice of its dialog. */
    void clearRequest(int lane, long process) throws IOException {
        Files.deleteIfExists(dir(lane).resolve("request-" + process + ".json"));
        clearReply(lane, process);
        clear(lane, Signal.NOTICE);
        if (requests(lane).isEmpty()) {
            for (Path ran : inside(lane, "ran-*")) Files.deleteIfExists(ran);
        }
    }

    Optional<Request.Reply> reply(int lane, long process) throws IOException {
        return read(replyFile(lane, process), Request.Reply.class);
    }

    void reply(int lane, long process, Request.Reply reply) throws IOException {
        write(replyFile(lane, process), reply);
    }

    void clearReply(int lane, long process) throws IOException {
        Files.deleteIfExists(replyFile(lane, process));
    }

    private Path replyFile(int lane, long process) {
        return dir(lane).resolve("reply-" + process + ".json");
    }

    /** Whether the tool call {@code asked} is about has ended since {@code since}; kept only while a request is open. */
    boolean hasRun(int lane, JsonNode asked, long since) throws IOException {
        for (Path file : inside(lane, "ran-*.json")) {
            Optional<JsonNode> ran = read(file, JsonNode.class);
            // Gone meanwhile, or the same command from before.
            if (ran.isEmpty() || Files.getLastModifiedTime(file).toMillis() < since) continue;
            if (Request.same(asked, ran.get())) return true;
        }
        return false;
    }

    /** Which question or request the user was last shown, by when it was asked; 0 for none. */
    long shown(int lane) throws IOException {
        return read(dir(lane).resolve("shown.json"), Long.class).orElse(0L);
    }

    void shown(int lane, long asked) throws IOException {
        write(dir(lane).resolve("shown.json"), asked);
    }

    /** Where the user's guard notes the commands it wants a yes for, as lines of JSON. */
    Path flaggedFile(int lane) {
        return dir(lane).resolve("flagged.jsonl");
    }

    List<Flagged> flagged(int lane) throws IOException {
        List<Flagged> flagged = new ArrayList<>();
        if (!Files.exists(flaggedFile(lane))) return flagged;
        for (String line : Files.readAllLines(flaggedFile(lane))) flagged.add(JSON.readValue(line, Flagged.class));
        return flagged;
    }

    private List<Path> inside(int lane, String names) throws IOException {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> found = Files.newDirectoryStream(dir(lane), names)) {
            found.forEach(files::add);
        } catch (NoSuchFileException e) {
            return List.of();   // a lane that was removed
        }
        return files;
    }

    /** Forgets what the session before this one left. */
    void clearRequests(int lane) throws IOException {
        for (Path file : inside(lane, "{request,reply,ran}-*")) Files.deleteIfExists(file);
        Files.deleteIfExists(flaggedFile(lane));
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
