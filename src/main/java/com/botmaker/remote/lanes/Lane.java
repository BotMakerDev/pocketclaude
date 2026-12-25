// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A queue of phases of one plan, built one after the other in one folder; or, with no plan, one free session the user
 * talks to. It is not an account: each phase takes the account that has room when it starts.
 *
 * @param plan     the plan's file; empty for a free session
 * @param dir      the folder its sessions work in
 * @param phases   the ids of its phases, in order
 * @param done     those that are finished
 * @param modules  what it may change; empty for the whole folder
 * @param accounts the slots it may use; empty for all
 * @param check    a command that must succeed before a phase counts as done; empty for none
 */
public record Lane(int number, String plan, String dir, List<String> phases, List<String> done, List<String> modules,
                   List<String> accounts, String check) {

    boolean free() {
        return plan.isEmpty();
    }

    String label() {
        return (free() ? "Session " : "Lane ") + number;
    }

    Optional<String> next() {
        return left().stream().findFirst();
    }

    List<String> left() {
        return phases.stream().filter(p -> !done.contains(p)).toList();
    }

    Lane withDone(String phase) {
        List<String> all = new ArrayList<>(done);
        if (!all.contains(phase)) all.add(phase);
        return new Lane(number, plan, dir, phases, List.copyOf(all), modules, accounts, check);
    }

    /** Whether the lanes of one plan can all end: no phase waits for one that itself waits for it. */
    static boolean canEnd(List<Lane> lanes, List<Phase> plan) {
        List<List<String>> queues = new ArrayList<>();
        for (Lane lane : lanes) queues.add(new ArrayList<>(lane.left()));
        boolean moved = true;
        while (moved) {
            moved = false;
            for (List<String> queue : queues) {
                if (queue.isEmpty()) continue;
                boolean waits = plan.stream().filter(p -> p.id().equals(queue.getFirst()))
                        .flatMap(p -> p.after().stream()).anyMatch(n -> queues.stream().anyMatch(q -> q.contains(n)));
                if (waits) continue;
                queue.removeFirst();
                moved = true;
            }
        }
        return queues.stream().allMatch(List::isEmpty);
    }

    /** Its own note, not the branch's: two lanes may share a folder and a branch. */
    Path note() {
        return note(dir, number);
    }

    static Path note(String dir, int number) {
        return Path.of(dir, ".handoff", "lane-" + number + ".md");
    }
}
