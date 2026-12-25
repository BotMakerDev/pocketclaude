#!/usr/bin/env bash
#
# install.sh [jar] — install the server, its launcher, the unit and the hook under ~/.local, for one user.
#
# With no argument, downloads the newest release's jar; with one, copies that file (a local build:
# target/pocketclaude-<version>-all.jar). Idempotent: run it again to update.
#
# On Fedora or any dnf/apt machine there is a package instead — `pocketclaude.rpm` /`.deb` on the
# GitHub Release — and it installs the same four files system-wide. This script stays for the case the
# package cannot serve: a build from a checkout, and a machine where the person has no root. Both may be
# installed at once; the launcher prefers this jar, so a local build shadows the packaged one.

set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
lib="$HOME/.local/lib/botmaker"
bin="$HOME/.local/bin"
units="$HOME/.config/systemd/user"
mkdir -p "$lib" "$bin" "$units"

# Beside the jar, then moved over it: a running server reads its classes from the file it holds open, so that file
# must never change under it.
new="$lib/pocketclaude-all.jar.new"
trap 'rm -f "$new"' EXIT
if [ $# -ge 1 ]; then
  cp "$1" "$new"
else
  curl -fsSL -o "$new" \
    https://github.com/BotMakerDev/pocketclaude/releases/latest/download/pocketclaude-all.jar
fi
mv -f "$new" "$lib/pocketclaude-all.jar"
cp "$here/claude-hook.sh" "$bin/botmaker-remote-hook"
chmod +x "$bin/botmaker-remote-hook"
# The unit runs `pocketclaude` off PATH, so the launcher is part of the installation rather than
# a nicety — and having it on PATH is also what makes running the server by hand the same command as the
# service's.
cp "$here/../packaging/pocketclaude" "$bin/pocketclaude"
chmod +x "$bin/pocketclaude"
cp "$here/../packaging/lanes" "$bin/lanes"
chmod +x "$bin/lanes"
cp "$here/../packaging/lanes-claude" "$bin/lanes-claude"
chmod +x "$bin/lanes-claude"
cp "$here/botmaker-remote.service" "$units/botmaker-remote.service"

systemctl --user daemon-reload
systemctl --user enable botmaker-remote
# Starts it, or restarts the one that is running: `enable --now` leaves that one on the old jar.
systemctl --user restart botmaker-remote
echo "installed. Pairing URL:"
sleep 3
journalctl --user -u botmaker-remote -n 20 --no-pager | grep 'pair: ' | tail -n 1 || echo "  (not up yet — journalctl --user -u botmaker-remote -f)"
echo
echo "Now add the hooks to ~/.claude/settings.json (README.md › Hooks) and start a session:"
echo "  tmux new -d -s claude -n <account> 'cswap run <slot> -- claude'"
