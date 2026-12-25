// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import java.util.Map;

/**
 * The user's choices, from {@code ~/.config/botmaker/lanes.json}; a value left out keeps its default.
 *
 * @param maxLanes       how many lanes run at once
 * @param fiveHour       percent of an account's five hours past which no phase starts on it
 * @param sevenDay       the same for its seven days
 * @param useActiveLogin whether lanes may use the account that is the default login. A later {@code cswap switch}
 *                       takes that login from under them, so it is off, which also leaves the user an account
 * @param accounts       {@code fiveHour} for one slot, in place of the one above
 * @param reviewer       the model that looks at a flagged command before the user is asked; empty for none
 * @param orca           Orca's command, for a plan's phases to be chats in Orca; empty for terminals of the lanes' own
 */
public record Settings(Integer maxLanes, Integer fiveHour, Integer sevenDay, Boolean useActiveLogin,
                       Map<String, Integer> accounts, String reviewer, String orca) {

    public Settings {
        if (maxLanes == null) maxLanes = 3;
        if (fiveHour == null) fiveHour = 80;
        if (sevenDay == null) sevenDay = 90;
        if (useActiveLogin == null) useActiveLogin = false;
        accounts = accounts == null ? Map.of() : Map.copyOf(accounts);
        if (reviewer == null) reviewer = "sonnet";
        if (orca == null) orca = "";
    }

    static final Settings DEFAULTS = new Settings(null, null, null, null, null, null, null);

    int fiveHourOf(String slot) {
        return accounts.getOrDefault(slot, fiveHour);
    }
}
