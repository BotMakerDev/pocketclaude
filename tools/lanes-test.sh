#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 LiQiyeDev
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
#
# lanes-test.sh [jar] — the `lanes` command from start to end: the real jar and a real tmux, with a fake `cswap` that
# plays Claude. It fires the hooks it is given, and does what its brief says.
#
# Everything is under a folder of its own: the state, the settings, and the tmux server (its own TMUX_TMPDIR), so it
# never reaches the lanes or the accounts of whoever runs it. Needs jq and tmux.

set -eu
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
jar="${1:-$(ls -1t "$here"/../target/pocketclaude-*-all.jar | head -1)}"
command -v jq >/dev/null && command -v tmux >/dev/null || { echo "lanes-test: jq and tmux are needed" >&2; exit 1; }
unset TMUX TMUX_PANE LANES_COMMAND

work="$(mktemp -d)"
mkdir -p "$work/bin" "$work/sockets" "$work/project" "$work/state" "$work/config"
export TMUX_TMPDIR="$work/sockets" XDG_STATE_HOME="$work/state" XDG_CONFIG_HOME="$work/config"
export BOTMAKER_REMOTE_JAR
BOTMAKER_REMOTE_JAR="$(readlink -f "$jar")"
cp "$here/../packaging/pocketclaude" "$here/../packaging/lanes" "$work/bin/"
export PATH="$work/bin:$PATH" FAKE="$work"
trap 'tmux -L lanes kill-server 2>/dev/null || true; rm -rf "$work"' EXIT

cat > "$work/bin/cswap" <<'EOF'
#!/usr/bin/env bash
if [ "$1" = list ]; then
  echo '{"accounts":[{"number":1,"active":false,"usageStatus":"ok","usage":{"fiveHour":{"pct":50},"sevenDay":{"pct":5}}},
    {"number":3,"active":false,"usageStatus":"ok","usage":{"fiveHour":{"pct":10},"sevenDay":{"pct":5}}}]}'
  exit
fi
echo "$*" | tr '\n' ' ' >> "$FAKE/runs"; echo >> "$FAKE/runs"
[ -z "${ANTHROPIC_API_KEY:-}" ] || echo "key" >> "$FAKE/leaks"
prompt=""; previous=""
for argument in "$@"; do
  [ "$previous" = --settings ] && settings="$argument"
  previous="$argument"; prompt="$argument"
done
fire() {   # fire <event> <json>
  jq -r --arg e "$1" '.hooks[$e][]?.hooks[].command' <<< "$settings" | head -1 | while read -r hook; do
    printf '%s' "$2" | sh -c "$hook"
  done
}
turn() {
  fire UserPromptSubmit "$(jq -n --arg p "$1" '{session_id: "talk-1", source: "user", prompt: $p}')"
  sleep 1
  case "$1" in
    *"only this one: 1 "*) mkdir -p .handoff; echo note > .handoff/lane-1.md; lanes done 1 "first works" ;;
    *"only this one: 2 "*) lanes done 1 "too early" 2>> "$FAKE/refused"; lanes ask 1 "Which one?" --option red --option blue ;;
    red|blue) echo "$1" > "$FAKE/answer"; echo note > .handoff/lane-1.md; lanes done 1 "second works" ;;
  esac
  sleep 0.1
  fire Stop '{"background_tasks": [], "session_crons": []}'
}
fire SessionStart '{"source":"startup"}'
sleep 0.1
case " $* " in *" --resume "*) ;; *" -- "*" -- "*|*"only this one"*) turn "$prompt" ;; esac
while read -r line; do
  [ "$line" = /exit ] && exit 0
  [ -n "$line" ] && turn "$line"
done
EOF
chmod +x "$work/bin/"*
cat > "$work/plan.md" <<'EOF'
## Phase 1 — The first
## Phase 2 — The second (after 1)
## Phase 3 — The third
EOF
cd "$work/project"
git init -q .

fail() { echo "lanes-test: $1" >&2; lanes >&2 || true; cat "$work"/state/botmaker/lanes/*/log >&2 || true; exit 1; }
shows() {   # shows <text>: waits until `lanes` says it
  for _ in $(seq 40); do
    if lanes | grep -qF -- "$1"; then echo "ok   $1"; return; fi
    sleep 1
  done
  fail "never showed: $1"
}
refuses() {   # refuses <text> <command...>
  local want="$1" said; shift
  if said="$("$@" 2>&1)"; then fail "not refused: $*"; fi
  case "$said" in *"$want"*) echo "ok   refused: $want" ;; *) fail "expected '$want', got '$said'" ;; esac
}

# A lane: two phases, a question between them.
refuses "give them in that order" lanes add "$work/plan.md" --phases 2,1
lanes add "$work/plan.md" --phases 1-2 >/dev/null
refuses "phase 2 is in Lane 1" lanes add "$work/plan.md" --phases 2-3
ANTHROPIC_API_KEY=not-a-key lanes start 1 >/dev/null
shows "Lane 1 asks you: Which one?"
refuses "runs already" lanes start 1
refuses "stop it first" lanes remove 1
grep -q "handoff note first" "$work/refused" || fail "a phase ended with no note of its own"
lanes answer 1 2 >/dev/null
shows "Lane 1 (project): finished"
[ "$(cat "$work/answer")" = blue ] || fail "the answer was '$(cat "$work/answer")'"
[ "$(grep -c '^run 3 --require-session' "$work/runs")" = 2 ] || fail "not one session a phase, on the freest account"
[ ! -e "$work/leaks" ] || fail "an API key reached Claude"

# A free session: talked to, stopped smoothly, gone on with.
lanes new --background --account 1 "- hello" >/dev/null
shows "Session 2 (project): your turn, account 1"
lanes stop 2 >/dev/null
shows "Session 2 (project): stopped"
lanes start 2 >/dev/null
shows "Session 2 (project): your turn, account 1"
grep -q -- '--resume talk-1' "$work/runs" || fail "the conversation was not gone on with"

# Ended from outside, and by hand.
tmux -L lanes kill-session -t =lane-2
shows "Session 2 interrupted: its terminal is gone"
lanes start 2 >/dev/null
shows "Session 2 (project): your turn"
if echo n | lanes kill 2 >/dev/null; then fail "killed without a yes"; fi
shows "Session 2 (project): your turn"
echo y | lanes kill 2 >/dev/null
shows "Session 2 interrupted: you stopped it"
lanes remove 2 >/dev/null
lanes remove 1 >/dev/null
shows "Nothing runs."
echo "lanes-test: ok"
