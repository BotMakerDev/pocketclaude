# Changelog

All notable changes to `pocketclaude` (until 2026-11-27 `botmaker-remote-server`, then `botmaker-remote-claude`).

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this module uses
[semantic versioning](https://semver.org/). `sluice release` refuses to cut a version with no section here.

## [0.5.2] — 2026-12-26

### Fixed

- A session whose terminal was killed is always shown as interrupted, and no longer now and then as stopped.

## [0.5.1] — 2026-12-26

### Added

- **The `lanes` command**: runs a plan's phases on their own, several lanes at once, each phase on the Claude account with
  the most room. It also opens free sessions to talk to, which go on under another account when started again. `lanes`
  shows what runs and what waits for an answer; `stop` ends a lane after its phase.
- **`lanes serve` shows and leads the lanes from a phone or a browser**, on the Tailscale address: each session as a chat,
  questions and permission requests as buttons, and new sessions and plans started from any project.
- **A conversation begun in any terminal goes on in the lanes**: *Resume* on the page, `lanes past` and `lanes resume` in a
  terminal. They list what you said to Claude Code and to Codex in every folder; only Claude's can be gone on with here.
- **The page finds a project by its name**, in any folder of your home.
- **`lanes answer` allows or refuses what Claude asks permission for**, and answers its question menus, with no need to open
  its terminal. A command a hook flagged as risky is looked at by a second Claude first, which allows it only when nothing
  would be lost.

- **`lanes-claude` gives each chat of another program an account of its own.** Set as the Claude command in Orca, it starts
  every chat on the account with the most room, so chats on several accounts run at the same time.
- **A plan's phases can run as chats in Orca**, followed and answered from its phone app: `"orca"` in `lanes.json` names
  Orca's command. A phase whose account reaches its limit goes on on another one, and a lane started again takes up the
  chat it had.

### Changed

- Jackson is 2.22.4, the version Studio uses.
- The README says how to choose the name of the ntfy topic: long and random, since whoever knows it reads the messages.
- The rpm and the deb are built with a fixed version of `nfpm`, checked against its sum.

### Fixed

- **A phone's terminal shows its own window and no other.** Its view holds only that window. When the window closes the
  view ends, and the terminal's WebSocket closes with 4404; it does so too for a window that is already closed.
- `botmaker-remote-hook` reports a window's index in the session `claude`, and nothing for a Claude in another tmux
  session.
- **A new window starts with no badge.** What the hooks said of a window is kept under tmux's id of it, no longer under
  its index, which the next window takes over. `POST /api/hook` for a window that is not there is a 404.
- **The hook reaches a server started with `--bind`, `--lan` or `--port`.** A running server writes the `host:port` it
  bound in `address`, beside the token, and `botmaker-remote-hook` posts there. `BOTMAKER_REMOTE_PORT` still sets the
  port by hand.
- **A waiting window stays waiting until the phone presses Enter in it**, or a hook reports a prompt. Scrolling it by
  finger, a key other than Enter, or what the phone's terminal answers by itself no longer shows it as running.
- **Update the server**: this version is needed to stay safe on a shared network.
- **`POST /api/sessions/{i}/send` with a text returns a scrolled-back window to the live screen first**, so the reply
  reaches Claude.
- `botmaker-remote-hook` gives curl the token through a pipe. A computer that runs `tools/install.sh` needs it run
  again to have this version.
- **A command that hangs is stopped at its timeout**, with what it started. A `cswap list` stuck on the network no longer
  keeps the app's list of sessions from loading.
- **`tools/install.sh` run again updates the running server**: it moves the new jar into place and restarts the service.
  A download that breaks off leaves the installed jar as it was.
- `GET /api/accounts` answers from the same 30-second reading as the list of sessions.
- The token file is kept to its owner at every start, and the server says so when it cannot be.
- `--port`, `--bind`, `--token-file` and `--ntfy` without a value say which option lacks it.

## [0.5.0] — 2026-11-30

### Fixed

- **The phone's terminal can no longer leave its window.** Its view of the session has no tmux prefix and no status
  line (session options, so the desktop's terminal keeps both): `C-b n`, `C-b 1`, `C-b c`, `C-b d` and `C-b :` do
  nothing, and there is no status bar to tap. Scrolling by finger still works. Checked by `tools/lab.sh`.
- **`POST /api/sessions/{i}/send` presses only the keys the phone's key bar has** (`PhoneKey`: `Escape Tab BTab Enter
  Up Down Left Right PageUp PageDown C-c C-d`); any other `key`, a tmux prefix included, is a 400. It was passed to
  `tmux send-keys` as written.
- A window index that is not a non-negative integer is a 400 on `send` and `DELETE`, and closes the terminal socket
  with 4400, instead of a 500.
- **`botmaker-remote-hook` posts valid JSON whatever Claude puts in the message** (quotes, backslashes, newlines,
  tabs): it builds the body with `jq` when present, and `tools/hook-test.sh` (run by CI) checks six inputs.

### Added

- **`POST /api/sessions {slot, continue: true, from: <window>}` continues a conversation under another account**:
  a new window runs `cswap run <slot> -- claude --continue` in the directory window `from` is in (still checked
  to be under home); the old window keeps running. `cswap run` shares `projects/` across accounts by default
  (`run.shareHistory`), which is what lets `--continue` find the conversation.
- **Each window in `GET /api/sessions` names its account**: `slot` (kept in the window's `@slot` option, so a rename
  keeps it; empty for a window not opened here) and `account {label, fiveHour, sevenDay}`. `cswap list` is read at
  most every 30 s, and a failed read keeps the last good list.
- `POST /api/sessions/{i}/live` leaves copy-mode when the window is in it and does nothing otherwise (`if-shell -F
  '#{pane_in_mode}'`), so the app's ⤓ never sends `Escape` or `q` into Claude.
- `tools/lab.sh`: a throwaway tmux server and a phone-style view of it, to try what each keystroke does. It shows
  what each keystroke does to the view (`C-b n/1` changed window, `C-b c` added a window to the desktop's session,
  `C-b d` detached before the lock above).

### Changed

- **Renamed to `pocketclaude`** (from `botmaker-remote-server`, then `botmaker-remote-claude`): the repository,
  Maven artifact, jar, rpm/deb, `pocketclaude` command and package repository. The rpm/deb
  `replaces`/`provides`/`conflicts` both old names, so `dnf`/`apt` swap it; re-add the `.repo` file from the new
  address (`pocketclaude.repo`).
- **Renamed `botmaker-remote-server` → `botmaker-remote-claude`** (earlier, same day): see the entry above.
  The rpm/deb `replaces`/`provides`/`conflicts` the old
  package, so `dnf`/`apt` swap it. The systemd unit (`botmaker-remote`), the `botmaker-remote-hook` command and
  `~/.config/botmaker/remote/` keep their names, so a paired phone and an enabled unit keep working after the
  upgrade (restart the unit: `systemctl --user restart botmaker-remote`).

## [0.4.0] — 2026-11-21

### Changed

- Every file states its license and copyright by REUSE (`REUSE.toml`, `LICENSES/`), every Java source starts with
  its SPDX header, and the `reuse` workflow checks both on each push.
- Licensed under PolyForm Noncommercial 1.0.0, copyright LiQiyeDev: free for any noncommercial use, commercial use
  needs a license from LiQiyeDev. Releases up to v0.3.0 stay CC0 1.0.

No source changes since v0.3.0; re-released for updated upstream pins.

No source changes since v0.2.2; re-released for updated upstream pins.

No source changes since v0.2.1; re-released for updated upstream pins.

No source changes since v0.2.0; re-released for updated upstream pins.

### Changed

- The pom carries a real version instead of the cosmetic `0.0.0-SNAPSHOT`; CI finds the shaded jar by
  pattern (umbrella `docs/refactor/43-real-versions.md`). The release assets keep their unversioned names.
- The reactor coordinate is `com.github.BotMakerDev:botmaker-remote-server` (was `com.github.LiQiyeDev`).
  Nothing resolves it; the release assets are unchanged.

No source changes since v0.1.2; re-released for updated upstream pins.

### Added

- **A new session starts in a directory the phone picks.** `POST /api/sessions` takes `cwd`, passed to tmux
  as `-c`; it must be a directory under the operator's home (real path, so `..` and symlinks out of home are
  refused) and is home when blank, so an older app still works. `GET /api/dirs?path=` lists a directory's
  visible sub-directories for the app's browser, and `GET /api/dirs/recent` the last eight directories used,
  kept in `recent-dirs` beside the token.

### Fixed

- **Claude Code's output can be scrolled from the phone.** tmux draws on the alternate screen, which has no
  scrollback, so the terminal had nothing to scroll. The phone's own view of the session now has tmux's
  `mouse` on (the desktop's session keeps its setting), and a wheel report scrolls the pane's history.

## [0.3.0] — 2026-10-18

No source changes since v0.2.2; re-released for updated upstream pins.

No source changes since v0.2.1; re-released for updated upstream pins.

No source changes since v0.2.0; re-released for updated upstream pins.

### Changed

- The pom carries a real version instead of the cosmetic `0.0.0-SNAPSHOT`; CI finds the shaded jar by
  pattern (umbrella `docs/refactor/43-real-versions.md`). The release assets keep their unversioned names.
- The reactor coordinate is `com.github.BotMakerDev:botmaker-remote-server` (was `com.github.LiQiyeDev`).
  Nothing resolves it; the release assets are unchanged.

No source changes since v0.1.2; re-released for updated upstream pins.

### Added

- **A new session starts in a directory the phone picks.** `POST /api/sessions` takes `cwd`, passed to tmux
  as `-c`; it must be a directory under the operator's home (real path, so `..` and symlinks out of home are
  refused) and is home when blank, so an older app still works. `GET /api/dirs?path=` lists a directory's
  visible sub-directories for the app's browser, and `GET /api/dirs/recent` the last eight directories used,
  kept in `recent-dirs` beside the token.

### Fixed

- **Claude Code's output can be scrolled from the phone.** tmux draws on the alternate screen, which has no
  scrollback, so the terminal had nothing to scroll. The phone's own view of the session now has tmux's
  `mouse` on (the desktop's session keeps its setting), and a wheel report scrolls the pane's history.

## [0.2.2] — 2026-10-12

No source changes since v0.2.1; re-released for updated upstream pins.

No source changes since v0.2.0; re-released for updated upstream pins.

### Changed

- The pom carries a real version instead of the cosmetic `0.0.0-SNAPSHOT`; CI finds the shaded jar by
  pattern (umbrella `docs/refactor/43-real-versions.md`). The release assets keep their unversioned names.
- The reactor coordinate is `com.github.BotMakerDev:botmaker-remote-server` (was `com.github.LiQiyeDev`).
  Nothing resolves it; the release assets are unchanged.

No source changes since v0.1.2; re-released for updated upstream pins.

### Added

- **A new session starts in a directory the phone picks.** `POST /api/sessions` takes `cwd`, passed to tmux
  as `-c`; it must be a directory under the operator's home (real path, so `..` and symlinks out of home are
  refused) and is home when blank, so an older app still works. `GET /api/dirs?path=` lists a directory's
  visible sub-directories for the app's browser, and `GET /api/dirs/recent` the last eight directories used,
  kept in `recent-dirs` beside the token.

### Fixed

- **Claude Code's output can be scrolled from the phone.** tmux draws on the alternate screen, which has no
  scrollback, so the terminal had nothing to scroll. The phone's own view of the session now has tmux's
  `mouse` on (the desktop's session keeps its setting), and a wheel report scrolls the pane's history.

## [0.2.1] — 2026-10-10

No source changes since v0.2.0; re-released for updated upstream pins.

### Changed

- The pom carries a real version instead of the cosmetic `0.0.0-SNAPSHOT`; CI finds the shaded jar by
  pattern (umbrella `docs/refactor/43-real-versions.md`). The release assets keep their unversioned names.
- The reactor coordinate is `com.github.BotMakerDev:botmaker-remote-server` (was `com.github.LiQiyeDev`).
  Nothing resolves it; the release assets are unchanged.

No source changes since v0.1.2; re-released for updated upstream pins.

### Added

- **A new session starts in a directory the phone picks.** `POST /api/sessions` takes `cwd`, passed to tmux
  as `-c`; it must be a directory under the operator's home (real path, so `..` and symlinks out of home are
  refused) and is home when blank, so an older app still works. `GET /api/dirs?path=` lists a directory's
  visible sub-directories for the app's browser, and `GET /api/dirs/recent` the last eight directories used,
  kept in `recent-dirs` beside the token.

### Fixed

- **Claude Code's output can be scrolled from the phone.** tmux draws on the alternate screen, which has no
  scrollback, so the terminal had nothing to scroll. The phone's own view of the session now has tmux's
  `mouse` on (the desktop's session keeps its setting), and a wheel report scrolls the pane's history.

## [0.2.0] — 2026-10-10

### Changed

- The pom carries a real version instead of the cosmetic `0.0.0-SNAPSHOT`; CI finds the shaded jar by
  pattern (umbrella `docs/refactor/43-real-versions.md`). The release assets keep their unversioned names.
- The reactor coordinate is `com.github.BotMakerDev:botmaker-remote-server` (was `com.github.LiQiyeDev`).
  Nothing resolves it; the release assets are unchanged.

No source changes since v0.1.2; re-released for updated upstream pins.

### Added

- **A new session starts in a directory the phone picks.** `POST /api/sessions` takes `cwd`, passed to tmux
  as `-c`; it must be a directory under the operator's home (real path, so `..` and symlinks out of home are
  refused) and is home when blank, so an older app still works. `GET /api/dirs?path=` lists a directory's
  visible sub-directories for the app's browser, and `GET /api/dirs/recent` the last eight directories used,
  kept in `recent-dirs` beside the token.

### Fixed

- **Claude Code's output can be scrolled from the phone.** tmux draws on the alternate screen, which has no
  scrollback, so the terminal had nothing to scroll. The phone's own view of the session now has tmux's
  `mouse` on (the desktop's session keeps its setting), and a wheel report scrolls the pane's history.

## [0.1.2] — 2026-09-29

### Added

- **A new session starts in a directory the phone picks.** `POST /api/sessions` takes `cwd`, passed to tmux
  as `-c`; it must be a directory under the operator's home (real path, so `..` and symlinks out of home are
  refused) and is home when blank, so an older app still works. `GET /api/dirs?path=` lists a directory's
  visible sub-directories for the app's browser, and `GET /api/dirs/recent` the last eight directories used,
  kept in `recent-dirs` beside the token.

### Fixed

- **Claude Code's output can be scrolled from the phone.** tmux draws on the alternate screen, which has no
  scrollback, so the terminal had nothing to scroll. The phone's own view of the session now has tmux's
  `mouse` on (the desktop's session keeps its setting), and a wheel report scrolls the pane's history.

## [0.1.1] — 2026-09-29

### Fixed

- The phone app could not reach the server: every request failed with "Failed to fetch". The app's WebView
  sends a CORS preflight first, and the server refused it with 401 and no CORS headers. The server now
  grants CORS to the app's origin (`https://localhost`) only, and lets the preflight through without the
  token. Every other request still needs the token.

## [0.1.0] — 2026-09-29

### Added

- **`--doctor`** says why a phone cannot reach the server, from this machine: tailscaled's state, the
  `tailscale0` address, every tailnet peer with whether it is online and when it was last seen (phones first),
  the port, tmux and the token file, then what to do. It binds nothing.
- **`--lan`** binds the local network address (the default route's source; Docker, Waydroid and other
  bridges are skipped) and warns at every start that the token is then the only lock. It cannot be combined
  with `--bind`. There is still no public-tunnel option.

### Changed

- The README's and the parsing fixture's tmux window naming example now reads `main` and `account 1`
  instead of naming a specific account.

## [0.0.8] — 2026-09-21

### Changed

- The README's and the parsing fixture's tmux window naming example now reads `main` and `account 1`
  instead of naming a specific account.

## [0.0.7] — 2026-09-19

### Changed

- The refusal to start without a `tailscale0` address now says when tailscaled still reports one
  (`tailscale ip -4`): the daemon lost its interface configuration, usually after starting while the
  network was down, and `sudo systemctl restart tailscaled` restores it. The server still binds the
  tailnet or nothing.

## [0.0.6] — 2026-09-19

### Changed

- **The package page looks like the rest of the project, and its commands copy.** The stylesheet and the
  copy button come from `botmakerdev.github.io/assets/`, the organization's front page — the same origin
  this site is served from — rather than from a `<style>` block repeated in four repositories, and the page
  links to that front page, where one command installs every BotMaker tool at once. The unsigned-repository
  notice, the repository itself and the snippets are untouched.

## [0.0.5] — 2026-09-19

### Changed

- **`docs/signing.md` leads with `tools/signing-secret.sh`**, including the organization-wide form that
  sets the three secrets once for every repository, and keeps the by-hand Seahorse export underneath as
  the explanation of what the script does.
- **Every address is `BotMakerDev`'s**: the dnf/apt repository is served from
  `botmakerdev.github.io/botmaker-remote-server`, and the README's clone, release-asset and phone-app links
  name the organization the repository moved into on 2026-09-18. The signing secrets are the
  organization's now, so this repository signs its next release without a step of its own.

## [0.0.4] — 2026-09-18

### Added

- **`--pair` prints the pairing QR without binding anything.** The packaged unit runs `--quiet` and holds
  port 7788, so the only way to see a QR code was to stop the very server the code pairs with. The QR is a
  function of the address, the port and the token file — never of a socket — so `--pair` reads those three
  and prints the same block a fresh start prints.

### Changed

- **`docs/signing.md` says how this repository gets signed**, with the key `botmaker-cli`'s Pages site
  already publishes (`5300F1BC092474AC`): the three secrets, how to export the key without it passing
  through a terminal, the re-run that republishes the site, and what an already-installed machine must
  import once `gpgcheck` goes on. No workflow changed — it takes the signed branch the moment the secrets
  exist.
- **A refused bind is a sentence.** `Could not bind <address>:<port>`, who holds it (`ss -ltnp`, so
  `java (pid 247245)` rather than nothing), and the three ways out: stop the service, `--port N`, or
  `--pair`. Jetty's stack trace named neither the port nor the program.
- **`--quiet` keeps the `pair:` line** and drops the QR block only, so
  `journalctl --user -u botmaker-remote` is a second way to pair again.
- **The release and Pages jobs run on the Node 24 action majors** (`checkout@v7`, `setup-java@v6`,
  `upload-artifact@v7`, `download-artifact@v8`, `configure-pages@v6`, `upload-pages-artifact@v5`,
  `deploy-pages@v5`). GitHub was forcing the Node 20 versions onto Node 24 and `setup-java@v4` no longer
  receives updates. No input changed; `download-artifact@v8` now fails a download whose digest does not
  match, which is the verdict the rpm and the deb want.

## [0.0.3] — 2026-09-17

No source changes since v0.0.2; re-released for updated upstream pins.

No source changes since v0.0.1; re-released for updated upstream pins.

### Added

- **`sudo dnf install botmaker-remote-server`** — a dnf and an apt repository on GitHub Pages
  (`.github/scripts/build-repo.sh`, `botmaker-cli`'s script with the names changed), so the server arrives
  and updates with the rest of the system rather than by downloading a file. The repository carries the
  latest release only; the signing key is the one `botmaker-cli`'s repository already publishes. A separate
  index from the cli's rather than one serving both: a Pages site is built from the artifacts of the
  release that triggered it, so a shared index would make two repositories able to break each other.
  **It is published unsigned for now**, and says so: the `.repo` sets `gpgcheck=0`/`repo_gpgcheck=0`, the
  apt line is `[trusted=yes]`, and the page states that nothing verifies where a package came from. Setting
  `GPG_KEY_ID`, `GPG_PASSPHRASE` and `GPG_PRIVATE_KEY` on the repository signs the rpm and both indexes on
  the next release and switches every snippet to the verified form; nothing else changes.
- **An rpm and a deb** (`packaging/nfpm.yaml`, one description for both, like `botmaker-cli`'s):
  installing the package puts `/usr/bin/botmaker-remote-server`,
  `/usr/bin/botmaker-remote-hook`, the jar under `/usr/share/botmaker/` and a systemd **user** unit on the
  machine, and the jar then updates with the system. Installing starts nothing — `systemctl --user enable
  --now botmaker-remote` is where a person consents to it listening, and it runs as them because it needs
  their PATH, their `~/.claude` and their tmux server. `java-25-openjdk-headless` and `tmux` are hard
  dependencies; `cswap` and `claude` are per-user installs no distribution ships.
- **`botmaker-remote-server` is a command now** (`packaging/botmaker-remote-server`), on `PATH` from either
  installation. It resolves the jar itself — `$BOTMAKER_REMOTE_JAR`, then `~/.local/lib/botmaker/`, then
  `/usr/share/botmaker/` — which is what lets one systemd unit serve the package and `tools/install.sh`
  alike, and lets a local build shadow the packaged jar with nothing uninstalled.
- **The server.** One executable jar that serves the tmux session `claude` — one window per Claude
  account, each `cswap run <slot> -- claude` — to a phone over the Tailscale address: the window list
  with a `running` / `waiting` / `idle` state, opening and closing windows, typing into one without
  opening it, and the terminal itself as a PTY over WebSocket. Every request carries a pairing token
  created once in `~/.config/botmaker/remote/token` and printed as a QR code at start (`--big-qr` for
  consoles that pad their lines, such as an IDE run window).
- **Binds the tailnet or nothing.** Without a `tailscale0` address the server refuses to start; `--bind`
  is the typed override.
- **Hooks.** `tools/claude-hook.sh` reports Claude Code's `Stop`, `Notification` and `UserPromptSubmit`
  hooks with the tmux window index, which is what tells a *waiting* Claude from a working one. A
  `--ntfy` topic forwards every *waiting* event as a phone notification.
- **A view per phone.** The terminal attaches through a grouped tmux session so a phone opening window 2
  does not swap the desktop terminal to window 2; the view is destroyed on detach.
- `tools/install.sh` and a systemd user unit.

## [0.0.2] — 2026-09-17

No source changes since v0.0.1; re-released for updated upstream pins.

### Added

- **`sudo dnf install botmaker-remote-server`** — a dnf and an apt repository on GitHub Pages
  (`.github/scripts/build-repo.sh`, `botmaker-cli`'s script with the names changed), so the server arrives
  and updates with the rest of the system rather than by downloading a file. The repository carries the
  latest release only; the signing key is the one `botmaker-cli`'s repository already publishes. A separate
  index from the cli's rather than one serving both: a Pages site is built from the artifacts of the
  release that triggered it, so a shared index would make two repositories able to break each other.
  **It is published unsigned for now**, and says so: the `.repo` sets `gpgcheck=0`/`repo_gpgcheck=0`, the
  apt line is `[trusted=yes]`, and the page states that nothing verifies where a package came from. Setting
  `GPG_KEY_ID`, `GPG_PASSPHRASE` and `GPG_PRIVATE_KEY` on the repository signs the rpm and both indexes on
  the next release and switches every snippet to the verified form; nothing else changes.
- **An rpm and a deb** (`packaging/nfpm.yaml`, one description for both, like `botmaker-cli`'s):
  installing the package puts `/usr/bin/botmaker-remote-server`,
  `/usr/bin/botmaker-remote-hook`, the jar under `/usr/share/botmaker/` and a systemd **user** unit on the
  machine, and the jar then updates with the system. Installing starts nothing — `systemctl --user enable
  --now botmaker-remote` is where a person consents to it listening, and it runs as them because it needs
  their PATH, their `~/.claude` and their tmux server. `java-25-openjdk-headless` and `tmux` are hard
  dependencies; `cswap` and `claude` are per-user installs no distribution ships.
- **`botmaker-remote-server` is a command now** (`packaging/botmaker-remote-server`), on `PATH` from either
  installation. It resolves the jar itself — `$BOTMAKER_REMOTE_JAR`, then `~/.local/lib/botmaker/`, then
  `/usr/share/botmaker/` — which is what lets one systemd unit serve the package and `tools/install.sh`
  alike, and lets a local build shadow the packaged jar with nothing uninstalled.
- **The server.** One executable jar that serves the tmux session `claude` — one window per Claude
  account, each `cswap run <slot> -- claude` — to a phone over the Tailscale address: the window list
  with a `running` / `waiting` / `idle` state, opening and closing windows, typing into one without
  opening it, and the terminal itself as a PTY over WebSocket. Every request carries a pairing token
  created once in `~/.config/botmaker/remote/token` and printed as a QR code at start (`--big-qr` for
  consoles that pad their lines, such as an IDE run window).
- **Binds the tailnet or nothing.** Without a `tailscale0` address the server refuses to start; `--bind`
  is the typed override.
- **Hooks.** `tools/claude-hook.sh` reports Claude Code's `Stop`, `Notification` and `UserPromptSubmit`
  hooks with the tmux window index, which is what tells a *waiting* Claude from a working one. A
  `--ntfy` topic forwards every *waiting* event as a phone notification.
- **A view per phone.** The terminal attaches through a grouped tmux session so a phone opening window 2
  does not swap the desktop terminal to window 2; the view is destroyed on detach.
- `tools/install.sh` and a systemd user unit.

## [0.0.1] — 2026-09-17

### Added

- **`sudo dnf install botmaker-remote-server`** — a dnf and an apt repository on GitHub Pages
  (`.github/scripts/build-repo.sh`, `botmaker-cli`'s script with the names changed), so the server arrives
  and updates with the rest of the system rather than by downloading a file. The repository carries the
  latest release only; the signing key is the one `botmaker-cli`'s repository already publishes. A separate
  index from the cli's rather than one serving both: a Pages site is built from the artifacts of the
  release that triggered it, so a shared index would make two repositories able to break each other.
  **It is published unsigned for now**, and says so: the `.repo` sets `gpgcheck=0`/`repo_gpgcheck=0`, the
  apt line is `[trusted=yes]`, and the page states that nothing verifies where a package came from. Setting
  `GPG_KEY_ID`, `GPG_PASSPHRASE` and `GPG_PRIVATE_KEY` on the repository signs the rpm and both indexes on
  the next release and switches every snippet to the verified form; nothing else changes.
- **An rpm and a deb** (`packaging/nfpm.yaml`, one description for both, like `botmaker-cli`'s):
  installing the package puts `/usr/bin/botmaker-remote-server`,
  `/usr/bin/botmaker-remote-hook`, the jar under `/usr/share/botmaker/` and a systemd **user** unit on the
  machine, and the jar then updates with the system. Installing starts nothing — `systemctl --user enable
  --now botmaker-remote` is where a person consents to it listening, and it runs as them because it needs
  their PATH, their `~/.claude` and their tmux server. `java-25-openjdk-headless` and `tmux` are hard
  dependencies; `cswap` and `claude` are per-user installs no distribution ships.
- **`botmaker-remote-server` is a command now** (`packaging/botmaker-remote-server`), on `PATH` from either
  installation. It resolves the jar itself — `$BOTMAKER_REMOTE_JAR`, then `~/.local/lib/botmaker/`, then
  `/usr/share/botmaker/` — which is what lets one systemd unit serve the package and `tools/install.sh`
  alike, and lets a local build shadow the packaged jar with nothing uninstalled.
- **The server.** One executable jar that serves the tmux session `claude` — one window per Claude
  account, each `cswap run <slot> -- claude` — to a phone over the Tailscale address: the window list
  with a `running` / `waiting` / `idle` state, opening and closing windows, typing into one without
  opening it, and the terminal itself as a PTY over WebSocket. Every request carries a pairing token
  created once in `~/.config/botmaker/remote/token` and printed as a QR code at start (`--big-qr` for
  consoles that pad their lines, such as an IDE run window).
- **Binds the tailnet or nothing.** Without a `tailscale0` address the server refuses to start; `--bind`
  is the typed override.
- **Hooks.** `tools/claude-hook.sh` reports Claude Code's `Stop`, `Notification` and `UserPromptSubmit`
  hooks with the tmux window index, which is what tells a *waiting* Claude from a working one. A
  `--ntfy` topic forwards every *waiting* event as a phone notification.
- **A view per phone.** The terminal attaches through a grouped tmux session so a phone opening window 2
  does not swap the desktop terminal to window 2; the view is destroyed on detach.
- `tools/install.sh` and a systemd user unit.
