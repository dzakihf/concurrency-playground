package playground;

import io.javalin.Javalin;
import org.junit.jupiter.api.Test;
import playground.core.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Lead-owned: guards the JSON shape of the shared contract. */
class ContractSmokeTest {

    @Test
    void eventSerializesWithContractFieldNames() throws Exception {
        Event e = new Event(1, 2, "r", 3, "t", EventType.STATE, null, ThreadState.BLOCKED, Map.of("value", 4));
        String json = Json.MAPPER.writeValueAsString(e);
        assertEquals("{\"seq\":1,\"t\":2,\"runId\":\"r\",\"threadId\":3,\"threadName\":\"t\",\"type\":\"STATE\","
                + "\"resource\":null,\"state\":\"BLOCKED\",\"data\":{\"value\":4}}", json);
    }

    @Test
    void paramSchemaUsesDefaultKeyAndOmitsNulls() throws Exception {
        String json = Json.MAPPER.writeValueAsString(ParamSchema.intParam("threads", "Threads", 1, 64, 8));
        assertEquals("{\"name\":\"threads\",\"type\":\"int\",\"min\":1,\"max\":64,\"default\":8,\"label\":\"Threads\"}", json);
        String e = Json.MAPPER.writeValueAsString(ParamSchema.enumParam("mode", "Mode", List.of("A", "B"), "A"));
        assertTrue(e.contains("\"options\":[\"A\",\"B\"]") && !e.contains("min"), e);
    }

    @Test
    void paramsNormalizeAppliesDefaultsAndClamps() {
        ScenarioInfo info = new ScenarioInfo("x", "X", "", List.of(), List.of(
                ParamSchema.intParam("n", "N", 1, 10, 5),
                ParamSchema.enumParam("mode", "Mode", List.of("A", "B"), "A"),
                ParamSchema.boolParam("b", "B", false)));
        Map<String, Object> p = Params.normalize(info, Map.of("n", 99));
        assertEquals(Map.of("n", 10, "mode", "A", "b", false), p);
        assertThrows(IllegalArgumentException.class, () -> Params.normalize(info, Map.of("mode", "C")));
    }

    @Test
    void harnessRunsAScenarioWithWorkersAndLocks() throws Exception {
        Scenario s = new Scenario() {
            @Override public ScenarioInfo info() {
                return new ScenarioInfo("smoke", "Smoke", "", List.of(), List.of(ParamSchema.intParam("threads", "T", 1, 8, 3)));
            }

            @Override public void run(ScenarioContext ctx) throws InterruptedException {
                TracedLock lock = ctx.sync().lock("mutex");
                for (int i = 0; i < ctx.intParam("threads"); i++) {
                    ctx.newThread("worker-" + i, () -> {
                        lock.lock();
                        try {
                            ctx.sleep(5);
                            ctx.recordAction();
                        } finally {
                            lock.unlock();
                        }
                    }).start();
                }
                ctx.joinWorkers();
            }
        };
        var r = playground.testkit.ScenarioHarness.run(s, Map.of(), 10_000);
        assertFalse(r.timedOut());
        assertNull(r.error());
        assertEquals(3, r.ofType(EventType.THREAD_START).size());
        assertEquals(3, r.ofType(EventType.LOCK_ACQUIRED).size());
        assertEquals(EventType.RUN_START, r.events().get(0).type());
        assertEquals(EventType.RUN_END, r.events().get(r.events().size() - 1).type());
    }

    @Test
    void serverStartsAndServesHealth() throws Exception {
        Javalin app = Main.createServer(Wiring.services()).start(0);
        try {
            var res = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + "/api/health")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, res.statusCode());
            assertTrue(res.body().contains("\"ok\":true"));
        } finally {
            app.stop();
        }
    }
}
