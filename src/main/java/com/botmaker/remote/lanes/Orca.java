// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.botmaker.remote.Proc;

/** Orca, the program whose chats the user sees on the phone, through its own command line. */
final class Orca {

    /** What Orca says of a chat. {@code UNREACHABLE} says nothing of the chat: its Claude goes on without Orca. */
    enum State {
        WORKING, WAITING, DONE, CLOSED, UNREACHABLE;

        static State of(JsonNode answer) {
            if (!answer.path("ok").asBoolean()) {
                return answer.path("error").path("code").asText("").equals("agent_unknown") ? CLOSED : UNREACHABLE;
            }
            JsonNode places = answer.path("result").path("places");
            if (places.isEmpty()) return CLOSED;
            return switch (places.path(0).path("state").asText("")) {
                case "waiting", "blocked" -> WAITING;
                case "done" -> DONE;
                default -> WORKING;
            };
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration QUICK = Duration.ofSeconds(15);
    private static final Duration LAUNCH = Duration.ofSeconds(90);

    private final String command;

    Orca(String command) {
        this.command = command;
    }

    static Optional<Orca> of(Settings settings) {
        return settings.orca().isBlank() ? Optional.empty() : Optional.of(new Orca(settings.orca()));
    }

    String command() {
        return command;
    }

    /** Starts a chat with Claude in {@code dir}, which Orca gets to know if it did not. @return Orca's id of it */
    String launch(Path dir, String prompt) throws IOException {
        String[] launch = {"agent", "launch", "--agent", "claude", "--surface", "chat", "--worktree", "path:" + dir,
                "--prompt", prompt};
        JsonNode answer = ask(LAUNCH, launch);
        if (answer.path("error").path("code").asText("").equals("selector_not_found")) {
            result(ask(QUICK, "repo", "add", "--path", dir.toString()));
            answer = ask(LAUNCH, launch);
        }
        JsonNode started = result(answer);
        String id = started.path("outcome").path("sessionId").asText("");
        if (!started.path("outcome").path("kind").asText("").equals("structured") || id.isEmpty()) {
            throw new IOException("Orca started something else than a chat: "
                    + started.path("receipt").path("detail").asText("it does not say what"));
        }
        return id;
    }

    /** Gives the chat its name in Orca's lists; it keeps its first words when that fails. */
    void rename(String chat, String name) {
        ask(QUICK, "chat", "rename", "--session", chat, "--name", name);
    }

    /** Sends the chat a message, behind its turn if one runs. */
    void send(String chat, String text) throws IOException {
        result(ask(QUICK, "agent", "send", "--id", "orca_session_id:" + chat, "--text", text));
    }

    State state(String chat) {
        return State.of(ask(QUICK, "agent", "show", "orca_session_id:" + chat));
    }

    private static JsonNode result(JsonNode answer) throws IOException {
        if (answer.path("ok").asBoolean()) return answer.path("result");
        throw new IOException("Orca: " + answer.path("error").path("message").asText("no answer"));
    }

    /** What Orca answered; an answer that is no JSON becomes an error of the same shape. */
    private JsonNode ask(Duration timeout, String... words) {
        List<String> line = new ArrayList<>(List.of(command));
        line.addAll(List.of(words));
        line.add("--json");
        Proc said = Proc.run(timeout, line);
        int start = said.out().indexOf('{');   // a warning may come first: Proc merges stderr
        try {
            if (start >= 0) return JSON.readTree(said.out().substring(start));
        } catch (IOException e) {
            // Said below, as it came.
        }
        JsonNode error = JSON.createObjectNode().put("message", said.out().strip());
        return JSON.createObjectNode().put("ok", false).set("error", error);
    }
}
