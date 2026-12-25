// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import java.time.Duration;
import java.util.Optional;

/** What a session's signals mean: the lane's state, and what the loop does about it. Reads no file and no clock. */
final class Watch {

    /** A new folder makes Claude ask whether to trust it, before any hook runs. */
    static final Duration START = Duration.ofSeconds(60);
    /** How long a session may sit between turns with nothing running before it is told so. */
    static final Duration QUIET = Duration.ofMinutes(5);
    static final Duration RETRY = Duration.ofMinutes(2);

    enum Action {
        NONE, EXIT, NUDGE, CONTINUE, CLOSE_QUESTION
    }

    /**
     * The signals, each with the time it was left (0 for never), in epoch milliseconds.
     *
     * @param notice    when Claude last said that a dialog waits in the terminal; 0 while a request is open, which says more
     * @param request   what the user can allow or answer from anywhere
     * @param stopBusy the turn ended with work in the background, which will wake the session
     * @param userTyped when the user last sent a prompt; a prompt Claude Code makes itself does not count
     * @param question  when the open question was asked; 0 for none
     * @param limitEnds when the account has room again, for a turn that failed on its limit
     * @param nudged    when it was last told that it had stopped
     * @param continued when it was last told to go on after a failure
     * @param watched   somebody has the lane open, and may be typing
     */
    record Signals(long phaseStarted, long started, long prompt, long userTyped, long stop, boolean stopBusy,
                   long failure, String failureKind, long notice, String noticeText,
                   Optional<Request> request, long question, String questionText, long done, long limitEnds, long nudged, long continued,
                   boolean watched) {
    }

    record Step(LaneState state, long until, String detail, Action action) {
        static Step of(LaneState state, String detail) {
            return new Step(state, 0, detail, Action.NONE);
        }
    }

    private Watch() {
    }

    static Step step(Signals s, long now) {
        if (s.started() == 0) return starting(s, now);
        long turn = Math.max(s.prompt(), s.started());
        // Before the question: an answer typed now would go to the dialog's own menu.
        if (s.request().isPresent()) return asks(s.request().get());
        if (s.notice() > Math.max(turn, s.stop())) return Step.of(LaneState.LOOK, s.noticeText());
        if (s.question() > 0) {
            return s.userTyped() > s.question()
                    ? new Step(LaneState.WORKING, 0, "", Action.CLOSE_QUESTION)
                    : Step.of(LaneState.ASKING, s.questionText());
        }
        if (s.done() > 0) {
            boolean ended = Math.max(s.stop(), s.failure()) > s.done();
            return new Step(LaneState.WORKING, 0, "ending the phase", ended ? Action.EXIT : Action.NONE);
        }
        if (s.failure() > Math.max(turn, s.stop())) return failed(s, now);
        if (s.stop() > turn && !s.stopBusy() && now - s.stop() > QUIET.toMillis()) {
            return s.nudged() > 0 || s.watched()
                    ? Step.of(LaneState.LOOK, "stopped, with its phase neither done nor asked about")
                    : new Step(LaneState.WORKING, 0, "", Action.NUDGE);
        }
        return Step.of(LaneState.WORKING, "");
    }

    /**
     * A free session's step. The user leads it, so nothing is typed into it but {@code /exit}, once they asked for its
     * end and its turn is over.
     */
    static Step free(Signals s, boolean stopAsked, long now) {
        if (s.started() == 0) return starting(s, now);
        if (s.request().isPresent()) return asks(s.request().get());
        long over = Math.max(s.stop(), s.failure());
        boolean turn = s.prompt() > Math.max(over, s.started());
        if (s.notice() > Math.max(over, Math.max(s.prompt(), s.started()))) {
            return Step.of(LaneState.LOOK, s.noticeText());
        }
        if (turn) return Step.of(LaneState.WORKING, "");
        boolean busy = s.stopBusy() && s.stop() > s.started();
        // Typed into what the user may be writing, `/exit` would send it.
        if (stopAsked && s.watched()) return Step.of(LaneState.YOUR_TURN, "ends once you leave it (Ctrl-b then d)");
        if (stopAsked && !busy) return new Step(LaneState.WORKING, 0, "ending", Action.EXIT);
        if (s.failure() > Math.max(s.stop(), s.started())) {
            return s.failureKind().equals("rate_limit")
                    ? new Step(LaneState.WAITING_LIMIT, s.limitEnds(), "stop and start it to change account", Action.NONE)
                    : Step.of(LaneState.YOUR_TURN, "Claude stopped on an error: " + s.failureKind());
        }
        return Step.of(LaneState.YOUR_TURN, busy ? "something still runs in the background" : "");
    }

    /**
     * The same step for a phase that is a chat in Orca, which has dialogs of its own.
     *
     * @param waits  Orca shows a dialog there that no request here is about
     * @param silent Orca has not answered for a while
     */
    static Step inOrca(Step step, Signals s, boolean waits, boolean silent) {
        if (silent) return Step.of(LaneState.LOOK, "Orca does not answer; its chat may go on without it");
        if (step.action() != Action.NONE) return step;
        if (s.started() == 0 && step.state() == LaneState.LOOK) {
            return Step.of(LaneState.LOOK, "its chat has not started as this lane's. In Orca, the Command of the Claude agent "
                    + "must be lanes-claude");
        }
        return waits && step.state() == LaneState.WORKING ? Step.of(LaneState.ASKING, "answer it in Orca") : step;
    }

    private static Step starting(Signals s, long now) {
        return now - s.phaseStarted() < START.toMillis() ? Step.of(LaneState.WORKING, "starting")
                : Step.of(LaneState.LOOK, "Claude has not started. A folder new to it asks for your trust first");
    }

    private static Step asks(Request request) {
        return Step.of(request.menu() ? LaneState.ASKING : LaneState.PERMISSION, request.summary());
    }

    /**
     * When the turn last stopped. The idle notice counts only for a turn that ended with no word of its own (Esc): it
     * also comes a minute after a failure, which it must not hide.
     */
    static long stopped(long prompt, long stop, long failure, long idle) {
        return Math.max(stop, failure) > prompt ? stop : Math.max(stop, idle);
    }

    private static Step failed(Signals s, long now) {
        if (s.continued() > s.failure()) {
            return now - s.continued() < START.toMillis() ? Step.of(LaneState.WORKING, "")
                    : Step.of(LaneState.LOOK, "was told to go on, and did not");
        }
        return switch (s.failureKind()) {
            case "rate_limit" -> retry(LaneState.WAITING_LIMIT, s.limitEnds(), "", now);
            case "overloaded", "server_error" ->
                    retry(LaneState.WORKING, s.failure() + RETRY.toMillis(), "Claude's service was busy", now);
            default -> Step.of(LaneState.LOOK, "Claude stopped on an error: " + s.failureKind());
        };
    }

    private static Step retry(LaneState state, long at, String detail, long now) {
        return new Step(state, at, detail, now >= at ? Action.CONTINUE : Action.NONE);
    }
}
