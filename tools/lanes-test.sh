#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 LiQiyeDev
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
#
# lanes-test.sh [jar] [lane|session|page|chats|orca] — the `lanes` command from start to end: the real jar and a real tmux, with a
# fake `cswap` that plays Claude. It fires the hooks it is given, and does what its brief says. With no part named, all
# five run side by side.
#
# Everything is under a folder of its own: the state, the settings, and the tmux server (its own TMUX_TMPDIR), so it
# never reaches the lanes or the accounts of whoever runs it. Needs jq and tmux.

set -eu
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
jar="${1:-$(ls -1t "$here"/../target/pocketclaude-*-all.jar | head -1)}"
command -v jq >/dev/null && command -v tmux >/dev/null || { echo "lanes-test: jq and tmux are needed" >&2; exit 1; }
unset TMUX TMUX_PANE LANES_COMMAND CLAUDECODE   # the last: an assistant may run this, and only a user may answer
part="${2:-}"
if [ -z "$part" ]; then
  status=0
  runs=()
  for part in lane session page chats orca; do
    bash "$0" "$jar" "$part" > >(sed "s/^/$part: /") 2>&1 & runs+=($!)
  done
  for run in "${runs[@]}"; do wait "$run" || status=1; done
  exit "$status"
fi

work="$(mktemp -d)"
mkdir -p "$work/bin" "$work/sockets" "$work/project" "$work/state" "$work/config"
export TMUX_TMPDIR="$work/sockets" XDG_STATE_HOME="$work/state" XDG_CONFIG_HOME="$work/config"
export BOTMAKER_REMOTE_JAR
BOTMAKER_REMOTE_JAR="$(readlink -f "$jar")"
cp "$here/../packaging/"{pocketclaude,lanes,lanes-claude} "$work/bin/"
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
prompt=""; previous=""; chat=""; conversation=talk-1
for argument in "$@"; do
  [ "$previous" = --settings ] && settings="$argument"
  case "$argument" in
    --plugin-dir=*) settings="$(cat "${argument#*=}/hooks/hooks.json")"; chat=1 ;;
    --session-id=*|--resume=*) conversation="${argument#*=}" ;;
  esac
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
  jq -nc --arg p "$1" '{type: "user", message: {content: $p}}' >> "$FAKE/talk.jsonl"
  fire UserPromptSubmit "$(jq -n --arg p "$1" --arg t "$FAKE/talk.jsonl" \
    --arg s "$conversation" '{session_id: $s, source: "user", prompt: $p, transcript_path: $t}')"
  sleep 1
  case "$chat$1" in
    1*"only this one: 1 "*)   # in Orca: the account's limit comes first
      fire StopFailure '{"error": "rate_limit"}'; return ;;
    1"Go on with the phase"*) mkdir -p .handoff; echo note > .handoff/lane-1.md; lanes done 1 "first works" ;;
    1*"only this one: 2 "*)
      lanes ask 1 "Which one?" 2>> "$FAKE/refused" || true
      fire PermissionRequest '{"tool_name": "AskUserQuestion", "tool_input": {"questions":
        [{"question": "Which one?", "options": [{"label": "red"}, {"label": "blue"}]}]}}' > "$FAKE/decided.new"
      mv "$FAKE/decided.new" "$FAKE/decided"; echo note > .handoff/lane-1.md; lanes done 1 "second works" ;;
    1*"only this one: 3 "*) ;;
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
  jq -nc --arg p "You said $1" '{type: "assistant", message: {content: [{type: "text", text: $p}]}}' >> "$FAKE/talk.jsonl"
  sleep 0.1
  fire Stop '{"background_tasks": [], "session_crons": []}'
}
if [ -n "$chat" ]; then
  mkdir -p "$FAKE/.claude/sessions"
  jq -nc --argjson p "$$" --arg s "$conversation" '{pid: $p, sessionId: $s}' > "$FAKE/.claude/sessions/$$.json"
  [ -n "${HARNESS_ASKED:-}" ] || echo "no guard file" >> "$FAKE/leaks"
fi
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

decided() {   # decided <jq filter> <value>: what Claude was told
  for _ in $(seq 20); do [ -s "$work/decided" ] && break; sleep 0.5; done
  got="$(jq -r ".hookSpecificOutput.decision$1" "$work/decided")"
  [ "$got" = "$2" ] || fail "expected '$2', Claude was told '$got'"
  echo "ok   Claude was told: $2"
  rm "$work/decided"
}

lane_part() {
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
lanes remove 1 >/dev/null
shows "Nothing runs."
}

