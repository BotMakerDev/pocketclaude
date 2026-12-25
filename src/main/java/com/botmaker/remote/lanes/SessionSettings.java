// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Path;

import com.botmaker.remote.lanes.LaneFiles.Signal;

/**
 * What {@code claude --settings} is given, on top of the user's own settings: hooks that leave each event as
 * a file, for the loop to read. They are plain shell, since one runs after every tool call.
 */
final class SessionSettings {

    private static final ObjectMapper JSON = new ObjectMapper();

    private SessionSettings() {
    }

    static String json(LaneFiles files, Lane of) {
        int lane = of.number();
        ObjectNode root = JSON.createObjectNode();
        ObjectNode hooks = root.putObject("hooks");
        hook(hooks, "SessionStart", "startup|resume", keep(files.path(lane, Signal.STARTED)));
        hook(hooks, "UserPromptSubmit", "", keep(files.path(lane, Signal.PROMPT)));
        hook(hooks, "Stop", "", keep(files.path(lane, Signal.STOP)));
        hook(hooks, "StopFailure", "", keep(files.path(lane, Signal.FAILURE)));
        hook(hooks, "Notification", "permission_prompt|elicitation_dialog", keep(files.path(lane, Signal.NOTICE)));
        // Esc ends a turn with no Stop: a minute later this is what says so.
        hook(hooks, "Notification", "idle_prompt", keep(files.path(lane, Signal.IDLE)));
        if (of.free()) hook(hooks, "PreToolUse", "AskUserQuestion", keep(files.path(lane, Signal.NOTICE)));
        hook(hooks, "PostToolUse", "", "rm -f " + quoted(files.path(lane, Signal.NOTICE)));
        hook(hooks, "PreCompact", "", "echo >> " + quoted(files.path(lane, Signal.COMPACTIONS)));
        if (of.free()) return root.toString();
        ObjectNode permissions = root.putObject("permissions");
        permissions.putArray("allow").add("Bash(lanes ask:*)").add("Bash(lanes done:*)");
        // Its dialog waits in the terminal, where nobody looks: a question goes through `lanes ask`.
        permissions.putArray("deny").add("AskUserQuestion");
        return root.toString();
    }

    private static void hook(ObjectNode hooks, String event, String matcher, String command) {
        ArrayNode groups = hooks.withArray(event);
        ObjectNode group = groups.addObject();
        if (!matcher.isEmpty()) group.put("matcher", matcher);
        group.putArray("hooks").addObject().put("type", "command").put("command", command);
    }

    /** Keeps the hook's input, whole: moved into place, so the loop never reads half of it. */
    private static String keep(Path file) {
        String fresh = quoted(Path.of(file + ".new"));
        return "cat > " + fresh + " && mv -f " + fresh + " " + quoted(file);
    }

    private static String quoted(Path file) {
        return "'" + file.toString().replace("'", "'\\''") + "'";
    }
}
