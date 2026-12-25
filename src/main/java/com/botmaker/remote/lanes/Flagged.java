// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A command the user's {@code guard} hook wants a yes for, as it notes it in the file {@code HARNESS_ASKED} names.
 *
 * @param userOnly it cannot be taken back, or reaches beyond this machine: no reviewer may allow it
 */
record Flagged(String command, String why, @JsonProperty("final") boolean userOnly) {

    /**
     * One git command and nothing beside it, on the folder it runs in: what git says of that folder then covers all that a
     * yes would let run.
     */
    private static final Pattern ALONE = Pattern.compile(
            "(rtk (proxy )?)?git (reset|clean|checkout|switch|restore|stash|branch) [^;&|<>$`()\\\\\\n\\r]*");

    /** Whether the reviewer may look at it, and so allow it. */
    boolean reviewable() {
        return !userOnly && ALONE.matcher(command.strip()).matches();
    }

    /** What was noted about a command; the strictest, when it was noted more than once. */
    static Optional<Flagged> about(String command, List<Flagged> noted) {
        String wanted = plain(command);
        List<Flagged> same = noted.stream().filter(f -> f.command() != null && plain(f.command()).equals(wanted)).toList();
        return same.stream().filter(Flagged::userOnly).findFirst().or(() -> same.stream().findFirst());
    }

    /** Another hook may have put {@code rtk} before a command since: Claude asks about what that one made of it. */
    private static String plain(String command) {
        return command.replaceAll("\\brtk (proxy )?", "").strip();
    }
}
