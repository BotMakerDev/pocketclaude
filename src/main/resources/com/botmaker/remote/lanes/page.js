// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

// The lanes' page. Whatever Claude or a file wrote is set as text, never as HTML.
"use strict"

const KEY = "lanes-token"
const list = document.getElementById("list")
const main = document.getElementById("main")

// The address `lanes serve` prints ends with #<token>. Kept here, then taken out of the address bar.
function takeKey() {
  if (!/^#[\w-]{20,}$/.test(location.hash)) return false
  localStorage.setItem(KEY, location.hash.slice(1))
  history.replaceState(null, "", "#/")
  return true
}
takeKey()

let work = []            // the lanes, as last read
let view = null          // what `main` shows: { route, update?(), close?() }
const drafts = new Map() // what is being written to each lane: { text, to }, `to` being what it answers
const answered = new Set() // "<lane> <asked>" of what was answered here; it stays open until Claude has read it

/** An element: h("a.box", { href }, child, "text"). */
function h(tag, attributes, ...children) {
  const [name, ...classes] = tag.split(".")
  const element = document.createElement(name)
  if (classes.length) element.className = classes.join(" ")
  for (const [key, value] of Object.entries(attributes ?? {})) {
    if (key.startsWith("on")) element.addEventListener(key.slice(2), value)
    else if (typeof value === "boolean" || key === "value") element[key] = value
    else element.setAttribute(key, value)
  }
  element.append(...children.filter((c) => c !== null && c !== undefined && c !== ""))
  return element
}

async function api(path, body) {
  const answer = await fetch("api/" + path, {
    method: body === undefined ? "GET" : "POST",
    headers: { "X-Botmaker-Token": localStorage.getItem(KEY) ?? "" },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  if (answer.status === 401) throw Object.assign(new Error("not let in"), { locked: true })
  const read = await answer.json().catch(() => ({}))
  if (!answer.ok) throw new Error(read.error ?? "the server answered " + answer.status)
  return read
}

let noticeTimer
function notice(text) {
  const box = document.getElementById("notice")
  box.textContent = text
  box.hidden = false
  clearTimeout(noticeTimer)
  noticeTimer = setTimeout(() => { box.hidden = true }, 8000)
}

/** Runs what a button does, once at a time, and says why it failed. @return whether it worked */
async function act(button, does) {
  if (button?.disabled) return false
  if (button) button.disabled = true
  try {
    await does()
    refresh()
    return true
  } catch (e) {
    notice(e.message)
    return false
  } finally {
    if (button) button.disabled = false
  }
}

function ago(at) {
  const minutes = Math.floor((Date.now() - at) / 60000)
  return minutes < 60 ? minutes + " min" : Math.floor(minutes / 60) + " h " + (minutes % 60) + " min"
}

const nameOf = (lane) => (lane.free ? lane.project : lane.label)
const dot = (lane) => h("span.dot" + (lane.needsUser ? ".waits" : lane.state === "WORKING" ? ".runs" : ""))

function stateOf(lane) {
  const words = [lane.stateName]
  if (lane.until > Date.now()) {
    words.push("until " + new Date(lane.until).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" }))
  }
  if (!lane.over && lane.since > 0 && !lane.free) words.push(ago(lane.since))
  if (lane.stopAsked) words.push(lane.free ? "stops after this turn" : "stops after this phase")
  return words.join(", ")
}

// --- what waits for the user

/** The box to answer in, or null when nothing waits. Rebuilt only when `waitsFor` changes: it may be half filled in. */
function waiting(lane) {
  if (!lane.needsUser) return null
  const box = h("div.box.ask", null, h("div.row", null, h("span.dot.waits"),
    h("a", { href: "#/lane/" + lane.number, class: "grow" }, h("b", null, nameOf(lane) + (lane.free ? " (" + lane.label.toLowerCase() + ") " : " ") + lane.stateName))))
  const request = lane.requests[0]
  const answer = (button, asked, words) => act(button, () => reply(lane.number, asked, words))
  if (isAnswered(lane)) {
    box.append(h("p.muted", null, "Answered. Claude has not taken it yet."), terminal(lane))
  } else if (request && request.menus.length === 0) {
    const why = h("input", { placeholder: "Why not (optional)", "aria-label": "Why not" })
    box.append(h("pre", null, request.text), request.why ? h("p.small.muted", null, "Because " + request.why) : "",
      h("div.buttons", null,
        h("button.main", { onclick: (e) => answer(e.currentTarget, request.asked, ["yes"]) }, "Allow"),
        h("button", { onclick: (e) => answer(e.currentTarget, request.asked, ["no", why.value]) }, "Refuse")),
      h("div.buttons", null, why))
  } else if (request) {
    menus(box, request, answer)
  } else if (lane.question) {
    box.append(h("p.question", null, lane.question.text), h("div.buttons", null, ...lane.question.options.map((o, i) =>
      h("button", { onclick: (e) => answer(e.currentTarget, lane.question.asked, [String(i + 1)]) }, o))))
  } else {
    box.append(h("p", null, lane.detail))
    if (lane.over) {
      box.append(h("div.buttons", null, h("button.main", {
        onclick: (e) => act(e.currentTarget, () => api("lanes/" + lane.number + "/start", {})),
      }, "Go on with it")))
    } else {
      box.append(terminal(lane))
    }
  }
  return box
}

/** One question with one answer is sent by its button; anything more, by Send. */
function menus(box, request, answer) {
  const direct = request.menus.length === 1 && !request.menus[0].several
  const chosen = request.menus.map(() => new Set())
  const written = []
  request.menus.forEach((menu, m) => {
    const buttons = menu.options.map((option, i) => h("button", {
      "aria-pressed": "false",
      onclick: (e) => {
        if (direct) return answer(e.currentTarget, request.asked, [String(i + 1)])
        if (!menu.several && !chosen[m].has(i)) chosen[m].clear()
        if (!chosen[m].delete(i)) chosen[m].add(i)
        buttons.forEach((b, j) => {
          b.classList.toggle("on", chosen[m].has(j))
          b.setAttribute("aria-pressed", String(chosen[m].has(j)))
        })
      },
    }, option))
    written.push(h("input", { placeholder: "Or write an answer", "aria-label": "Answer to: " + menu.question }))
    box.append(h("p.question", null, menu.question + (menu.several ? " (several are possible)" : "")),
      h("div.buttons", null, ...buttons), h("div.buttons", null, written[m]))
  })
  box.append(h("div.buttons", null, h("button.main", {
    onclick: (e) => {
      const words = chosen.map((set, m) => written[m].value.trim() || [...set].sort((a, b) => a - b).map((i) => i + 1).join(","))
      if (words.some((w) => !w)) return notice("Answer every question first.")
      answer(e.currentTarget, request.asked, words)
    },
  }, "Send")))
}

/** What an answer to this lane would answer, by when it was asked; 0 when nothing is. */
const askedOf = (lane) => lane.requests[0]?.asked ?? lane.question?.asked ?? 0
const isAnswered = (lane) => answered.has(lane.number + " " + askedOf(lane))

async function reply(number, asked, words) {
  await api("lanes/" + number + "/answer", { asked, words })
  answered.add(number + " " + asked)
}

const waitsFor = (lane) => JSON.stringify([isAnswered(lane), lane.needsUser,lane.state, lane.over, lane.detail, lane.requests[0], lane.question])

function terminal(lane) {
  return h("p.small.muted", null, "In a terminal on the computer: ", h("code", null, "lanes open " + lane.number))
}

// --- the list

const asks = new Map()   // the boxes on the list, kept while what they ask stays the same
let drawn = ""

function draw() {
  const wait = work.filter((l) => l.needsUser)
  document.title = (wait.length ? "(" + wait.length + ") " : "") + "Lanes"
  const minute = Math.floor(Date.now() / 60000)
  const now = JSON.stringify([work, location.hash, minute, answered.size])
  if (now !== drawn) {
    drawn = now
    // A lane's number is given again once it is removed.
    for (const number of drafts.keys()) if (!work.some((l) => l.number === number)) drafts.delete(number)
    for (const [number, kept] of asks) {
      const lane = wait.find((l) => l.number === number)
      if (!lane || waitsFor(lane) !== kept.of) asks.delete(number)
    }
    for (const lane of wait) if (!asks.has(lane.number)) asks.set(lane.number, { of: waitsFor(lane), box: waiting(lane) })
    drawList(wait)
  }
  view?.update?.()
}

function drawList(wait) {
  const box = (lane) => h("a.box" + (location.hash.startsWith("#/lane/" + lane.number + "/")
      || location.hash === "#/lane/" + lane.number ? ".on" : ""), { href: "#/lane/" + lane.number },
    h("div.row", null, dot(lane), h("div.grow", null,
      h("div.cut", null, h("b", null, nameOf(lane)), " ", h("span.muted", null, lane.free ? lane.label.toLowerCase() : lane.project)),
      lane.title ? h("div.cut", null, (lane.phase ? "Phase " + lane.phase + ": " : "") + lane.title) : null,
      h("div.small.muted", null, stateOf(lane) + (lane.free ? "" : ", " + lane.left + " of " + lane.total + " phases left")))))
  const part = (title, lanes) => (lanes.length ? [h("h2", null, title), ...lanes.map(box)] : [])
  // Moved, a field loses its focus and the keyboard closes.
  const writing = list.contains(document.activeElement) ? document.activeElement : null
  const top = list.scrollTop
  list.replaceChildren(
    h("div.row", null, h("h1.grow", null, "Work"), h("a.button", { href: "#/past" }, "Resume"),
      h("a.button.main", { href: "#/new" }, "New")),
    ...(wait.length ? [h("h2", null, "Needs you (" + wait.length + ")"), ...wait.map((l) => asks.get(l.number).box)] : []),
    ...part("Lanes", work.filter((l) => !l.free)), ...part("Sessions", work.filter((l) => l.free)),
    work.length ? "" : h("p.muted", null, "Nothing runs. New starts a session or a plan; Resume goes on with a conversation you had."))
  list.scrollTop = top
  if (writing?.isConnected) writing.focus()
}

// --- a lane: its chat

const READS = new Set(["Read", "Grep", "Glob", "LS", "NotebookRead"])
const CHANGES = new Set(["Edit", "Write", "MultiEdit", "NotebookEdit"])

function didWords(lines) {
  const count = (test) => lines.filter(test).length
  const read = count((l) => READS.has(l.tool))
  const changed = new Set(lines.filter((l) => CHANGES.has(l.tool)).map((l) => l.text)).size
  const ran = count((l) => l.tool === "Bash")
  const other = lines.filter((l) => !READS.has(l.tool) && !CHANGES.has(l.tool) && l.tool !== "Bash")
  const words = []
  if (read) words.push("looked " + read + (read > 1 ? " times" : " time"))
  if (changed) words.push("changed " + changed + (changed > 1 ? " files" : " file"))
  if (ran) words.push("ran " + ran + (ran > 1 ? " commands" : " command"))
  if (other.length) words.push("used " + [...new Set(other.map((l) => l.tool))].join(", "))
  const text = words.join(", ")
  return text.charAt(0).toUpperCase() + text.slice(1)
}

/** Lines as elements, tool uses that follow each other as one. */
function bubbles(lines) {
  const out = []
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    if (line.who === "USER") out.push(h("div.said", null, line.text))
    else if (line.who === "CLAUDE") out.push(h("div.claude", null, ...prose(line.text)))
    else if (line.who === "LANES") {
      out.push(h("details.did", null, h("summary", null, "The lanes program told it what to do"), h("p", null, line.text)))
    } else {
      const from = i
      while (i + 1 < lines.length && lines[i + 1].who === "DID") i++
      out.push(did(lines.slice(from, i + 1)))
    }
  }
  return out
}

function did(lines) {
  const box = h("details.did", null, h("summary", null, didWords(lines)),
    h("ul", null, ...lines.map((l) => h("li", null, l.tool + (l.text ? ": " + l.text : "")))))
  box.lines = lines
  return box
}

/** The Markdown Claude writes most: paragraphs, lists, headings, code, tables. */
function prose(text) {
  const out = []
  const lines = text.split("\n")
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    const fence = line.match(/^\s*(```+|~~~+)/)
    if (fence) {
      const code = []
      while (++i < lines.length && !lines[i].trim().startsWith(fence[1])) code.push(lines[i])
      out.push(h("pre", null, h("code", null, code.join("\n"))))
    } else if (/^#{1,6}\s/.test(line)) {
      out.push(h("h3", null, ...inline(line.replace(/^#+\s/, ""))))
    } else if (/^\s*([-*]|\d+[.)])\s/.test(line)) {
      const ordered = /^\s*\d/.test(line)
      const items = []
      for (; i < lines.length && lines[i].trim(); i++) {
        const item = lines[i].match(/^\s*(?:[-*]|\d+[.)])\s+(.*)$/)
        if (item) items.push([item[1]])
        else items.at(-1).push(lines[i].trim())
      }
      i--
      const start = ordered ? { start: line.trim().match(/^\d+/)[0] } : null
      out.push(h(ordered ? "ol" : "ul", start, ...items.map((words) => h("li", null, ...inline(words.join(" "))))))
    } else if (/^\s*\|.*\|\s*$/.test(line) && /^\s*\|[\s:|-]+\|\s*$/.test(lines[i + 1] ?? "")) {
      const rows = []
      for (; i < lines.length && /^\s*\|/.test(lines[i]); i++) {
        if (rows.length !== 1 || !/^\s*\|[\s:|-]+\|\s*$/.test(lines[i])) rows.push(lines[i])
        else rows.push(null)
      }
      i--
      const cells = (row, tag) => h("tr", null, ...row.trim().replace(/^\||\|$/g, "").split("|")
        .map((c) => h(tag, null, ...inline(c.trim()))))
      out.push(h("table", null, ...rows.filter((r) => r !== null).map((r, n) => cells(r, n ? "td" : "th"))))
    } else if (line.trim()) {
      const words = [line]
      while (i + 1 < lines.length && lines[i + 1].trim() && !/^\s*([-*]\s|\d+[.)]\s|#{1,6}\s|```|~~~|\|)/.test(lines[i + 1])) {
        words.push(lines[++i])
      }
      out.push(h("p", null, ...inline(words.join(" "))))
    }
  }
  return out
}

function inline(text) {
  return text.split(/(`[^`]+`|\*\*[^*]+\*\*)/).map((part) => {
    if (/^`[^`]+`$/.test(part)) return h("code", null, part.slice(1, -1))
    if (/^\*\*[^*]+\*\*$/.test(part)) return h("b", null, ...inline(part.slice(2, -2)))
    return part
  })
}

