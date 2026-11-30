package playground.core;

import java.util.List;

/**
 * Describes one scenario parameter so the UI can render a control generically.
 * JSON: {name, type: "int"|"enum"|"bool", min?, max?, options?, default, label}.
 * Null components are omitted from JSON (min/max only for int, options only for enum).
 *
 * <p>The Java component is called {@code defaultValue} but is serialized as {@code "default"}.
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
public record ParamSchema(
        String name,
        String type,
        Integer min,
        Integer max,
        List<String> options,
        @com.fasterxml.jackson.annotation.JsonProperty("default") Object defaultValue,
        String label) {

    public static final String INT = "int";
    public static final String ENUM = "enum";
    public static final String BOOL = "bool";

    public static ParamSchema intParam(String name, String label, int min, int max, int defaultValue) {
        return new ParamSchema(name, INT, min, max, null, defaultValue, label);
    }

    public static ParamSchema enumParam(String name, String label, List<String> options, String defaultValue) {
        return new ParamSchema(name, ENUM, null, null, List.copyOf(options), defaultValue, label);
    }

    public static ParamSchema boolParam(String name, String label, boolean defaultValue) {
        return new ParamSchema(name, BOOL, null, null, null, defaultValue, label);
    }

    /** Standard "recovery" parameter for every scenario that can deadlock. */
    public static ParamSchema recoveryParam() {
        return enumParam("recovery", "Deadlock recovery", List.of("NONE", "KILL_VICTIM", "PREEMPT"), "NONE");
    }

    /** Standard "durationSec" parameter for scenarios that loop until stopped. */
    public static ParamSchema durationParam(int defaultSeconds) {
        return intParam("durationSec", "Duration (s)", 5, 600, defaultSeconds);
    }
}
