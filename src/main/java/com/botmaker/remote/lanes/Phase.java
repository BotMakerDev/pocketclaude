// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One phase of a plan, read off its heading: {@code ## Phase 12 — title (ask) (after 2, 6)}.
 *
 * @param id    the number in the heading, as written ({@code 7a} is one)
 * @param title the rest of the heading, without its marks
 * @param ask   the phase needs a decision of the user
 * @param after the phases that must be done first
 */
public record Phase(String id, String title, boolean ask, List<String> after) {

    private static final Pattern HEADING =
            Pattern.compile("^#{2,4}\\s+(?:Phase|Task)\\s+(\\d+[a-z]?)\\b\\s*[—–:.-]*\\s*(.*)$");
    private static final Pattern AFTER = Pattern.compile("\\(after ([^)]*)\\)");
    private static final Pattern RANGE = Pattern.compile("(\\d+)-(\\d+)");

    static List<Phase> read(Path plan) throws IOException {
        return parse(Files.readString(plan));
    }

    static List<Phase> parse(String plan) {
        List<Phase> phases = new ArrayList<>();
        boolean code = false;
        for (String line : plan.lines().toList()) {
            if (line.stripLeading().startsWith("```")) code = !code;
            Matcher heading = HEADING.matcher(line);
            if (code || !heading.matches()) continue;
            String rest = heading.group(2);
            Matcher after = AFTER.matcher(rest);
            List<String> needed = after.find() ? ids(after.group(1)) : List.of();
            boolean ask = rest.contains("(ask)");
            String title = AFTER.matcher(rest).replaceAll("").replace("(ask)", "").strip();
            phases.add(new Phase(heading.group(1), title, ask, needed));
        }
        return List.copyOf(phases);
    }

    /** {@code 1,3-5} as 1, 3, 4, 5. */
    static List<String> ids(String text) {
        List<String> ids = new ArrayList<>();
        for (String part : split(text)) {
            Matcher range = RANGE.matcher(part);
            if (!range.matches()) {
                ids.add(part);
                continue;
            }
            int last = Integer.parseInt(range.group(2));
            for (int i = Integer.parseInt(range.group(1)); i <= last; i++) ids.add(String.valueOf(i));
        }
        return List.copyOf(ids);
    }

    static List<String> split(String text) {
        return Pattern.compile(",").splitAsStream(text).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }
}
