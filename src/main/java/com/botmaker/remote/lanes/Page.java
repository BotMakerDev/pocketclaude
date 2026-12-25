// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.UnauthorizedResponse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import com.botmaker.remote.Dirs;
import com.botmaker.remote.Proc;
import com.botmaker.remote.Token;
import com.botmaker.remote.lanes.LaneFiles.Signal;

/**
 * The page the lanes are seen and led from, on a phone or a computer: {@code lanes serve}. It holds no state: each request
 * reads the lanes' files, so it can end and start again while they go on.
 *
 * <pre>
 *   GET  /api/work                       every lane, with what it waits for
 *   GET  /api/accounts                   each account's use
 *   GET  /api/folders?path=              where a session can start, under home
 *   GET  /api/folders/find?words=        the folders of home whose path has those words
 *   GET  /api/past                       the conversations held with an AI in any folder
 *   POST /api/past/{id}/resume {copy}    goes on with one, or with a copy of it
 *   GET  /api/plans?dir=                the plans a folder has
 *   GET  /api/plan?path=                 a plan's phases, and which lane has each
 *   POST /api/sessions {dir,account,message}
 *   POST /api/lanes    {dir,plan,phases,modules}    made and started
 *   GET  /api/lanes/{n}/chat?since= | ?before=      its session as a chat; the end of it with neither
 *   GET  /api/lanes/{n}/changes          what is not committed
 *   POST /api/lanes/{n}/say    {text}
 *   POST /api/lanes/{n}/answer {asked,words}
 *   POST /api/lanes/{n}/start | stop | kill | remove
 * </pre>
 *
 * <p>Every {@code /api} route wants the token in the {@code X-Botmaker-Token} header, never in an address. The page itself
 * says nothing and needs none; it takes the token from the part of its address after {@code #}, which no browser sends.
 */
final class Page {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long ACCOUNTS_KEPT = 60_000;
    private static final int DIFF = 300_000;
    private static final int PLANS = 40;
    private static final int RECENT = 10;
    private static final List<String> PLAN_FOLDERS = List.of("", "docs", "plans", "docs/plans", "docs/superpowers/plans");

    record Row(int number, String label, boolean free, String project, String dir, LaneState state, String stateName,
               boolean needsUser, boolean over, String detail, String phase, String title, String account, long since,
               long until, int left, int total, boolean stopAsked, List<Request> requests, Question question) {
    }

    /** @param log which session it is: a lane has a new one for each phase */
    record Talk(String log, Chat.Part part) {
    }

    record Usage(String slot, long fiveHour, long sevenDay, boolean known, boolean active) {
    }

    /** @param parent empty at home, the highest one shown */
    record Folder(String path, String parent, List<String> dirs) {
    }

    record Folders(List<String> recent, Folder here) {
    }

    /** @param lane the lane whose session it is; 0 for none */
    record PastTalk(Past.Ai ai, String aiName, String id, String title, String last, String dir, long at, boolean open,
                    int lane) {
    }

    record PlanFile(String path, String name, int phases) {
    }

    /** @param lane the lane that has it; empty for none */
    record PlanPhase(String id, String title, boolean ask, List<String> after, String lane) {
    }

    private final Lanes lanes;
    private final Token token;
    private final Dirs dirs;
    private final FolderSearch search;
    private List<Usage> accounts = List.of();
    private long accountsAt;

    Page(Lanes lanes, Token token, Dirs dirs) {
        this.lanes = lanes;
        this.token = token;
        this.dirs = dirs;
        this.search = new FolderSearch(dirs.home());
    }

    Javalin start(String host, int port) {
        Javalin app = Javalin.create(config -> config.showJavalinBanner = false);
        install(app);
        return app.start(host, port);
    }

