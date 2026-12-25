// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

import com.botmaker.remote.lanes.LaneFiles.Signal;
import com.botmaker.remote.lanes.Watch.Signals;
import com.botmaker.remote.lanes.Watch.Step;

/**
 * A phase built by a chat in Orca, where the user follows it and answers. The loop is the one of {@link Runner}, with the
 * chat in place of the terminal: the same hooks leave the same signals, and what was typed is sent.
 *
 * <p>The chat outlives this program. A lane that is started again goes on with the chat it had.
 */
final class OrcaPhase {

    private static final Duration TICK = Duration.ofSeconds(1);
    private static final Duration ASK_ORCA = Duration.ofSeconds(4);
    private static final Duration ASK_ACCOUNTS = Duration.ofMinutes(2);
    /** How long a chat that Orca started may take to ask for its account; past it, it is no longer waited for. */
    static final Duration CLAIM = Duration.ofMinutes(2);

    private final Runner runner;
    private final LaneFiles files;
    private final Lane lane;
    private final Phase phase;
    /** What Orca last said when it did not take a message, noted once. */
    private String refusal = "";

    OrcaPhase(Runner runner, LaneFiles files, Lane lane, Phase phase) {
        this.runner = runner;
        this.files = files;
        this.lane = lane;
        this.phase = phase;
    }

    /** Starts the chat on the run's account. */
    void start(Orca orca, Run run, boolean again) throws IOException, InterruptedException {
        int n = lane.number();
        SessionSettings.writePlugin(files, lane);
        files.clearRequests(n);
        while (!expect(orca)) Thread.sleep(TICK);
        String id;
        try {
            id = orca.launch(Path.of(lane.dir()), Brief.inOrca(lane, phase, again));
        } catch (IOException e) {
            runner.endClaude(conversation());   // Orca may have started it all the same
            files.clearChat(n);
            throw new IOException(e.getMessage() + ". If Orca has a chat for this phase, close it before you start the lane "
                    + "again", e);
        }
        files.locked(() -> {
            files.save(n, files.chat(n).orElseThrow(() -> new IOException("the chat's note is gone")).withId(id));
            return n;
        });
        String name = Brief.name(lane, phase) + ": " + phase.title();
        orca.rename(id, name);
        files.log(n, "phase " + phase.id() + " is a chat in Orca, on account " + run.account());
        System.out.println(name + "\nIt is a chat in Orca: follow and answer it there. This terminal only watches it.");
    }

    /**
     * Notes that the next chat in the lane's folder is this lane's: Orca cannot tell a Claude it starts whose it is. False
     * while another lane waits for its own there.
     */
    private boolean expect(Orca orca) throws IOException {
        return files.locked(() -> {
            long now = System.currentTimeMillis();
            for (Lane other : files.lanes()) {
                if (other.number() != lane.number() && other.dir().equals(lane.dir())
                        && files.chat(other.number()).filter(c -> expected(c, now)).isPresent()) return false;
            }
            files.save(lane.number(), new OrcaChat(orca.command(), "", "", now));
            return true;
        });
    }

    static boolean expected(OrcaChat chat, long now) {
        return chat.conversation().isEmpty() && now - chat.asked() < CLAIM.toMillis();
    }

    /**
     * Takes up the chat this phase had when the lane last ended.
     *
     * @param since when the phase began
     * @return the run to go on with; empty when there is no chat to go on with
     */
    Optional<Run> rejoin(long since) throws IOException {
        int n = lane.number();
        Optional<OrcaChat> had = files.chat(n);
        if (had.isEmpty()) return Optional.empty();
        OrcaChat chat = had.get();
        if (chat.id().isEmpty()) {
            files.clearChat(n);
            throw new IOException("it ended while its chat was being started. If Orca has that chat, close it; then start "
                    + "the lane again");
        }
        Orca orca = new Orca(chat.command());
        Orca.State state = orca.state(chat.id());
        if (state == Orca.State.UNREACHABLE) throw new IOException("Orca does not answer: start it first");
        if (state == Orca.State.CLOSED) {
            files.clearChat(n);
            return Optional.empty();
        }
        Run run = new Run(LaneState.WORKING, phase.id(), files.slotOf(chat.conversation()), since, 0, "");
        files.save(n, run);
        files.log(n, "phase " + phase.id() + " goes on in its chat");
        // Orca may not know yet that its Claude was ended in the middle of a turn.
        if (state == Orca.State.DONE || !runner.runs(chat.conversation())) orca.send(chat.id(), Brief.CONTINUE);
        return Optional.of(run);
    }

