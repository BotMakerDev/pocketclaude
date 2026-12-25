#!/usr/bin/env bash
#
# claude-hook.sh — tell pocketclaude what Claude Code just did in this tmux window.
#
# Wired as a Claude Code hook (see README.md › Hooks). Claude Code runs it with the hook's JSON on stdin;
# the only fields read are `hook_event_name` and, for a Notification, `message`. The tmux window index is
# read off $TMUX_PANE, which Claude inherits from the shell tmux started — so a Claude that is not running
# under tmux (a desktop terminal, an IDE) exits 0 having sent nothing, which is the right answer: there is
# no window for a phone to open.
#
# Never fails the hook: a server that is down must not make Claude Code report a hook error on every turn.

set -u

[ -n "${TMUX_PANE:-}" ] || exit 0
command -v tmux >/dev/null 2>&1 || exit 0

token_file="${BOTMAKER_REMOTE_TOKEN_FILE:-${XDG_CONFIG_HOME:-$HOME/.config}/botmaker/remote/token}"
[ -r "$token_file" ] || exit 0
token="$(head -n1 "$token_file")"

# A running server writes the host:port it bound beside the token. Without that file (a server older than it), the
# default: the tailnet address, or the loopback for a --bind 127.0.0.1 server, on port 7788.
bound="$(head -n1 "$(dirname "$token_file")/address" 2>/dev/null)"
if [ -n "$bound" ]; then
  host="${bound%:*}"
else
  host="$(ip -4 -o addr show tailscale0 2>/dev/null | sed -n 's/.*inet \([0-9.]*\)\/.*/\1/p' | head -n1)"
  [ -n "$host" ] || host="127.0.0.1"
  bound="$host:7788"
fi
port="${BOTMAKER_REMOTE_PORT:-${bound##*:}}"

# Asked of the session `claude` by name: a phone's view holds the window too, and tmux would answer for either.
# The colon matters: without it, tmux first looks for a window of that name in the caller's own session.
window="$(tmux list-panes -s -t '=claude:' -f "#{==:#{pane_id},$TMUX_PANE}" -F '#{window_index}' 2>/dev/null)" || exit 0
[ -n "$window" ] || exit 0

input="$(cat 2>/dev/null || true)"
fallback="${1:-Stop}"

if command -v jq >/dev/null 2>&1; then
  # jq reads the hook's JSON properly and writes ours escaped: a message with quotes, backslashes, tabs or
  # newlines cannot break the body. A stdin that is not JSON gives the fallback event and no message.
  body="$(printf '%s' "$input" | jq -c --argjson window "$window" --arg fallback "$fallback" \
    '{event: ((.hook_event_name // "") | if . == "" then $fallback else . end),
      window: $window,
      message: ((.message // "") | tostring)}' 2>/dev/null)" \
    || body="{\"event\":\"$fallback\",\"window\":$window,\"message\":\"\"}"
else
  # Without jq: the two fields by sed, which reads one line and one level, and the message escaped the only
  # ways that matter on one line. A message with an escaped quote or a newline is cut short, never malformed.
  event="$(printf '%s' "$input" | sed -n 's/.*"hook_event_name"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n1)"
  message="$(printf '%s' "$input" | sed -n 's/.*"message"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n1)"
  [ -n "$event" ] || event="$fallback"
  message="${message//\\/\\\\}"
  message="${message//\"/\\\"}"
  message="${message//$'\t'/ }"
  body="{\"event\":\"$event\",\"window\":$window,\"message\":\"$message\"}"
fi

# The token goes through a pipe, never on a command line; printf is bash's own.
curl -s -m 3 -o /dev/null \
  -H @<(printf 'X-Botmaker-Token: %s\n' "$token") \
  -H "Content-Type: application/json" \
  -d "$body" \
  "http://$host:$port/api/hook" || true
exit 0
