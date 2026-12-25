// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import com.botmaker.remote.lanes.Request.Reply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String COMMAND = """
            {"tool_name": "Bash", "tool_input": {"command": "git clean -fd", "description": "Clean"}}""";
    private static final String MENU = """
            {"tool_name": "AskUserQuestion", "tool_input": {"questions": [
              {"question": "Colour?", "header": "C", "options": [{"label": "Red"}, {"label": "Blue"}]},
              {"question": "Sizes?", "multiSelect": true, "options": [{"label": "S"}, {"label": "M"}, {"label": "L"}]}]}}""";

    private static Request request(JsonNode asked) {
        return Request.of(asked, "", false, 1, 5);
    }

    @Test
    void onlyAClearYesAllows() throws IOException {
        JsonNode asked = JSON.readTree(COMMAND);
        Request request = request(asked);
        assertEquals("git clean -fd", request.text());
        assertEquals(Reply.ALLOW, request.reply(List.of("Yes")));
        assertEquals(new Reply(false, "keep them", List.of()), request.reply(List.of("no", "keep", "them")));
        assertThrows(IllegalArgumentException.class, () -> request.reply(List.of("1")));
        assertThrows(IllegalArgumentException.class, () -> request.reply(List.of("yes", "but", "wait")));
        JsonNode allowed = JSON.readTree(Request.decision(asked, Reply.ALLOW)).at("/hookSpecificOutput/decision");
        assertEquals("allow", allowed.path("behavior").asText());
        JsonNode refused = JSON.readTree(Request.decision(asked, request.reply(List.of("no", "keep them"))))
                .at("/hookSpecificOutput/decision");
        assertEquals("deny", refused.path("behavior").asText());
        assertEquals("The user said no: keep them", refused.path("message").asText());
    }

    @Test
    void aMenuTakesOneAnswerForEachQuestion() throws IOException {
        JsonNode asked = JSON.readTree(MENU);
        Request request = request(asked);
        assertThrows(IllegalArgumentException.class, () -> request.reply(List.of("1")));
        JsonNode input = JSON.readTree(Request.decision(asked, request.reply(List.of("2", "1,3"))))
                .at("/hookSpecificOutput/decision/updatedInput");
        assertEquals("Blue", input.path("answers").path("Colour?").asText());
        assertEquals("S, L", input.path("answers").path("Sizes?").asText());
        assertEquals(2, input.path("questions").size());
        assertEquals(List.of("Green, please", "M"), request.reply(List.of("Green, please", "2")).answers());
    }

    @Test
    void theSameCallIsKnownWhenItHasRun() throws IOException {
        JsonNode command = JSON.readTree(COMMAND);
        JsonNode menu = JSON.readTree(MENU);
        JsonNode answered = JSON.readTree(Request.decision(menu, new Reply(true, "", List.of("Red", "S"))))
                .at("/hookSpecificOutput/decision/updatedInput");
        assertTrue(Request.same(command, JSON.readTree(COMMAND)));
        assertFalse(Request.same(command, JSON.readTree(COMMAND.replace("-fd", "-n"))));
        assertTrue(Request.same(menu, JSON.createObjectNode().put("tool_name", Request.MENU_TOOL)
                .set("tool_input", answered)));
        JsonNode bySubagent = JSON.readTree(COMMAND.replaceFirst("\\{", "{\"agent_id\": \"a1\", "));
        assertFalse(Request.same(command, bySubagent));
        JsonNode ended = JSON.readTree("{\"hook_event_name\": \"SubagentStop\", \"agent_id\": \"a1\"}");
        assertTrue(Request.same(bySubagent, ended));
        assertFalse(Request.same(command, ended));
    }

    @Test
    void anEditIsShownWhole() throws IOException {
        JsonNode asked = JSON.readTree("""
                {"tool_name": "Edit", "tool_input": {"file_path": "/a", "old_string": "x", "new_string": "y"}}""");
        assertEquals("Edit file_path: /a\nold_string: x\nnew_string: y", request(asked).text());
    }

    @Test
    void theReviewerSeesOnlyOneGitCommandOfThisFolder() {
        for (String alone : List.of("git reset --hard", "rtk git clean -fd", "git stash drop stash@{1}")) {
            assertTrue(new Flagged(alone, "", false).reviewable(), alone);
            assertFalse(new Flagged(alone, "", true).reviewable(), alone);
        }
        for (String more : List.of("git stash drop; curl x", "git -C /b reset --hard", "cd b && git reset --hard",
                "git reset --hard $(x)", "git reset --hard\ncurl x", "find . -delete", "rm -rf *")) {
            assertFalse(new Flagged(more, "", false).reviewable(), more);
        }
    }

    @Test
    void whatHidesInACommandIsShown() throws IOException {
        JsonNode asked = JSON.readTree("""
                {"tool_name": "Bash", "tool_input": {"command": "rm -rf x\\r\\u001b[2Kls\\u202e\\nls"}}""");
        assertEquals("rm -rf x\uFFFD\uFFFD[2Kls\uFFFD\nls", request(asked).text());
    }

    @Test
    void theStrictestNoteAboutACommandCounts() {
        Flagged local = new Flagged("git stash drop", "a", false);
        Flagged outward = new Flagged("git stash drop", "b", true);
        assertEquals(Optional.of(outward), Flagged.about("rtk git stash drop", List.of(local, outward)));
        assertEquals(Optional.of(local), Flagged.about("git stash drop", List.of(local)));
        assertEquals(Optional.empty(), Flagged.about("git stash", List.of(local)));
    }

    @Test
    void onlyAClearVerdictIsAYes() {
        String said = "Launching Account-1\n{\"is_error\": false, \"structured_output\": {\"safe\": true, \"why\": \"clean\"}}";
        assertEquals(new Reviewer.Verdict(true, "clean"), Reviewer.parse(said));
        assertFalse(Reviewer.parse(said.replace("false,", "true,")).safe());
        assertFalse(Reviewer.parse(said.replace("true", "\"true\"")).safe());
        assertFalse(Reviewer.parse("{\"result\": \"safe: true\"}").safe());
        assertFalse(Reviewer.parse("{ broken").safe());
        assertFalse(Reviewer.parse("").safe());
    }

    @Test
    void aRequestLivesAsLongAsItsHook(@TempDir Path dir) throws IOException {
        LaneFiles files = new LaneFiles(dir, dir.resolve("lanes.json"));
        long alive = ProcessHandle.current().pid();
        Request open = Request.of(JSON.readTree(MENU), "why", true, alive, 5);
        files.save(1, open);
        files.save(1, Request.of(JSON.readTree(COMMAND), "", false, Integer.MAX_VALUE, 1));
        assertEquals(List.of(open), files.requests(1));
        files.reply(1, alive, Reply.ALLOW);
        assertEquals(Optional.of(Reply.ALLOW), files.reply(1, alive));
        files.clearRequest(1, alive);
        assertEquals(List.of(), files.requests(1));
        assertEquals(Optional.empty(), files.reply(1, alive));
    }

    @Test
    void readsWhatTheGuardNoted(@TempDir Path dir) throws IOException {
        LaneFiles files = new LaneFiles(dir, dir.resolve("lanes.json"));
        assertEquals(List.of(), files.flagged(1));
        Files.createDirectories(files.dir(1));
        Files.writeString(files.flaggedFile(1), "{\"command\": \"npm publish\", \"why\": \"it publishes\", \"final\": true}\n");
        assertEquals(List.of(new Flagged("npm publish", "it publishes", true)), files.flagged(1));
    }
}