    /** Watches the chat. @return whether its phase is done; false when the chat was closed before */
    boolean follow(Run started) throws IOException, InterruptedException {
        int n = lane.number();
        OrcaChat chat = files.chat(n).orElseThrow(() -> new IOException("the chat's note is gone"));
        Orca orca = new Orca(chat.command());
        Run run = started;
        Orca.State state = Orca.State.WORKING;
        long asked = 0;
        long over = 0;          // since when Orca says the turn is over; 0 while it is not
        long silent = 0;        // since when Orca does not answer
        long nudged = 0;
        long continued = 0;
        long limitOf = 0;       // the failure the two below are about
        long limitEnds = 0;
        long tryAgain = 0;
        long movedFor = 0;      // the failure the account was changed for
        while (true) {
            Thread.sleep(TICK);
            long now = System.currentTimeMillis();
            if (now - asked > ASK_ORCA.toMillis()) {
                asked = now;
                state = orca.state(chat.id());
                over = state != Orca.State.DONE ? 0 : over == 0 ? now : over;
                silent = state != Orca.State.UNREACHABLE ? 0 : silent == 0 ? now : silent;
            }
            if (state == Orca.State.CLOSED) return files.done(n).isPresent();
            long failure = files.at(n, Signal.FAILURE);
            String kind = files.input(n, Signal.FAILURE).path("error").asText("");
            boolean limited = kind.equals("rate_limit");
            if (limited && failure != limitOf) {
                limitOf = failure;
                limitEnds = runner.limitEnds(run.account());
                tryAgain = now;   // another account may have room
            }
            Signals signals = runner.signals(run, failure, kind, tryAgain, nudged, continued, over, false);
            boolean shown = files.at(n, Signal.ASKING) > 0 || !files.requests(n).isEmpty();
            Step step = Watch.inOrca(Watch.step(signals, now), signals, state == Orca.State.WAITING && !shown,
                    silent > 0 && now - silent > Watch.START.toMillis());
            if (step.state() == LaneState.WAITING_LIMIT) {
                step = new Step(step.state(), limitEnds, step.detail(), step.action());
            }
            runner.show(run, step);
            switch (step.action()) {
                case NONE, CLOSE_QUESTION -> { }
                case NUDGE -> {
                    if (sent(orca, chat, Brief.NUDGE_IN_ORCA)) nudged = now;
                }
                case CONTINUE -> {
                    String conversation = conversation();
                    Optional<Run> moved = limited && movedFor != failure && !conversation.isEmpty()
                            ? runner.otherAccount(lane, run) : Optional.empty();
                    if (moved.isPresent()) {
                        run = moved.get();
                        movedFor = failure;
                        files.log(n, "goes on on account " + run.account() + ": the other reached its limit");
                        runner.endClaude(conversation);   // the next message starts it anew, on that account
                    } else if (limited && movedFor != failure && now < limitEnds) {
                        tryAgain = now + ASK_ACCOUNTS.toMillis();
                        continue;
                    }
                    if (sent(orca, chat, Brief.CONTINUE)) continued = now;
                }
                case EXIT -> {
                    return true;
                }
            }
        }
    }

    /** Claude's id of the chat; empty until its Claude has asked for an account, which may be after Orca's answer. */
    private String conversation() throws IOException {
        return files.chat(lane.number()).map(OrcaChat::conversation).orElse("");
    }

    /** False when Orca did not take it; the loop then tries again. */
    private boolean sent(Orca orca, OrcaChat chat, String text) throws IOException {
        try {
            orca.send(chat.id(), text);
            refusal = "";
            return true;
        } catch (IOException e) {
            if (!refusal.equals(e.getMessage())) files.log(lane.number(), e.getMessage());
            refusal = String.valueOf(e.getMessage());
            return false;
        }
    }
}
