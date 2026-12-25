#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 LiQiyeDev
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
#
# hook-test.sh — what claude-hook.sh posts, where to, and for which window.
#
# Runs the hook with a fake `curl` that keeps what it was given, so nothing reaches a network:
#   - the body, for hook input a one-line sed would mangle, with a fake `tmux` (window 3);
#   - the address, from the file the server writes beside the token;
#   - the window, on a real tmux server of this test's own (its own TMUX_TMPDIR, never the operator's `claude`).
# Needs jq to check the bodies; without tmux the last part is skipped, and says so.

set -eu
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
command -v jq >/dev/null || { echo "hook-test: jq is needed to check the bodies" >&2; exit 1; }
unset TMUX BOTMAKER_REMOTE_PORT

work="$(mktemp -d)"
mkdir -p "$work/tmux-bin" "$work/bin" "$work/sockets"
real() { TMUX_TMPDIR="$work/sockets" tmux "$@"; }
trap 'real kill-server 2>/dev/null || true; rm -rf "$work"' EXIT
printf 'secret-token\n' > "$work/token"
cat > "$work/tmux-bin/tmux" <<'EOF'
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
chmod +x "$work/tmux-bin/tmux" "$work/bin/curl"

fail=0
expect() {   # expect <label> <expected> <got>
  if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: expected '$2', got '$3'"; fail=1; fi
}

run_hook() {   # run_hook <stdin json> [NAME=value...]
  local input="$1"; shift
  rm -f "$work/body" "$work/body.args" "$work/body.headers"
  printf '%s' "$input" | env PATH="$work/tmux-bin:$work/bin:$PATH" TMUX_PANE=%1 \
      BOTMAKER_REMOTE_TOKEN_FILE="$work/token" BODY_FILE="$work/body" "$@" "$here/claude-hook.sh" Stop
}

check() {   # check <label> <stdin json> <expected event> <expected message>
  run_hook "$2"
  expect "$1" "$3/3/$4" "$(jq -r '"\(.event)/\(.window)/\(.message)"' "$work/body")"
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

# The address: what a server started with --bind 192.0.2.7 --port 7799 wrote, and the guess when none wrote any.
url() { tail -n1 "$work/body.args"; }
printf '192.0.2.7:7799\n' > "$work/address"
run_hook '{}'
expect "the server's address" "http://192.0.2.7:7799/api/hook" "$(url)"
run_hook '{}' BOTMAKER_REMOTE_PORT=7800
expect "a port given by hand" "http://192.0.2.7:7800/api/hook" "$(url)"
printf '[::1]:7799\n' > "$work/address"
run_hook '{}'
expect "an IPv6 address" "http://[::1]:7799/api/hook" "$(url)"
rm "$work/address"
run_hook '{}'
expect "no address written" ":7788/api/hook" "$(url | grep -o ':7788/api/hook$')"

# The window, asked of a real tmux: two sessions, so two windows have the index 0.
if command -v tmux >/dev/null; then
  real -f /dev/null new-session -d -s claude 'sleep 60'
  real new-window -d -t claude:4 'sleep 60'
  real new-session -d -s other 'sleep 60'
  # A phone's view, as Tmux.openView makes it: window 4 is in two sessions.
  real new-session -d -s claude-view-x 'sleep 60'
  real link-window -k -s claude:4 -t claude-view-x:4
  reported() {   # reported <target>: the window the hook posts for a Claude in that pane; empty when it posts nothing
    rm -f "$work/body"
    printf '{}' | env PATH="$work/bin:$PATH" TMUX_TMPDIR="$work/sockets" \
        TMUX_PANE="$(real display-message -p -t "$1" '#{pane_id}')" \
        BOTMAKER_REMOTE_TOKEN_FILE="$work/token" BODY_FILE="$work/body" "$here/claude-hook.sh" Stop
    if [ -e "$work/body" ]; then jq -r .window "$work/body"; fi
  }
  expect "a window of claude"          0  "$(reported claude:0)"
  expect "a window a phone shows"      4  "$(reported claude:4)"
  expect "a window of another session" "" "$(reported other:0)"
else
  echo "skip the window: no tmux here"
fi
exit $fail
