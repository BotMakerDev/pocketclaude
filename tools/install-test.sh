#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 LiQiyeDev
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
#
# install-test.sh — that running install.sh again updates a server that is running.
#
# Runs it in a HOME of its own with a fake `systemctl`, `journalctl`, `curl` and `sleep`: nothing reaches the
# operator's service, their ~/.local or a network.

set -eu
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin" "$work/home"
export HOME="$work/home" CALLS="$work/calls" PATH="$work/bin:$PATH"
jar="$HOME/.local/lib/botmaker/pocketclaude-all.jar"

cat > "$work/bin/systemctl" <<'EOF'
#!/bin/sh
echo "$*" >> "$CALLS"
EOF
# The journal still holds the line of the server that ran before.
cat > "$work/bin/journalctl" <<'EOF'
#!/bin/sh
printf 'pair: old\npair: new\n'
EOF
# A download that breaks off after its first bytes.
cat > "$work/bin/curl" <<'EOF'
#!/bin/sh
while [ $# -gt 0 ]; do [ "$1" = "-o" ] && printf 'half' > "$2"; shift; done
exit 18
EOF
printf '#!/bin/sh\n' > "$work/bin/sleep"
chmod +x "$work/bin/"*

fail() { echo "install-test: $1" >&2; exit 1; }

echo first > "$work/first.jar"
echo second > "$work/second.jar"
"$here/install.sh" "$work/first.jar" > /dev/null
exec 3< "$jar"          # the running server, which holds its jar open
: > "$CALLS"
"$here/install.sh" "$work/second.jar" > "$work/said"

[ "$(cat "$jar")" = second ] || fail "the jar is not the new one"
[ "$(cat <&3)" = first ] || fail "the jar the running server holds was written over"
grep -qx -- '--user restart botmaker-remote' "$CALLS" || fail "the service was not restarted"
grep -qx 'pair: new' "$work/said" || fail "the pairing URL is not the restarted server's"

: > "$CALLS"
if "$here/install.sh" > /dev/null 2>&1; then fail "a broken download was taken"; fi
[ "$(cat "$jar")" = second ] || fail "a broken download replaced the jar"
[ "$(ls -A "$(dirname "$jar")")" = pocketclaude-all.jar ] || fail "a broken download was left behind"
[ ! -s "$CALLS" ] || fail "the service was touched after a broken download"

echo "install-test: ok"
