package playground.core;

import io.javalin.Javalin;

/**
 * Hook for feature packages to add their own HTTP / WebSocket routes without editing the server file.
 * Implementations need a public no-arg constructor and are listed in playground.Wiring.
 * {@link #register} is called once, before the server starts.
 */
public interface RouteRegistrar {
    void register(Javalin app, AppServices services);
}
