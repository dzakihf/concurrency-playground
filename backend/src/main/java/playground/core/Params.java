package playground.core;

import java.util.LinkedHashMap;
import java.util.Map;

/** Validates raw request params against a scenario's schema: applies defaults, clamps ints, checks enum options. */
public final class Params {
    private Params() {
    }

    /**
     * @return a new map with exactly one entry per schema param (Integer, String or Boolean values)
     * @throws IllegalArgumentException on a wrong type or unknown enum option
     */
    public static Map<String, Object> normalize(ScenarioInfo info, Map<String, ?> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (ParamSchema p : info.params()) {
            Object v = raw == null ? null : raw.get(p.name());
            if (v == null) v = p.defaultValue();
            switch (p.type()) {
                case ParamSchema.INT -> {
                    long n;
                    if (v instanceof Number num) n = num.longValue();
                    else if (v instanceof String s) n = Long.parseLong(s.trim());
                    else throw new IllegalArgumentException(p.name() + " must be an int");
                    if (p.min() != null) n = Math.max(n, p.min());
                    if (p.max() != null) n = Math.min(n, p.max());
                    out.put(p.name(), (int) n);
                }
                case ParamSchema.BOOL -> {
                    if (v instanceof Boolean b) out.put(p.name(), b);
                    else if (v instanceof String s) out.put(p.name(), Boolean.parseBoolean(s));
                    else throw new IllegalArgumentException(p.name() + " must be a bool");
                }
                case ParamSchema.ENUM -> {
                    String s = String.valueOf(v);
                    if (p.options() != null && !p.options().contains(s))
                        throw new IllegalArgumentException(p.name() + " must be one of " + p.options());
                    out.put(p.name(), s);
                }
                default -> throw new IllegalArgumentException("unknown param type " + p.type());
            }
        }
        return out;
    }
}
