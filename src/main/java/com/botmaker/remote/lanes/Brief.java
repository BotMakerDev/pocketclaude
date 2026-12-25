// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import java.nio.file.Path;
import java.util.Optional;

/** What a session is told as it starts: its phase, what it may do, and how it asks and ends. */
final class Brief {

    /** Typed when a session stopped with neither a question nor the end of its phase. */
    static final String NUDGE = "This lane has stopped, but its phase is not marked as done and no question is open. "
            + "If you need the user's decision, ask it with `lanes ask`. If the phase is finished, write the note and "
            + "run `lanes done`. Otherwise go on.";

    /** The same for a chat in Orca, which asks with Claude's own question menu. */
    static final String NUDGE_IN_ORCA = "This lane has stopped, but its phase is not marked as done and no question is "
            + "open. If you need the user's decision, ask it with the AskUserQuestion tool. If the phase is finished, write "
            + "the note and run `lanes done`. Otherwise go on.";

    /** Typed when the limit has reset, or a busy service is worth another try. */
    static final String CONTINUE = "Go on with the phase where you stopped.";

    private Brief() {
    }

    /** Whether the {@code lanes} program wrote this prompt, and not the user. */
    static boolean typed(String prompt) {
        return prompt.startsWith(NUDGE) || prompt.startsWith(NUDGE_IN_ORCA) || prompt.startsWith(CONTINUE)
                || prompt.matches("(?s)You are lane \\d+ of a plan\\. The `lanes` program started you.*");
    }

    /** @param again the phase was started before and did not end */
    static String of(Lane lane, Phase phase, boolean again) {
        return of(lane, phase, again, false);
    }

    /** The same for a chat in Orca: its questions are Claude's own, which the user answers there. */
    static String inOrca(Lane lane, Phase phase, boolean again) {
        return of(lane, phase, again, true);
    }

    private static String of(Lane lane, Phase phase, boolean again, boolean inOrca) {
        int n = lane.number();
        StringBuilder brief = new StringBuilder();
        brief.append("You are lane ").append(n).append(" of a plan. The `lanes` program started you and will close "
                + "this session when the phase is done. Nobody watches this screen, so work on your own.\n\n");
        brief.append("Plan: ").append(lane.plan()).append('\n');
        brief.append("Your phase, and only this one: ").append(phase.id()).append(" — ").append(phase.title())
                .append("\n\n");
        brief.append("Read first: what the plan says before its phases, then your phase, then `").append(lane.note())
                .append("` if it exists. That file is this lane's handoff note; use it in place of the branch's.\n");
        if (again) {
            brief.append("This phase was started before and stopped halfway. Look at `git status` and `git log` first, "
                    + "and keep what is good of the work already there.\n");
        }
        if (phase.ask()) {
            brief.append("The plan marks this phase (ask): it needs a decision of the user. Prepare it, then ask.\n");
        }
        brief.append('\n');
        if (!lane.modules().isEmpty()) {
            brief.append("Change only: ").append(String.join(", ", lane.modules())).append(".\n");
        }
        brief.append("Other lanes may work in this folder at the same time. Stage files by name, never all of them, and "
                + "never stash, reset or restore what is not yours.\n");
        brief.append("The user has allowed you to commit, branch, merge and push without asking. Ask before a force "
                + "push, rewriting history, a release, deleting anything outside the project, anything that costs "
                + "money, and anything that needs a secret.\n\n");
        if (inOrca) {
            brief.append("To ask the user: use the AskUserQuestion tool, your recommendation first. The answer may take "
                    + "hours. Never decide such a question yourself, however long it takes.\n\n");
        } else brief.append("To ask the user: run `lanes ask ").append(n).append(" \"<question>\" --option \"<answer>\" "
                + "--option \"<answer>\"`, your recommendation first, then end your turn. The answer comes as your next "
                + "message. Never decide such a question yourself, however long it takes.\n\n");
        brief.append("To finish: test what you changed, commit, and write `").append(lane.note())
                .append("` for a reader who knows nothing of this session: commit, what is done, what the user decided, "
                        + "what was not checked, what comes next. Git must ignore `.handoff/`; add it to "
                        + "`.git/info/exclude` if it does not. Then run `lanes done ").append(n)
                .append(" \"<one line: what works now>\"` and end your turn.");
        checkOf(lane).ifPresent(check -> brief.append(" It runs `").append(check)
                .append("` first and refuses while that fails."));
        brief.append(" Do not start the next phase.\n");
        return brief.toString();
    }

    private static Optional<String> checkOf(Lane lane) {
        return lane.check().isBlank() ? Optional.empty() : Optional.of(lane.check());
    }

    /** The name of a free session; it gets no brief. */
    static String name(Lane session) {
        return "session " + session.number() + ", " + Path.of(session.dir()).getFileName();
    }

    /** A name for the session, in the terminal's title and Claude's own lists. */
    static String name(Lane lane, Phase phase) {
        return name(lane, phase.id());
    }

    static String name(Lane lane, String phase) {
        return "lane " + lane.number() + ", " + Path.of(lane.dir()).getFileName() + " phase " + phase;
    }
}
