# CLAUDE.md — pocketclaude

Guidance for Claude Code working in this module. The umbrella's `CLAUDE.md` is the map; this is what is
true here.

## What it is

The server half of the phone app `botmaker-remote`: one executable jar that serves the tmux session
`claude` — one window per Claude account, each `cswap run <slot> -- claude` — to a phone over the
Tailscale address. `README.md` is the operator's document and lists the routes; this file is the rules.

**A program, not a library.** Nothing resolves it as a dependency, JitPack never builds it, and the GitHub
Release's three assets — `pocketclaude-all.jar`, `.rpm`, `.deb`, all unversioned names — are the
artifact. It depends on nothing of ours: Javalin, pty4j, Jackson, ZXing. Reactor position after
`botmaker-cli`; released with `sluice release --pocketclaude <version>` from the umbrella. **Renamed from
`botmaker-remote-server` (to `botmaker-remote-claude`, then `pocketclaude`) on 2026-11-27** (the user's call; it
serves Claude Code, not any terminal): the package `replaces`/`provides`/`conflicts` both old names so dnf/apt swap it, the systemd unit and `~/.config/botmaker/remote/`
keep their names, and the Java package stays `com.botmaker.remote`.

**Packaged with nfpm, not jpackage** (`packaging/nfpm.yaml`) — `botmaker-cli`'s argument, and its rpm
signing rules: a headless jar with no desktop presence gains nothing from a bundled runtime, and dnf checks
a package's own signature where apt trusts a signed index. The dnf/apt repository on Pages
(`.github/scripts/build-repo.sh`) is that repository's script with the names changed; **the reasoning lives
there and is not copied here**. It is its own index rather than a shared one, because a Pages site is built
from the artifacts of the release that triggered it.

**The rpm and both repository indexes are signed**, with the key `botmaker-cli` publishes: the three secrets are the
`BotMakerDev` organization's (2026-09-19). `build-repo.sh` keeps its unsigned branch for a build that has no secrets,
such as a fork's, and every snippet that branch publishes says it is unsigned — what must not happen is the shape the
cli hit: checks turned off while the page still reads as if something was verified. **`docs/signing.md` is the
procedure**, run by the maintainer from their own keyring; no assistant session ever reads a secret value.

**The unit names the command, never a jar.** `packaging/pocketclaude` resolves the jar
(`$BOTMAKER_REMOTE_JAR` → `~/.local/lib/botmaker/` → `/usr/share/botmaker/`), so the package and
`tools/install.sh` share **one** `botmaker-remote.service` — a second copy of a unit is two descriptions of
one service. It is a **user** unit and the package enables nothing: this program hands out a shell and runs
`cswap`/`claude` as the operator, so it is their process and their decision to start it.

## The rules

- **Binds the tailnet or nothing** (`Tailnet`). This is a shell on the operator's machine; the token is a
  second lock behind WireGuard, never the only one. `--bind` is the typed override, and `--lan` (`Lan`) the
  named one, with a warning at every start. Never add Funnel or any public tunnel (the user's rule,
  2026-09-29: the Pilot may have them, a shell may not). `--doctor` (`Doctor`) binds nothing and reads
  `tailscale status --json` for each peer's online and last-seen state.
- **The QR is a function of the address, the port and the token file — never of a socket** (`--pair`,
  2026-09-17). The packaged unit runs `--quiet` and holds the port, so a question that needed the server
  stopped to be answered was the one question it must not need. `--quiet` suppresses the QR block and keeps
  the `pair:` line, so the journal answers it too. A refused bind names its holder (`Ports`) and the three
  ways out, because Jetty's own failure names neither the port nor the program.
- **cswap's usage is cached 30 s** (`Cswap.Cached`, 2026-11-27): `cswap list` takes seconds and each window row
  carries its account's label and 5h/7d %. A failed read keeps the last good list. This is cswap only; the rule
  below is about tmux. A window's slot is its `@slot` option, set by `Tmux.create`, so a rename keeps it.
- **tmux is the truth, nothing is cached.** `Tmux.list()` runs `tmux` every time a screen is drawn; the
  only state held is `Activity` (the last hook per window), and losing it costs a badge.
