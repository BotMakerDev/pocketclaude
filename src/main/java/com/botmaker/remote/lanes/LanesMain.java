// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.util.JavalinBindException;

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
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import com.botmaker.remote.Dirs;
import com.botmaker.remote.Ports;
import com.botmaker.remote.Proc;
import com.botmaker.remote.Qr;
import com.botmaker.remote.Tailnet;
import com.botmaker.remote.Token;

/** The {@code lanes} command: every way to start, see, answer and close what runs. */
public final class LanesMain {

    static final String USAGE = """
            lanes                       what runs, and what needs you
            lanes new [message]         open a session in this folder and talk to it
                  --dir D  --account N  --background
            lanes past [words]          your conversations with an AI in any folder, the newest first
            lanes resume <id>           go on with one of them here; the beginning of its id is enough
                  --copy  --account N  --background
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
            lanes account [id]          what starts a conversation, by Claude's id of it, on its account; `lanes-claude` asks this
            lanes serve                 all of it as a page, for a phone or a browser, on this computer's Tailscale address
                  --port N  --bind IP

            For a lane's own session:
            lanes ask <n> "question" --option "answer" --option "answer"
            lanes done <n> "what works now"
            """;

    /** The words of a command line, and its {@code --name value} options. */
    record Arguments(List<String> words, Map<String, List<String>> options) {

        static final List<String> FLAGS = List.of("background", "copy");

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

    private static final int PORT = 7789;
    private static final int PAST = 20;
    /** How long a conversation nobody opens keeps its account. */
    private static final Duration CHATS_KEPT = Duration.ofDays(30);

    private final LaneFiles files;
    private final Lanes lanes;

    private LanesMain(LaneFiles files) {
        this.files = files;
        this.lanes = new Lanes(files, new Past(Path.of(System.getProperty("user.home"))));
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
            case "resume" -> given.allow("copy", "account", "background");
            case "add" -> given.allow("phases", "dir", "modules", "accounts", "check");
            case "serve" -> given.allow("bind", "port");
            case "ask" -> given.allow("option");
            default -> given.allow();
        }
        return switch (args.getFirst()) {
            case "new" -> open(given);
            case "past" -> past(given);
            case "resume" -> resume(given);
            case "add" -> add(given);
            case "start" -> start(given);
            case "open" -> show(given);
            case "answer" -> answer(given);
            case "stop" -> stop(given);
            case "kill" -> kill(given);
            case "log" -> log(given);
            case "remove" -> remove(given);
            case "accounts" -> accounts();
            case "account" -> account(given);
            case "serve" -> serve(given);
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
            Run run = this.lanes.seen(lane);
            all.append(row(lane, run)).append('\n');
            if (run.state().needsUser()) needs.append(need(lane, run));
        }
        if (!needs.isEmpty()) System.out.println("Needs you\n" + needs);
        System.out.print(all);
        return 0;
    }