function laneView(number) {
  const title = h("div.grow")
  const others = h("div.others")
  const menu = h("details.menu")
  const older = h("button", { onclick: (e) => act(e.currentTarget, before), hidden: true }, "Show what came before")
  const chat = h("div")
  const now = h("p.now")
  const scroll = h("div.scroll", null, older, chat, now)
  const ask = h("div.waiting")
  const text = h("textarea", { rows: 1, "aria-label": "Message", value: drafts.get(number)?.text ?? "" })
  const send = h("button.main", { type: "submit" }, "Send")
  const form = h("form", { onsubmit: (e) => { e.preventDefault(); submit() } }, text, send)
  const lane = () => work.find((l) => l.number === number)
  let log = null
  let first = 0
  let next = 0
  let busy = false       // a message is on its way
  let sending = []       // sent, and not in the chat yet
  let asked = ""
  let menuOf = ""
  let closed = false
  let reading = false

  const size = () => {
    text.style.height = "auto"
    text.style.height = Math.min(text.scrollHeight + 2, 180) + "px"
  }
  text.addEventListener("input", () => {
    const l = lane()
    if (!text.value.trim()) drafts.delete(number)
    else drafts.set(number, { text: text.value, to: drafts.get(number)?.to ?? (l ? askedOf(l) : 0) })
    size()
  })
  text.addEventListener("keydown", (e) => {
    // On a phone, Enter makes a new line: there is no Shift to hold.
    if (e.key === "Enter" && !e.shiftKey && !e.isComposing && matchMedia("(pointer: fine)").matches) {
      e.preventDefault()
      submit()
    }
  })

  const atEnd = () => scroll.scrollHeight - scroll.scrollTop - scroll.clientHeight < 80
  const toEnd = () => { scroll.scrollTop = scroll.scrollHeight }

  function add(lines) {
    for (const line of lines) {
      const at = line.who === "USER" ? sending.findIndex((s) => s.text === line.text) : -1
      if (at >= 0) sending.splice(at, 1)[0].box.remove()
    }
    const last = [...chat.children].findLast((c) => !c.classList.contains("sending"))
    if (last?.lines && lines[0]?.who === "DID") {   // goes on with the same work
      let more = lines.findIndex((l) => l.who !== "DID")
      if (more < 0) more = lines.length
      const joined = did([...last.lines, ...lines.slice(0, more)])
      joined.open = last.open
      last.replaceWith(joined)
      lines = lines.slice(more)
    }
    const waits = sending[0]?.box ?? null
    for (const bubble of bubbles(lines)) chat.insertBefore(bubble, waits)
  }

  async function read() {
    if (reading || closed) return
    reading = true
    try {
      const talk = await api("lanes/" + number + "/chat" + (log ? "?since=" + next : ""))
      if (closed) return
      const end = atEnd() || !log
      if (log && talk.log !== log) {   // a new phase, or a new conversation: from its end
        log = null
        chat.replaceChildren(...sending.map((s) => s.box))
        return
      }
      if (!log) {
        first = talk.part.first
        older.hidden = first === 0
      }
      log = talk.log || null
      next = talk.part.next
      if (talk.part.lines.length) add(talk.part.lines)
      if (end) toEnd()
    } catch (e) {
      if (!e.locked) now.textContent = "The chat could not be read: " + e.message
    } finally {
      reading = false
    }
  }

  async function before() {
    const talk = await api("lanes/" + number + "/chat?before=" + first)
    if (talk.log !== log) return
    const height = scroll.scrollHeight
    first = talk.part.first
    older.hidden = first === 0
    chat.prepend(...bubbles(talk.part.lines))
    scroll.scrollTop += scroll.scrollHeight - height
  }

  async function submit() {
    const words = text.value.trim()
    const to = lane()
    if (!words || !to || busy) return
    const request = to.requests[0]
    const asked = askedOf(to)
    const draft = drafts.get(number)
    if (draft && draft.to !== asked) {   // written as a message, or to another question
      draft.to = asked
      return notice(asked ? "Something is asked there since you began to write. Send again to answer it with this."
        : "What you were answering is over. Send again to send this as a message.")
    }
    if (asked && isAnswered(to)) return notice("You answered that already; Claude has not taken it yet.")
    busy = true
    await act(send, async () => {
      if (asked) await reply(number, asked, [words])
      else await api("lanes/" + number + "/say", { text: words })
      if (text.value.trim() === words) {
        text.value = ""
        drafts.delete(number)
        size()
      }
      // A dialog's answer is no message, and a command is not in the log as it was typed.
      if (request || /^[/!]/.test(words)) return
      const box = h("div.said.sending", null, words)
      sending.push({ text: words, box })
      chat.append(box)
      toEnd()
    })
    busy = false
    if (closed) return
    update()
    text.focus()
  }

  function drawMenu(l) {
    const item = (words, does) => h("button", { onclick: (e) => { menu.open = false; act(e.currentTarget, does) } }, words)
    const go = (what) => () => api("lanes/" + number + "/" + what, {})
    const items = [h("a.button", { href: "#/lane/" + number + "/changes" }, "Changes")]
    if (l.over) {
      if (l.free || l.left) items.push(item("Go on with it", go("start")))
      items.push(item("Remove from the list", async () => { await go("remove")(); location.hash = "#/" }))
    } else {
      if (!l.stopAsked) items.push(item(l.free ? "Stop after this turn" : "Stop after this phase", go("stop")))
      items.push(h("a.button", { href: "#/lane/" + number + "/end" }, "Stop now…"), terminal(l))
    }
    menu.replaceChildren(h("summary", null, "More"), h("div", null, ...items))
  }

  function update() {
    const l = lane()
    if (!l) {
      title.replaceChildren(h("b", null, "This one is not there any more"))
      form.hidden = true
      return
    }
    title.replaceChildren(
      h("div.cut", null, h("b", null, l.free ? (l.title || l.project) + ", " + l.label.toLowerCase() : l.label + (l.phase ? ", phase " + l.phase + ": " + l.title : ""))),
      h("div.small.muted.cut", null, (l.account ? "Account " + l.account + ", " : "") + stateOf(l)))
    const waits = work.filter((o) => o.needsUser && o.number !== number)
    others.replaceChildren(...waits.slice(0, 1).map((o) => h("a.box", { href: waits.length > 1 ? "#/" : "#/lane/" + o.number },
      h("div.row", null, dot(o), waits.length > 1 ? waits.length + " others need you" : nameOf(o) + " " + o.stateName))))
    others.hidden = !waits.length
    const state = JSON.stringify([l.over, l.free, l.left, l.stopAsked])
    if (state !== menuOf) {
      menuOf = state
      drawMenu(l)
    }
    if (waitsFor(l) !== asked) {
      asked = waitsFor(l)
      const box = waiting(l)
      const end = atEnd()
      ask.replaceChildren(...(box ? [box] : []))
      ask.hidden = !box
      if (end) toEnd()
    }
    now.textContent = l.state === "WORKING" ? "Working…" : l.needsUser || !l.detail ? "" : l.detail
    const request = l.requests[0]
    const several = request && request.menus.length !== 1
    form.hidden = l.over
    text.disabled = Boolean(several)
    send.disabled = busy || Boolean(several)
    text.placeholder = several ? "Answer above first" : request || l.question ? "Or write an answer" : "Message"
  }

  main.replaceChildren(h("div.head", null, h("a.button.back", { href: "#/" }, "Back"), title, menu), others, scroll,
    h("div.foot", null, ask, form))
  update()
  size()
  read()
  const timer = setInterval(() => { if (!document.hidden) read() }, 1500)
  return { update, close() { closed = true; clearInterval(timer) } }
}

