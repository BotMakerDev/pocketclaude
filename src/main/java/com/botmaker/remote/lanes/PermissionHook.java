// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.Optional;

import com.botmaker.remote.lanes.LaneFiles.Signal;
import com.botmaker.remote.lanes.Request.Reply;

/**
 * Claude's {@code PermissionRequest} hook, one process for each dialog. Claude Code shows the dialog meanwhile, and takes
 * whichever answers first: a key in the terminal, or what this prints once {@code lanes answer} has replied.
 */
final class PermissionHook {

    private static final long TICK = 300;

    private final LaneFiles files;
    private final Lane lane;
    private final long process = ProcessHandle.current().pid();

    PermissionHook(LaneFiles files, Lane lane) {
        this.files = files;
        this.lane = lane;
    }

    void run(JsonNode asked) throws IOException, InterruptedException {
        int n = lane.number();
        long now = System.currentTimeMillis();
        String command = asked.path("tool_name").asText().equals("Bash")
                ? asked.path("tool_input").path("command").asText() : "";
        Optional<Flagged> flagged = command.isEmpty() ? Optional.empty() : Flagged.about(command, files.flagged(n));
        String model = files.settings().reviewer();
        boolean review = flagged.isPresent() && flagged.get().reviewable() && !model.isBlank();
        Request request = Request.of(asked, flagged.map(Flagged::why).orElse(""), review, process, now);
        // Claude stops this process when Esc closes the dialog, or as it ends.
        Runtime.getRuntime().addShutdownHook(new Thread(this::close));
        files.clearReply(n, process);
        files.save(n, request);
        files.clear(n, Signal.ASKING);

        if (review) {
            Reviewer.Verdict verdict = Reviewer.review(files.run(n).account(), model, asked.path("cwd").asText(lane.dir()),
                    new Flagged(command, flagged.get().why(), false));
            if (verdict.safe()) {
                files.log(n, "the reviewer allowed: " + request.summary() + " (" + verdict.why() + ")");
                System.out.println(Request.decision(asked, Reply.ALLOW));
                return;
            }
            request = request.reviewed(verdict.why());
            files.save(n, request);
        }
        while (!answeredThere(asked, now)) {
            Optional<Reply> reply = files.reply(n, process);
            if (reply.isPresent()) {
                files.log(n, (request.menu() ? "you answered: " : reply.get().allow() ? "you allowed: " : "you refused: ")
                        + request.summary());
                System.out.println(Request.decision(asked, reply.get()));
                return;
            }
            Thread.sleep(TICK);
        }
    }

    /**
     * Whether the terminal's own dialog was answered, which Claude Code does not tell a hook that waits: the tool has run,
     * or the turn is over. A command allowed there still shows as asked for until it has ended.
     */
    private boolean answeredThere(JsonNode asked, long since) throws IOException {
        int n = lane.number();
        if (files.hasRun(n, asked, since)) return true;
        // A subagent asks while the turn that started it may be over; its own end is among what has run.
        if (asked.hasNonNull("agent_id")) return false;
        return files.at(n, Signal.STOP) > since || files.at(n, Signal.FAILURE) > since
                || files.at(n, Signal.PROMPT) > since;
    }

    private void close() {
        try {
            files.clearRequest(lane.number(), process);
        } catch (IOException e) {
            // A reader drops a request whose process has ended.
            System.err.println("lanes: " + e.getMessage());
        }
    }
}
