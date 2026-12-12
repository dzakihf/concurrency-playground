package playground.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import playground.Main;
import playground.Wiring;
import playground.core.AppServices;
import playground.core.Json;
import playground.run.TestScenarios;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ApiRoutesTest {
    private Javalin app;
    private int port;
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void start() {
        AppServices services = new AppServices(Wiring.eventBus(), TestScenarios.all(), Wiring.syncProvider(), Wiring.detectorProvider());
        app = Main.createServer(services).start(0);
        port = app.port();
    }

    @AfterEach
    void stop() throws Exception {
        app.stop();
        long deadline = System.currentTimeMillis() + 3000;
        while (!TestScenarios.liveScenarioThreads().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20);
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String startRun(String scenarioId) throws Exception {
        HttpResponse<String> r = post("/api/runs", "{\"scenarioId\":\"" + scenarioId + "\",\"params\":{}}");
        assertEquals(200, r.statusCode(), r.body());
        return Json.MAPPER.readTree(r.body()).get("runId").asText();
    }

    /** Collects frames and the close code of one WebSocket. */
    private static final class Client implements WebSocket.Listener {
        final List<JsonNode> events = new CopyOnWriteArrayList<>();
        final AtomicInteger closeCode = new AtomicInteger(-1);
        final CountDownLatch closed = new CountDownLatch(1);
        private final StringBuilder partial = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                try {
                    JsonNode frame = Json.MAPPER.readTree(partial.toString());
                    frame.get("events").forEach(events::add);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                partial.setLength(0);
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
            closeCode.set(statusCode);
            closed.countDown();
            return null;
        }

        List<String> types() {
            List<String> out = new ArrayList<>();
            events.forEach(e -> out.add(e.get("type").asText()));
            return out;
        }
    }

    private Client connect(String runId) {
        Client c = new Client();
        http.newWebSocketBuilder().buildAsync(URI.create("ws://localhost:" + port + "/ws/runs/" + runId), c).join();
        return c;
    }

    @Test
    void scenariosList() throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/scenarios")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode());
        JsonNode arr = Json.MAPPER.readTree(r.body());
        assertEquals(TestScenarios.all().size(), arr.size());
        JsonNode first = arr.get(0);
        assertEquals("t-sleepers", first.get("id").asText());
        assertTrue(first.get("chapters").isArray());
        JsonNode mode = first.get("params").get(0);
        assertEquals("mode", mode.get("name").asText());
        assertEquals("A", mode.get("default").asText());
        assertFalse(mode.has("min"), "absent keys are omitted");
    }

    @Test
    void startErrors() throws Exception {
        HttpResponse<String> r = post("/api/runs", "{\"scenarioId\":\"nope\"}");
        assertEquals(404, r.statusCode());
        assertNotNull(Json.MAPPER.readTree(r.body()).get("error"));
        r = post("/api/runs", "{\"scenarioId\":\"t-sleepers\",\"params\":{\"mode\":\"ZZZ\"}}");
        assertEquals(400, r.statusCode());
        assertNotNull(Json.MAPPER.readTree(r.body()).get("error"));
        assertEquals(400, post("/api/runs", "not json").statusCode());
        assertEquals(400, post("/api/runs", "{}").statusCode());
    }

    @Test
    void startConflictStopAndSpeed() throws Exception {
        String runId = startRun("t-sleepers");
        assertTrue(runId.matches("r-[0-9a-f]{8}"), runId);
        assertEquals(409, post("/api/runs", "{\"scenarioId\":\"t-sleepers\"}").statusCode());
        assertEquals(204, post("/api/runs/" + runId + "/speed", "{\"scale\":50}").statusCode());
        assertEquals(204, post("/api/runs/" + runId + "/speed", "{\"scale\":1}").statusCode());
        assertEquals(400, post("/api/runs/" + runId + "/speed", "{}").statusCode());
        assertEquals(404, post("/api/runs/r-nope/speed", "{\"scale\":1}").statusCode());
        assertEquals(404, post("/api/runs/r-nope/stop", "").statusCode());
        assertEquals(204, post("/api/runs/" + runId + "/stop", "").statusCode());
        assertEquals(204, post("/api/runs/" + runId + "/stop", "").statusCode());
    }

    @Test
    void websocketStreamsRunAndCloses() throws Exception {
        String runId = startRun("t-quick");
        Client c = connect(runId);
        assertTrue(c.closed.await(5, TimeUnit.SECONDS), "socket not closed");
        assertEquals(1000, c.closeCode.get());
        List<String> types = c.types();
        assertEquals("RUN_START", types.get(0));
        assertEquals("RUN_END", types.get(types.size() - 1));
        assertTrue(types.contains("THREAD_START"));
    }

    @Test
    void websocketUnknownRunClosesWith4404() throws Exception {
        Client c = connect("r-unknown");
        assertTrue(c.closed.await(5, TimeUnit.SECONDS));
        assertEquals(4404, c.closeCode.get());
    }

    @Test
    void websocketBeyondConnectionLimitClosesWith4429() throws Exception {
        String runId = startRun("t-sleepers");
        List<Client> open = new ArrayList<>();
        for (int i = 0; i < ApiRoutes.MAX_CONNECTIONS; i++) open.add(connect(runId));
        long deadline = System.currentTimeMillis() + 5000;
        while (open.stream().anyMatch(c -> c.events.isEmpty()) && System.currentTimeMillis() < deadline) Thread.sleep(20);
        assertTrue(open.stream().noneMatch(c -> c.events.isEmpty()), "first sockets got no replay");

        Client extra = connect(runId);
        assertTrue(extra.closed.await(5, TimeUnit.SECONDS));
        assertEquals(ApiRoutes.CLOSE_TOO_MANY, extra.closeCode.get());
        assertTrue(extra.events.isEmpty());
        assertEquals(204, post("/api/runs/" + runId + "/stop", "").statusCode());
    }

    @Test
    void lateSubscriberGetsReplay() throws Exception {
        String runId = startRun("t-quick");
        Client early = connect(runId);
        assertTrue(early.closed.await(5, TimeUnit.SECONDS));
        Client late = connect(runId);
        assertTrue(late.closed.await(5, TimeUnit.SECONDS));
        assertEquals(1000, late.closeCode.get());
        assertEquals(early.events.size(), late.events.size());
        assertEquals("RUN_START", late.types().get(0));
    }

    @Test
    void stopOverRestEndsRunWithStoppedAndNoThreadsLeft() throws Exception {
        for (String id : List.of("t-sleepers", "t-blocked", "t-stubborn")) {
            String runId = startRun(id);
            Client c = connect(runId);
            Thread.sleep(300);
            assertFalse(TestScenarios.liveScenarioThreads().isEmpty(), id);
            assertEquals(204, post("/api/runs/" + runId + "/stop", "").statusCode());
            assertTrue(c.closed.await(3, TimeUnit.SECONDS), id + ": socket not closed after stop; events=" + c.events.size() + " last=" + (c.types().isEmpty() ? "-" : c.types().subList(Math.max(0, c.types().size() - 5), c.types().size())));
            long deadline = System.currentTimeMillis() + 2000;
            while (!TestScenarios.liveScenarioThreads().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20);
            assertEquals(List.of(), TestScenarios.liveScenarioThreads(), id);
            JsonNode end = c.events.get(c.events.size() - 1);
            assertEquals("RUN_END", end.get("type").asText());
            assertEquals("stopped", end.get("data").get("reason").asText());
        }
    }
}
