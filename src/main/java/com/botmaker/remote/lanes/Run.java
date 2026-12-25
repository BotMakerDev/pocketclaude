// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

/**
 * What a lane's loop last wrote of itself.
 *
 * @param phase   the phase it is on; empty for none
 * @param account the slot its session runs on; empty for none
 * @param since   when the phase started, in epoch milliseconds
 * @param until   when it goes on by itself, in epoch milliseconds; 0 when that is not a matter of time
 * @param detail  one line for the user; may be empty
 */
public record Run(LaneState state, String phase, String account, long since, long until, String detail) {

    static final Run NONE = new Run(LaneState.READY, "", "", 0, 0, "");

    Run as(LaneState next, long nextUntil, String nextDetail) {
        return new Run(next, phase, account, since, nextUntil, nextDetail);
    }
}