    private String need(Lane lane, Run run) throws IOException {
        int n = lane.number();
        StringBuilder text = new StringBuilder("  " + lane.label() + " " + run.state().displayName());
        if (!run.detail().isEmpty()) text.append(": ").append(run.detail());
        text.append('\n');
        List<Request> requests = lanes.open(n);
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
            text.append("      ").append(run.state().over() ? "lanes start " + n : lanes.whereToOpen(n).replace("`", ""))
                    .append('\n');
        }
        return text.toString();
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
        String title = Lanes.title(lane, phase);
        return title.isEmpty() ? "" : " \"" + title + "\"";
    }

    private static String clock(Instant at) {
        boolean soon = at.isBefore(Instant.now().plus(Duration.ofHours(20)));
        return DateTimeFormatter.ofPattern(soon ? "HH:mm" : "EEE d MMM HH:mm").format(at.atZone(ZoneId.systemDefault()));
    }

    private int open(Arguments given) throws Refused, IOException, InterruptedException {
        Path dir = folder(given);
        Lane session = lanes.talk(dir, accountOf(given), String.join(" ", given.words()));
        return show(session, given);
    }

    private int show(Arguments given) throws IOException, InterruptedException {
        Lane lane = running(given);
        if (files.chat(lane.number()).isPresent()) {
            throw new Refused(lane.label() + "'s phase is a chat in Orca, named \"" + Brief.name(lane,
                    files.run(lane.number()).phase()) + "\": open it there");
        }
        return LaneTmux.open(lane.number());
    }

    private static int show(Lane session, Arguments given) throws IOException, InterruptedException {
        System.out.println(session.label() + " starts in " + session.dir());
        if (given.options().containsKey("background") || System.console() == null) return 0;
        return LaneTmux.open(session.number());
    }

    private int past(Arguments given) throws IOException {
        List<String> words = given.words().stream().map(w -> w.toLowerCase(Locale.ROOT)).toList();
        List<Past.Talk> found = lanes.past().talks().stream().filter(t -> {
            String all = (t.title() + " " + t.last() + " " + t.dir() + " " + t.ai().displayName()).toLowerCase(Locale.ROOT);
            return words.stream().allMatch(all::contains);
        }).toList();
        for (Past.Talk talk : found.subList(0, Math.min(PAST, found.size()))) {
            System.out.println(talk.id() + "  " + DateTimeFormatter.ofPattern("d MMM HH:mm")
                    .format(Instant.ofEpochMilli(talk.at()).atZone(ZoneId.systemDefault())) + "  " + talk.ai().displayName()
                    + " in " + talk.dir() + (talk.open() ? ", open now" : "") + "\n    "
                    + (talk.title().isEmpty() ? talk.last() : talk.title()));
        }
        if (found.isEmpty()) System.out.println("None found.");
        if (found.size() > PAST) System.out.println((found.size() - PAST) + " older ones: `lanes past <words>` finds them");
        return 0;
    }

    private int resume(Arguments given) throws Refused, IOException, InterruptedException {
        if (given.words().size() != 1) throw new IllegalArgumentException("which conversation? `lanes past` has their ids");
        String id = given.words().getFirst();
        List<Past.Talk> found = lanes.past().talks().stream().filter(t -> t.id().startsWith(id)).toList();
        if (found.size() != 1) throw new Refused((found.isEmpty() ? "no conversation " : "several conversations begin with ") + id);
        return show(lanes.resume(found.getFirst(), given.options().containsKey("copy"), accountOf(given)), given);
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

    private int add(Arguments given) throws Refused, IOException {
        if (given.words().size() != 1) throw new IllegalArgumentException("add takes one plan");
        Path plan = Path.of(given.words().getFirst());
        if (!Files.isRegularFile(plan)) throw new Refused("no plan " + plan);
        List<String> phases = Phase.ids(given.option("phases", ""));
        if (given.options().containsKey("phases") && phases.isEmpty()) {
            throw new IllegalArgumentException("--phases takes numbers: 1,3-5");
        }
        Lane lane = lanes.add(plan, folder(given), phases, Phase.split(given.option("modules", "")),
                Phase.split(given.option("accounts", "")), given.option("check", ""));
        System.out.println(lane.label() + ": " + lane.phases().size() + " phases in " + lane.dir());
        lanes.notes(lane).forEach(System.out::println);
        System.out.println("lanes start " + lane.number());
        return 0;
    }

    private int start(Arguments given) throws Refused, IOException {
        if (!given.words().equals(List.of("all"))) {
            lanes.launch(lane(given));
            System.out.println("started; `lanes` shows it");
            return 0;
        }
        for (Lane lane : files.lanes()) {
            LaneState state = lanes.seen(lane).state();
            // One that was interrupted is started by its number: its half-done work deserves a look first.
            if (!lane.free() && (state == LaneState.READY || state == LaneState.STOPPED)) {
                lanes.launch(lane);
                System.out.println(lane.label() + " started");
            } else if (state == LaneState.INTERRUPTED) {
                System.out.println(lane.label() + " was interrupted: look at it, then `lanes start " + lane.number()
                        + "`");
            }
        }
        return 0;
    }

    /** Serves the page until it is ended; the lanes go on without it. */
    private int serve(Arguments given) throws Refused, IOException, InterruptedException {
        // The key it prints answers permission requests, as `lanes answer` does.
        if (System.getenv("CLAUDECODE") != null) {
            throw new Refused("the page is the user's: they start it in a terminal of their own");
        }
        String port = given.option("port", String.valueOf(PORT));
        if (!port.matches("\\d{1,5}")) throw new IllegalArgumentException("--port takes a number");
        String host = given.option("bind", "");
        if (host.isEmpty()) {
            host = Tailnet.address().orElseThrow(() -> new Refused("this computer has no Tailscale address. The page "
                    + "starts and leads sessions, so it is served there and nowhere else; --bind gives another address"));
        }
        Path tokenFile = files.tokenFile();
        Token token = Token.load(tokenFile);
        Dirs dirs = new Dirs(Path.of(System.getProperty("user.home")), tokenFile.resolveSibling("lanes-recent-dirs"));
        try {
            new Page(lanes, token, dirs).start(host, Integer.parseInt(port));
        } catch (JavalinBindException e) {
            throw new Refused("could not serve on " + host + ":" + port + ", held by "
                    + Ports.holder(Integer.parseInt(port)).orElse("another program") + "; --port gives another");
        }
        // After the #: a browser keeps that part to itself.
        String url = "http://" + host + ":" + port + "/#" + token.value();
        System.out.println("\n" + Qr.render(url) + "\nOpen this on the phone or the computer. Whoever has it can start "
                + "and lead your sessions:\n" + url + "\nCtrl-c ends the page; the lanes go on.");
        Thread.currentThread().join();
        return 0;
    }

    /** Claude's hook, with its input on stdin: waits for the reply to one dialog and prints it. */
    private int permission(Arguments given) throws Refused, IOException, InterruptedException {
        new PermissionHook(files, lane(given)).run(new ObjectMapper().readTree(System.in));
        return 0;
    }

    private int answer(Arguments given) throws Refused, IOException {
        if (System.getenv("CLAUDECODE") != null) {
            throw new Refused("an answer is the user's: they give it in a terminal of their own");
        }
        Lane lane = running(given);
        List<String> typed = given.words().subList(1, given.words().size());
        System.out.println(lanes.answer(lane, typed, files.shown(lane.number())));
        return 0;
    }

    private int stop(Arguments given) throws Refused, IOException {
        List<Lane> asked = given.words().equals(List.of("all"))
                ? files.lanes().stream().filter(l -> LaneTmux.alive(l.number())).toList() : List.of(running(given));
        for (Lane lane : asked) {
            lanes.stop(lane);
            LaneState state = files.run(lane.number()).state();
            System.out.println(lane.label() + (lane.free() ? " stops after this turn" : " stops after this phase")
                    + (state.needsUser() ? "; it still " + state.displayName() + " first" : ""));
        }
        return 0;
    }

    private int kill(Arguments given) throws Refused, IOException {
        Lane lane = lane(given);
        if (files.chat(lane.number()).isEmpty()) lanes.running(lane.number());
        Proc changed = Lanes.git(lane, "status", "--short");
        System.out.println(changed.ok() && changed.out().isBlank() ? "Nothing is uncommitted in " + lane.dir()
                : "Not committed in " + lane.dir() + " (these files stay as they are):\n" + changed.out().stripTrailing());
        System.out.print("Stop " + lane.label() + " now, in the middle of its work? [y/N] ");
        System.out.flush();
        String typed = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
        if (typed == null || !typed.strip().equalsIgnoreCase("y")) {
            System.out.println("It goes on.");
            return 1;
        }
        lanes.kill(lane);
        System.out.println("Stopped: " + files.run(lane.number()).detail() + ". `lanes start " + lane.number()
                + "` goes on with it.");
        return 0;
    }

    private int log(Arguments given) throws Refused, IOException {
        Path log = files.dir(lane(given).number()).resolve("log");
        System.out.print(Files.exists(log) ? Files.readString(log) : "Nothing yet.\n");
        return 0;
    }

    private int remove(Arguments given) throws Refused, IOException {
        lanes.remove(lane(given));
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

    /**
     * Prints the command {@code lanes-claude} starts, one word a line: Claude on the conversation's account, off the default
     * login unless the settings allow that. A lane's own chat also gets the lane's hooks and what its session may run.
     */
    private int account(Arguments given) throws IOException {
        if (given.words().size() > 1) throw new IllegalArgumentException("account takes one conversation");
        String session = given.words().isEmpty() ? "" : given.words().getFirst();
        Path dir = Path.of("").toRealPath();
        List<String> command = new ArrayList<>();
        List<String> options = new ArrayList<>();
        Optional<Lane> lane = session.isEmpty() ? Optional.empty() : files.locked(() -> laneOf(session, dir.toString()));
        if (lane.isPresent()) {
            int n = lane.get().number();
            command.add("HARNESS_ASKED=" + files.flaggedFile(n));
            command.add("PATH=" + System.getenv("PATH"));   // its session runs `lanes`, which may not be installed
            options.add("--plugin-dir=" + files.plugin(n));
            options.add("--allowedTools=Bash(lanes done:*)");
            options.add("--disallowedTools=Bash(lanes answer:*)");
        }
        command.addAll(List.of("cswap", "run", slot(session, lane)));
        if (!files.settings().useActiveLogin()) command.add("--require-session");
        command.add("--");
        command.addAll(options);
        command.forEach(System.out::println);
        return 0;
    }

    /** The lane whose chat this is; one that waits for its chat in this folder takes it. With the lock held. */
    private Optional<Lane> laneOf(String session, String dir) throws IOException {
        Lane waits = null;
        for (Lane lane : files.lanes()) {
            Optional<OrcaChat> chat = files.chat(lane.number());
            if (chat.isEmpty()) continue;
            if (chat.get().conversation().equals(session)) return Optional.of(lane);
            if (lane.dir().equals(dir) && OrcaPhase.expected(chat.get(), System.currentTimeMillis())) waits = lane;
        }
        // One started before is somebody's, whatever a lane waits for.
        if (waits == null || !files.slotOf(session).isEmpty()) return Optional.empty();
        files.save(waits.number(), files.chat(waits.number()).orElseThrow().withConversation(session));
        return Optional.of(waits);
    }

    private String slot(String session, Optional<Lane> lane) throws IOException {
        Run run = lane.isPresent() ? files.run(lane.get().number()) : Run.NONE;
        // The loop chose it, and says when it changes; one that has ended says nothing any more.
        boolean chosen = lane.isPresent() && LaneTmux.alive(lane.get().number()) && !run.state().over()
                && !run.account().isEmpty();
        List<String> only = lane.map(Lane::accounts).orElse(List.of());
        List<Accounts.Account> accounts = chosen ? List.of() : Accounts.list().stream()
                .filter(a -> only.isEmpty() || only.contains(a.slot())).toList();
        return files.locked(() -> {
            Instant now = Instant.now();
            String slot = chosen ? run.account() : Accounts.forChat(accounts, files.slotOf(session),
                    Busy.bySlot(files, 0, session, now.toEpochMilli()), files.settings(), now).slot();
            if (!session.isEmpty()) {
                files.save(new ChatStart(session, slot, now.toEpochMilli()), now.minus(CHATS_KEPT).toEpochMilli());
            }
            return slot;
        });
    }

    private static String usage(String window, Accounts.Usage usage) {
        return Math.round(usage.percent()) + "% of " + window
                + (usage.resets() == null ? "" : " (resets " + clock(usage.resets()) + ")");
    }

    private int ask(Arguments given) throws Refused, IOException {
        Lane lane = running(given);
        if (files.chat(lane.number()).isPresent()) throw new Refused("ask it with the AskUserQuestion tool");
        if (given.words().size() != 2) throw new IllegalArgumentException("ask takes the lane and one quoted question");
        files.save(lane.number(), new Question(given.words().get(1),
                given.options().getOrDefault("option", List.of()), System.currentTimeMillis()));
        System.out.println("Asked. End your turn now: the answer comes as your next message.");
        return 0;
    }

    private int done(Arguments given) throws Refused, IOException, InterruptedException {
        Lane lane = lane(given);
        int n = lane.number();
        if (files.chat(n).isEmpty()) lanes.running(n);   // a chat goes on without its lane's loop, which notes it later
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
        return lanes.lane(Integer.parseInt(number));
    }

    private Lane running(Arguments given) throws Refused, IOException {
        return lanes.running(lane(given).number());
    }
}