session_part() {
# A killed terminal ends the loop and its Claude together. Here the loop always outlives its Claude, which it does only
# now and then by itself, so that what it writes last is seen.
sed -i "s/^set -eu$/&\n[ \"\${1:-}\" != run ] || trap '' HUP/" "$work/bin/lanes"
grep -q HUP "$work/bin/lanes" || fail "the loop would not outlive its Claude"
mkdir .handoff
touch .handoff/lane-1.md   # a removed lane's note keeps its number taken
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
sleep 2   # what the loop writes as it ends comes a little later
shows "Session 2 interrupted: its terminal is gone"
lanes start 2 >/dev/null
shows "Session 2 (project): your turn"
if echo n | lanes kill 2 >/dev/null; then fail "killed without a yes"; fi
shows "Session 2 (project): your turn"
echo y | lanes kill 2 >/dev/null
sleep 2
shows "Session 2 interrupted: you stopped it"
lanes remove 2 >/dev/null
shows "Nothing runs."
}

page_part() {
# A session started from the page, talked to, answered, and ended.
refuses "the page is the user's" env CLAUDECODE=1 lanes serve --bind 127.0.0.1
port=$((20000 + RANDOM % 20000))
BOTMAKER_JAVA_OPTS="-Duser.home=$work" lanes serve --bind 127.0.0.1 --port "$port" > "$work/served" 2>&1 &
page=$!
trap 'kill "$page" 2>/dev/null || true; tmux -L lanes kill-server 2>/dev/null || true; rm -rf "$work"' EXIT
for _ in $(seq 40); do grep -q "Ctrl-c ends" "$work/served" && break; sleep 0.25; done
key="$(grep -oE '#[A-Za-z0-9_-]{40,}$' "$work/served" | tr -d '#')"
[ -n "$key" ] || fail "no address: $(cat "$work/served")"
api() {   # api <path> [body]
  curl -s --max-time 30 -H "X-Botmaker-Token: $key" ${2:+--data-binary "$2"} "http://127.0.0.1:$port/api/$1"
}
waits() {   # waits <path> <jq filter>: until it is true
  for _ in $(seq 40); do
    if api "$1" | jq -e "$2" >/dev/null 2>&1; then echo "ok   page: $2"; return; fi
    sleep 0.5
  done
  fail "the page never had $2: $(api "$1")"
}
number="$(api sessions "$(jq -nc --arg d "$work/project" '{dir: $d, account: "", message: "from the phone"}')" | jq .number)"
[ "$number" = 1 ] || fail "no session was started from the page: $number"
waits work '.[0] | .state == "YOUR_TURN" and .account == "3"'
waits lanes/1/chat '.part.lines | map(.who + " " + .text) | .[-2:] == ["USER from the phone", "CLAUDE You said from the phone"]'
next="$(api lanes/1/chat | jq .part.next)"
api lanes/1/say '{"text": "clean"}' >/dev/null
waits "lanes/1/chat?since=$next" '.part.lines[0].text == "clean"'
waits work '.[0].requests[0] | .reviewing == false and (.text | contains("git clean -fd"))'
api lanes/1/say '{"text": "into the dialog"}' | jq -e .error >/dev/null || fail "a message went to an open dialog"
api lanes/1/answer '{"asked": 1, "words": ["yes"]}' | grep -q "not seen" || fail "an old answer was taken"
api lanes/1/answer "{\"asked\": $(api work | jq '.[0].requests[0].asked'), \"words\": [\"no\", \"\"]}" >/dev/null
decided .behavior deny
waits work '.[0] | .state == "YOUR_TURN" and .requests == []'
asking="$work/state/botmaker/lanes/1/asking"
[ ! -e "$asking" ] || fail "a request that is there still shows as opening"
sleep 0.1; : > "$asking"
api lanes/1/say '{"text": "too early"}' | jq -e .error >/dev/null || fail "a message went to a dialog that was opening"
rm "$asking"
(sleep 0.2; : > "$asking") & api lanes/1/say '{"text": "at the same time"}' | jq -e .error >/dev/null \
  || fail "the Enter went to a dialog that opened during the paste"
wait $!; rm "$asking"
[ "$(api lanes/1/changes | jq .git)" = true ] || fail "no changes were shown"
api lanes/1/stop '{}' >/dev/null
waits work '.[0].over'
api lanes/1/remove '{}' >/dev/null
waits work '. == []'

# A conversation begun in some terminal, gone on with from the page; a copy of it while it is open there.
home="$(readlink -f "$work")"
logs="$work/.claude/projects/$(echo "$home/project" | sed 's/[^A-Za-z0-9]/-/g')"
mkdir -p "$logs" "$work/.claude/sessions"
jq -nc --arg d "$home/project" '{type: "user", cwd: $d, entrypoint: "cli", message: {content: "said before"}},
  {type: "ai-title", aiTitle: "An old talk"}' > "$logs/old-1.jsonl"
waits past '.[0] | .id == "old-1" and .title == "An old talk" and .open == false and .lane == 0'
jq -nc --argjson p "$$" '{pid: $p, sessionId: "old-1"}' > "$work/.claude/sessions/$$.json"
api past/old-1/resume '{"copy": false}' | grep -q "open in a terminal" || fail "a conversation was opened twice"
[ "$(api past/old-1/resume '{"copy": true}' | jq .number)" = 1 ] || fail "no copy was started"
waits work '.[0] | .state == "YOUR_TURN" and .title == "An old talk"'
grep -q -- '--resume old-1 --fork-session' "$work/runs" || fail "the copy was not one"
waits lanes/1/chat '.part.lines[0].text == "said before"'
rm "$work/.claude/sessions/$$.json"
[ "$(api past/old-1/resume '{"copy": false}' | jq .number)" = 2 ] || fail "it was not gone on with"
waits past '.[0].lane == 2'
api past/old-1/resume '{"copy": false}' | grep -q "Session 2 has that" || fail "a lane's conversation was opened twice"
waits work '.[1].state == "YOUR_TURN"'
grep -q -- '--resume old-1 *$' "$work/runs" || fail "it was gone on with as a copy"
api lanes/2/stop '{}' >/dev/null
waits work '.[1].over'
jq -nc --argjson p "$$" '{pid: $p, sessionId: "old-1"}' > "$work/.claude/sessions/$$.json"
BOTMAKER_JAVA_OPTS="-Duser.home=$work" refuses "open in a terminal" lanes start 2
api folders/find?words=proj | jq -e --arg d "$home/project" 'index($d) != null' >/dev/null || fail "the folder was not found"
}

