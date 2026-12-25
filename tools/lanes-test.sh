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
unset TMUX TMUX_PANE LANES_COMMAND CLAUDECODE   # the last: an assistant may run this, and only a user may answer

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
[ -z "${ANTHROPIC_API_KEY:-}" ] || echo "key" >> "$FAKE/leaks"
case " $* " in *" -p "*)   # the reviewer
  echo "Launching"
  case "$*" in *"git stash drop"*) safe=true ;; *) safe=false ;; esac
  echo "{\"is_error\":false,\"structured_output\":{\"safe\":$safe,\"why\":\"files are lost\"}}"
  echo "$*" | grep -oE 'git (stash drop|clean -fd|push)' | head -1 >> "$FAKE/reviews"
  exit ;;
esac
echo "$*" | tr '\n' ' ' >> "$FAKE/runs"; echo >> "$FAKE/runs"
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
flag() {   # flag <command> <only the user>: the guard's note, then Claude's request; its decision goes to $FAKE/decided
  jq -nc --arg c "$1" --argjson f "$2" '{command: $c, why: "it can lose work", final: $f}' >> "$HARNESS_ASKED"
  fire PermissionRequest "$(call "rtk $1")" > "$FAKE/decided.new"
  mv "$FAKE/decided.new" "$FAKE/decided"
}
call() { jq -nc --arg c "$1" --arg d "$PWD" '{tool_name: "Bash", tool_input: {command: $c}, cwd: $d}'; }
turn() {
  fire UserPromptSubmit "$(jq -n --arg p "$1" '{session_id: "talk-1", source: "user", prompt: $p}')"
  sleep 1
  case "$1" in
    *"only this one: 1 "*) mkdir -p .handoff; echo note > .handoff/lane-1.md; lanes done 1 "first works" ;;
    *"only this one: 2 "*) lanes done 1 "too early" 2>> "$FAKE/refused"; lanes ask 1 "Which one?" --option red --option blue ;;
    drop) flag "git stash drop" false ;;
    clean) flag "git clean -fd" false ;;
    push) flag "git push origin :x" true ;;
    there) flag "git clean -fdx" true & sleep 4; fire PostToolUse "$(call "rtk git clean -fdx")"; wait ;;
    menu) fire PermissionRequest '{"tool_name": "AskUserQuestion", "tool_input": {"questions":
            [{"question": "Colour?", "options": [{"label": "Red"}, {"label": "Blue"}]}]}}' > "$FAKE/decided" ;;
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

# What needs a yes: the reviewer first where it may, then the user, from anywhere.
says() { tmux -L lanes send-keys -t =lane-2: "$1" Enter; }
decided() {   # decided <jq filter> <value>: what Claude was told
  for _ in $(seq 20); do [ -s "$work/decided" ] && break; sleep 0.5; done
  got="$(jq -r ".hookSpecificOutput.decision$1" "$work/decided")"
  [ "$got" = "$2" ] || fail "expected '$2', Claude was told '$got'"
  echo "ok   Claude was told: $2"
  rm "$work/decided"
}
says drop
decided .behavior allow
says clean
shows "because it can lose work (reviewer: files are lost)"
refuses "answer yes, or no and why" lanes answer 2 1
refuses "an answer is the user's" env CLAUDECODE=1 lanes answer 2 yes
echo 1 > "$work/state/botmaker/lanes/2/shown.json"
refuses "you have not seen" lanes answer 2 yes
lanes >/dev/null
lanes answer 2 no "keep them" >/dev/null
decided .message "The user said no: keep them"
says push
shows "Session 2 waits for your yes: rtk git push origin :x"
lanes answer 2 yes >/dev/null
decided .behavior allow
[ "$(paste -sd, "$work/reviews")" = "git stash drop,git clean -fd" ] || fail "reviewed: $(cat "$work/reviews")"
says menu
shows "Session 2 asks you: Colour?"
lanes answer 2 2 >/dev/null
decided '.updatedInput.answers["Colour?"]' Blue
says there
shows "waits for your yes: rtk git clean -fdx"
shows "Session 2 (project): your turn"
[ ! -s "$work/decided" ] || fail "a request answered in the terminal was answered twice"
if ls "$work"/state/botmaker/lanes/2/{request,reply,ran}-* 2>/dev/null; then fail "requests that are over were kept"; fi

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
