package playground.bankers;

import io.javalin.Javalin;
import org.junit.jupiter.api.Test;
import playground.Main;
import playground.Wiring;
import playground.core.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

class BankersTest {
    static final int[][] MAX = {{7, 5, 3}, {3, 2, 2}, {9, 0, 2}, {2, 2, 2}, {4, 3, 3}};
    static final int[][] ALLOC = {{0, 1, 0}, {2, 0, 0}, {3, 0, 2}, {2, 1, 1}, {0, 0, 2}};

    @Test
    void textbookSafeState() {
        BankersResponse r = BankersAlgorithm.analyze(new int[]{3, 3, 2}, MAX, ALLOC);
        assertTrue(r.safe());
        assertArrayEquals(new int[]{1, 3, 4, 0, 2}, r.sequence());
        assertArrayEquals(new int[][]{{7, 4, 3}, {1, 2, 2}, {6, 0, 0}, {0, 1, 1}, {4, 3, 1}}, r.need());
        // Pass 1: P0 fails, P1 ok, P2 fails, P3 ok, P4 ok. Pass 2: P0 ok, P2 ok.
        assertEquals(7, r.steps().size());
        BankersStep first = r.steps().get(0);
        assertEquals(0, first.index());
        assertEquals(0, first.process());
        assertFalse(first.granted());
        assertArrayEquals(new int[]{3, 3, 2}, first.workBefore());
        assertArrayEquals(new int[]{3, 3, 2}, first.workAfter());
        assertArrayEquals(new boolean[]{false, false, false, false, false}, first.finish());
        BankersStep second = r.steps().get(1);
        assertEquals(1, second.process());
        assertTrue(second.granted());
        assertArrayEquals(new int[]{5, 3, 2}, second.workAfter());
        assertArrayEquals(new boolean[]{false, true, false, false, false}, second.finish());
        BankersStep last = r.steps().get(6);
        assertEquals(2, last.process());
        assertArrayEquals(new int[]{10, 5, 7}, last.workAfter());
        assertArrayEquals(new boolean[]{true, true, true, true, true}, last.finish());
    }

    @Test
    void textbookUnsafeStateAfterP1GrantedThenP0RequestsTwoOfB() {
        int[][] alloc = {{0, 3, 0}, {3, 0, 2}, {3, 0, 2}, {2, 1, 1}, {0, 0, 2}};
        BankersResponse r = BankersAlgorithm.analyze(new int[]{2, 1, 0}, MAX, alloc);
        assertFalse(r.safe());
        assertEquals(0, r.sequence().length);
        assertEquals(5, r.steps().size()); // one full pass, nothing granted
        assertTrue(r.steps().stream().noneMatch(BankersStep::granted));
    }

    @Test
    void unsafeWithPartialSequence() {
        // P1 needs nothing and finishes, freeing 1; P0 still needs 2 -> stuck.
        BankersResponse p = BankersAlgorithm.analyze(new int[]{0}, new int[][]{{3}, {1}}, new int[][]{{1}, {1}});
        assertFalse(p.safe());
        assertArrayEquals(new int[]{1}, p.sequence());
        assertEquals(3, p.steps().size()); // P0 fail, P1 ok, P0 fail
    }

    @Test
    void singleProcessAndAllZero() {
        BankersResponse r = BankersAlgorithm.analyze(new int[]{1}, new int[][]{{3}}, new int[][]{{2}});
        assertTrue(r.safe());
        assertArrayEquals(new int[]{0}, r.sequence());
        BankersResponse z = BankersAlgorithm.analyze(new int[]{0, 0}, new int[][]{{0, 0}, {0, 0}}, new int[][]{{0, 0}, {0, 0}});
        assertTrue(z.safe());
        assertArrayEquals(new int[]{0, 1}, z.sequence());
        assertFalse(BankersAlgorithm.analyze(new int[]{0}, new int[][]{{3}}, new int[][]{{2}}).safe());
    }

    @Test
    void validation() {
        int[] a = {1, 1};
        assertThrows(IllegalArgumentException.class, () -> BankersAlgorithm.analyze(new int[0], new int[0][0], new int[0][0]));
        assertThrows(IllegalArgumentException.class, () -> BankersAlgorithm.analyze(a, new int[][]{{1, 1}}, new int[][]{{0, 0}, {0, 0}}));
        assertThrows(IllegalArgumentException.class, () -> BankersAlgorithm.analyze(a, new int[][]{{1}}, new int[][]{{0}}));
        assertThrows(IllegalArgumentException.class, () -> BankersAlgorithm.analyze(new int[]{-1, 0}, new int[][]{{1, 1}}, new int[][]{{0, 0}}));
        assertThrows(IllegalArgumentException.class, () -> BankersAlgorithm.analyze(a, new int[][]{{1, 1}}, new int[][]{{2, 0}}));
    }

    private static HttpResponse<String> post(Javalin app, String body) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + "/api/bankers"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void httpEndpoint() throws Exception {
        Javalin app = Main.createServer(Wiring.services()).start(0);
        try {
            var ok = post(app, "{\"available\":[3,3,2],\"max\":[[7,5,3],[3,2,2],[9,0,2],[2,2,2],[4,3,3]],"
                    + "\"allocation\":[[0,1,0],[2,0,0],[3,0,2],[2,1,1],[0,0,2]]}");
            assertEquals(200, ok.statusCode());
            var json = Json.MAPPER.readTree(ok.body());
            assertTrue(json.get("safe").asBoolean());
            assertEquals("[1,3,4,0,2]", json.get("sequence").toString());
            assertEquals(5, json.get("need").size());
            var step = json.get("steps").get(0);
            for (String f : new String[]{"index", "process", "need", "workBefore", "granted", "workAfter", "finish"}) {
                assertTrue(step.has(f), f);
            }

            var bad = post(app, "{\"available\":[1],\"max\":[[1,1]],\"allocation\":[[0,0]]}");
            assertEquals(400, bad.statusCode());
            assertTrue(Json.MAPPER.readTree(bad.body()).has("error"));
            var malformed = post(app, "not json");
            assertEquals(400, malformed.statusCode());
            assertTrue(malformed.body().contains("error"));
        } finally {
            app.stop();
        }
    }
}
