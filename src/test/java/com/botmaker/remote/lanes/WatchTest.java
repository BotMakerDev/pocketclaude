// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import com.botmaker.remote.lanes.Watch.Action;
import com.botmaker.remote.lanes.Watch.Signals;
import com.botmaker.remote.lanes.Watch.Step;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WatchTest {

    private static final long QUIET = Watch.QUIET.toMillis();

    /** A session up at 10 whose first prompt came at 20; each test changes what it is about. */
    private static final class Seen {
        long started = 10;
        long prompt = 20;
        long userTyped = 20;
        long stop;
        boolean busy;
        long failure;
        String kind = "";
        long notice;
        Optional<Request> request = Optional.empty();
        long question;
        long done;
        long limitEnds;
        long nudged;
        long continued;
        boolean watched;

        Signals signals() {
            return new Signals(1, started, prompt, userTyped, stop, busy, failure, kind, notice, "may it?", request,
                    question, "Which?", done, limitEnds, nudged, continued, watched);
        }

        void is(long now, LaneState state, Action action) {
            Step step = Watch.step(signals(), now);
            assertEquals(state, step.state());
            assertEquals(action, step.action());
        }

        void freeIs(boolean stopAsked, LaneState state, Action action) {
            Step step = Watch.free(signals(), stopAsked, 100);
            assertEquals(state, step.state());
            assertEquals(action, step.action());
        }
    }

    private final Seen seen = new Seen();

    @Test
    void aSessionThatNeverStartsNeedsALook() {
        seen.started = 0;
        seen.is(30, LaneState.WORKING, Action.NONE);
        seen.is(2 + Watch.START.toMillis(), LaneState.LOOK, Action.NONE);
        assertEquals(LaneState.LOOK, Watch.free(seen.signals(), false, 2 + Watch.START.toMillis()).state());
    }

    @Test
    void aQuestionStaysOpenUntilTheUserTypes() {
        seen.question = 30;
        seen.stop = 40;
        seen.is(50 + QUIET, LaneState.ASKING, Action.NONE);
        seen.prompt = 45;   // a prompt of Claude Code's own
        seen.is(50, LaneState.ASKING, Action.NONE);
        seen.userTyped = 50;
        seen.is(60, LaneState.WORKING, Action.CLOSE_QUESTION);
    }

    @Test
    void aDialogOfTheTerminalEndsWithTheTurn() {
        seen.notice = 30;
        seen.is(40, LaneState.LOOK, Action.NONE);
        seen.stop = 50;
        seen.is(60, LaneState.WORKING, Action.NONE);
    }

    @Test
    void aRequestIsShownForAsLongAsItIsOpen() {
        seen.request = Optional.of(new Request(1, "Bash", "git clean -fd", "", List.of(), false, 30));
        seen.stop = 50;   // a subagent asks, after the turn that started it
        seen.is(60, LaneState.PERMISSION, Action.NONE);
        seen.freeIs(true, LaneState.PERMISSION, Action.NONE);
        seen.request = Optional.of(new Request(1, Request.MENU_TOOL, "",
                "", List.of(new Request.Menu("Which?", List.of(), false)), false, 30));
        seen.freeIs(false, LaneState.ASKING, Action.NONE);
    }

    @Test
    void aLimitIsWaitedForThenGoesOn() {
        seen.failure = 30;
        seen.kind = "rate_limit";
        seen.limitEnds = 100;
        seen.is(99, LaneState.WAITING_LIMIT, Action.NONE);
        seen.is(100, LaneState.WAITING_LIMIT, Action.CONTINUE);
        seen.continued = 100;
        seen.is(101, LaneState.WORKING, Action.NONE);
        seen.is(100 + Watch.START.toMillis(), LaneState.LOOK, Action.NONE);
        seen.continued = 0;
        seen.kind = "authentication_failed";
        seen.is(100, LaneState.LOOK, Action.NONE);
    }

    @Test
    void theIdleNoticeEndsOnlyATurnThatEndedSilently() {
        assertEquals(80, Watch.stopped(20, 10, 0, 80));    // Esc
        assertEquals(10, Watch.stopped(20, 10, 30, 90));   // a failure, which stays the last word
        assertEquals(40, Watch.stopped(20, 40, 0, 100));
    }

    @Test
    void aDialogComesBeforeAQuestion() {
        seen.question = 30;
        seen.notice = 40;
        seen.is(50, LaneState.LOOK, Action.NONE);
    }

    @Test
    void aStoppedLaneIsToldOnceThenShown() {
        seen.stop = 30;
        seen.is(31 + QUIET, LaneState.WORKING, Action.NUDGE);
        seen.busy = true;
        seen.is(31 + QUIET, LaneState.WORKING, Action.NONE);
        seen.busy = false;
        seen.watched = true;
        seen.is(31 + QUIET, LaneState.LOOK, Action.NONE);
        seen.watched = false;
        seen.nudged = 32;
        seen.is(31 + QUIET, LaneState.LOOK, Action.NONE);
    }

    @Test
    void aChatInOrcaShowsWhatOnlyOrcaKnows() {
        Signals now = seen.signals();
        Step works = Watch.step(now, 40);
        assertEquals(works, Watch.inOrca(works, now, false, false));
        assertEquals(LaneState.ASKING, Watch.inOrca(works, now, true, false).state());
        assertEquals(LaneState.LOOK, Watch.inOrca(works, now, true, true).state());

        seen.done = 30;
        seen.stop = 41;
        Step ends = Watch.step(seen.signals(), 42);
        assertEquals(Action.EXIT, Watch.inOrca(ends, seen.signals(), true, false).action());

        Seen never = new Seen();
        never.started = 0;
        Step late = Watch.step(never.signals(), 2 + Watch.START.toMillis());
        assertTrue(Watch.inOrca(late, never.signals(), false, false).detail().contains("lanes-claude"));
    }

    @Test
    void aDonePhaseIsClosedOnceItsTurnEnds() {
        seen.done = 30;
        seen.is(40, LaneState.WORKING, Action.NONE);
        seen.stop = 41;
        seen.is(42, LaneState.WORKING, Action.EXIT);
    }

    @Test
    void aFreeSessionIsOnlyClosedBetweenTurns() {
        seen.freeIs(true, LaneState.WORKING, Action.NONE);
        seen.stop = 30;
        seen.freeIs(false, LaneState.YOUR_TURN, Action.NONE);
        seen.freeIs(true, LaneState.WORKING, Action.EXIT);
        seen.watched = true;   // a draft may be in its prompt
        seen.freeIs(true, LaneState.YOUR_TURN, Action.NONE);
        seen.watched = false;
        seen.busy = true;
        seen.freeIs(true, LaneState.YOUR_TURN, Action.NONE);
    }

    @Test
    void aFreeSessionResumedMidTurnIsTheUsers() {
        seen.started = 30;   // its last prompt, at 20, never got its Stop
        seen.freeIs(false, LaneState.YOUR_TURN, Action.NONE);
    }

    @Test
    void aFreeSessionAtItsLimitIsLeftToTheUser() {
        seen.failure = 30;
        seen.kind = "rate_limit";
        seen.freeIs(false, LaneState.WAITING_LIMIT, Action.NONE);
        seen.freeIs(true, LaneState.WORKING, Action.EXIT);
    }
}
