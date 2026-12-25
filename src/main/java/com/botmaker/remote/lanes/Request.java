// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What Claude waits for the user to allow or answer, while its own dialog shows in the terminal. {@link PermissionHook}
 * keeps it as a file for as long as it is open.
 *
 * @param process   the hook that waits for the reply; without it, nobody would read one
 * @param text      what would be done, whole
 * @param why       why it needs a yes; empty when not known
 * @param menus     the questions of a menu; empty for a permission
 * @param reviewing the reviewer looks at it, and may allow it without the user
 */
record Request(long process, String tool, String text, String why, List<Menu> menus, boolean reviewing, long asked) {

    static final String MENU_TOOL = "AskUserQuestion";
    private static final String PLAN_TOOL = "ExitPlanMode";
    private static final int SUMMARY = 100;
    private static final ObjectMapper JSON = new ObjectMapper();

    /** @param several whether more than one option may be taken */
    record Menu(String question, List<String> options, boolean several) {

        /** The option a number stands for, or the words themselves; {@code 1,3} takes two where that is allowed. */
        String answer(String typed) {
            Question one = new Question(question, options, 0);
            if (!several || !typed.strip().matches("\\d{1,2}(\\s*,\\s*\\d{1,2})+")) return one.answer(typed);
            return String.join(", ", List.of(typed.strip().split("\\s*,\\s*")).stream().map(one::answer).toList());
        }
    }

    /** @param answers one for each menu; {@code message} is what a refusal tells Claude */
    record Reply(boolean allow, String message, List<String> answers) {
        static final Reply ALLOW = new Reply(true, "", List.of());
    }

    Request {
        menus = menus == null ? List.of() : List.copyOf(menus);
    }

    static Request of(JsonNode asked, String why, boolean reviewing, long process, long now) {
        String tool = asked.path("tool_name").asText("");
        JsonNode input = asked.path("tool_input");
        List<Menu> menus = new ArrayList<>();
        if (tool.equals(MENU_TOOL)) {
            for (JsonNode question : input.path("questions")) {
                List<String> options = new ArrayList<>();
                for (JsonNode option : question.path("options")) options.add(shown(option.path("label").asText()));
                menus.add(new Menu(shown(question.path("question").asText()), options,
                        question.path("multiSelect").asBoolean()));
            }
        }
        return new Request(process, tool, shown(text(tool, input)), why, menus, reviewing, now);
    }

    private static String text(String tool, JsonNode input) {
        return switch (tool) {
            case "Bash" -> input.path("command").asText()
                    + (input.path("dangerouslyDisableSandbox").asBoolean() ? "\n(outside the sandbox)" : "");
            case MENU_TOOL -> "";
            case PLAN_TOOL -> "go on with this plan:\n" + input.path("plan").asText();
            default -> tool + fields(input);
        };
    }

    /** All of them: an edit's file alone would not say what is written there. */
    private static String fields(JsonNode input) {
        StringBuilder text = new StringBuilder();
        input.properties().forEach(field -> text.append(text.isEmpty() ? " " : "\n").append(field.getKey()).append(": ")
                .append(field.getValue().isValueNode() ? field.getValue().asText() : field.getValue().toString()));
        return text.toString();
    }

    /** Without the control characters, which could make a terminal show something else than what would run. */
    private static String shown(String text) {
        return text.replaceAll("[\\p{Cntrl}\\p{Cf}&&[^\\n\\t]]", "\uFFFD");
    }

    Request reviewed(String verdict) {
        return new Request(process, tool, text, verdict.isEmpty() ? why : why + " (reviewer: " + shown(verdict) + ")",
                menus, false, asked);
    }

    boolean menu() {
        return !menus.isEmpty();
    }

    /** One line of it. */
    String summary() {
        String line = (menu() ? menus.getFirst().question() : text).strip().replace('\n', ' ');
        return line.length() > SUMMARY ? line.substring(0, SUMMARY) + "…" : line;
    }

    /**
     * What the user's words mean here.
     *
     * @throws IllegalArgumentException when they do not say, which must never count as a yes
     */
    Reply reply(List<String> words) {
        if (menu()) {
            List<String> given = menus.size() == 1 ? List.of(String.join(" ", words)) : words;
            if (given.size() != menus.size()) {
                throw new IllegalArgumentException("it asks " + menus.size() + " questions: give one quoted answer each");
            }
            List<String> answers = new ArrayList<>();
            for (int i = 0; i < given.size(); i++) {
                if (given.get(i).isBlank()) throw new IllegalArgumentException("an answer is missing");
                answers.add(menus.get(i).answer(given.get(i)));
            }
            return new Reply(true, "", answers);
        }
        String rest = String.join(" ", words.subList(1, words.size())).strip();
        return switch (words.getFirst().toLowerCase(Locale.ROOT)) {
            case "yes", "y" -> {
                if (!rest.isEmpty()) throw new IllegalArgumentException("a yes takes no other words");
                yield Reply.ALLOW;
            }
            case "no", "n" -> new Reply(false, rest, List.of());
            default -> throw new IllegalArgumentException("it waits for a permission: answer yes, or no and why");
        };
    }

    /** The hook's answer to Claude Code. */
    static String decision(JsonNode asked, Reply reply) {
        ObjectNode root = JSON.createObjectNode();
        ObjectNode decision = root.putObject("hookSpecificOutput").put("hookEventName", "PermissionRequest")
                .putObject("decision");
        if (!reply.allow()) {
            decision.put("behavior", "deny").put("message", "The user said no"
                    + (reply.message().isEmpty() ? ". Do not try another way to do the same." : ": " + reply.message()));
            return root.toString();
        }
        decision.put("behavior", "allow");
        String tool = asked.path("tool_name").asText();
        if (tool.equals(PLAN_TOOL)) decision.set("updatedInput", asked.path("tool_input"));
        if (tool.equals(MENU_TOOL)) {
            ObjectNode input = asked.path("tool_input").deepCopy();
            ObjectNode answers = input.putObject("answers");
            int i = 0;
            for (JsonNode question : input.path("questions")) {
                answers.put(question.path("question").asText(), reply.answers().get(i++));
            }
            decision.set("updatedInput", input);
        }
        return root.toString();
    }

    /**
     * Whether {@code ran}, a tool call or a subagent that has ended, is the one {@code asked} was about: the terminal
     * answered it.
     */
    static boolean same(JsonNode asked, JsonNode ran) {
        // Another agent may run the same command.
        if (!asked.path("agent_id").asText("").equals(ran.path("agent_id").asText(""))) return false;
        if (ran.path("hook_event_name").asText().equals("SubagentStop")) return asked.hasNonNull("agent_id");
        if (!asked.path("tool_name").equals(ran.path("tool_name"))) return false;
        JsonNode before = asked.path("tool_input");
        JsonNode after = ran.path("tool_input");
        // Its answers were added to it.
        if (asked.path("tool_name").asText().equals(MENU_TOOL)) return before.path("questions").equals(after.path("questions"));
        return before.equals(after);
    }
}
