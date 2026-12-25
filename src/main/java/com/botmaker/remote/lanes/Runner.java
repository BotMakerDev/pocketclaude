// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.botmaker.remote.lanes.Accounts.Taken;
import com.botmaker.remote.lanes.Accounts.Wait;
import com.botmaker.remote.lanes.LaneFiles.Signal;
import com.botmaker.remote.lanes.Watch.Signals;
import com.botmaker.remote.lanes.Watch.Step;

/**
 * A lane's loop, in the lane's own tmux session: for each phase it takes an account, starts Claude in this terminal,
 * watches it, and closes it once the phase is done. A program and not an AI: it answers nothing and decides nothing
 * about the work.
 */
final class Runner {

    private static final Duration TICK = Duration.ofSeconds(1);
    private static final Duration ASK_ACCOUNTS = Duration.ofMinutes(2);
    /** How often a lane that waits for another asks again. */
    private static final Duration TURN = Duration.ofSeconds(5);
    /** How long {@code /exit} may take before the session is ended by a signal. */
    private static final Duration EXIT = Duration.ofSeconds(40);

    private final LaneFiles files;
    private final int number;

    Runner(LaneFiles files, int number) {
        this.files = files;
        this.number = number;
    }

    /** Until no phase is left, the user asked to stop, or a session ended with its phase unfinished. */
    void run() throws InterruptedException {
        try {
            while (true) {
                Lane lane = files.lane(number).orElseThrow(() -> new IOException("no lane " + number));
                if (lane.free()) {
                    if (takeAccount(lane, "")) {
                        session(lane);
                        return;
                    }
                    if (!files.stopAsked(number)) continue;
                    end(LaneState.STOPPED, "");
                    return;
                }
                Optional<String> next = lane.next();
                if (next.isEmpty()) {
                    end(LaneState.FINISHED, "");
                    return;
                }
                if (Files.exists(begun(next.get())) && files.done(number).isPresent()) {
                    finish(lane, next.get());   // done, but this loop was killed before it could note it
                    continue;
                }
                if (files.stopAsked(number)) {
                    end(LaneState.STOPPED, "");
                    return;
                }
                Phase phase = Phase.read(Path.of(lane.plan())).stream().filter(p -> p.id().equals(next.get()))
                        .findFirst().orElseThrow(() -> new IOException("the plan has no phase " + next.get()));
                if (waitsForAnother(lane, phase) || !takeAccount(lane, phase.id())) continue;
                if (!phase(lane, phase)) return;
            }
        } catch (IOException e) {
            System.err.println("lanes: " + e.getMessage());
            try {
                files.save(number, files.run(number).as(LaneState.INTERRUPTED, 0, e.getMessage()));
                files.log(number, "interrupted: " + e.getMessage());
            } catch (IOException unsaved) {
                // `lanes` still shows it as interrupted: its tmux session is gone while its state is not an ended one.
                System.err.println("lanes: " + unsaved.getMessage());
            }
        }
    }

    private void end(LaneState state, String detail) throws IOException {
        files.save(number, new Run(state, "", "", 0, 0, detail));
        files.askStop(number, false);
        files.log(number, state.displayName());
    }

    /** Whether a phase this one comes after is still to be done in some lane; waits a little when so. */
    private boolean waitsForAnother(Lane lane, Phase phase) throws IOException, InterruptedException {
        for (Lane other : files.lanes()) {
            if (!other.plan().equals(lane.plan())) continue;
            for (String needed : phase.after()) {
                if (!other.left().contains(needed)) continue;
                pause(LaneState.WAITING_PHASE, phase.id(), 0, "phase " + needed + " of lane " + other.number(), TURN);
                return true;
            }
        }
        return false;
    }

