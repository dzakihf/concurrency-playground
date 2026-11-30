package playground.core;

import java.util.List;

/**
 * Static description of a scenario, returned by GET /api/scenarios.
 *
 * @param id          stable id, e.g. "dining-philosophers" (see /contract/events.md for the fixed list)
 * @param name        display name
 * @param description one or two sentences shown in the UI
 * @param chapters    course chapters, e.g. ["Bab 6", "Bab 7"]
 * @param params      parameter schemas; must include a "mode" enum param
 */
public record ScenarioInfo(String id, String name, String description, List<String> chapters, List<ParamSchema> params) {
}
