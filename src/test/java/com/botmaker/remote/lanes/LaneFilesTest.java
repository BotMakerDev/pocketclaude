// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import com.botmaker.remote.lanes.LaneFiles.Signal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LaneFilesTest {

    @TempDir
    Path dir;

    private LaneFiles files() {
        return new LaneFiles(dir.resolve("lanes"), dir.resolve("lanes.json"));
    }

    @Test
    void readsBackWhatItWrote() throws IOException {
        Lane lane = new Lane(2, "/p/plan.md", "/p", List.of("1", "2"), List.of("1"), List.of("a"), List.of("3"), "true");
        Question question = new Question("Which?", List.of("this", "that"), 5);
        files().save(lane);
        files().save(2, question);
        assertEquals(List.of(lane), files().lanes());
        assertEquals(Optional.of(question), files().question(2));
        assertEquals(Optional.of("2"), lane.next());
    }

    @Test
    void whatIsMissingIsEmpty() throws IOException {
        assertEquals(List.of(), files().lanes());
        assertEquals(Run.NONE, files().run(1));
        assertEquals(0, files().at(1, Signal.STOP));
        assertEquals(Settings.DEFAULTS, files().settings());
    }

    @Test
    void aDamagedFileIsNamed() throws IOException {
        Files.writeString(dir.resolve("lanes.json"), "{ \"maxLanes\": ");
        assertTrue(assertThrows(IOException.class, () -> files().settings()).getMessage().contains("lanes.json"));
    }

    @Test
    void aSettingLeftOutKeepsItsDefault() throws IOException {
        Files.writeString(dir.resolve("lanes.json"), "{ \"maxLanes\": 5, \"accounts\": { \"2\": 50 } }");
        assertEquals(5, files().settings().maxLanes());
        assertEquals(90, files().settings().sevenDay());
        assertEquals(50, files().settings().fiveHourOf("2"));
        assertEquals(80, files().settings().fiveHourOf("1"));
    }

    @Test
    void anAnswerIsAnOptionsNumberOrWords() {
        Question question = new Question("Which?", List.of("this", "that"), 5);
        assertEquals("that", question.answer("2"));
        assertEquals("3", question.answer("3"));
        assertEquals("neither", question.answer("neither"));
    }
}
