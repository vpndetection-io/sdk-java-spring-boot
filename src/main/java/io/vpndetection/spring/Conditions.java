package io.vpndetection.spring;

import io.vpndetection.middleware.Bound;
import io.vpndetection.middleware.Condition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A block condition as YAML gave it to us, in the types the core matches against.
 *
 * <p>Spring's binder has no target type for the values inside a {@code Map<String, Object>}, so a
 * scalar arrives as its source wrote it: a {@code String} from a properties file or a variable,
 * where {@code is_vpn=true} is the string "true" and {@code hits.gte=5} a plain map of strings,
 * and whatever YAML made of it from {@code application.yml}. A condition matches a served answer by
 * type - a string want only ever matches a string member - so left alone, a condition written as text
 * silently matches nothing and blocks no one. A list fares no better: the binder hands {@code
 * confidence: [high, medium]} over as the map {@code {0=high, 1=medium}}, which as a nested condition
 * matches no confidence at all.
 */
final class Conditions {
    private Conditions() {}

    // Deliberately narrower than Double.parseDouble, which also accepts "5d", "0x1p3", "Infinity"
    // and "NaN" - a provider slug that happens to start with a digit must stay a string.
    private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?");

    // The members that hold a country, continent or region.
    private static final Set<String> PLACES = Set.of("country", "continent", "region", "region_code");

    /** The bound condition, with strings read back as the booleans and numbers they were written as. */
    static List<Map<String, Object>> typed(List<Map<String, Object>> conditions) {
        if (conditions == null) {
            return null;
        }
        List<Map<String, Object>> out = new ArrayList<>(conditions.size());
        for (Map<String, Object> one : conditions) {
            out.add(object(one));
        }
        return out;
    }

    private static Map<String, Object> object(Map<String, Object> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            Object typed = value(value);
            if (PLACES.contains(key)) {
                refuseBooleanPlace(key, typed);
            }
            out.put(key, typed);
        });
        return out;
    }

    // A false is ignored in a condition, so `country: NO` beside `is_vpn: true` refused VPN visitors
    // from every country.
    private static void refuseBooleanPlace(String key, Object want) {
        if (want instanceof Boolean || want instanceof List<?> anyOf
                && anyOf.stream().anyMatch(Boolean.class::isInstance)) {
            throw new IllegalArgumentException("vpndetection: block condition has " + key + ": " + want
                    + ". YAML reads an unquoted NO (Norway) as false and ON (Ontario) as true: quote country"
                    + " and region codes, as in country: \"NO\"");
        }
    }

    private static Object value(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) map;
            if (isIndexed(typed)) {
                return value(new ArrayList<>(indexed(typed)));
            }
            return isBound(typed) ? bound(typed) : object(typed);
        }
        if (raw instanceof List<?> anyOf) {
            List<Object> out = new ArrayList<>(anyOf.size());
            for (Object entry : anyOf) {
                out.add(value(entry));
            }
            refuseMixedBooleans(out);
            return out;
        }
        if (raw instanceof String text) {
            return scalar(text);
        }
        // Digits left unquoted in YAML arrive as a number, and may as well be one of those strings.
        if (raw instanceof Number number) {
            return List.of(number, number.toString());
        }
        return raw;
    }

    // No member the API serves is a boolean, so reading one back is unambiguous. Digits are not:
    // asn.asn is a number while carrier.mcc and location.postal_code are strings of digits, so digits
    // read back as both, the number and the text, which the core matches as any-of. Every remaining
    // string - a provider slug, a confidence, a date - stays a string.
    private static Object scalar(String text) {
        String trimmed = text.trim();
        if (trimmed.equalsIgnoreCase("true")) {
            return Boolean.TRUE;
        }
        if (trimmed.equalsIgnoreCase("false")) {
            return Boolean.FALSE;
        }
        return NUMBER.matcher(trimmed).matches() ? (Object) List.of(Double.valueOf(trimmed), text) : text;
    }

    // YAML 1.1 reads an unquoted NO as false, so `country: [NO, SE]` binds the list {false, SE}:
    // Norway is dropped with no warning and nobody from there is ever blocked. No member the API
    // serves is a boolean beside text, so a list holding both is that, never what was meant.
    private static void refuseMixedBooleans(List<Object> anyOf) {
        boolean flag = anyOf.stream().anyMatch(Boolean.class::isInstance);
        boolean other = anyOf.stream().anyMatch(entry -> !(entry instanceof Boolean));
        if (flag && other) {
            throw new IllegalArgumentException("vpndetection: block condition lists " + anyOf + ", a true or"
                    + " false beside other values. YAML reads an unquoted NO (Norway) as false: quote country"
                    + " and region codes, as in country: [\"NO\", \"SE\"]");
        }
    }

    // No member the API serves is named by digits, so a map keyed 0 to n - 1 is a list the binder
    // took apart, whatever order it handed the entries over in.
    private static boolean isIndexed(Map<String, Object> raw) {
        for (int i = 0; i < raw.size(); i++) {
            if (!raw.containsKey(String.valueOf(i))) {
                return false;
            }
        }
        return !raw.isEmpty();
    }

    private static List<Object> indexed(Map<String, Object> raw) {
        List<Object> out = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            out.add(raw.get(String.valueOf(i)));
        }
        return out;
    }

    private static boolean isBound(Map<String, Object> raw) {
        return !raw.isEmpty() && Condition.BOUND_KEYS.containsAll(raw.keySet());
    }

    private static Bound bound(Map<String, Object> raw) {
        Bound bound = null;
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            double value = number(entry.getValue());
            String side = entry.getKey().toLowerCase(Locale.ROOT);
            bound = switch (side) {
                case "gte" -> bound == null ? Bound.gte(value) : bound.andGte(value);
                case "gt" -> bound == null ? Bound.gt(value) : bound.andGt(value);
                case "lte" -> bound == null ? Bound.lte(value) : bound.andLte(value);
                default -> bound == null ? Bound.lt(value) : bound.andLt(value);
            };
        }
        return bound;
    }

    private static double number(Object raw) {
        if (raw instanceof Number already) {
            return already.doubleValue();
        }
        String text = String.valueOf(raw).trim();
        if (!NUMBER.matcher(text).matches()) {
            throw new IllegalArgumentException(
                    "vpndetection: block condition bound " + raw + " is not a number");
        }
        return Double.parseDouble(text);
    }
}
