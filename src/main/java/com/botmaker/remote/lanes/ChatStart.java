// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

/**
 * That another program, such as Orca, started a conversation on an account the lanes chose.
 *
 * @param session Claude's id of the conversation
 * @param at      in epoch milliseconds
 */
public record ChatStart(String session, String slot, long at) {
}