- **A phone attaches to a view, not to the session** (`Tmux.openView`): a session of its own that holds only
  that window, linked by tmux's id (`@3`) at the index it has in `claude`, `destroy-unattached` set *after* attaching
  (set before, tmux destroys it on the spot). Never a grouped session (until 2026-12-25): it holds every window, so
  tmux moves it to another one when its own closes. A window that closes ends its view, and the socket closes with
  4404; an attach that ends with the window still open closes it with 1000. 4404 is final for the app, so it is sent
  only when tmux said the window is missing (`Proc.refused`), never when tmux did not answer (1011). A window can be in two sessions, so a
  script that wants its index asks the session `claude` by name (`tools/claude-hook.sh`).
- **The wire interprets nothing** (`Terminal`): bytes both ways; xterm.js on the phone is the terminal.
- **The phone's view is locked** (2026-11-27, `Tmux.attachCommand`): `prefix` and `prefix2` `None` and `status off`,
  session options set after attaching, never `-g`. A keystroke from the phone is then never a tmux command, so it
  cannot switch window, open one or detach. A root-table binding in the operator's own `tmux.conf` (`bind -n`) still
  applies; `tools/lab.sh` shows the result on a clean config. Restart of a closed window was dropped: Claude exiting
  closes its window and the app already says so.
- **The phone's view has `mouse on`, and only it** (2026-09-29, `Tmux.attachCommand`): set on the view after
  attaching, like `destroy-unattached`; `mouse` is a session option, so a desktop client on `claude` keeps
  its own. It is what lets the app's finger drag (sent as SGR wheel reports) scroll tmux's history —
  tmux draws on the alternate screen, which has no scrollback. Verified by hand on a private `-L` socket.
- **A session starts in a directory under home, nothing else** (`Dirs`): the requested path is resolved with
  `toRealPath`, so `..` and a symlink out of home are both refused; the recent list is `recent-dirs` beside
  the token, a convenience that loses nothing when lost.
- **Every route wants the token** (`Routes.tokenOf`), including the hook — the hook script reads it off
  the same file. The one request let through is a CORS preflight (`Routes.needsToken`), which cannot carry
  it and reaches no route; CORS is granted to the app's WebView origin `https://localhost` only
  (`Routes.APP_ORIGIN`), never to any host (2026-09-29: without it every fetch read as "Failed to fetch").
- **A window's state is kept under `Tmux.WindowId`** (2026-12-25), the tmux server's pid and `#{window_id}`: an index
  goes to the next window, and a new tmux server numbers its windows from `@0` again. The wire keeps the index, resolved
  when it arrives. Of what the phone sends, only Enter marks a window as running (`Routes.answers`): a terminal also
  sends scroll reports and replies nobody typed.
- **A running server writes its `host:port` in `address` beside the token** (`BoundAddress`, 2026-12-25), for the hook,
  and removes it as it ends. Of two servers with one token file, the last to start has the hook.
- **No external command is waited for past its timeout** (`Proc`, 2026-12-25): one still running is stopped, with what it
  started. Its output is read on another thread, since a command that hangs keeps it open. What a command that has ended
  left running with its output open is no longer waited for, but goes on.
- **A file that holds a secret is written by `PrivateFile`**, which creates it owner-only.
- **`tools/install.sh` moves a new jar into place and restarts the service** (`tools/install-test.sh`): a running server
  reads its classes from the jar it holds open.
- Only `TmuxTest` runs tmux, and `ProcTest` runs `sh` and `sleep`; no other test spawns a process. `TmuxTest` has a
  real tmux on the `TMUX_TMPDIR` the pom gives the tests, under `target`, and with no `TMUX`. It skips itself without them, so a run from an IDE never reaches the operator's `claude`. `ParsingTest` holds the text formats read (tmux, cswap, ip addr and route, `ss`,
  `tailscale status --json`) and the option parsing;
  `TokenTest` the token and its file, `GuardsTest` the keys, `ActivityTest` the activity state. **`tools/lab.sh`
  checks what keys do to the phone's view** (2026-11-27): a throwaway tmux server on its own `TMUX_TMPDIR`, never the
  operator's `claude`; run it after any change to `Tmux.openView` or `Tmux.attachCommand`, and keep its copy of the attach command
  in step. `tools/hook-test.sh` checks the hook's JSON, address and window with a fake `curl`, the window on a tmux
  server of its own.
- **`send`'s `key` is a closed set** (`PhoneKey`, 2026-11-27): `tmux send-keys` takes any key name, a prefix
  included, so an open string would let a request do what a locked view must not. Typed text goes through
  `Tmux.type`, literally, after the window left its scrolled-back view.
