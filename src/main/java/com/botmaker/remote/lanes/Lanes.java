// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.botmaker.remote.Proc;
import com.botmaker.remote.lanes.LaneFiles.Signal;

/** What the user can do with the lanes, the same from the {@code lanes} command and from the page. */
final class Lanes {

    private static final Duration GIT = Duration.ofSeconds(20);

    private final LaneFiles files;
    private final Past past;

    Lanes(LaneFiles files, Past past) {
        this.files = files;
        this.past = past;
    }

    Past past() {
        return past;
    }

    LaneFiles files() {
        return files;
    }

    Lane lane(int number) throws IOException {
        return files.lane(number).orElseThrow(() -> new Refused("no lane " + number));
    }

    Lane running(int number) throws IOException {
        Lane lane = lane(number);
        if (!LaneTmux.alive(number)) throw new Refused(lane.label() + " does not run");
        return lane;
    }

    /** The lane's state, unless its terminal is gone: a killed tmux or a reboot leaves the last one written. */
    Run seen(Lane lane) throws IOException {
        Run run = files.run(lane.number());
        return run.state().over() || LaneTmux.alive(lane.number()) ? run
                : run.as(LaneState.INTERRUPTED, 0, "its terminal is gone");
    }

    /** The requests the user can answer; one the reviewer looks at is not theirs yet. */
    List<Request> open(int lane) throws IOException {
        return files.requests(lane).stream().filter(r -> !r.reviewing()).toList();
    }