chats_part() {
# Conversations another program starts, each on an account of its own.
printf '#!/bin/sh\necho "plain claude $*"\n' > "$work/bin/claude"
chmod +x "$work/bin/claude"
chat() { ANTHROPIC_API_KEY=not-a-key CLAUDE_CONFIG_DIR=/nowhere lanes-claude "$@" < /dev/null; }
ran() {   # ran <slot> <arguments>: the last start
  [ "$(tail -1 "$work/runs")" = "run $1 --require-session -- $2 " ] || fail "expected $1 with '$2', got '$(tail -1 "$work/runs")'"
  echo "ok   account $1: $2"
}
[ "$(chat --version)" = "plain claude --version" ] || fail "asking for the version took an account"
[ ! -e "$work/runs" ] || fail "asking for the version started a conversation"
chat --session-id=aaa --verbose; ran 3 "--session-id=aaa --verbose"
for new in bbb ccc; do chat --session-id "$new"; ran 3 "--session-id $new"; done
chat --session-id=ddd; ran 1 "--session-id=ddd"      # 10% and three new ones at 15 each is past the other's 50%
jq 'map(if .session == "bbb" then .slot = "1" else . end)' "$work/state/botmaker/lanes/chats.json" > "$work/chats"
cp "$work/chats" "$work/state/botmaker/lanes/chats.json"
chat --resume=bbb; ran 1 "--resume=bbb"              # its own account, though the other has more room
chat --resume ddd; ran 1 "--resume ddd"
chat -- --resume=ddd; ran 3 "-- --resume=ddd"        # words after -- are a message, so this is a new conversation
[ "$(jq -r 'map(.session) | sort | join(",")' "$work/state/botmaker/lanes/chats.json")" = aaa,bbb,ccc,ddd ] \
  || fail "kept: $(cat "$work/state/botmaker/lanes/chats.json")"
[ ! -e "$work/leaks" ] || fail "an API key reached Claude"
echo '#!/bin/sh' > "$work/bin/cswap"; echo 'echo "{\"accounts\":[]}"' >> "$work/bin/cswap"
refuses "no account can be used" lanes-claude --resume=aaa
}

