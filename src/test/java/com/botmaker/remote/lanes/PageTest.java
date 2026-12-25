// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.botmaker.remote.Dirs;
import com.botmaker.remote.Token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The page's server on the loopback, with no lane made, so no test reaches tmux. `tools/lanes-test.sh` leads one. */
class PageTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path dir;

    private final HttpClient client = HttpClient.newHttpClient();
    private final Token token = Token.fresh();
    private Path home;
    private Javalin app;

    @BeforeEach
    void start() throws IOException {
        home = Files.createDirectories(dir.resolve("home")).toRealPath();
        Files.createDirectories(home.resolve("project/docs"));
        Files.createDirectories(dir.resolve("outside"));
        Files.writeString(home.resolve("project/docs/plan.md"), "## Phase 1 — First\n## Phase 2 — Second (ask) (after 1)\n");
        Files.writeString(dir.resolve("outside/plan.md"), "## Phase 1 — First\n");
        LaneFiles files = new LaneFiles(dir.resolve("lanes"), dir.resolve("lanes.json"));
        app = new Page(new Lanes(files, new Past(home)), token, new Dirs(home, dir.resolve("recent"))).start("127.0.0.1", 0);
    }

    @AfterEach
    void stop() {
        app.stop();
    }

    private HttpResponse<String> send(String path, String key, String body) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path));
        if (key != null) request.header("X-Botmaker-Token", key);
        if (body != null) request.POST(HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode read(String path) throws IOException, InterruptedException {
        HttpResponse<String> answer = send(path, token.value(), null);
        assertEquals(200, answer.statusCode(), answer.body());
        return JSON.readTree(answer.body());
    }

    private static String of(Path path) {
        return URLEncoder.encode(path.toString(), StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/work", "/api/accounts", "/api/folders", "/api/lanes/1/chat"})
    void nothingIsSaidWithoutTheTokenInTheHeader(String path) throws Exception {
        assertEquals(401, send(path, null, null).statusCode());
        assertEquals(401, send(path, "wrong", null).statusCode());
        assertEquals(401, send(path + "?token=" + token.value(), null, null).statusCode());
        assertEquals(401, send("/api/sessions", null, "{}").statusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/page.js", "/page.css"})
    void thePageItselfOpensAndRunsOnlyItsOwnScript(String path) throws Exception {
        HttpResponse<String> answer = send(path, null, null);
        assertEquals(200, answer.statusCode());
        assertFalse(answer.body().contains(token.value()));
        assertTrue(answer.headers().firstValue("Content-Security-Policy").orElse("").contains("script-src 'self';"));
    }

    @Test
    void foldersAndPlansAreThoseUnderHome() throws Exception {
        assertEquals("[]", read("/api/work").toString());
        JsonNode here = read("/api/folders?path=" + of(home.resolve("project"))).path("here");
        assertEquals(home.toString(), here.path("parent").asText());
        assertEquals("docs", here.path("dirs").path(0).asText());
        JsonNode plans = read("/api/plans?dir=" + of(home.resolve("project")));
        assertEquals(1, plans.size());
        assertEquals(2, plans.path(0).path("phases").asInt());
        JsonNode phases = read("/api/plan?path=" + of(home.resolve("project/docs/plan.md")));
        assertTrue(phases.path(1).path("ask").asBoolean());
        assertEquals("1", phases.path(1).path("after").path(0).asText());

        String outside = of(dir.resolve("outside"));
        assertEquals(409, send("/api/folders?path=" + outside, token.value(), null).statusCode());
        assertEquals(409, send("/api/plans?dir=" + outside, token.value(), null).statusCode());
        assertEquals(409, send("/api/plan?path=" + outside + "%2Fplan.md", token.value(), null).statusCode());
        String body = JSON.writeValueAsString(JSON.createObjectNode().put("dir", dir.resolve("outside").toString()));
        assertEquals(409, send("/api/sessions", token.value(), body).statusCode());
    }

    @Test
    void whatIsNotThereIsSaid() throws Exception {
        HttpResponse<String> answer = send("/api/lanes/7/stop", token.value(), "{}");
        assertEquals(409, answer.statusCode());
        assertEquals("no lane 7", JSON.readTree(answer.body()).path("error").asText());
    }
}
