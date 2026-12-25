// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

/**
 * The chat in Orca that builds a lane's phase, from just before it is started until the phase is done.
 *
 * @param command      the Orca command that started it: the settings may name another by now
 * @param id           Orca's id of it; empty until Orca has said it
 * @param conversation Claude's id of it; empty until its Claude has asked for an account
 * @param asked        when Orca was asked for it, in epoch milliseconds
 */
public record OrcaChat(String command, String id, String conversation, long asked) {

    OrcaChat withId(String given) {
        return new OrcaChat(command, given, conversation, asked);
    }

    OrcaChat withConversation(String given) {
        return new OrcaChat(command, id, given, asked);
    }
}