orca_part() {
# A lane whose phases are chats in Orca: a limit, a question, its loop ended meanwhile, a chat that was closed.
cat > "$work/bin/orca" <<'EOF'
#!/usr/bin/env bash
# Plays Orca: a chat is a Claude that reads its messages from a pipe, and that a message starts again once it has ended.
said() { printf '%s' "$1" | tr '\n' ' ' >&3; echo >&3; }
begin() {   # begin <chat> <option>
  (cd "$(cat "$FAKE/chat-$1/dir")" && exec setsid lanes-claude "$2=claude-$1" < "$FAKE/chat-$1/pipe" >> "$FAKE/chat-$1/out" 2>&1) &
  echo $! > "$FAKE/chat-$1/process"; echo $! >> "$FAKE/processes"
}
case "$1 $2" in
  "agent launch")
    shift 2
    while [ $# -gt 0 ]; do
      case "$1" in --worktree) dir="${2#path:}"; shift ;; --prompt) prompt="$2"; shift ;; esac
      shift
    done
    if [ ! -e "$FAKE/known" ]; then echo '{"ok":false,"error":{"code":"selector_not_found","message":"no"}}'; exit 1; fi
    id=$(($(ls -d "$FAKE"/chat-* 2>/dev/null | wc -l) + 1))
    mkdir "$FAKE/chat-$id"; echo "$dir" > "$FAKE/chat-$id/dir"; mkfifo "$FAKE/chat-$id/pipe"
    exec 3<> "$FAKE/chat-$id/pipe"
    said "$prompt"; begin "$id" --session-id   # its Claude may come after the answer
    echo "{\"ok\":true,\"result\":{\"outcome\":{\"kind\":\"structured\",\"sessionId\":\"$id\"}}}" ;;
  "repo add") touch "$FAKE/known"; echo '{"ok":true,"result":{}}' ;;
  "chat rename") echo "$6" >> "$FAKE/names"; echo '{"ok":true,"result":{}}' ;;
  "agent send")
    id="${4#orca_session_id:}"
    exec 3<> "$FAKE/chat-$id/pipe"
    said "$6"
    kill -0 "$(cat "$FAKE/chat-$id/process")" 2>/dev/null || begin "$id" --resume
    sleep 1; echo '{"ok":true,"result":{}}' ;;
  "agent show")
    if [ -e "$FAKE/closed" ]; then echo '{"ok":true,"result":{"places":[]}}'
    else echo '{"ok":true,"result":{"places":[{"state":"working"}]}}'; fi ;;
esac
EOF
chmod +x "$work/bin/orca"
trap 'xargs -r kill < "$work/processes" 2>/dev/null || true; tmux -L lanes kill-server 2>/dev/null || true; rm -rf "$work"' EXIT
export BOTMAKER_JAVA_OPTS="-Duser.home=$work"
mkdir -p "$work/config/botmaker"
echo '{"orca": "orca"}' > "$work/config/botmaker/lanes.json"
lanes add "$work/plan.md" --phases 1-3 >/dev/null
ANTHROPIC_API_KEY=not-a-key lanes start 1 >/dev/null
shows "Lane 1 asks you: Which one?"
grep -q "AskUserQuestion" "$work/refused" || fail "a chat asked with \`lanes ask\`"
grep -q -- "^run 3 --require-session -- --plugin-dir=[^ ]*/1/plugin --allowedTools=Bash(lanes done:\*) .*--session-id=claude-1" \
  "$work/runs" || fail "the first chat was not started as the lane's"
grep -q -- "^run 1 .*--resume=claude-1" "$work/runs" || fail "at its limit, the chat did not go to the other account"
[ "$(head -1 "$work/names")" = "lane 1, project phase 1: The first" ] || fail "the chat is named $(head -1 "$work/names")"
refuses "is a chat in Orca" lanes open 1

# Its loop ends; the chat goes on, and the lane takes it up again.
tmux -L lanes kill-session -t =lane-1
shows "Lane 1 interrupted: its terminal is gone"
lanes start 1 >/dev/null
shows "Lane 1 asks you: Which one?"
lanes answer 1 2 >/dev/null
decided '.updatedInput.answers["Which one?"]' blue
shows "phase 3"
[ "$(ls -d "$work"/chat-* | wc -l)" = 3 ] || fail "not one chat a phase"
if kill -0 "$(cat "$work/chat-1/process")" 2>/dev/null; then fail "the Claude of a finished phase was left running"; fi
sleep 2
touch "$work/closed"
shows "Lane 1 interrupted: its chat was closed"
[ ! -e "$work/leaks" ] || fail "leaked, or without: $(cat "$work/leaks")"
lanes remove 1 >/dev/null
shows "Nothing runs."
}

"${part}_part"
echo "lanes-test: ok"
