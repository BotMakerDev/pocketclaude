# pocketclaude

Phone access to the Claude Code terminals on a dev box, over Tailscale. The server half of
[botmaker-remote](https://github.com/BotMakerDev/botmaker-remote), the phone app.

**The problem it answers.** Claude Code's Remote Control binds one Claude account; switching accounts with
`cswap` ends the session. So the phone attaches to *terminals*
instead: one tmux window per account, each running `cswap run <slot> -- claude`, and the phone opens
whichever it likes. Nothing switches, so nothing disconnects.

**What it is.** One executable jar. It serves, on the machine's Tailscale address only:

| Route | What |
|---|---|
| `GET /api/sessions` | the tmux windows in session `claude`, each with `running` / `waiting` / `idle`, its `slot`, and that account's `label`, `fiveHour` and `sevenDay` usage % (cswap read at most every 30 s) |
| `POST /api/sessions {slot, cwd}` | open a window running Claude under that `cswap` account, started in `cwd` (a directory under home; home when blank) |
| `POST /api/sessions {slot, continue: true, from: i}` | the same conversation under another account: a new window on `claude --continue` in window `i`'s directory; window `i` keeps running |
| `DELETE /api/sessions/{i}` | close one |
| `GET /api/dirs?path=` | a directory's visible sub-directories, under home only (symlinks resolved) |
| `GET /api/dirs/recent` | the directories sessions started in, newest first (kept beside the token as `recent-dirs`) |
| `POST /api/sessions/{i}/send {text}` or `{key}` | type into one without opening it (quick replies); `key` is one of `Escape Tab BTab Enter Up Down Left Right PageUp PageDown C-c C-d`, anything else is a 400 |
| `POST /api/sessions/{i}/live` | leave scroll (copy) mode if the window is in it; nothing otherwise |
| `GET /api/accounts` | the `cswap` slots and their usage |
| `WS /ws/term/{i}?cols=&rows=` | the terminal itself: a PTY on `tmux attach`, bytes both ways |
| `WS /ws/events` | every state change, as JSON |
| `POST /api/hook` | where Claude Code's own hooks report *turn finished* / *needs an answer* |

Every request carries the pairing token (`X-Botmaker-Token`, `Authorization: Bearer`, or `?token=` on a
WebSocket). The token is created once in `~/.config/botmaker/remote/token` (`0600`) and is in the pairing
URL the server prints, as a QR code, when it starts.

## Security, in one paragraph

This is a shell on your machine. The server therefore **binds the `tailscale0` address and refuses to
start without one**: on the tailnet, the token is a second lock behind WireGuard and your tailnet's ACLs.
`--bind <ip>` overrides that, and it takes a full address on purpose — typing `0.0.0.0` is a decision, and
it should be typed. `--lan` binds the local network address instead (the source of the default route, never a
Docker or Waydroid bridge) and prints a warning at every start: anyone on that Wi-Fi can try the token. Never
expose it through Tailscale Funnel or any public tunnel — the Remote Pilot offers those, a shell does not.

## When the phone cannot connect

```bash
pocketclaude --doctor
```

It binds nothing and checks the chain from this side: tailscaled, the `tailscale0` address, every tailnet
peer with whether it is online and when it was last seen (phones first), the port, tmux and the token file,
then lists what to do. Most often the answer is the phone: Tailscale disconnected there, or Android stopped
it in the background. On the phone, turn on *Settings ▸ Network ▸ VPN ▸ Tailscale ▸ Always-on VPN* and set
Tailscale's battery use to *Unrestricted*. The app shows the same steps when it cannot reach the server.

## Install

**Fedora, RHEL, openSUSE** — add the repository once, then it updates with the rest of the system:

```bash
sudo curl -fsSL -o /etc/yum.repos.d/pocketclaude.repo \
  https://botmakerdev.github.io/pocketclaude/pocketclaude.repo
sudo dnf install pocketclaude
systemctl --user enable --now botmaker-remote
journalctl --user -u botmaker-remote -f          # the pairing URL is in the log
```

**Debian, Ubuntu** — take the apt line from
[the repository page](https://botmakerdev.github.io/pocketclaude/), which prints the snippet that
matches what is published.

**Signing.** The rpm and both repository indexes are signed with the key `botmaker-cli`'s repository
publishes, and the `.repo` turns on `gpgcheck` and `repo_gpgcheck`. [`docs/signing.md`](docs/signing.md) has
the details, including what a machine installed from an unsigned release has to import.

Later: `sudo dnf upgrade pocketclaude` (or apt's equivalent), then `systemctl --user restart
botmaker-remote`. The repository carries the **latest release only** — it is an upgrade channel, not an
archive; every version stays on the Releases page, and
[`pocketclaude.rpm`](https://github.com/BotMakerDev/pocketclaude/releases/latest/download/pocketclaude.rpm)
installs directly with `sudo dnf install ./pocketclaude.rpm`.

The package installs `/usr/bin/pocketclaude`, `/usr/bin/botmaker-remote-hook`, the jar under
`/usr/share/botmaker/` and a systemd **user** unit. It starts nothing: a server that hands out a shell
should listen because somebody enabled it, and it runs as *you* — it needs your PATH, your `~/.claude` and
your tmux server, which a root service would not have. `java` and `tmux` come with it; `tailscale` is
assumed, and `cswap` + `claude` are per-user installs the "new session" screen needs.

**Any Linux, no root** — the same four files under `~/.local`:

```bash
git clone https://github.com/BotMakerDev/pocketclaude && cd pocketclaude
tools/install.sh                 # newest release; or tools/install.sh target/…-all.jar for a local build
systemctl --user enable --now botmaker-remote   # install.sh does this for you
```

Both may be installed at once — the launcher prefers `~/.local/lib/botmaker/pocketclaude-all.jar`,
so a local build shadows the packaged one without uninstalling anything, and `BOTMAKER_REMOTE_JAR=<path>`
beats both.

By hand instead: `java -jar pocketclaude-all.jar [--port 7788] [--bind IP | --lan] [--token-file PATH]
[--ntfy URL] [--big-qr] [--quiet]` prints the QR and serves until killed. The QR uses half-block glyphs,
which an IDE run window (IntelliJ's console pads its lines) tears into stripes — `--big-qr` draws one
full block per module instead, square anywhere.

## Hooks — the "Claude is waiting" badge

A terminal cannot tell a thinking Claude from one waiting for you; Claude Code's hooks can. Add to
`~/.claude/settings.json`:

```json
{
  "hooks": {
    "Stop":             [{ "hooks": [{ "type": "command", "command": "botmaker-remote-hook" }] }],
    "Notification":     [{ "hooks": [{ "type": "command", "command": "botmaker-remote-hook" }] }],
    "UserPromptSubmit": [{ "hooks": [{ "type": "command", "command": "botmaker-remote-hook" }] }]
  }
}
```

The script finds its window from `$TMUX_PANE`, so a Claude that is not in the tmux session `claude` sends nothing,
and never fails the hook when the server is down. It posts to the address the running server wrote in
`~/.config/botmaker/remote/address`, so `--bind`, `--lan` and `--port` need nothing here. A server with its own
`--token-file` writes `address` beside that file: give the hook the same path in `BOTMAKER_REMOTE_TOKEN_FILE`.

A waiting window shows as running again once you press Enter in it from the phone, or once Claude Code reports your
prompt.

**Background notifications** need no push service of ours: install the [ntfy](https://ntfy.sh) app,
subscribe to a topic, and start the server with `--ntfy https://ntfy.sh/<topic>` (in the unit:
`Environment=ARGS=--quiet --ntfy https://ntfy.sh/<topic>`). Every *waiting* event lands as a notification.

**The topic's name is a password.** On ntfy.sh anyone who knows it reads the notifications, which carry Claude's
message (a command, a file, a project's name), and can send you false ones. Make it long and random, for example
`openssl rand -hex 16`, and keep it to yourself. ntfy.sh itself sees the text: with your own ntfy server, give its address
instead.

## Pairing again

A phone that was wiped, a second phone, or a QR nobody scanned in time — the pairing code is not something
the running server has to be stopped to see:

```bash
pocketclaude --pair              # the QR, the URL and the token file; binds nothing
journalctl --user -u botmaker-remote | grep -m1 '^pair:'    # the same URL, from the service's own log
```

`--pair` reads the address the server would bind (`tailscale0`, or `--bind`), the port and the token file,
and prints what a fresh start prints. Nothing is served, so it works while the service is running — which
is the case that matters, since the service holds the port.

**If a start refuses the port**, it now says who has it and what to do: `systemctl --user stop
botmaker-remote.service` to take it over, `--port N` to serve beside it, or `--pair` if the code was all
that was wanted.

The token itself is `~/.config/botmaker/remote/token`. Deleting it and restarting the server mints a new
one — every paired phone then has to scan again, which is how a leaked URL is revoked.

## Sessions

```bash
tmux new -d -s claude -n main 'cswap run 1 -- claude'       # one window per account, or
tmux new-window -t claude -n other 'cswap run 2 -- claude'    # … the app's ＋ button does the same
```

The phone attaches through a **session of its own** that holds only the window it opened (`tmux link-window`),
so opening window 2 on the phone does not swap the desktop terminal to window 2. The view is destroyed when the
phone detaches, and ends when the window closes: the app then goes back to the list and says so.

## Lanes — work that goes on by itself

`lanes` is a command of its own in the same package. It needs `tmux`, `cswap` and `claude`, not the server.

```bash
lanes new "Fix the login page"     # a free session in this folder, shown here; Ctrl-b then d leaves it running
lanes past login                   # your conversations with an AI, in any folder, that have this word
lanes resume 3f2a                  # goes on with one here, by the beginning of its id; --copy leaves it as it is
lanes add plan.md --phases 1-4     # a lane: these phases, one after the other
lanes start 2                      # it works alone, a new session for each phase
lanes                              # what runs, and what needs you
lanes answer 2 1                   # its question's first option; words work too
lanes answer 2 yes                 # allow the command it waits with; `no "why"` refuses it
lanes stop 2                       # smoothly: a lane after its phase, a session after its turn
```

**`lanes serve` is all of it as a page**, for a phone or a browser: every session as a chat, what waits for you on top, and
*New* to start a session or a plan in any folder of your home, found by its name. *Resume* lists the conversations you had
with Claude Code or Codex in any folder, and goes on with one of Claude's; for one of Codex it shows the command to type.
One still open in a terminal is ended there first, or gone on with as a copy. Open the address it prints, or scan its code. It is served
on this computer's Tailscale address and nowhere else, port 7789; `--bind` and `--port` change that. The address holds the
key (`~/.config/botmaker/lanes-token`): whoever has it can start and lead your sessions. Ctrl-c ends the page only.

A plan is Markdown whose phases are headings: `## Phase 2 — title (ask) (after 1)`. `(ask)` makes the session ask you
before it decides, and `(after 1)` makes it wait for phase 1, in whatever lane that is.

- **Accounts.** Each phase starts on the account with the most room: under 80% of its 5 hours and 90% of its 7 days. When
  none has room, it waits. The account that is your default login is left to you. `--account 3` picks one for a session.
- **Limits.** `~/.config/botmaker/lanes.json` changes them:
  `{"maxLanes": 3, "fiveHour": 80, "sevenDay": 90, "useActiveLogin": false, "accounts": {"3": 50}}`.
- **What a lane may do.** It runs in Claude Code's `auto` permission mode, and is told to commit, merge and push on its
  own. It is told to ask before a force push, a release, or deleting outside the project: an instruction, not a lock.
- **What needs your yes.** Whatever Claude asks permission for shows in `lanes`, whole, and `lanes answer` replies; the
  dialog in its terminal works too. A `PreToolUse` hook of yours can ask for risky commands. If it also adds them to the
  file `$HARNESS_ASKED`, as lines of `{"command": "…", "why": "…", "final": false}`, a second Claude with no tools looks first
  at each that is one git command on the session's own folder, on the lane's account. It allows one only when git shows that nothing would be lost. `"final": true` always
  waits for you. `"reviewer"` in `lanes.json` names its model (`"sonnet"`); `""` turns it off.
- **How a phase ends.** The session must write a handoff note (`.handoff/lane-2.md`), and pass `--check "command"` if the
  lane has one. A phase that ends without that shows as interrupted, and is never started again by itself.
- **In Orca.** [Orca](https://github.com/stablyai/orca) has one Claude account at a time. Give its Claude agent the command
  `lanes-claude` instead of `claude`, and each chat gets the account with the most room when it starts, so chats on several
  accounts run at once. A chat keeps its account while that is under the limits above,
  and otherwise moves the next time its Claude starts.
- **A plan as chats in Orca.** With `"orca": "orca-ide"` in `lanes.json` (Orca's command on this computer) and the command
  above, each phase of a plan is a chat in Orca, so it is followed and answered from Orca's phone app too. The session asks
  with Claude's own question menu; `lanes` and `lanes answer` show and answer it as well. A phase whose account reaches its
  limit goes on on another that has room. Closing the chat interrupts the lane; a lane whose own terminal ended takes its
  chat up again with `lanes start`. A finished phase's chat stays there to read, with its Claude ended.
  What such a chat may do without asking is Orca's permission setting, not the lane's: set it to `auto`, as a lane in a
  terminal has.
- **Closing.** Closing the terminal ends nothing. A reboot does: `lanes start` goes on, a session with its conversation.
- **From a checkout.** `mvn package && tools/lanes-dev.sh serve` runs the build with nothing installed. It runs a copy, so a
  session may rebuild this program while it runs.

## Releasing

From the umbrella: `sluice release --pocketclaude <version>`. The GitHub Release carries
`pocketclaude-all.jar` under a stable name, which is what `tools/install.sh` downloads.
