// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import com.botmaker.remote.PrivateFile;
import com.botmaker.remote.lanes.LaneFiles.Signal;

/**
 * What {@code claude --settings} is given, on top of the user's own settings: hooks that leave each event as
 * a file, for the loop to read. They are plain shell, since one runs after every tool call, but for the one that waits
 * for the user's yes ({@link PermissionHook}).
 */
final class SessionSettings {

    private static final ObjectMapper JSON = new ObjectMapper();
    /** In seconds. A request that waits longer is answered in the terminal only. */
    private static final int A_DAY = 86_400;

    private SessionSettings() {
    }

    static String json(LaneFiles files, Lane of) {
        ObjectNode root = JSON.createObjectNode();
        hooks(root, files, of.number());
        ObjectNode permissions = root.putObject("permissions");
        // The yes is the user's: no session gives it, to itself or to another.
        ArrayNode denied = permissions.putArray("deny").add("Bash(lanes answer:*)");
        if (of.free()) return root.toString();
        permissions.putArray("allow").add("Bash(lanes ask:*)").add("Bash(lanes done:*)");
        // A question of a lane may wait for days, longer than a hook does: it goes through `lanes ask`.
        denied.add("AskUserQuestion");
        return root.toString();
    }

    /**
     * Writes the same hooks as a plugin, for a Claude that Orca starts: it gives {@code --settings} of its own, and only the
     * last one counts.
     */
    static void writePlugin(LaneFiles files, Lane lane) throws IOException {
        ObjectNode root = JSON.createObjectNode();
        hooks(root, files, lane.number());
        Path plugin = files.plugin(lane.number());
        PrivateFile.write(plugin.resolve("hooks").resolve("hooks.json"), root.toString());
        PrivateFile.write(plugin.resolve(".claude-plugin").resolve("plugin.json"), JSON.createObjectNode()
                .put("name", "lane").put("version", "1.0.0").put("description", "Tells `lanes` how the chat goes")
                .toString());
    }

    private static void hooks(ObjectNode root, LaneFiles files, int lane) {
        ObjectNode hooks = root.putObject("hooks");
        hook(hooks, "SessionStart", "startup|resume|fork", keep(files.path(lane, Signal.STARTED)));
        hook(hooks, "UserPromptSubmit", "", keep(files.path(lane, Signal.PROMPT)));
        hook(hooks, "Stop", "", keep(files.path(lane, Signal.STOP)));
        hook(hooks, "StopFailure", "", keep(files.path(lane, Signal.FAILURE)));
        hook(hooks, "Notification", "permission_prompt|elicitation_dialog", keep(files.path(lane, Signal.NOTICE)));
        // Esc ends a turn with no Stop: a minute later this is what says so.
        hook(hooks, "Notification", "idle_prompt", keep(files.path(lane, Signal.IDLE)));
        for (String event : List.of("PostToolUse", "PostToolUseFailure", "SubagentStop")) hook(hooks, event, "", ran(files, lane));
        hook(hooks, "PreCompact", "", "echo >> " + quoted(files.path(lane, Signal.COMPACTIONS)));
        hook(hooks, "PermissionRequest", "", ": > " + quoted(files.path(lane, Signal.ASKING)) + "; "
                + quoted(Path.of(Lanes.self())) + " permission " + lane)
                .put("timeout", A_DAY);
    }

    /** Keeps which tool call or subagent has ended, only while a request is open: its dialog may have been answered in the terminal. */
    private static String ran(LaneFiles files, int lane) {
        String dir = quoted(files.dir(lane));
        String ran = dir + "/ran-$$";
        return "rm -f " + quoted(files.path(lane, Signal.NOTICE)) + "; for r in " + dir + "/request-*.json; do "
                + "[ ! -e \"$r\" ] || { cat > " + ran + ".new && mv -f " + ran + ".new " + ran + ".json; }; break; done";
    }

    private static ObjectNode hook(ObjectNode hooks, String event, String matcher, String command) {
        ArrayNode groups = hooks.withArray(event);
        ObjectNode group = groups.addObject();
        if (!matcher.isEmpty()) group.put("matcher", matcher);
        return group.putArray("hooks").addObject().put("type", "command").put("command", command);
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
