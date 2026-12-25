// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PhaseTest {

    @Test
    void readsHeadingsAndTheirMarks() {
        List<Phase> phases = Phase.parse("""
                # A plan
                ## Phase 1 — The reader
                ### Task 2: The writer (after 1)
                ## Phase 7a — Which colour (ask) (after 2, 6)
                ## Phases to come
                """);
        assertEquals(List.of(new Phase("1", "The reader", false, List.of()),
                new Phase("2", "The writer", false, List.of("1")),
                new Phase("7a", "Which colour", true, List.of("2", "6"))), phases);
    }

    @Test
    void aHeadingInACodeBlockIsNoPhase() {
        assertEquals(List.of(), Phase.parse("```\n## Phase 9 — an example\n```\n"));
    }

    @Test
    void lanesThatWaitForEachOtherCannotEnd() {
        List<Phase> plan = Phase.parse("## Phase 1 (after 3)\n## Phase 2\n## Phase 3 (after 2)\n");
        Lane three = new Lane(1, "p", "/", List.of("3"), List.of(), List.of(), List.of(), "");
        Lane good = new Lane(2, "p", "/", List.of("2", "1"), List.of(), List.of(), List.of(), "");
        Lane bad = new Lane(2, "p", "/", List.of("1", "2"), List.of(), List.of(), List.of(), "");
        assertEquals(true, Lane.canEnd(List.of(three, good), plan));
        assertEquals(false, Lane.canEnd(List.of(three, bad), plan));
    }

    @Test
    void aRangeOfPhasesToComeAfter() {
        assertEquals(List.of("1", "2", "3"), Phase.parse("## Phase 4 — x (after 1-3)").getFirst().after());
    }

    @Test
    void readsAListOfPhases() {
        assertEquals(List.of("1", "3", "4", "5", "7a"), Phase.ids("1, 3-5,7a"));
    }
}