- **A WebSocket's token is checked in `wsBeforeUpgrade`** (2026-12-24, `SocketTokenTest`): the handshake is answered 401.
  The test's server is on the loopback and its terminal windows are never numbers, so it reaches no tmux.
- **`lanes` is a second program in the same jar** (2026-12-25, package `lanes`, `RemoteServer.main`'s first word): it
  shares no state with the server, and only `lanes serve` opens a port. Each lane is a tmux session on a tmux server of its own
  (`-L lanes`), running `lanes run N`; there is no daemon. State is JSON files under `~/.local/state/botmaker/lanes`, one
  writer each, and any screen of the lanes reads those. A lane with no plan is a free session.
- **The loop decides nothing about the work**: it answers no question, never starts a half-done phase again by itself, and
  types nothing into a free session but `/exit`, once asked. What the signals mean is `Watch`, which is pure
  (`WatchTest`). Claude's hooks reach a lane through `--settings`; nothing in `~/.claude` changes.
- **A yes is the user's, or the reviewer's on a command that can only lose local work** (2026-12-25). `PermissionHook` waits
  beside Claude's own dialog, and the first answer counts. It never waits in `PreToolUse`: that hides the dialog. Only the
  guard's note (`Flagged`) sends a command to `Reviewer`, and only one plain git command on the session's own folder, which
  is all its facts cover; one with no note, or a `final` one, goes to the user. Whatever is not a clear verdict is a no.
  `lanes answer` replies only to what `lanes` last showed, and never from inside a Claude session.
- **The page (`Page`) holds no state and decides nothing** (2026-12-25): what it and the command both do is in `Lanes`. The
  chat is read from Claude Code's own session log (`Chat`), never from the terminal's screen. An answer from the page names
  the request it is for (`asked`). Same bind rule as the server, with a token of its own, sent in a header and put after
  the `#` of the address, which no browser sends. `page.js` sets text, never HTML, and the policy allows no inline script or style.
  `lanes serve` refuses to start inside a Claude session, since its key answers requests. That stops slips, not evasion: a
  session runs as the user and could read the key's file.
- **One conversation, one Claude** (2026-12-25, `Past`, `Lanes.resume`): one open in a terminal or held by a lane is refused,
  or gone on with as a copy. What is open is read from Claude Code's own notes (`sessions/<pid>.json`), of every account. A
  conversation is only ever one `Past` listed, never an id a request made up. A dialog Claude shows as it starts cannot be
  answered from the page, so `Runner` turns each off (the browser's, the old conversation's summary).
- **`packaging/lanes-claude` stands in for `claude` in another program** (2026-12-25; Orca's *Command* for its Claude agent):
  `lanes account <conversation>` chooses (`Accounts.forChat`), the script ends as `cswap run`. It never waits for room, since
  somebody waits for the chat. What it chose is in `chats.json`, and counts as use for ten minutes (`Busy`), for lanes too.
- **A plan's phase can be a chat in Orca** (2026-12-25, `Settings.orca`, `Orca`, `OrcaPhase`; free sessions stay in tmux).
  The loop still runs in tmux and only the session moves. Orca gives its own `--settings`, so the hooks go in as a plugin
  (`SessionSettings.writePlugin`), which `lanes account` hands to `lanes-claude` with the rest of the command, one word a line.
  Orca cannot tell a Claude it starts whose it is: the lane notes `orca.json` before the launch, and the first new
  conversation in its folder within two minutes takes it, under the lock. So only one lane waits in a folder at a time, and a
  chat the user opens there in those seconds would be taken for the lane's. The chain down to Claude stays `exec`: its process
  is found by Claude's own note. An Orca that does not answer is never read as a closed chat.
- **No API key and no account address in a lane**: `Runner.isNotTheSessions` drops the key, and an account is its slot.
  `tools/lanes-test.sh` runs the whole with a real tmux and a fake `cswap`; run it after any change there.

## Building

```bash
mvn verify                                   # here
java -jar "$(ls -1t target/pocketclaude-*-all.jar | head -1)" --port 7799 --token-file /tmp/t --quiet
```

Pins: `maven-compiler-plugin` 3.11.0, `maven-shade-plugin` 3.5.1 — the same set as the rest of the
reactor, so one fact is kept once.
