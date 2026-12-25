// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.botmaker.remote.Proc;

/** The Claude accounts of {@code cswap list --json}, by slot number, and which one a phase starts on. */
public final class Accounts {

    /** What a phase that has just started will still use of its five hours, in percent: usage shows it only later. */
    static final int RUNNING_PHASE = 15;

    /** When to ask again about an account whose reset time is not known. */
    static final Duration ASK_AGAIN = Duration.ofMinutes(10);

    private static final ObjectMapper JSON = new ObjectMapper();

    /** @param resets when the window empties; null when cswap does not say */
    record Usage(double percent, Instant resets) {
    }

    /** @param loginEnds null when cswap does not say */
    record Account(String slot, boolean active, boolean known, Usage fiveHour, Usage sevenDay, Instant loginEnds) {

        boolean signedIn(Instant now) {
            return loginEnds == null || loginEnds.isAfter(now);
        }
    }

    sealed interface Choice {
    }

    record Taken(Account account) implements Choice {
    }

    /**
     * @param account the one waited for; null when none can be used
     * @param why     one line for the user
     */
    record Wait(Account account, Instant until, String why) implements Choice {
    }

    private Accounts() {
    }

    static List<Account> list() throws IOException {
        Proc listed = Proc.run(Duration.ofSeconds(40), "cswap", "list", "--json");
        if (!listed.ok()) throw new IOException("cswap list: " + listed.out().strip());
        return parse(listed.out());
    }

    static List<Account> parse(String text) throws IOException {
        int start = text.indexOf('{');   // a warning may come first: Proc merges stderr
        if (start < 0) throw new IOException("cswap list gave no JSON");
        List<Account> accounts = new ArrayList<>();
        for (JsonNode a : JSON.readTree(text.substring(start)).path("accounts")) {
            accounts.add(new Account(a.path("number").asText(), a.path("active").asBoolean(),
                    "ok".equals(a.path("usageStatus").asText()), usage(a.path("usage").path("fiveHour")),
                    usage(a.path("usage").path("sevenDay")), instant(a.path("loginExpiresAt"))));
        }
        return List.copyOf(accounts);
    }

    private static Usage usage(JsonNode window) {
        return new Usage(window.path("pct").asDouble(0), instant(window.path("resetsAt")));
    }

    private static Instant instant(JsonNode node) {
        if (!node.isTextual()) return null;
        try {
            return OffsetDateTime.parse(node.asText()).toInstant();
        } catch (DateTimeParseException e) {
            return null;   // read as "not said"
        }
    }

    /**
     * The account with the most room, or how long to wait for one.
     *
     * @param allowed the lane's slots; empty for all
     * @param busy    how many lanes run on each slot
     */
    static Choice choose(List<Account> accounts, List<String> allowed, Map<String, Integer> busy, Settings settings,
                         Instant now) {
        List<Account> usable = accounts.stream()
                .filter(a -> allowed.isEmpty() || allowed.contains(a.slot()))
                .filter(a -> settings.useActiveLogin() || !a.active())
                .toList();
        List<Account> ready = usable.stream().filter(a -> a.known() && a.signedIn(now)).toList();
        if (ready.isEmpty()) {
            String signIn = String.join(", ", usable.stream().filter(a -> !a.signedIn(now)).map(Account::slot).toList());
            return new Wait(null, now.plus(ASK_AGAIN), signIn.isEmpty() ? "no account can be used: see `lanes accounts`"
                    : "sign in again to account " + signIn);
        }
        Comparator<Account> mostRoom = Comparator.comparingDouble(a -> load(a, busy));
        return ready.stream()
                .filter(a -> load(a, busy) < settings.fiveHourOf(a.slot())
                        && a.sevenDay().percent() < settings.sevenDay())
                .min(mostRoom.thenComparingDouble(a -> a.sevenDay().percent()))
                .<Choice>map(Taken::new)
                .orElseGet(() -> firstFree(ready, settings, now));
    }

    /**
     * The account for a conversation that somebody waits for, so it never waits. Past the lanes' own limits it gets the
     * account with the most left; with nothing left, the one that resets first, and Claude itself says when; with no use
     * known, any that is signed in.
     *
     * @param last the slot it ran on before, which it keeps while there is room: the start of a long conversation is
     *             cached there. Empty for a new one
     */
    static Account forChat(List<Account> accounts, String last, Map<String, Integer> busy, Settings settings,
                           Instant now) throws IOException {
        if (!last.isEmpty() && choose(accounts, List.of(last), Map.of(), settings, now) instanceof Taken same) {
            return same.account();
        }
        Choice choice = choose(accounts, List.of(), busy, settings, now);
        if (choice instanceof Taken taken) return taken.account();
        Wait wait = (Wait) choice;
        List<Account> signedIn = accounts.stream()
                .filter(a -> a.signedIn(now) && (settings.useActiveLogin() || !a.active())).toList();
        return signedIn.stream().filter(a -> a.known() && fullest(a) < 100)
                .min(Comparator.comparingDouble(Accounts::fullest))
                .or(() -> Optional.ofNullable(wait.account()))
                .or(() -> signedIn.stream().filter(a -> a.slot().equals(last)).findFirst())
                .or(() -> signedIn.stream().findFirst())
                .orElseThrow(() -> new IOException(wait.why()));
    }

    private static double fullest(Account account) {
        return Math.max(account.fiveHour().percent(), account.sevenDay().percent());
    }

    private static double load(Account account, Map<String, Integer> busy) {
        return account.fiveHour().percent() + RUNNING_PHASE * busy.getOrDefault(account.slot(), 0);
    }

    private static Wait firstFree(List<Account> ready, Settings settings, Instant now) {
        Wait first = null;
        for (Account a : ready) {
            Instant free = now;
            // Only a lane on it fills it: its end is not a matter of time, so ask again soon.
            boolean lanesOnly = true;
            if (a.fiveHour().percent() >= settings.fiveHourOf(a.slot())) {
                free = later(free, a.fiveHour().resets(), now);
                lanesOnly = false;
            }
            if (a.sevenDay().percent() >= settings.sevenDay()) {
                free = later(free, a.sevenDay().resets(), now);
                lanesOnly = false;
            }
            if (lanesOnly) free = now.plus(ASK_AGAIN);
            if (first == null || free.isBefore(first.until())) {
                first = new Wait(a, free, "account " + a.slot() + " is the first with room again");
            }
        }
        return first;
    }

    private static Instant later(Instant free, Instant resets, Instant now) {
        Instant known = resets == null || resets.isBefore(now) ? now.plus(ASK_AGAIN) : resets;
        return known.isAfter(free) ? known : free;
    }
}