    private void install(Javalin app) {
        app.before(ctx -> ctx.header("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; "
                        + "connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
                .header("X-Content-Type-Options", "nosniff").header("Referrer-Policy", "no-referrer")
                .header("Cache-Control", "no-store"));
        app.before("/api/*", ctx -> {
            if (!token.matches(ctx.header("X-Botmaker-Token"))) throw new UnauthorizedResponse("bad or missing token");
        });
        app.exception(IllegalArgumentException.class, (e, ctx) -> failed(ctx, 400, e));
        app.exception(Refused.class, (e, ctx) -> failed(ctx, 409, e));
        app.exception(IOException.class, (e, ctx) -> failed(ctx, 500, e));

        app.get("/", ctx -> file(ctx, "page.html", "text/html; charset=utf-8"));
        app.get("/page.js", ctx -> file(ctx, "page.js", "text/javascript; charset=utf-8"));
        app.get("/page.css", ctx -> file(ctx, "page.css", "text/css; charset=utf-8"));

        app.get("/api/work", ctx -> ctx.json(work()));
        app.get("/api/accounts", ctx -> ctx.json(accounts()));
        app.get("/api/folders", ctx -> ctx.json(folders(ctx.queryParam("path"))));
        app.get("/api/folders/find", ctx -> ctx.json(search.find(Objects.requireNonNullElse(ctx.queryParam("words"), ""))));
        app.get("/api/past", ctx -> ctx.json(past()));
        app.post("/api/past/{id}/resume", ctx -> {
            String id = ctx.pathParam("id");
            Past.Talk talk = talks().stream().filter(t -> t.id().equals(id)).findFirst()
                    .orElseThrow(() -> new Refused("no conversation " + id));
            Lane made = lanes.resume(talk, JSON.readTree(ctx.body()).path("copy").asBoolean(), List.of());
            ctx.json(Map.of("number", made.number()));
        });
        app.get("/api/plans", ctx -> ctx.json(plans(folder(ctx.queryParam("dir")))));
        app.get("/api/plan", ctx -> ctx.json(phases(plan(ctx.queryParam("path")))));
        app.post("/api/sessions", ctx -> {
            JsonNode body = JSON.readTree(ctx.body());
            Path dir = folder(body.path("dir").asText());
            String account = body.path("account").asText("");
            if (!account.matches("\\d{0,3}")) throw new IllegalArgumentException("an account is a number");
            Lane made = lanes.talk(dir, account.isEmpty() ? List.of() : List.of(account), body.path("message").asText(""));
            dirs.used(dir);
            ctx.json(Map.of("number", made.number()));
        });
        app.post("/api/lanes", ctx -> {
            JsonNode body = JSON.readTree(ctx.body());
            Path dir = folder(body.path("dir").asText());
            List<String> phases = strings(body.path("phases"));
            if (phases.isEmpty()) throw new IllegalArgumentException("choose at least one phase");
            Lane made = lanes.add(plan(body.path("plan").asText()), dir, phases,
                    Phase.split(body.path("modules").asText("")), List.of(), "");
            lanes.launch(made);
            dirs.used(dir);
            ctx.json(Map.of("number", made.number(), "notes", lanes.notes(made)));
        });
        app.get("/api/lanes/{n}/chat", ctx -> ctx.json(chat(lane(ctx), ctx.queryParam("since"), ctx.queryParam("before"))));
        app.get("/api/lanes/{n}/changes", ctx -> ctx.json(changes(lane(ctx))));
        app.post("/api/lanes/{n}/say", ctx -> {
            lanes.say(running(ctx), JSON.readTree(ctx.body()).path("text").asText(""));
            ctx.json(Map.of());
        });
        app.post("/api/lanes/{n}/answer", ctx -> {
            JsonNode body = JSON.readTree(ctx.body());
            ctx.json(Map.of("said", lanes.answer(running(ctx), strings(body.path("words")), body.path("asked").asLong())));
        });
        app.post("/api/lanes/{n}/start", ctx -> {
            lanes.launch(lane(ctx));
            ctx.json(Map.of());
        });
        app.post("/api/lanes/{n}/stop", ctx -> {
            lanes.stop(running(ctx));
            ctx.json(Map.of());
        });
        app.post("/api/lanes/{n}/kill", ctx -> {
            lanes.kill(running(ctx));
            ctx.json(Map.of());
        });
        app.post("/api/lanes/{n}/remove", ctx -> {
            lanes.remove(lane(ctx));
            ctx.json(Map.of());
        });
    }

    private static void failed(Context ctx, int status, Exception e) {
        ctx.status(status).json(Map.of("error", String.valueOf(e.getMessage())));
    }

    private static void file(Context ctx, String name, String type) throws IOException {
        try (InputStream file = Page.class.getResourceAsStream(name)) {
            if (file == null) throw new IOException("the program was built without " + name);
            ctx.contentType(type).result(file.readAllBytes());
        }
    }

    private static List<String> strings(JsonNode array) {
        List<String> strings = new ArrayList<>();
        for (JsonNode one : array) strings.add(one.asText());
        return strings;
    }

    private static int number(Context ctx) {
        String number = ctx.pathParam("n");
        if (!number.matches("\\d{1,4}")) throw new IllegalArgumentException("a lane is a number");
        return Integer.parseInt(number);
    }

    private Lane lane(Context ctx) throws IOException {
        return lanes.lane(number(ctx));
    }

    private Lane running(Context ctx) throws IOException {
        return lanes.running(number(ctx));
    }

    private Path folder(String asked) throws Refused {
        if (asked == null || asked.isBlank()) throw new IllegalArgumentException("choose a folder");
        return dirs.resolve(asked).orElseThrow(() -> new Refused("no folder " + asked + " in your home"));
    }

    private Path plan(String asked) throws IOException {
        if (asked == null || !asked.endsWith(".md")) throw new IllegalArgumentException("a plan is a .md file");
        Path plan = Path.of(asked);
        if (!plan.isAbsolute() || !Files.isRegularFile(plan) || !plan.toRealPath().startsWith(dirs.home())) {
            throw new Refused("no plan " + asked + " in your home");
        }
        return plan.toRealPath();
    }

    private List<Row> work() throws IOException {
        List<Row> rows = new ArrayList<>();
        for (Lane lane : lanes.files().lanes()) rows.add(row(lane));
        return rows;
    }

    private Row row(Lane lane) throws IOException {
        int n = lane.number();
        Run run = lanes.seen(lane);
        boolean over = run.state().over();
        List<Request> requests = over ? List.of() : lanes.open(n);
        Question question = run.state() == LaneState.ASKING && requests.isEmpty() ? lanes.files().question(n).orElse(null)
                : null;
        return new Row(n, lane.label(), lane.free(), String.valueOf(Path.of(lane.dir()).getFileName()), lane.dir(),
                run.state(), run.state().displayName(), run.state().needsUser(), over, run.detail(), run.phase(),
                lane.free() ? lanes.files().resumed(n).map(Resumed::title).orElse("") : Lanes.title(lane, run.phase()),
                run.account(), run.since(), run.until(), lane.left().size(),
                lane.phases().size(), !over && lanes.files().stopAsked(n), requests, question);
    }

    private synchronized List<Usage> accounts() throws IOException {
        if (System.currentTimeMillis() - accountsAt > ACCOUNTS_KEPT) {
            try {
                accounts = Accounts.list().stream().map(a -> new Usage(a.slot(), Math.round(a.fiveHour().percent()),
                        Math.round(a.sevenDay().percent()), a.known(), a.active())).toList();
            } catch (IOException e) {
                System.err.println("lanes: " + e.getMessage());   // may name an account's address: not for the page
                throw new IOException("the accounts could not be read; the terminal of `lanes serve` says why");
            }
            accountsAt = System.currentTimeMillis();
        }
        return accounts;
    }

    private List<PastTalk> past() throws IOException {
        Map<String, Lane> holders = lanes.holders();
        return talks().stream().map(t -> new PastTalk(t.ai(), t.ai().displayName(), t.id(), t.title(), t.last(), t.dir(),
                t.at(), t.open(), holders.containsKey(t.id()) ? holders.get(t.id()).number() : 0)).toList();
    }

    /** Those the page may show and start: in a folder of home. */
    private List<Past.Talk> talks() throws IOException {
        return lanes.past().talks().stream().filter(t -> dirs.resolve(t.dir()).isPresent()).toList();
    }

    private Folders folders(String path) throws IOException {
        List<String> recent = new ArrayList<>(dirs.recent());
        List<String> used = new ArrayList<>(lanes.files().lanes().stream().map(Lane::dir).toList());
        // Not the scratch folders programs work in.
        talks().stream().map(Past.Talk::dir).filter(d -> !d.contains("/.")).forEach(used::add);
        for (String dir : used) {
            if (recent.size() < RECENT && !recent.contains(dir) && dirs.resolve(dir).isPresent()) recent.add(dir);
        }
        Dirs.Listing here = dirs.list(path)
                .orElseThrow(() -> new Refused("no folder " + path + " in your home"));
        return new Folders(recent, new Folder(here.path(), here.parent().orElse(""), here.dirs()));
    }

    /** The Markdown files of the usual places that have phases, the newest first. */
    private List<PlanFile> plans(Path dir) throws IOException {
        List<Path> places = new ArrayList<>(PLAN_FOLDERS.stream().map(dir::resolve).toList());
        places.add(dirs.home().resolve(".claude/plans"));
        List<Path> found = new ArrayList<>();
        for (Path place : places) {
            if (!Files.isDirectory(place)) continue;
            try (Stream<Path> inside = Files.list(place)) {
                inside.filter(f -> f.toString().endsWith(".md") && Files.isRegularFile(f)).forEach(found::add);
            }
        }
        found.sort(Comparator.comparingLong((Path f) -> f.toFile().lastModified()).reversed());
        List<PlanFile> plans = new ArrayList<>();
        for (Path file : found) {
            if (plans.size() == PLANS) break;
            try {
                int phases = Phase.read(file).size();
                if (phases > 0) plans.add(new PlanFile(file.toString(), file.getFileName().toString(), phases));
            } catch (IOException e) {
                System.err.println("not a plan: " + file + ": " + e);   // not UTF-8, or not readable
            }
        }
        return plans;
    }

    private List<PlanPhase> phases(Path plan) throws IOException {
        List<Lane> holders = lanes.ofPlan(plan.toString());
        return Phase.read(plan).stream().map(p -> new PlanPhase(p.id(), p.title(), p.ask(), p.after(),
                holders.stream().filter(l -> l.phases().contains(p.id())).map(Lane::label).findFirst().orElse(""))).toList();
    }

    private Talk chat(Lane lane, String since, String before) throws IOException {
        String log = log(lane);
        // A copy has a log of its own only once something was said in it.
        if (log.isEmpty() || !Files.exists(Path.of(log))) {
            log = lanes.files().resumed(lane.number()).map(Resumed::log).orElse("");
        }
        if (log.isEmpty() || !Files.exists(Path.of(log))) return new Talk("", new Chat.Part(0, 0, List.of()));
        Path file = Path.of(log);
        String name = file.getFileName().toString();
        if (since != null) return new Talk(name, Chat.since(file, place(since)));
        return new Talk(name, before != null ? Chat.before(file, place(before)) : Chat.last(file));
    }

    /** Where Claude Code said its session's log is; its last prompt knows better than its start. */
    private String log(Lane lane) throws IOException {
        LaneFiles files = lanes.files();
        int n = lane.number();
        boolean prompted = files.at(n, Signal.PROMPT) > files.at(n, Signal.STARTED);
        String path = files.input(n, prompted ? Signal.PROMPT : Signal.STARTED).path("transcript_path").asText("");
        return path.isEmpty() ? files.input(n, Signal.PROMPT).path("transcript_path").asText("") : path;
    }

    private static long place(String given) {
        if (!given.matches("\\d{1,18}")) throw new IllegalArgumentException("a place in the chat is a number");
        return Long.parseLong(given);
    }

    private static Map<String, Object> changes(Lane lane) {
        Proc files = Lanes.git(lane, "status", "--short");
        Proc diff = Lanes.git(lane, "diff", "--no-ext-diff", "--no-color", "HEAD");
        String text = diff.ok() ? diff.out() : "";
        boolean cut = text.length() > DIFF;
        return Map.of("git", files.ok(), "files", files.ok() ? files.out().stripTrailing() : "",
                "diff", cut ? text.substring(0, DIFF) : text, "cut", cut);
    }
}
