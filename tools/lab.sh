#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 LiQiyeDev
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
#
# lab.sh — what can a phone's keystrokes do to the view the server gives it?
#
# Builds a throwaway tmux server (its own TMUX_TMPDIR, so the operator's `claude` session is never touched),
# a session `claude` with two windows, and a view made as Tmux.openView + Tmux.attachCommand make it.
# A second throwaway tmux server (prefix off) hosts a pane running `tmux attach` on that view: typing into
# that pane reaches the view through a PTY, as the phone's xterm.js does.
#
# Run it after any change to Tmux.openView or Tmux.attachCommand; every row prints what a key did. A locked view answers
# "window 0, 1 client, view alive, copy-mode no, windows 2" to every key.
#
#   tools/lab.sh            # report
#   tools/lab.sh --verbose  # also the inner server's window list after each key

set -u
verbose=0; [ "${1:-}" = "--verbose" ] && verbose=1
command -v tmux >/dev/null || { echo "lab: tmux is not on PATH" >&2; exit 1; }

root="$(mktemp -d)"
labdir="$root/lab"; phonedir="$root/phone"; mkdir -p "$labdir" "$phonedir"
trap 'TMUX_TMPDIR="$phonedir" tmux kill-server 2>/dev/null; TMUX_TMPDIR="$labdir" tmux kill-server 2>/dev/null; rm -rf "$root"' EXIT
unset TMUX

lab()   { TMUX_TMPDIR="$labdir" tmux "$@"; }
phone() { TMUX_TMPDIR="$phonedir" tmux -f /dev/null "$@"; }

TMUX_TMPDIR="$labdir" tmux -f /dev/null new-session -d -s claude -n a -x 100 -y 30 'sleep 3000'
lab new-window -d -t claude -n b 'sleep 3000'
view="claude-view-lab"
lab new-session -d -s "$view" 'sleep 60'
lab link-window -k -s "$(lab display-message -p -t claude:0 '#{window_id}')" -t "$view:0"
lab kill-window -a -t "$view:0"

# The attach command of Tmux.attachCommand, kept in step by hand: a lab that passes while the server is open
# has drifted (compare `grep -n -A8 'String\[\] attachCommand' src/main/java/com/botmaker/remote/Tmux.java`).
# The ';' arguments reach tmux literally, as the PTY's argv does in Java: a wrapper script keeps them so.
cat > "$root/attach.sh" <<EOF
#!/bin/sh
exec env -u TMUX TMUX_TMPDIR='$labdir' tmux attach-session -t $view \\; set-option destroy-unattached on \\; set-option mouse on \\; set-option prefix None \\; set-option prefix2 None \\; set-option status off
EOF
chmod +x "$root/attach.sh"
phone new-session -d -s phone -x 100 -y 30 "$root/attach.sh"
phone set-option -g prefix None
sleep 1

state() {
  local win clients alive mode
  win=$(lab display-message -p -t "$view" '#{window_index}' 2>/dev/null || echo "?")
  clients=$(lab list-clients -t "$view" 2>/dev/null | wc -l)
  if lab has-session -t "$view" 2>/dev/null; then alive=alive; else alive=GONE; fi
  mode=$(lab display-message -p -t "$view" '#{pane_in_mode}' 2>/dev/null || echo "?")
  if [ "$mode" = "1" ]; then mode=yes; else mode=no; fi
  echo "window $win, $clients client, view $alive, copy-mode $mode, windows $(lab list-windows -t claude | wc -l)"
}

try() {   # try <label> <send-keys args...>
  local label="$1"; shift
  phone send-keys -t phone "$@"; sleep 0.4
  printf '%-30s %s\n' "$label" "$(state)"
  if [ "$verbose" = 1 ]; then lab list-windows -t claude -F '    #{window_index} #{window_name}'; fi
}

printf '%-30s %s\n' "(start)" "$(state)"
try "C-b n  (next window)"        C-b n
lab select-window -t "$view:0"
try "C-b 1  (window 1)"           C-b 1
lab select-window -t "$view:0"
try "C-b c  (new window)"         C-b c
try "C-b [  (copy-mode)"          C-b '['
phone send-keys -t phone q; sleep 0.3
try "wheel up (SGR report)"       -l $'\e[<64;10;10M'
phone send-keys -t phone q; sleep 0.3
try "C-b d  (detach)"             C-b d

echo
lab respawn-pane -k -t claude:0 'exit 0' 2>/dev/null
sleep 0.5
echo "windows after the command of window 0 exits: $(lab list-windows -t claude -F '#{window_index}:#{window_name}:#{pane_current_command}' 2>/dev/null | tr '\n' ' ')"
echo "(Tmux.create runs cswap directly, so a window ends with Claude; a window listed as a shell is one the phone made.)"