    /** Takes an account for the phase (none for a free session), or waits a little when none has room. */
    private boolean takeAccount(Lane lane, String phase) throws IOException, InterruptedException {
        if (lane.free() && !lane.accounts().isEmpty()) {
            // The user named it: neither its use nor its being the default login is a reason to refuse.
            files.save(number, new Run(LaneState.WORKING, "", lane.accounts().getFirst(),
                    System.currentTimeMillis(), 0, "starting"));
            return true;
        }
        if (!lane.free() && full()) {
            pause(LaneState.WAITING_ACCOUNT, phase, 0, "as many lanes work as you allow (maxLanes)", TURN);
            return false;
        }
        List<Accounts.Account> accounts;
        try {
            accounts = Accounts.list();
        } catch (IOException e) {
            pause(LaneState.WAITING_ACCOUNT, phase, 0, e.getMessage(), ASK_ACCOUNTS);
            return false;
        }
        Accounts.Choice choice = files.locked(() -> {
            if (!lane.free() && full()) return null;   // another lane was faster
            Accounts.Choice chosen =
                    Accounts.choose(accounts, lane.accounts(), busy(), files.settings(), Instant.now());
            if (chosen instanceof Taken taken) {
                files.save(number, new Run(LaneState.WORKING, phase, taken.account().slot(),
                        System.currentTimeMillis(), 0, "starting"));
            }
            return chosen;
        });
        if (choice == null) return false;
        if (choice instanceof Wait wait) {
            pause(LaneState.WAITING_ACCOUNT, phase, wait.until().toEpochMilli(), wait.why(), ASK_ACCOUNTS);
            return false;
        }
        return true;
    }

    private Map<String, Integer> busy() throws IOException {
        Map<String, Integer> busy = new HashMap<>();
        for (Lane other : files.lanes()) {
            if (holdsAccount(other)) busy.merge(files.run(other.number()).account(), 1, Integer::sum);
        }
        return busy;
    }

    /** Whether as many other lanes work as the user allows; one that waits, with no account, is none of them. */
    private boolean full() throws IOException {
        int working = 0;
        for (Lane other : files.lanes()) if (!other.free() && holdsAccount(other)) working++;
        return working >= files.settings().maxLanes();
    }

    private boolean holdsAccount(Lane other) throws IOException {
        Run run = files.run(other.number());
        return other.number() != number && !run.state().over() && !run.account().isEmpty()
                && LaneTmux.alive(other.number());
    }

    /** Shows why the lane waits, for {@code length} or until the user asks it to stop. */
    private void pause(LaneState state, String phase, long until, String why, Duration length)
            throws IOException, InterruptedException {
        Run before = files.run(number);
        Run now = new Run(state, phase, "", before.since(), until, why);
        if (before.state() != state) {
            files.log(number, state.displayName() + ": " + why);
            System.out.println(number + " " + state.displayName() + ": " + why);
        }
        files.save(number, now);
        long end = System.currentTimeMillis() + length.toMillis();
        while (System.currentTimeMillis() < end && !files.stopAsked(number)) Thread.sleep(TICK);
    }

    /** Builds one phase; false when its session ended without finishing it. */
    private boolean phase(Lane lane, Phase phase) throws IOException, InterruptedException {
        boolean again = Files.exists(begun(phase.id()));
        for (Signal signal : Signal.values()) files.clear(number, signal);
        Files.writeString(begun(phase.id()), "");
        Run run = files.run(number);
        files.log(number, "phase " + phase.id() + " starts on account " + run.account());

        // Without --require-session a session on the default login would lose it to the next `cswap switch`.
        claude(lane, run, !files.settings().useActiveLogin(), List.of("--permission-mode", "auto", "--session-id",
                UUID.randomUUID().toString(), "--name", Brief.name(lane, phase), Brief.of(lane, phase, again)));
        if (files.done(number).isEmpty()) {
            files.save(number, files.run(number).as(LaneState.INTERRUPTED, 0,
                    "the session ended before its phase was done"));
            files.log(number, "phase " + phase.id() + " interrupted");
            return false;
        }
        finish(lane, phase.id());
        return true;
    }

    /** There once the phase was started, until it is noted as done. */
    private Path begun(String phase) {
        return files.dir(number).resolve("begun-" + phase);
    }

