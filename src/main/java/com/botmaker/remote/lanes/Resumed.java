// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

/**
 * The conversation a free session goes on with, that was begun elsewhere.
 *
 * @param log  where Claude Code keeps it
 * @param copy whether it goes on as a conversation of its own, and the first stays as it is
 */
record Resumed(String id, String title, String log, boolean copy) {
}
