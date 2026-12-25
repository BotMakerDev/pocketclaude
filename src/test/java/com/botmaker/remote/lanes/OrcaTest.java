// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import com.botmaker.remote.lanes.Orca.State;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrcaTest {

    private static State of(String answer) throws IOException {
        return State.of(new ObjectMapper().readTree(answer));
    }

    private static State shown(String state) throws IOException {
        return of("{\"ok\":true,\"result\":{\"places\":[{\"state\":\"" + state + "\"}]}}");
    }

    @Test
    void aChatIsClosedOnlyWhenOrcaSaysSo() throws IOException {
        assertEquals(State.CLOSED, of("{\"ok\":true,\"result\":{\"places\":[]}}"));
        assertEquals(State.CLOSED, of("{\"ok\":false,\"error\":{\"code\":\"agent_unknown\"}}"));
        assertEquals(State.UNREACHABLE, of("{\"ok\":false,\"error\":{\"code\":\"runtime_unavailable\"}}"));
        assertEquals(State.UNREACHABLE, of("{}"));
    }

    @Test
    void aDialogOfEitherKindWaitsForTheUser() throws IOException {
        assertEquals(State.WAITING, shown("waiting"));
        assertEquals(State.WAITING, shown("blocked"));
        assertEquals(State.DONE, shown("done"));
        assertEquals(State.WORKING, shown("working"));
    }

    @Test
    void aChatIsExpectedUntilItsClaudeComesOrTheTimeIsUp() {
        OrcaChat chat = new OrcaChat("orca", "", "", 1000);
        assertTrue(OrcaPhase.expected(chat, 2000));
        assertFalse(OrcaPhase.expected(chat, 1000 + OrcaPhase.CLAIM.toMillis()));
        assertFalse(OrcaPhase.expected(chat.withConversation("talk"), 2000));
    }
}