    private void finish(Lane lane, String phase) throws IOException {
        long minutes = (files.done(number).map(Done::at).orElse(0L)
                - Files.getLastModifiedTime(begun(phase)).toMillis()) / 60_000;
        files.save(files.lane(number).orElse(lane).withDone(phase));
        Files.delete(begun(phase));
        files.log(number, "phase " + phase + " done in " + minutes + " min, " + files.compactions(number)
                + " compactions: " + files.done(number).map(Done::summary).orElse(""));
    }

    /**
     * A free session, until the user ends it. One that was talked to before goes on with that conversation, on whatever
     * account it gets now: cswap's accounts share their history.
     */
    private void session(Lane lane) throws IOException, InterruptedException {
        String talk = files.input(number, Signal.PROMPT).path("session_id").asText("");
        for (Signal signal : Signal.values()) {
            // Kept, for the next start: what says which conversation it was, and that its turn was over.
            if (signal != Signal.PROMPT && signal != Signal.STOP) files.clear(number, signal);
        }
        Optional<Resumed> resumed = files.resumed(number);
        // One begun elsewhere keeps the name the user knows it by.
        List<String> arguments = new ArrayList<>(resumed.isPresent() ? List.of() : List.of("--name", Brief.name(lane)));
        Path first = files.dir(number).resolve("message");
        if (!talk.isEmpty()) {
            arguments.addAll(List.of("--resume", talk));
        } else if (resumed.isPresent()) {
            arguments.addAll(List.of("--resume", resumed.get().id()));
            if (resumed.get().copy()) arguments.add("--fork-session");
        } else if (Files.exists(first) && !Files.readString(first).isBlank()) {
            arguments.addAll(List.of("--", Files.readString(first)));   // it may begin with a dash
        }
        Run run = files.run(number);
        files.log(number, (talk.isEmpty() && resumed.isEmpty() ? "starts" : "goes on") + " on account " + run.account());
        int exit = claude(lane, run, lane.accounts().isEmpty() && !files.settings().useActiveLogin(), arguments);
        if (exit == 0) end(LaneState.STOPPED, "");
        else end(LaneState.INTERRUPTED, "Claude ended with status " + exit);
    }