// --- what a lane changed, and ending it now

function changesView(number, ending) {
  const body = h("div.scroll", null, h("p.muted", null, "Reading…"))
  const lane = work.find((l) => l.number === number)
  main.replaceChildren(h("div.head", null, h("a.button", { href: "#/lane/" + number }, "Back"),
    h("b.grow", null, (ending ? "Stop now: " : "Not committed: ") + (lane ? nameOf(lane) : number))), body)
  api("lanes/" + number + "/changes").then((c) => {
    const files = !c.git ? "Its folder is not a git repository." : c.files ? null : "Nothing is uncommitted."
    body.replaceChildren(
      ...(ending ? [h("div.box.ask", null,
        h("p", null, "This ends it in the middle of its work. Its files stay as they are, and it can be gone on with later."),
        h("div.buttons", null, h("button.main", {
          onclick: async (e) => {
            if (await act(e.currentTarget, () => api("lanes/" + number + "/kill", {}))) location.hash = "#/lane/" + number
          },
        }, "Stop it now")))] : []),
      files ? h("p", null, files) : h("pre", null, c.files), c.diff ? h("pre", null, c.diff) : "",
      c.cut ? h("p.muted", null, "The rest is not shown.") : "")
  }).catch((e) => body.replaceChildren(h("p", null, e.message)))
  return {}
}

