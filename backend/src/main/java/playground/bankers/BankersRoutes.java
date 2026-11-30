package playground.bankers;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import playground.core.AppServices;
import playground.core.Json;
import playground.core.RouteRegistrar;

import java.util.Map;

/** Registers POST /api/bankers. */
public class BankersRoutes implements RouteRegistrar {
    public BankersRoutes() {
    }

    @Override
    public void register(Javalin app, AppServices services) {
        app.post("/api/bankers", this::handle);
    }

    private void handle(Context ctx) {
        BankersRequest req;
        try {
            req = Json.MAPPER.readValue(ctx.body(), BankersRequest.class);
        } catch (Exception e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "malformed JSON body"));
            return;
        }
        if (req == null) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "request body required"));
            return;
        }
        try {
            ctx.json(BankersAlgorithm.analyze(req.available(), req.max(), req.allocation()));
        } catch (IllegalArgumentException e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", e.getMessage()));
        }
    }
}