    /** Runs Claude in this terminal on the run's account and watches it to its end. @return its exit status */
    private int claude(Lane lane, Run run, boolean requireSession, List<String> arguments)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("cswap", "run", run.account()));
        if (requireSession) command.add("--require-session");
        // Claude Code asks about the browser when it starts, in a dialog that only a terminal can answer.
        command.addAll(List.of("--", "--no-chrome", "--settings", SessionSettings.json(files, lane)));
        command.addAll(arguments);
        ProcessBuilder builder = new ProcessBuilder(command).directory(Path.of(lane.dir()).toFile()).inheritIO();
        builder.environment().keySet().removeIf(Runner::isNotTheSessions);
        files.clearRequests(number);
        builder.environment().put("HARNESS_ASKED", files.flaggedFile(number).toString());
        // Another such dialog: whether to go on with an old, long conversation from a summary of it.
        builder.environment().put("CLAUDE_CODE_RESUME_TOKEN_THRESHOLD", "100000000");
        Process claude = builder.start();
        try {
            return watch(lane, claude, run);
        } finally {
            if (claude.isAlive()) claude.destroy();
        }
    }

    /**
     * What must not reach the session: a key that would bill it, what a Claude or an Orca that started the lanes set
     * for itself, this program's own Java options, and the lanes' tmux, which a {@code tmux kill-server} would end.
     */
    static boolean isNotTheSessions(String variable) {
        return variable.equals("ANTHROPIC_API_KEY") || variable.equals("ANTHROPIC_AUTH_TOKEN")
                || variable.equals("CLAUDECODE") || variable.startsWith("CLAUDE_CODE_") || variable.startsWith("ORCA_")
                || variable.equals("BOTMAKER_JAVA_OPTS") || variable.equals("TMUX") || variable.equals("TMUX_PANE");
    }

    /** @return how Claude ended; 0 when it was asked to */
    private int watch(Lane lane, Process claude, Run run) throws IOException, InterruptedException {
        long nudged = 0;
        long continued = 0;
        long exiting = 0;
        long limitOf = 0;     // the failure limitEnds was asked for
        long limitEnds = 0;
        while (!claude.waitFor(TICK)) {
            long now = System.currentTimeMillis();
            long failure = files.at(number, Signal.FAILURE);
            String kind = files.input(number, Signal.FAILURE).path("error").asText("");
            if (failure != limitOf && kind.equals("rate_limit")) {
                limitOf = failure;
                limitEnds = limitEnds(run.account());
            }
            Signals signals = signals(run, failure, kind, limitEnds, nudged, continued);
            // It became part of a prompt somebody was writing: a new turn, and then another try.
            if (exiting > 0 && signals.prompt() > exiting) exiting = 0;
            Step step = lane.free() ? Watch.free(signals, files.stopAsked(number), now) : Watch.step(signals, now);
            show(run, step);
            switch (step.action()) {
                case NONE -> { }
                case CLOSE_QUESTION -> {
                    files.clear(number, Signal.QUESTION);
                    files.log(number, "answered");
                    nudged = 0;
                }
                case NUDGE -> {
                    nudged = now;
                    LaneTmux.type(number, Brief.NUDGE);
                }
                case CONTINUE -> {
                    continued = now;
                    LaneTmux.escape(number);   // whatever Claude shows about the limit would take the text
                    LaneTmux.type(number, Brief.CONTINUE);
                }
                case EXIT -> {
                    if (exiting == 0) LaneTmux.type(number, "/exit");
                    else if (now - exiting > EXIT.toMillis()) claude.destroy();
                    if (exiting == 0) exiting = now;
                }
            }
        }
        return exiting > 0 ? 0 : claude.exitValue();
    }

    private Signals signals(Run run, long failure, String kind, long limitEnds, long nudged, long continued)
            throws IOException {
        JsonNode stop = files.input(number, Signal.STOP);
        JsonNode prompt = files.input(number, Signal.PROMPT);
        long prompted = files.at(number, Signal.PROMPT);
        JsonNode notice = files.input(number, Signal.NOTICE);
        Optional<Question> question = files.question(number);
        List<Request> requests = files.requests(number);
        return new Signals(run.since(), files.at(number, Signal.STARTED), prompted, byUser(prompt) ? prompted : 0,
                Watch.stopped(prompted, files.at(number, Signal.STOP), failure, files.at(number, Signal.IDLE)),
                !stop.path("background_tasks").isEmpty() || !stop.path("session_crons").isEmpty(),
                failure, kind, requests.isEmpty() ? files.at(number, Signal.NOTICE) : 0,
                notice.path("message").asText(""), requests.stream().filter(r -> !r.reviewing()).findFirst(),
                question.map(Question::asked).orElse(0L), question.map(Question::text).orElse(""),
                files.done(number).map(Done::at).orElse(0L), limitEnds, nudged, continued,
                LaneTmux.watched(number));
    }

    /** Older versions do not say who sent a prompt; their own ones begin with a tag. */
    static boolean byUser(JsonNode prompt) {
        String source = prompt.path("source").asText("");
        return source.isEmpty() ? !prompt.path("prompt").asText("<").startsWith("<") : source.equals("user");
    }

    private long limitEnds(String slot) {
        Instant now = Instant.now();
        Instant ends = now.plus(Accounts.ASK_AGAIN);
        try {
            for (Accounts.Account a : Accounts.list()) {
                if (!a.slot().equals(slot)) continue;
                for (Accounts.Usage usage : List.of(a.fiveHour(), a.sevenDay())) {
                    if (usage.percent() >= 95 && usage.resets() != null && usage.resets().isAfter(ends)) {
                        ends = usage.resets();
                    }
                }
            }
        } catch (IOException e) {
            System.err.println("lanes: " + e.getMessage());   // tried again after ASK_AGAIN
        }
        return ends.plusSeconds(30).toEpochMilli();
    }

    private void show(Run run, Step step) throws IOException {
        Run before = files.run(number);
        Run now = new Run(step.state(), run.phase(), run.account(), run.since(), step.until(), step.detail());
        if (now.equals(before)) return;
        files.save(number, now);
        if (step.state() != before.state()) files.log(number, step.state().displayName() + ": " + step.detail());
    }
}
