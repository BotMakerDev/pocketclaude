// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.botmaker.remote.Proc;
import com.botmaker.remote.lanes.LaneFiles.Signal;

/** The {@code lanes} command: every way to start, see, answer and close what runs. */
public final class LanesMain {

    static final String USAGE = """
            lanes                       what runs, and what needs you
            lanes new [message]         open a session in this folder and talk to it
                  --dir D  --account N  --background
            lanes add <plan.md>         make a lane of a plan's phases
                  --phases 1,3-5  --dir D  --modules a,b  --accounts 1,3  --check "command"
            lanes start <n|all>         start a lane, or go on where it stopped
            lanes open <n>              show it here; Ctrl-b then d leaves it running
            lanes answer <n> <answer>   answer its question, by number or in words
            lanes answer <n> yes        allow the command it waits with; no "why" refuses it
            lanes stop <n|all>          stop smoothly: a lane after its phase, a session after its turn
            lanes kill <n>              stop now; shows uncommitted files and asks first
            lanes log <n>               what it did so far
            lanes remove <n>            forget one that is not running
            lanes accounts              each account's use

            For a lane's own session:
            lanes ask <n> "question" --option "answer" --option "answer"
            lanes done <n> "what works now"
            """;

    /** Something the user can put right; its message says how. */
    private static final class Refused extends IOException {
        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message);
        }
    }

    /** The words of a command line, and its {@code --name value} options. */
    record Arguments(List<String> words, Map<String, List<String>> options) {

        static final List<String> FLAGS = List.of("background");

        static Arguments parse(List<String> args) {
            List<String> words = new ArrayList<>();
            Map<String, List<String>> options = new HashMap<>();
            for (int i = 0; i < args.size(); i++) {
                String arg = args.get(i);
                if (!arg.startsWith("--")) {
                    words.add(arg);
                    continue;
                }
                String name = arg.substring(2);
                boolean flag = FLAGS.contains(name);
                if (!flag && i + 1 == args.size()) throw new IllegalArgumentException(arg + " needs a value");
                options.computeIfAbsent(name, k -> new ArrayList<>()).add(flag ? "" : args.get(++i));
            }
            return new Arguments(words, options);
        }

        void allow(String... names) {
            for (String given : options.keySet()) {
                if (!List.of(names).contains(given)) throw new IllegalArgumentException("unknown option --" + given);
            }
        }

        String option(String name, String otherwise) {
            return options.containsKey(name) ? options.get(name).getLast() : otherwise;
        }
    }

    private final LaneFiles files;

    private LanesMain(LaneFiles files) {
        this.files = files;
    }

    /** @return the exit status */
    public static int run(List<String> args) {
        try {
            return new LanesMain(LaneFiles.ofUser()).command(args);
        } catch (IllegalArgumentException e) {
            System.err.println("lanes: " + e.getMessage() + "\n\n" + USAGE);
            return 2;
        } catch (IOException e) {
            System.err.println("lanes: " + e.getMessage());
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 130;
        }
    }

    private int command(List<String> args) throws Refused, IOException, InterruptedException {
        if (args.isEmpty()) return list();
        Arguments given = Arguments.parse(args.subList(1, args.size()));
        switch (args.getFirst()) {
            case "new" -> given.allow("dir", "account", "background");
            case "add" -> given.allow("phases", "dir", "modules", "accounts", "check");
            case "ask" -> given.allow("option");
            default -> given.allow();
        }
        return switch (args.getFirst()) {
            case "new" -> open(given);
            case "add" -> add(given);
            case "start" -> start(given);
            case "open" -> LaneTmux.open(running(given).number());
            case "answer" -> answer(given);
            case "stop" -> stop(given);
            case "kill" -> kill(given);
            case "log" -> log(given);
            case "remove" -> remove(given);
            case "accounts" -> accounts();
            case "ask" -> ask(given);
            case "done" -> done(given);
            case "permission" -> permission(given);
            case "run" -> {
                new Runner(files, lane(given).number()).run();
                yield 0;
            }
            case "help", "--help", "-h" -> {
                System.out.print(USAGE);
                yield 0;
            }
            default -> throw new IllegalArgumentException("unknown command " + args.getFirst());
        };
    }

    private int list() throws IOException {
        List<Lane> lanes = files.lanes();
        if (lanes.isEmpty()) {
            System.out.print("Nothing runs.\n\n" + USAGE);
            return 0;
        }
        StringBuilder needs = new StringBuilder();
        StringBuilder all = new StringBuilder();
        for (Lane lane : lanes) {
            Run run = seen(lane);
            all.append(row(lane, run)).append('\n');
            if (run.state().needsUser()) needs.append(need(lane, run));
        }
        if (!needs.isEmpty()) System.out.println("Needs you\n" + needs);
        System.out.print(all);
        return 0;
    }

    /** The lane's state, unless its terminal is gone: a killed tmux or a reboot leaves the last one written. */
    private Run seen(Lane lane) throws IOException {
        Run run = files.run(lane.number());
        return run.state().over() || LaneTmux.alive(lane.number()) ? run
                : run.as(LaneState.INTERRUPTED, 0, "its terminal is gone");
    }

    private String need(Lane lane, Run run) throws IOException {
        int n = lane.number();
        StringBuilder text = new StringBuilder("  " + lane.label() + " " + run.state().displayName());
        if (!run.detail().isEmpty()) text.append(": ").append(run.detail());
        text.append('\n');
        List<Request> requests = open(n);
        files.shown(n, requests.isEmpty() ? files.question(n).map(Question::asked).orElse(0L)
                : requests.getFirst().asked());
        if (!requests.isEmpty()) {
            for (Request request : requests) text.append(whole(request));
            boolean menu = requests.getFirst().menu();
            text.append("      lanes answer ").append(n).append(menu ? " 1".repeat(requests.getFirst().menus().size())
                    : " yes     or: lanes answer " + n + " no \"why\"");
            text.append(requests.size() > 1 ? "     (answers the first)\n" : "\n");
        } else if (run.state() == LaneState.ASKING) {
            List<String> options = files.question(n).map(Question::options).orElse(List.of());
            for (int i = 0; i < options.size(); i++) {
                text.append("      ").append(i + 1).append(". ").append(options.get(i)).append('\n');
            }
            text.append("      lanes answer ").append(n).append(options.isEmpty() ? " \"...\"" : " 1").append('\n');
        } else {
            text.append("      lanes ").append(run.state().over() ? "start " : "open ").append(n).append('\n');
        }
        return text.toString();
    }

    /** The requests the user can answer; one the reviewer looks at is not theirs yet. */
    private List<Request> open(int lane) throws IOException {
        return files.requests(lane).stream().filter(r -> !r.reviewing()).toList();
    }

    /** All of a request: nobody should allow what they were shown a part of. */
    private static String whole(Request request) {
        StringBuilder text = new StringBuilder();
        if (!request.menu()) text.append("      > ").append(request.text().strip().replace("\n", "\n      > ")).append('\n');
        if (!request.why().isEmpty()) text.append("      because ").append(request.why()).append('\n');
        for (Request.Menu menu : request.menus()) {
            text.append("      ").append(menu.question()).append(menu.several() ? " (several: 1,2)" : "").append('\n');
            for (int i = 0; i < menu.options().size(); i++) {
                text.append("        ").append(i + 1).append(". ").append(menu.options().get(i)).append('\n');
            }
        }
        return text.toString();
    }

    private String row(Lane lane, Run run) throws IOException {
        List<String> facts = new ArrayList<>();
        facts.add(run.state().displayName());
        if (!run.phase().isEmpty()) facts.add("phase " + run.phase() + title(lane, run.phase()));
        if (!run.account().isEmpty()) facts.add("account " + run.account());
        if (!run.state().over() && run.since() > 0) {
            facts.add(Duration.ofMillis(System.currentTimeMillis() - run.since()).toMinutes() + " min");
        }
        if (run.until() > System.currentTimeMillis()) facts.add("until " + clock(Instant.ofEpochMilli(run.until())));
        if (!run.state().needsUser() && !run.detail().isEmpty()) facts.add(run.detail());
        if (!lane.free()) facts.add(lane.left().size() + " of " + lane.phases().size() + " phases left");
        int compactions = files.compactions(lane.number());
        if (!lane.free() && !run.state().over() && compactions >= 2) {
            facts.add(compactions + " compactions: this phase is too big");
        }
        if (!run.state().over() && files.stopAsked(lane.number())) {
            facts.add(lane.free() ? "stops after this turn" : "stops after this phase");
        }
        return lane.label() + " (" + Path.of(lane.dir()).getFileName() + "): " + String.join(", ", facts);
    }

    private static String title(Lane lane, String phase) {
        try {
            return Phase.read(Path.of(lane.plan())).stream().filter(p -> p.id().equals(phase))
                    .map(p -> " \"" + p.title() + "\"").findFirst().orElse("");
        } catch (IOException e) {
            return "";   // a plan that moved: the number still says which
        }
    }

    private static String clock(Instant at) {
        boolean soon = at.isBefore(Instant.now().plus(Duration.ofHours(20)));
        return DateTimeFormatter.ofPattern(soon ? "HH:mm" : "EEE d MMM HH:mm").format(at.atZone(ZoneId.systemDefault()));
    }

    private int open(Arguments given) throws Refused, IOException, InterruptedException {
        Path dir = folder(given);
        Lane session = files.locked(() -> {
            Lane made = new Lane(nextNumber(dir.toString()), "", dir.toString(), List.of(), List.of(), List.of(),
                    accountOf(given), "");
            files.save(made);
            return made;
        });
        int n = session.number();
        Files.writeString(files.dir(n).resolve("message"), String.join(" ", given.words()));
        launch(session);
        System.out.println(session.label() + " starts in " + dir);
        if (given.options().containsKey("background") || System.console() == null) return 0;
        return LaneTmux.open(n);
    }

    private static List<String> accountOf(Arguments given) {
        String slot = given.option("account", "");
        if (!slot.isEmpty() && !slot.matches("\\d{1,3}")) {
            throw new IllegalArgumentException("--account takes a number: see `lanes accounts`");
        }
        return slot.isEmpty() ? List.of() : List.of(slot);
    }

    private static Path folder(Arguments given) throws Refused, IOException {
        Path dir = Path.of(given.option("dir", ""));
        if (!Files.isDirectory(dir.toAbsolutePath())) throw new Refused("no folder " + dir);
        return dir.toRealPath();
    }

    /** One whose handoff note is not there yet: a lane that was removed leaves its own, about other work. */
    private int nextNumber(String dir) throws IOException {
        int number = files.lanes().stream().mapToInt(Lane::number).max().orElse(0) + 1;
        while (Files.exists(Lane.note(dir, number))) number++;
        return number;
    }

    private int add(Arguments given) throws Refused, IOException {
        if (given.words().size() != 1) throw new IllegalArgumentException("add takes one plan");
        Path plan = Path.of(given.words().getFirst());
        if (!Files.isRegularFile(plan)) throw new Refused("no plan " + plan);
        String planFile = plan.toRealPath().toString();
        List<Phase> all = Phase.read(plan);
        Map<String, Phase> byId = new HashMap<>();
        for (Phase phase : all) {
            if (byId.put(phase.id(), phase) != null) throw new Refused("the plan has two phases " + phase.id());
        }
        List<String> chosen = given.options().containsKey("phases") ? Phase.ids(given.option("phases", ""))
                : all.stream().map(Phase::id).toList();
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
        String dir = folder(given).toString();
        List<Lane> others = files.lanes().stream().filter(o -> o.plan().equals(planFile)).toList();
        for (Lane other : others) {
            for (String id : chosen) {
                if (other.phases().contains(id)) throw new Refused("phase " + id + " is in " + other.label());
            }
        }
        Lane lane = files.locked(() -> {
            Lane made = new Lane(nextNumber(dir), planFile, dir, chosen, List.of(),
                    Phase.split(given.option("modules", "")), Phase.split(given.option("accounts", "")),
                    given.option("check", ""));
            List<Lane> together = new ArrayList<>(others);
            together.add(made);
            if (!Lane.canEnd(together, all)) {
                throw new Refused("with the plan's other lanes, these phases would wait for each other for ever");
            }
            files.save(made);
            return made;
        });
        System.out.println(lane.label() + ": " + chosen.size() + " phases in " + dir);
        for (String id : chosen) {
            for (String needed : byId.get(id).after()) {
                if (!chosen.contains(needed) && others.stream().noneMatch(o -> o.phases().contains(needed))) {
                    System.out.println("Phase " + id + " comes after " + needed
                            + ", which no lane has: it counts as done.");
                }
            }
        }
        if (lane.modules().isEmpty() && files.lanes().stream().anyMatch(
                o -> o.number() != lane.number() && !o.free() && o.dir().equals(dir))) {
            System.out.println("Another lane works in that folder: --modules keeps them apart.");
        }
        System.out.println("lanes start " + lane.number());
        return 0;
    }

    private int start(Arguments given) throws Refused, IOException {
        if (!given.words().equals(List.of("all"))) {
            launch(lane(given));
            System.out.println("started; `lanes` shows it");
            return 0;
        }
        for (Lane lane : files.lanes()) {
            LaneState state = seen(lane).state();
            // One that was interrupted is started by its number: its half-done work deserves a look first.
            if (!lane.free() && (state == LaneState.READY || state == LaneState.STOPPED)) {
                launch(lane);
                System.out.println(lane.label() + " started");
            } else if (state == LaneState.INTERRUPTED) {
                System.out.println(lane.label() + " was interrupted: look at it, then `lanes start " + lane.number()
                        + "`");
            }
        }
        return 0;
    }

    private void launch(Lane lane) throws Refused, IOException {
        int n = lane.number();
        files.locked(() -> {
            if (LaneTmux.alive(n)) throw new Refused(lane.label() + " runs already");
            if (!lane.free() && lane.next().isEmpty()) throw new Refused(lane.label() + " has no phase left");
            files.askStop(n, false);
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

    /** Claude's hook, with its input on stdin: waits for the reply to one dialog and prints it. */
    private int permission(Arguments given) throws Refused, IOException, InterruptedException {
        new PermissionHook(files, lane(given)).run(new ObjectMapper().readTree(System.in));
        return 0;
    }

    /** Refuses an answer meant for something else: what the user read may be over, and another request in its place. */
    private void mustBeShown(Lane lane, long asked) throws Refused, IOException {
        if (files.shown(lane.number()) != asked) {
            throw new Refused("something you have not seen waits there: look at `lanes` first");
        }
    }

    private int answer(Arguments given) throws Refused, IOException {
        if (System.getenv("CLAUDECODE") != null) {
            throw new Refused("an answer is the user's: they give it in a terminal of their own");
        }
        Lane lane = running(given);
        List<String> typed = given.words().subList(1, given.words().size());
        String words = String.join(" ", typed);
        if (words.isBlank()) throw new IllegalArgumentException("the answer is missing");
        List<Request> requests = files.requests(lane.number());
        Optional<Request> open = requests.stream().filter(r -> !r.reviewing()).findFirst();
        if (open.isPresent()) {
            Request request = open.get();
            mustBeShown(lane, request.asked());
            Request.Reply reply = request.reply(typed);
            files.reply(lane.number(), request.process(), reply);
            // Sent, not done: the terminal may have answered it just before.
            System.out.println(request.menu() ? "sent: " + String.join("; ", reply.answers())
                    : "sent: " + (reply.allow() ? "yes" : "no") + " to " + request.summary());
            return 0;
        }
        Question question = files.question(lane.number())
                .orElseThrow(() -> new Refused(lane.label() + " has no open question"));
        if (!requests.isEmpty() || files.at(lane.number(), Signal.NOTICE)
                > Math.max(files.at(lane.number(), Signal.PROMPT), files.at(lane.number(), Signal.STOP))) {
            throw new Refused("a dialog of its own is open, which your answer would go to: `lanes open "
                    + lane.number() + "`");
        }
        mustBeShown(lane, question.asked());
        String text = question.answer(words);
        if (!LaneTmux.type(lane.number(), text)) throw new Refused("tmux did not take the answer; `lanes open "
                + lane.number() + "`");
        System.out.println("answered: " + text);
        return 0;
    }

    private int stop(Arguments given) throws Refused, IOException {
        List<Lane> lanes = given.words().equals(List.of("all"))
                ? files.lanes().stream().filter(l -> LaneTmux.alive(l.number())).toList() : List.of(running(given));
        for (Lane lane : lanes) {
            files.askStop(lane.number(), true);
            LaneState state = files.run(lane.number()).state();
            System.out.println(lane.label() + (lane.free() ? " stops after this turn" : " stops after this phase")
                    + (state.needsUser() ? "; it still " + state.displayName() + " first" : ""));
        }
        return 0;
    }

    private int kill(Arguments given) throws Refused, IOException {
        Lane lane = running(given);
        Proc changed = Proc.run(Duration.ofSeconds(20), "git", "-C", lane.dir(), "status", "--short");
        System.out.println(changed.ok() && changed.out().isBlank() ? "Nothing is uncommitted in " + lane.dir()
                : "Not committed in " + lane.dir() + " (these files stay as they are):\n" + changed.out().stripTrailing());
        System.out.print("Stop " + lane.label() + " now, in the middle of its work? [y/N] ");
        System.out.flush();
        String typed = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
        if (typed == null || !typed.strip().equalsIgnoreCase("y")) {
            System.out.println("It goes on.");
            return 1;
        }
        if (!LaneTmux.kill(lane.number())) throw new Refused("tmux could not stop it");
        files.save(lane.number(), files.run(lane.number()).as(LaneState.INTERRUPTED, 0, "you stopped it"));
        files.log(lane.number(), "killed by the user");
        System.out.println("Stopped. `lanes start " + lane.number() + "` goes on with it.");
        return 0;
    }

    private int log(Arguments given) throws Refused, IOException {
        Path log = files.dir(lane(given).number()).resolve("log");
        System.out.print(Files.exists(log) ? Files.readString(log) : "Nothing yet.\n");
        return 0;
    }

    private int remove(Arguments given) throws Refused, IOException {
        Lane lane = lane(given);
        if (LaneTmux.alive(lane.number())) throw new Refused(lane.label() + " runs: stop it first");
        files.remove(lane.number());
        System.out.println("removed; its files, commits and handoff note stay");
        return 0;
    }

    private int accounts() throws IOException {
        Instant now = Instant.now();
        for (Accounts.Account a : Accounts.list()) {
            List<String> facts = new ArrayList<>();
            facts.add(usage("5 hours", a.fiveHour()));
            facts.add(usage("7 days", a.sevenDay()));
            if (!a.signedIn(now)) facts.add("sign in again");
            if (!a.known()) facts.add("use not known");
            if (a.active()) facts.add(files.settings().useActiveLogin() ? "your default login"
                    : "your default login, not used by lanes");
            System.out.println("Account " + a.slot() + ": " + String.join(", ", facts));
        }
        return 0;
    }

    private static String usage(String window, Accounts.Usage usage) {
        return Math.round(usage.percent()) + "% of " + window
                + (usage.resets() == null ? "" : " (resets " + clock(usage.resets()) + ")");
    }

    private int ask(Arguments given) throws Refused, IOException {
        Lane lane = running(given);
        if (given.words().size() != 2) throw new IllegalArgumentException("ask takes the lane and one quoted question");
        files.save(lane.number(), new Question(given.words().get(1),
                given.options().getOrDefault("option", List.of()), System.currentTimeMillis()));
        System.out.println("Asked. End your turn now: the answer comes as your next message.");
        return 0;
    }

    private int done(Arguments given) throws Refused, IOException, InterruptedException {
        Lane lane = running(given);
        int n = lane.number();
        if (lane.free()) throw new Refused("a free session has no phase to finish");
        if (given.words().size() != 2) throw new IllegalArgumentException("done takes the lane and one quoted line");
        Optional<Question> open = files.question(n);
        if (open.isPresent()) throw new Refused("your question is still open: wait for its answer");
        Path note = lane.note();
        if (!Files.exists(note) || Files.getLastModifiedTime(note).toMillis() < files.run(n).since()) {
            throw new Refused("write the handoff note first: " + note);
        }
        if (!lane.check().isBlank()) {
            int exit = new ProcessBuilder("bash", "-c", lane.check()).directory(Path.of(lane.dir()).toFile())
                    .inheritIO().start().waitFor();
            if (exit != 0) throw new Refused("the lane's check failed (" + lane.check() + "): fix it, then run this again");
        }
        files.save(n, new Done(given.words().get(1), System.currentTimeMillis()));
        System.out.println("Phase done. End your turn now: this session will be closed.");
        return 0;
    }

    private Lane lane(Arguments given) throws Refused, IOException {
        String number = given.words().isEmpty() ? "" : given.words().getFirst();
        if (!number.matches("\\d{1,4}")) throw new IllegalArgumentException("which lane? Give its number");
        return files.lane(Integer.parseInt(number)).orElseThrow(() -> new Refused("no lane " + number));
    }

    private Lane running(Arguments given) throws Refused, IOException {
        Lane lane = lane(given);
        if (!LaneTmux.alive(lane.number())) throw new Refused(lane.label() + " does not run");
        return lane;
    }
}
