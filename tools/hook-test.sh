#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 LiQiyeDev
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
#
# hook-test.sh — the body claude-hook.sh posts, for hook input a one-line sed would mangle.
#
# Runs the hook with a fake `tmux` (window 3) and a fake `curl` that keeps the -d body, and checks that body
# parses as JSON with the right fields. Needs jq to check; spawns no real tmux and reaches no network.

set -eu
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
command -v jq >/dev/null || { echo "hook-test: jq is needed to check the bodies" >&2; exit 1; }

work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"
printf 'secret-token\n' > "$work/token"
cat > "$work/bin/tmux" <<'EOF'
#!/bin/sh
# Answers only the question the hook has to ask: this pane, in the session `claude`.
[ "$*" = "list-panes -s -t =claude: -f #{==:#{pane_id},%1} -F #{window_index}" ] && echo 3
EOF
cat > "$work/bin/curl" <<'EOF'
#!/bin/sh
printf '%s\n' "$@" > "$BODY_FILE.args"
while [ $# -gt 0 ]; do
  case "$1" in
    -d) printf '%s' "$2" > "$BODY_FILE" ;;
    -H) case "$2" in @*) cat "${2#@}" ;; *) printf '%s\n' "$2" ;; esac >> "$BODY_FILE.headers" ;;
  esac
  shift
done
EOF
chmod +x "$work/bin/tmux" "$work/bin/curl"

fail=0
check() {   # check <label> <stdin json> <expected event> <expected message>
  rm -f "$work/body" "$work/body.args" "$work/body.headers"
  printf '%s' "$2" | env PATH="$work/bin:$PATH" TMUX_PANE=%1 BOTMAKER_REMOTE_TOKEN_FILE="$work/token" \
      BODY_FILE="$work/body" "$here/claude-hook.sh" Stop
  local event message window
  event="$(jq -r .event "$work/body")"; message="$(jq -r .message "$work/body")"; window="$(jq -r .window "$work/body")"
  if [ "$event" = "$3" ] && [ "$message" = "$4" ] && [ "$window" = "3" ]; then
    echo "ok   $1"
  else
    echo "FAIL $1: got event=$event window=$window message=$message"; fail=1
  fi
}

check "plain"            '{"hook_event_name":"Notification","message":"needs you"}'      Notification "needs you"
check "quotes"           '{"hook_event_name":"Notification","message":"say \"hi\""}'     Notification 'say "hi"'
check "newline and tab"  '{"hook_event_name":"Notification","message":"a\nb\tc"}'        Notification $'a\nb\tc'
check "backslash"        '{"hook_event_name":"Notification","message":"C:\\temp"}'       Notification 'C:\temp'
check "no message"       '{"hook_event_name":"Stop"}'                                    Stop ""
check "not json"         'garbage'                                                       Stop ""

# The last check's curl: the token reached it as a header, read from a file rather than given as an argument.
if grep -qx 'X-Botmaker-Token: secret-token' "$work/body.headers" && ! grep -q 'secret-token' "$work/body.args"; then
  echo "ok   token header"
else
  echo "FAIL token header: missing, or among curl's arguments"; fail=1
fi
exit $fail
