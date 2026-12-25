// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

/** What a lane is doing, in the words {@code lanes} shows. */
public enum LaneState {
    READY("not started", false),
    WORKING("working", false),
    YOUR_TURN("your turn", false),
    ASKING("asks you", true),
    PERMISSION("waits for you in its terminal", true),
    LOOK("needs a look", true),
    WAITING_ACCOUNT("waits for its turn", false),
    WAITING_LIMIT("waits for its limit to reset", false),
    WAITING_PHASE("waits for another lane", false),
    STOPPED("stopped", false),
    INTERRUPTED("interrupted", true),
    FINISHED("finished", false);

    private final String displayName;
    private final boolean needsUser;

    LaneState(String displayName, boolean needsUser) {
        this.displayName = displayName;
        this.needsUser = needsUser;
    }

    public String displayName() {
        return displayName;
    }

    public boolean needsUser() {
        return needsUser;
    }

    /** Whether the lane's loop has ended, and so whether no tmux session is expected. */
    boolean over() {
        return this == READY || this == STOPPED || this == INTERRUPTED || this == FINISHED;
    }
}