// --- the conversations held in any folder

const SHOWN = 30

function pastView() {
  const search = h("input", { type: "search", placeholder: "Search by name, words or folder", "aria-label": "Search conversations" })
  const found = h("div", null, h("p.muted", null, "Reading…"))
  let talks = []
  let chosen = ""
  let shown = SHOWN
  let resuming = false

  function choices(talk) {
    const quoted = (text) => "'" + text.replaceAll("'", "'\\''") + "'"
    if (talk.ai !== "CLAUDE") {
      return [h("p.small.muted", null, talk.aiName + " is not led from here yet. In a terminal on the computer:"),
        h("pre", null, "cd " + quoted(talk.dir) + " && codex resume " + quoted(talk.id))]
    }
    const go = (words, copy, main) => {
      const button = h("button" + (main ? ".main" : ""), { onclick: () => resume(button, talk, copy) }, words)
      button.disabled = resuming
      return button
    }
    if (talk.lane) {
      return [h("div.buttons", null, h("a.button.main", { href: "#/lane/" + talk.lane }, "Open session " + talk.lane),
        go("Go on with a copy", true, false))]
    }
    if (!talk.open) return [h("div.buttons", null, go("Go on with it", false, true), go("Go on with a copy", true, false))]
    return [h("p.small.muted", null, "It is open in a terminal. To go on with it here, end it there first, with /exit. "
      + "A copy starts from what was said so far; the one in the terminal does not see what you do in it."),
      h("div.buttons", null, go("Go on with a copy", true, true), h("button", { onclick: (e) => act(e.currentTarget, read) }, "I ended it: look again"))]
  }

  async function resume(button, talk, copy) {
    let made
    resuming = true   // the list may be drawn again before the answer comes
    const worked = await act(button, async () => {
      made = await api("past/" + encodeURIComponent(talk.id) + "/resume", { copy })
      work = await api("work")
    })
    resuming = false
    drawFound()
    if (worked) location.hash = "#/lane/" + made.number
  }

  function drawFound() {
    const words = search.value.toLowerCase().split(/\s+/).filter(Boolean)
    const fits = talks.filter((t) => {
      const all = [t.title, t.last, t.dir, t.aiName].join(" ").toLowerCase()
      return words.every((w) => all.includes(w))
    })
    found.replaceChildren(...fits.slice(0, shown).map((talk) => {
      const on = talk.id === chosen
      return h("div.box" + (on ? ".on" : ""), null,
        h("button.plain", { "aria-expanded": String(on), onclick: () => { chosen = on ? "" : talk.id; drawFound() } },
          h("div.cut", null, h("b", null, talk.title || talk.last || "No name")),
          talk.title && talk.last ? h("div.cut", null, "You: " + talk.last) : null,
          h("div.small.muted.cut", null, [talk.dir.split("/").at(-1), talk.aiName, when(talk.at),
            talk.lane ? "session " + talk.lane : talk.open ? "open in a terminal" : ""].filter(Boolean).join(", "))),
        ...(on ? [h("p.small.muted", null, talk.dir), ...choices(talk)] : []))
    }), fits.length ? "" : h("p.muted", null, talks.length ? "None has those words." : "No conversation was found."),
    fits.length > shown ? h("button", { onclick: () => { shown += SHOWN; drawFound() } }, "Show older ones (" + (fits.length - shown) + ")") : "")
  }

  async function read() {
    talks = await api("past")
    drawFound()
  }

  search.addEventListener("input", () => { shown = SHOWN; drawFound() })
  main.replaceChildren(h("div.head", null, h("a.button.back", { href: "#/" }, "Back"), h("b", null, "Resume"), h("div.grow", null, search)),
    h("div.scroll", null, found))
  read().catch((e) => found.replaceChildren(h("p", null, e.message)))
  return {}
}

