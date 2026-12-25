// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What each window is doing, by the hooks and what the phone sent. */
class ActivityTest {

    private final Activity activity = new Activity();

    @Test
    void hooksTurnAWindowWaitingAndAnsweringTurnsItBack() {
        List<Activity.Event> heard = new ArrayList<>();
        activity.listen(heard::add);
        Tmux.Window running = window(100, "@2", 2, "node");

        assertEquals(Activity.State.RUNNING, activity.stateOf(running), "nothing heard yet");
        assertTrue(activity.hook(running, "Stop", "done").isPresent());
        assertEquals(Activity.State.WAITING, activity.stateOf(running));
        activity.answered(running);
        assertEquals(Activity.State.RUNNING, activity.stateOf(running));
        assertTrue(activity.hook(running, "SomethingNew", "").isEmpty(), "an unknown hook is ignored, not refused");
        assertEquals(List.of(2, 2), heard.stream().map(Activity.Event::window).toList());
    }

    @Test
    void aWindowWithoutClaudeIsIdleWhateverTheHooksSaid() {
        activity.hook(window(100, "@1", 1, "node"), "Notification", "permission?");
        assertEquals(Activity.State.IDLE, activity.stateOf(window(100, "@1", 1, "bash")));
    }

    @Test
    void aNewWindowAtAUsedIndexStartsClean() {
        activity.hook(window(100, "@2", 2, "node"), "Stop", "done");
        assertStartsClean(window(100, "@5", 2, "node"));
    }

    @Test
    void aNewWindowOfARestartedTmuxStartsClean() {
        activity.hook(window(100, "@0", 0, "node"), "Stop", "done");
        assertStartsClean(window(200, "@0", 0, "node"));
    }

    @Test
    void aWindowMovedToAnotherIndexKeepsItsState() {
        activity.hook(window(100, "@2", 2, "node"), "Stop", "done");
        assertEquals(Activity.State.WAITING, activity.stateOf(window(100, "@2", 3, "node")));
    }

    private void assertStartsClean(Tmux.Window window) {
        assertEquals(Activity.State.RUNNING, activity.stateOf(window));
        assertEquals(Optional.empty(), activity.of(window));
    }

    private static Tmux.Window window(long server, String id, int index, String command) {
        return new Tmux.Window(new Tmux.WindowId(server, id), index, "x", command, false, "");
    }
}
