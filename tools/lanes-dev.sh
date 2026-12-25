#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 LiQiyeDev
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
#
# lanes-dev.sh <lanes arguments…> — the `lanes` command from the newest build here, with nothing installed:
#
#   mvn package && tools/lanes-dev.sh serve
#
# It runs a copy, so the lanes and the page that run go on while a session rebuilds this very program: a running JVM
# reads its classes from its jar. What is started after a build uses the new one. The lanes are the real ones.

set -eu
here="$(cd "$(dirname "$(readlink -f "$0")")" && pwd)"
jar="$(ls -1t "$here"/../target/pocketclaude-*-all.jar 2>/dev/null | head -1)"
[ -n "$jar" ] || { echo "lanes-dev: no build in target; run mvn package first" >&2; exit 1; }

copies="${XDG_CACHE_HOME:-$HOME/.cache}/botmaker/lanes-dev"
sum="$(cat "$jar" "$here/../packaging/lanes" "$here/../packaging/lanes-claude" "$here/../packaging/pocketclaude" | sha256sum | cut -c1-16)"
copy="$copies/$sum"
if [ ! -d "$copy" ]; then
  mkdir -p "$copies"
  new="$(mktemp -d "$copies/new.XXXXXX")"
  cp "$jar" "$new/all.jar"
  cp "$here/../packaging/lanes" "$here/../packaging/lanes-claude" "$new/"
  cp "$here/../packaging/pocketclaude" "$new/launcher"
  # Named here, not in the environment: a lane's tmux server keeps the one it was started with.
  printf '#!/bin/sh\nBOTMAKER_REMOTE_JAR="%s/all.jar" exec "%s/launcher" "$@"\n' "$copy" "$copy" > "$new/pocketclaude"
  chmod 755 "$new" "$new/lanes" "$new/lanes-claude" "$new/launcher" "$new/pocketclaude"
  mv -T "$new" "$copy" 2>/dev/null || rm -rf "$new"   # another call made it meanwhile
  for old in "$copies"/????????????????; do
    [ "$old" = "$copy" ] || pgrep -f "$old" >/dev/null || rm -rf "$old"
  done
fi
exec "$copy/lanes" "$@"