function when(at) {
  const minutes = Math.floor((Date.now() - at) / 60000)
  if (minutes < 1) return "now"
  if (minutes < 60) return minutes + " min ago"
  if (minutes < 24 * 60) return Math.floor(minutes / 60) + " h ago"
  return new Date(at).toLocaleDateString([], { day: "numeric", month: "short", year: "numeric" })
}

// --- a new session or lane

function newView() {
  let dir = ""
  let plan = ""
  let talk = true
  const folders = h("div")
  const kind = h("div.buttons")
  const what = h("div")
  const start = h("button.main", { onclick: (e) => begin(e.currentTarget) }, "Start")
  const message = h("textarea", { rows: 4, placeholder: "What should it do?", "aria-label": "First message" })
  const account = h("select", { "aria-label": "Account" }, h("option", { value: "" }, "The one with the most room"))
  const modules = h("input", { placeholder: "All of the folder", "aria-label": "What it may change" })
  const phases = h("div")

  const search = h("input", { type: "search", placeholder: "Search a folder by name", "aria-label": "Search a folder" })
  const pick = (path) => { dir = path; plan = ""; search.value = ""; drawFolders(); drawWhat() }
  let recent = []
  let searching
  search.addEventListener("input", () => {
    clearTimeout(searching)
    searching = setTimeout(find, 200)
  })

  async function find() {
    const words = search.value.trim()
    if (!words) return drawFolders()
    try {
      const paths = await api("folders/find?words=" + encodeURIComponent(words))
      if (words !== search.value.trim()) return   // typed on, or picked, meanwhile
      folders.replaceChildren(...choice(paths), paths.length ? "" : h("p.muted", null, "No folder has those words in its path."))
    } catch (e) { notice(e.message) }
  }

  const choice = (paths) => paths.map((path) => h("button.box" + (path === dir ? ".on" : ""), { onclick: () => pick(path) },
    h("b", null, path.split("/").at(-1)), h("div.small.muted", null, path)))

  async function drawFolders(browse) {
    if (browse === undefined) {
      folders.replaceChildren(...choice(recent.includes(dir) || !dir ? recent : [dir, ...recent]),
        h("button", { onclick: () => drawFolders("") }, "Look through the folders"))
      return
    }
    try {
      const { here } = await api("folders?path=" + encodeURIComponent(browse))
      folders.replaceChildren(h("p", null, here.path), h("div.buttons", null,
        h("button.main", { onclick: () => pick(here.path) }, "Take this folder"),
        here.parent ? h("button", { onclick: () => drawFolders(here.parent) }, "Up") : "",
        h("button", { onclick: () => drawFolders() }, "Cancel"),
        ...here.dirs.map((name) => h("button", { onclick: () => drawFolders(here.path + "/" + name) }, name))))
    } catch (e) { notice(e.message) }
  }

  function drawWhat() {
    kind.replaceChildren(...[["Talk", true], ["Run a plan", false]].map(([words, value]) =>
      h("button" + (talk === value ? ".on" : ""), { "aria-pressed": String(talk === value), onclick: () => { talk = value; drawWhat() } }, words)))
    if (talk) {
      what.replaceChildren(h("h2", null, "First message (optional)"), message, h("h2", null, "Account"), account)
    } else {
      const plans = h("div", null, h("p.muted", null, dir ? "Reading…" : "Choose the project first."))
      phases.replaceChildren()
      what.replaceChildren(h("h2", null, "Plan"), plans, phases, h("h2", null, "What it may change (names, with commas)"), modules)
      if (dir) drawPlans(plans, dir)
    }
  }

  async function drawPlans(box, of) {
    try {
      const plans = await api("plans?dir=" + encodeURIComponent(of))
      if (of !== dir) return
      const choice = h("select", { "aria-label": "Plan", onchange: () => { plan = choice.value; drawPhases() } },
        h("option", { value: "" }, plans.length ? "Choose a plan" : "No plan with phases found"),
        ...plans.map((p) => h("option", { value: p.path }, p.name + " (" + p.phases + " phases)")))
      box.replaceChildren(choice)
    } catch (e) { box.replaceChildren(h("p", null, e.message)) }
  }

  async function drawPhases() {
    phases.replaceChildren()
    if (!plan) return
    const of = plan
    try {
      const read = await api("plan?path=" + encodeURIComponent(of))
      if (of !== plan) return
      phases.replaceChildren(h("h2", null, "Phases"), ...read.map((p) => h("label.phase", null,
        h("input", { type: "checkbox", value: p.id, disabled: Boolean(p.lane) }),
        h("span", null, p.id + ": " + p.title, h("span.small.muted", null, (p.ask ? " Asks you." : "")
          + (p.after.length ? " After " + p.after.join(", ") + "." : "") + (p.lane ? " In " + p.lane + "." : ""))))))
    } catch (e) { notice(e.message) }
  }

  async function begin(button) {
    if (!dir) return notice("Choose the project first.")
    let made
    const worked = await act(button, async () => {
      made = talk ? await api("sessions", { dir, message: message.value.trim(), account: account.value })
        : await api("lanes", { dir, plan, modules: modules.value,
          phases: [...phases.querySelectorAll("input:checked")].map((i) => i.value) })
      work = await api("work")
    })
    if (!worked) return
    made.notes?.forEach(notice)
    location.hash = "#/lane/" + made.number
  }

  main.replaceChildren(h("div.head", null, h("a.button.back", { href: "#/" }, "Back"), h("b.grow", null, "New")),
    h("div.scroll", null, h("h2", null, "Project"), h("div.search", null, search), folders, h("h2", null, "What to do"), kind, what),
    h("div.foot", null, h("div.row", null, start)))
  drawWhat()
  api("folders").then((f) => { recent = f.recent; if (!dir) dir = recent[0] ?? ""; if (!search.value.trim()) drawFolders(); drawWhat() })
    .catch((e) => notice(e.message))
  api("accounts").then((all) => account.append(...all.map((a) => h("option", { value: a.slot }, "Account " + a.slot + ": "
      + (a.known ? a.fiveHour + "% of 5 hours, " + a.sevenDay + "% of 7 days used" : "use not known")
      + (a.active ? " (your default login)" : "")))))
    .catch((e) => notice(e.message))
  return {}
}

