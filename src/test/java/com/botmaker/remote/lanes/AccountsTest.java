// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.botmaker.remote.lanes.Accounts.Account;
import com.botmaker.remote.lanes.Accounts.Choice;
import com.botmaker.remote.lanes.Accounts.Taken;
import com.botmaker.remote.lanes.Accounts.Usage;
import com.botmaker.remote.lanes.Accounts.Wait;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AccountsTest {

    private static final Instant NOW = Instant.parse("2026-12-25T12:00:00Z");
    private static final Instant SOON = NOW.plusSeconds(3600);
    private static final Instant LATE = NOW.plusSeconds(90000);

    private static Account account(String slot, double fiveHour, double sevenDay) {
        return new Account(slot, false, true, new Usage(fiveHour, SOON), new Usage(sevenDay, LATE), LATE);
    }

    private static Choice choose(List<Account> accounts, Map<String, Integer> busy) {
        return Accounts.choose(accounts, List.of(), busy, Settings.DEFAULTS, NOW);
    }

    private static String taken(Choice choice) {
        return assertInstanceOf(Taken.class, choice).account().slot();
    }

    @Test
    void theOneWithMostRoomWins() {
        List<Account> accounts = List.of(account("1", 40, 10), account("3", 20, 10));
        assertEquals("3", taken(choose(accounts, Map.of())));
        assertEquals("1", taken(choose(accounts, Map.of("3", 2))));
        assertEquals("1", taken(Accounts.choose(accounts, List.of("1"), Map.of(), Settings.DEFAULTS, NOW)));
    }

    @Test
    void aFullOneIsRefusedAndTheFirstFreeIsWaitedFor() {
        Wait wait = assertInstanceOf(Wait.class,
                choose(List.of(account("1", 10, 90), account("3", 80, 10)), Map.of()));
        assertEquals(SOON, wait.until());
        assertEquals("account 3 is the first with room again", wait.why());
    }

    @Test
    void theDefaultLoginIsLeftToTheUser() {
        Account active = new Account("2", true, true, new Usage(0, null), new Usage(0, null), null);
        assertEquals("1", taken(choose(List.of(active, account("1", 70, 10)), Map.of())));
        assertEquals("2", taken(Accounts.choose(List.of(active), List.of(), Map.of(),
                new Settings(null, null, null, true, null, null, null), NOW)));
    }

    @Test
    void anEndedLoginIsNamed() {
        Account ended = new Account("4", false, true, new Usage(0, null), new Usage(0, null), NOW.minusSeconds(1));
        assertEquals("sign in again to account 4",
                assertInstanceOf(Wait.class, choose(List.of(ended), Map.of())).why());
    }

    private static String forChat(List<Account> accounts, String last, Map<String, Integer> busy) throws IOException {
        return Accounts.forChat(accounts, last, busy, Settings.DEFAULTS, NOW).slot();
    }

    @Test
    void aConversationKeepsItsAccountWhileThatHasRoom() throws IOException {
        List<Account> accounts = List.of(account("1", 70, 10), account("3", 20, 10));
        assertEquals("3", forChat(accounts, "", Map.of()));
        assertEquals("1", forChat(accounts, "1", Map.of("1", 3)));
        assertEquals("3", forChat(List.of(account("1", 80, 10), account("3", 20, 10)), "1", Map.of()));
        assertEquals("3", forChat(accounts, "7", Map.of()));   // an account that is gone
    }

    @Test
    void aConversationNeverWaits() throws IOException {
        Account week = new Account("1", false, true, new Usage(0, SOON), new Usage(100, LATE), null);
        assertEquals("3", forChat(List.of(week, account("3", 100, 10)), "1", Map.of()));
        assertThrows(IOException.class, () -> forChat(List.of(), "1", Map.of()));
        // Past a lane's limit there is still room for a chat.
        Account later = new Account("1", false, true, new Usage(82, LATE), new Usage(10, LATE), null);
        assertEquals("1", forChat(List.of(later, account("3", 100, 10)), "", Map.of()));
        assertEquals("1", forChat(List.of(later, account("3", 100, 10)), "3", Map.of()));
    }

    @Test
    void aConversationStartsWhenNoUseIsKnown() throws IOException {
        Account one = new Account("1", false, false, new Usage(0, null), new Usage(0, null), null);
        Account three = new Account("3", false, false, new Usage(0, null), new Usage(0, null), null);
        assertEquals("3", forChat(List.of(one, three), "3", Map.of()));
        assertEquals("1", forChat(List.of(one, three), "", Map.of()));
    }

    @Test
    void readsCswapsList() throws IOException {
        List<Account> accounts = Accounts.parse("""
                warning: something
                {"accounts": [{"number": 1, "active": true, "usageStatus": "ok", "loginExpiresAt": null,
                  "usage": {"fiveHour": {"pct": 12.5, "resetsAt": "2026-12-25T13:00:00+00:00"},
                            "sevenDay": {"pct": 3, "resetsAt": null}}}]}
                """);
        assertEquals(List.of(new Account("1", true, true, new Usage(12.5, SOON), new Usage(3, null), null)), accounts);
    }
}
