package playground;

import io.javalin.Javalin;
import io.javalin.json.JavalinJackson;
import playground.core.AppServices;
import playground.core.Json;
import playground.core.RouteRegistrar;

import java.util.Map;

/** Starts the HTTP + WebSocket server on port 7070 (override with env PORT). */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "7070"));
        createServer(Wiring.services()).start(port);
    }

    /** Builds the Javalin app with every RouteRegistrar from {@link Wiring}. Not started. */
    public static Javalin createServer(AppServices services) {
        Javalin app = Javalin.create(config -> {
            config.jsonMapper(new JavalinJackson(Json.MAPPER, false));
            config.showJavalinBanner = false;
        });
        app.get("/api/health", ctx -> ctx.json(Map.of("ok", true, "scenarios", services.scenarios().size())));
        for (RouteRegistrar r : Wiring.routes()) {
            r.register(app, services);
        }
        app.events(e -> e.serverStopping(() -> services.eventBus().shutdown()));
        return app;
    }
}