// --- which of them is shown

function route() {
  view?.close?.()
  const [, place, number, part] = location.hash.split("/")
  document.body.classList.toggle("inside", Boolean(place))
  if (place === "lane" && /^\d+$/.test(number ?? "")) {
    view = part ? changesView(Number(number), part === "end") : laneView(Number(number))
  } else if (place === "new") {
    view = newView()
  } else if (place === "past") {
    view = pastView()
  } else {
    view = null
    main.replaceChildren(h("div.scroll", null, h("p.muted", null, "Choose a lane or a session, or start a new one.")))
  }
  draw()
}

let failing = 0
let locked = false
async function refresh() {
  try {
    work = await api("work")
    if (failing > 2) document.getElementById("notice").hidden = true
    failing = 0
    draw()
  } catch (e) {
    if (e.locked) {
      locked = true
      clearInterval(polling)
      view?.close?.()
      document.body.classList.remove("inside")
      list.replaceChildren(h("h1", null, "Lanes"), h("p", null, "Open the whole address that ", h("code", null, "lanes serve"),
        " shows on the computer, or scan its code. It holds the key to this page."))
      main.replaceChildren()
    } else if (++failing > 2) {
      notice("The computer does not answer. What runs there goes on.")
    }
  }
}

addEventListener("hashchange", () => {
  if (takeKey()) location.reload()
  else if (!locked) route()
})
document.addEventListener("visibilitychange", () => { if (!document.hidden) refresh() })
const polling = setInterval(() => { if (!document.hidden) refresh() }, 2000)
refresh().then(() => { if (!locked) route() })
