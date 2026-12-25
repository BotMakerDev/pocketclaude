// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What runs on each account already, which its usage does not show yet. */
final class Busy {

    private Busy() {
    }

    /** How many lanes but {@code lane}, and just started conversations but {@code session}, are on each slot. */
    static Map<String, Integer> bySlot(LaneFiles files, int lane, String session, long now) throws IOException {
        Map<String, Integer> busy = new HashMap<>();
        for (Lane other : files.lanes()) {
            if (holdsAccount(files, lane, other)) busy.merge(files.run(other.number()).account(), 1, Integer::sum);
        }
        List<String> phases = new ArrayList<>();
        for (Lane each : files.lanes()) {
            if (each.number() == lane || holdsAccount(files, lane, each)) {
                files.chat(each.number()).map(OrcaChat::conversation).ifPresent(phases::add);
            }
        }
        // A conversation stays open for days and mostly waits for its user, so only a new one counts.
        for (ChatStart chat : files.chats()) {
            if (chat.at() > now - Accounts.ASK_AGAIN.toMillis() && !chat.session().equals(session)
                    && !phases.contains(chat.session())) {   // a lane's, counted above
                busy.merge(chat.slot(), 1, Integer::sum);
            }
        }
        return busy;
    }

    /** Whether {@code other} is a lane that runs, and not {@code lane} itself. */
    static boolean holdsAccount(LaneFiles files, int lane, Lane other) throws IOException {
        Run run = files.run(other.number());
        return other.number() != lane && !run.state().over() && !run.account().isEmpty()
                && LaneTmux.alive(other.number());
    }
}
