package playground.server;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.websocket.WsConfig;
import io.javalin.websocket.WsContext;
import playground.core.*;
import playground.run.RunManager;

import java.util.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

/** REST + WebSocket routes of the playground (see contract/events.md section 2). */
public class ApiRoutes implements RouteRegistrar {

    /** Replay can be large: split it into frames of at most this many events. */
    private static final int MAX_EVENTS_PER_FRAME = 5000;
    /**
     * Open WebSockets the server accepts at once. Every socket costs a sender thread and a JSON replay of
     * the whole run, so an unbounded number of viewers could still overload a small server.
     */
    static final int MAX_CONNECTIONS = 30;
    /** Close code for a refused socket (the frontend shows "server busy" and does not retry). */
    static final int CLOSE_TOO_MANY = 4429;

    private RunManager runs;
    private AppServices services;
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();

    @Override
    public void register(Javalin app, AppServices services) {
        this.services = services;
        this.runs = new RunManager(services);

        app.get("/api/scenarios", ctx -> ctx.json(services.scenarios().stream().map(Scenario::info).toList()));
        app.post("/api/runs", this::startRun);
        app.post("/api/runs/{runId}/stop", ctx -> {
            if (!runs.stop(ctx.pathParam("runId"))) error(ctx, 404, "unknown run");
            else ctx.status(204);
        });
        app.post("/api/runs/{runId}/speed", this::setSpeed);
        app.ws("/ws/runs/{runId}", this::configureWs);
        app.events(e -> e.serverStopping(runs::shutdown));
    }

    // ------------------------------------------------------------------ REST

    private void startRun(Context ctx) {
        Map<String, Object> body = readBody(ctx);
        if (body == null) return;
        Object id = body.get("scenarioId");
        if (!(id instanceof String scenarioId)) {
            error(ctx, 400, "scenarioId is required");
            return;
        }
        Map<String, Object> params = Map.of();
        if (body.get("params") instanceof Map<?, ?> m) {
            Map<String, Object> copy = new HashMap<>();
            m.forEach((k, v) -> copy.put(String.valueOf(k), v));
            params = copy;
        }
        try {
            String runId = runs.start(scenarioId, params);
            ctx.json(Map.of("runId", runId));
        } catch (RunManager.UnknownScenarioException e) {
            error(ctx, 404, e.getMessage());
        } catch (RunManager.ScenarioBusyException e) {
            error(ctx, 409, e.getMessage());
        } catch (IllegalArgumentException e) { // includes NumberFormatException
            error(ctx, 400, e.getMessage());
        }
    }

    private void setSpeed(Context ctx) {
        Map<String, Object> body = readBody(ctx);
        if (body == null) return;
        if (!(body.get("scale") instanceof Number n)) {
            error(ctx, 400, "scale (number) is required");
            return;
        }
        double scale = Math.max(0.1, Math.min(10.0, n.doubleValue()));
        if (!runs.setSpeed(ctx.pathParam("runId"), scale)) error(ctx, 404, "unknown run");
        else ctx.status(204);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readBody(Context ctx) {
        try {
            Object o = Json.MAPPER.readValue(ctx.body(), Object.class);
            if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        } catch (Exception e) {
            // fall through
        }
        error(ctx, 400, "body must be a JSON object");
        return null;
    }

    private static void error(Context ctx, int status, String message) {
        ctx.status(status).json(Map.of("error", String.valueOf(message)));
    }

    // ------------------------------------------------------------------ WebSocket

    /**
     * State of one open socket. The bus calls {@link #onBatch} on its own threads (flusher, or the
     * subscribing thread for the replay), so we only enqueue there; a dedicated sender thread does
     * the blocking socket I/O. This keeps a slow or broken client from ever stalling or throwing
     * into the bus, and serializes all frames of one socket (a single writer, in queue order).
     */
    private static final class Connection implements RunListener {
        private static final Object END = new Object();

        final WsContext ws;
        final AtomicReference<Subscription> subscription = new AtomicReference<>();
        private final BlockingQueue<Object> queue = new LinkedBlockingQueue<>();
        private volatile boolean closed;
        private final Thread sender;

        Connection(WsContext ws) {
            this.ws = ws;
            this.sender = Thread.ofPlatform().name("ws-sender-" + ws.sessionId()).daemon(true).unstarted(this::sendLoop);
        }

        void startSender() {
            sender.start();
        }

        @Override
        public void onBatch(List<Event> batch) {
            if (!closed) queue.add(batch);
        }

        @Override
        public void onEnd() {
            if (!closed) queue.add(END);
        }

        private void sendLoop() {
            try {
                while (true) {
                    Object item = queue.take();
                    if (item == END) {
                        ws.closeSession(1000, "run ended");
                        return;
                    }
                    @SuppressWarnings("unchecked")
                    List<Event> batch = (List<Event>) item;
                    for (int i = 0; i < batch.size(); i += MAX_EVENTS_PER_FRAME) {
                        List<Event> part = batch.subList(i, Math.min(batch.size(), i + MAX_EVENTS_PER_FRAME));
                        ws.send(Json.MAPPER.writeValueAsString(Map.of("events", part)));
                    }
                }
            } catch (InterruptedException e) {
                // shutdown() asked us to leave
            } catch (Throwable t) {
                // broken socket: just stop sending
            } finally {
                shutdown();
            }
        }

        /** Stops the sender and drops the bus subscription. Safe to call many times, from any thread. */
        void shutdown() {
            closed = true;
            queue.clear();
            sender.interrupt();
            Subscription s = subscription.getAndSet(null);
            if (s != null) s.close();
        }
    }

    private void configureWs(WsConfig ws) {
        ws.onConnect(ctx -> {
            if (connections.size() >= MAX_CONNECTIONS) {
                ctx.closeSession(CLOSE_TOO_MANY, "too many viewers");
                return;
            }
            String runId = ctx.pathParam("runId");
            Connection c = new Connection(ctx);
            connections.put(ctx.sessionId(), c);
            c.startSender();
            try {
                // subscribe() delivers the replay on this thread (into the queue), then live batches.
                Subscription s = services.eventBus().subscribe(runId, c);
                c.subscription.set(s);
                if (c.closed) c.shutdown(); // socket died while we were subscribing
            } catch (NoSuchElementException e) {
                connections.remove(ctx.sessionId());
                c.shutdown();
                ctx.closeSession(4404, "unknown run");
            }
        });
        ws.onClose(ctx -> {
            Connection c = connections.remove(ctx.sessionId());
            if (c != null) c.shutdown();
        });
        ws.onError(ctx -> {
            Connection c = connections.remove(ctx.sessionId());
            if (c != null) c.shutdown();
        });
    }
}