    /** The title its plan gives a phase; empty when the plan has moved: the number still says which. */
    static String title(Lane lane, String phase) {
        if (lane.free() || phase.isEmpty()) return "";
        try {
            return Phase.read(Path.of(lane.plan())).stream().filter(p -> p.id().equals(phase)).map(Phase::title)
                    .findFirst().orElse("");
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * Opens a session to talk to, and starts it.
     *
     * @param accounts its account's slot; empty for the freest
     */
    Lane talk(Path dir, List<String> accounts, String message) throws IOException {
        Lane session = files.locked(() -> newSession(dir.toString(), accounts));
        Files.writeString(files.dir(session.number()).resolve("message"), message);
        launch(session);
        return session;
    }

    /** With the lock held. */
    private Lane newSession(String dir, List<String> accounts) throws IOException {
        Lane made = new Lane(nextNumber(dir), "", dir, List.of(), List.of(), List.of(), accounts, "");
        files.save(made);
        return made;
    }

    /**
     * Opens a session that goes on with a conversation begun elsewhere, and starts it.
     *
     * @param copy leaves the conversation as it is and goes on with a copy of it
     */
    Lane resume(Past.Talk talk, boolean copy, List<String> accounts) throws IOException {
        if (talk.ai() != Past.Ai.CLAUDE) {
            throw new Refused("lanes leads Claude only, for now. In a terminal, in " + talk.dir() + ": codex resume "
                    + talk.id());
        }
        Lane session = files.locked(() -> {
            Lane holder = copy ? null : holders().get(talk.id());
            if (holder != null) throw new Refused(holder.label() + " has that conversation: go on with it there");
            // Two programs would each write their own end of one conversation.
            if (talk.open() && !copy) {
                throw new Refused("that conversation is open in a terminal: end it there with /exit first, or go on with a copy");
            }
            Lane made = newSession(talk.dir(), accounts);
            files.save(made.number(), new Resumed(talk.id(), talk.title(), talk.log(), copy));
            return made;
        });
        launch(session);
        return session;
    }

    /**
     * The lanes by the conversation their session has. A free session keeps its own when it ends, since started again it
     * goes on with it; a phase never does.
     */
    Map<String, Lane> holders() throws IOException {
        Map<String, Lane> holders = new HashMap<>();
        for (Lane lane : files.lanes()) {
            String talk = conversation(lane.number());
            if (!talk.isEmpty() && (lane.free() || LaneTmux.alive(lane.number()))) holders.putIfAbsent(talk, lane);
        }
        return holders;
    }

    /** The conversation of the lane's session, by Claude Code's id of it; empty when it has none yet. */
    private String conversation(int n) throws IOException {
        String prompted = files.input(n, Signal.PROMPT).path("session_id").asText("");
        if (!prompted.isEmpty()) return prompted;
        return files.resumed(n).filter(r -> !r.copy()).map(Resumed::id).orElse("");
    }

    /**
     * Makes a lane of a plan's phases; it does not start it.
     *
     * @param phases their ids in the order to build them in; empty for all
     */
    Lane add(Path plan, Path folder, List<String> phases, List<String> modules, List<String> accounts, String check)
            throws IOException {
        String planFile = plan.toRealPath().toString();
        List<Phase> all = Phase.read(plan);
        Map<String, Phase> byId = byId(all);
        List<String> chosen = phases.isEmpty() ? all.stream().map(Phase::id).toList() : phases;
        if (chosen.isEmpty()) throw new Refused("no phase: a plan's headings are `## Phase 1 — title`");
        List<String> before = new ArrayList<>();
        for (String id : chosen) {
            Phase phase = byId.get(id);
            if (phase == null) throw new Refused("the plan has no phase " + id);
            if (before.contains(id)) throw new Refused("phase " + id + " is given twice");
            for (String needed : phase.after()) {
                if (chosen.contains(needed) && !before.contains(needed)) {
                    throw new Refused("phase " + id + " comes after " + needed + ": give them in that order");
                }
            }
            before.add(id);
        }
        String dir = folder.toString();
        return files.locked(() -> {
            List<Lane> together = new ArrayList<>(ofPlan(planFile));
            for (Lane other : together) {
                for (String id : chosen) {
                    if (other.phases().contains(id)) throw new Refused("phase " + id + " is in " + other.label());
                }
            }
            Lane made = new Lane(nextNumber(dir), planFile, dir, chosen, List.of(), modules, accounts, check);
            together.add(made);
            if (!Lane.canEnd(together, all)) {
                throw new Refused("with the plan's other lanes, these phases would wait for each other for ever");
            }
            files.save(made);
            return made;
        });
    }

    /** What the user should know of a lane just made. */
    List<String> notes(Lane lane) throws IOException {
        List<String> notes = new ArrayList<>();
        Map<String, Phase> byId = byId(Phase.read(Path.of(lane.plan())));
        List<Lane> together = ofPlan(lane.plan());
        for (String id : lane.phases()) {
            for (String needed : byId.get(id).after()) {
                if (together.stream().noneMatch(l -> l.phases().contains(needed))) {
                    notes.add("Phase " + id + " comes after " + needed + ", which no lane has: it counts as done.");
                }
            }
        }
        if (lane.modules().isEmpty() && files.lanes().stream().anyMatch(
                o -> o.number() != lane.number() && !o.free() && o.dir().equals(lane.dir()))) {
            notes.add("Another lane works in that folder: --modules keeps them apart.");
        }
        return notes;
    }

    List<Lane> ofPlan(String planFile) throws IOException {
        return files.lanes().stream().filter(l -> l.plan().equals(planFile)).toList();
    }

    private static Map<String, Phase> byId(List<Phase> phases) throws Refused {
        Map<String, Phase> byId = new HashMap<>();
        for (Phase phase : phases) {
            if (byId.put(phase.id(), phase) != null) throw new Refused("the plan has two phases " + phase.id());
        }
        return byId;
    }

    /** One whose handoff note is not there yet: a lane that was removed leaves its own, about other work. */
    private int nextNumber(String dir) throws IOException {
        int number = files.lanes().stream().mapToInt(Lane::number).max().orElse(0) + 1;
        while (Files.exists(Lane.note(dir, number))) number++;
        return number;
    }

    void launch(Lane lane) throws IOException {
        int n = lane.number();
        files.locked(() -> {
            if (LaneTmux.alive(n)) throw new Refused(lane.label() + " runs already");
            if (!lane.free() && lane.next().isEmpty()) throw new Refused(lane.label() + " has no phase left");
            if (lane.free() && past.open().contains(conversation(n))) {
                throw new Refused(lane.label() + "'s conversation is open in a terminal: end it there with /exit first");
            }
            files.askStop(n, false);
            // Or a message would be typed where no Claude reads yet. A chat in Orca went on without its loop.
            if (files.chat(n).isEmpty()) files.clear(n, Signal.STARTED);
            files.save(n, new Run(LaneState.WORKING, "", "", System.currentTimeMillis(), 0, "starting"));
            LaneTmux.start(n, lane.dir(), List.of(self(), "run", String.valueOf(n)));
            return n;
        });
    }

    /** The command that runs this program again. */
    static String self() {
        String self = System.getenv("LANES_COMMAND");
        return self == null ? "lanes" : self;
    }

    /**
     * Answers the request or the question that waits.
     *
     * @param typed the answer's words; for a menu of several questions, one for each
     * @param shown when what the user read was asked. What they read may be over, and another request in its place
     * @return what was sent, for the user
     */
    synchronized String answer(Lane lane, List<String> typed, long shown) throws IOException {
        int n = lane.number();
        String words = String.join(" ", typed);
        if (words.isBlank()) throw new IllegalArgumentException("the answer is missing");
        Optional<Request> open = open(n).stream().findFirst();
        if (open.isPresent()) {
            Request request = open.get();
            mustBeShown(request.asked(), shown);
            Request.Reply reply = request.reply(typed);
            files.reply(n, request.process(), reply);
            // Sent, not done: the terminal may have answered it just before.
            return request.menu() ? "sent: " + String.join("; ", reply.answers())
                    : "sent: " + (reply.allow() ? "yes" : "no") + " to " + request.summary();
        }
        Question question = files.question(n).orElseThrow(() -> new Refused(lane.label() + " has no open question"));
        noDialog(n);
        mustBeShown(question.asked(), shown);
        String text = question.answer(words);
        type(n, text);
        return "answered: " + text;
    }

    private static void mustBeShown(long asked, long shown) throws Refused {
        if (asked != shown) throw new Refused("something you have not seen waits there: look at it first");
    }

    /** Sends the session a message, as if typed at its prompt. */
    synchronized void say(Lane lane, String text) throws IOException {
        int n = lane.number();
        if (text.isBlank()) throw new IllegalArgumentException("the message is empty");
        LaneState state = files.run(n).state();
        if (state == LaneState.WAITING_ACCOUNT || state == LaneState.WAITING_PHASE) {
            throw new Refused(lane.label() + " " + state.displayName() + ": no Claude runs there to read it");
        }
        if (files.at(n, Signal.STARTED) == 0) {
            throw new Refused("Claude has not started there yet. If it stays so, its terminal waits for you: "
                    + whereToOpen(n));
        }
        noDialog(n);
        type(n, text);
    }

    /** What is typed goes to the dialog that is open, not to the prompt. */
    private void noDialog(int n) throws IOException {
        // ASKING first: it goes only once its request is there.
        long opened = Math.max(files.at(n, Signal.ASKING), files.at(n, Signal.NOTICE));
        if (!files.requests(n).isEmpty() || opened > Math.max(files.at(n, Signal.PROMPT), files.at(n, Signal.STOP))) {
            throw new Refused("a dialog is open there, which your words would go to: answer it first, or "
                    + whereToOpen(n));
        }
    }

    /** What shows the user the session itself. */
    String whereToOpen(int n) throws IOException {
        return files.chat(n).isPresent() ? "open its chat in Orca" : "`lanes open " + n + "`";
    }

    /** A dialog that opens while the text is pasted would take the Enter for its yes. */
    private void type(int n, String text) throws IOException {
        Optional<OrcaChat> chat = files.chat(n);
        if (chat.isPresent()) {
            new Orca(chat.get().command()).send(chat.get().id(), text);
            return;
        }
        if (!LaneTmux.type(n, text, () -> noDialog(n))) {
            throw new Refused("tmux did not take the text; `lanes open " + n + "`");
        }
    }

    /** Asks for a smooth end: a lane's after its phase, a session's after its turn. */
    void stop(Lane lane) throws IOException {
        files.askStop(lane.number(), true);
    }

    void kill(Lane lane) throws IOException {
        // A chat may go on without its lane's loop.
        if (LaneTmux.alive(lane.number()) && !LaneTmux.kill(lane.number())) throw new Refused("tmux could not stop it");
        String left = endChat(lane) ? "" : "; its chat had not started yet: close it in Orca, or it works on alone";
        files.save(lane.number(), files.run(lane.number()).as(LaneState.INTERRUPTED, 0, "you stopped it" + left));
        files.log(lane.number(), "killed by the user");
    }

    void remove(Lane lane) throws IOException {
        if (LaneTmux.alive(lane.number())) throw new Refused(lane.label() + " runs: stop it first");
        // It may go on without its lane's loop.
        if (!endChat(lane)) throw new Refused("its chat had not started yet: close it in Orca, then remove " + lane.label());
        files.remove(lane.number());
    }

    /** Ends the Claude of the lane's chat. False when there is a chat whose Claude is not known, so cannot be ended. */
    private boolean endChat(Lane lane) throws IOException {
        Optional<OrcaChat> chat = files.chat(lane.number());
        if (chat.isEmpty()) return true;
        if (chat.get().conversation().isEmpty()) {
            files.clearChat(lane.number());   // or one that comes late would be the lane's
            return false;
        }
        past.end(chat.get().conversation());
        return true;
    }

    /** What git says of the lane's folder. The lanes work there meanwhile, so git takes no lock. */
    static Proc git(Lane lane, String... arguments) {
        List<String> command = new ArrayList<>(List.of("git", "--no-optional-locks", "-C", lane.dir()));
        command.addAll(List.of(arguments));
        return Proc.run(GIT, command);
    }
}
