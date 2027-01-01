package io.vpndetection.spring;

import org.springframework.boot.context.properties.ConfigurationPropertiesBindHandlerAdvisor;
import org.springframework.boot.context.properties.bind.AbstractBindHandler;
import org.springframework.boot.context.properties.bind.BindContext;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.ConfigurationPropertyState;
import org.springframework.boot.context.properties.source.IterableConfigurationPropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** What the properties under {@code vpndetection} are read as before they reach the filter. */
final class PropertyChecks {
    private static final ConfigurationPropertyName PREFIX = ConfigurationPropertyName.of("vpndetection");
    private static final ConfigurationPropertyName BLOCK_CONDITION =
            ConfigurationPropertyName.of("vpndetection.block-condition");

    private PropertyChecks() {}

    /**
     * A property left empty is one left unset. {@code ${SOME_VARIABLE:}} leaves one empty when the
     * variable is not set, and bound as written it stopped the app, or broke every request.
     */
    static ConfigurationPropertiesBindHandlerAdvisor onBind(Environment environment) {
        return next -> new AbstractBindHandler(next) {
            @Override
            public <T> Bindable<T> onStart(ConfigurationPropertyName name, Bindable<T> target,
                    BindContext context) {
                if (name.getNumberOfElements() == 2 && PREFIX.isAncestorOf(name)
                        && isEmpty(name, context, environment)) {
                    return null;
                }
                return super.onStart(name, target, context);
            }
        };
    }

    /** A condition written as a map never reaches the list the filter reads. */
    static ConfigurationPropertiesBindHandlerAdvisor checkConditionList() {
        return next -> new AbstractBindHandler(next) {
            @Override
            public <T> Bindable<T> onStart(ConfigurationPropertyName name, Bindable<T> target,
                    BindContext context) {
                if (BLOCK_CONDITION.equals(name)) {
                    refuseUnlisted(context);
                }
                return super.onStart(name, target, context);
            }
        };
    }

    /**
     * A warning for each property under {@code vpndetection} that names none of the starter's, which
     * Spring ignores without a word. The environment's variables are left out, since one that starts
     * {@code VPNDETECTION_} may belong to another tool.
     */
    static List<String> unknown(Environment environment) {
        Map<String, String> known = new LinkedHashMap<>();
        for (Field field : VPNDetectionProperties.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())) {
                String dashed = field.getName().replaceAll("([A-Z])", "-$1").toLowerCase(Locale.ROOT);
                known.put(plain(dashed), dashed);
            }
        }
        Set<String> strays = new LinkedHashSet<>();
        for (ConfigurationPropertySource source : ConfigurationPropertySources.get(environment)) {
            if (source instanceof IterableConfigurationPropertySource names
                    && !(source.getUnderlyingSource() instanceof SystemEnvironmentPropertySource)) {
                names.stream().filter(PREFIX::isAncestorOf).forEach(name -> {
                    String written = name.getElement(1, ConfigurationPropertyName.Form.ORIGINAL);
                    if (!known.containsKey(plain(written))) {
                        strays.add(written);
                    }
                });
            }
        }
        List<String> out = new ArrayList<>();
        for (String stray : strays) {
            String nearest = nearest(plain(stray), known);
            out.add("vpndetection: unknown property vpndetection." + stray + ", which does nothing. "
                    + (nearest != null ? "Did you mean vpndetection." + nearest + "?"
                            : "The properties are " + String.join(", ", known.values()) + "."));
        }
        return out;
    }

    // A list's entry is named by its number, so any other name under block-condition is a condition
    // written without its dash, which binds to nothing: the filter then refuses nobody.
    private static void refuseUnlisted(BindContext context) {
        for (ConfigurationPropertySource source : context.getSources()) {
            if (source instanceof IterableConfigurationPropertySource names) {
                names.stream().filter(BLOCK_CONDITION::isAncestorOf).forEach(name -> {
                    String entry = name.getElement(2, ConfigurationPropertyName.Form.ORIGINAL);
                    if (!entry.chars().allMatch(Character::isDigit)) {
                        throw new IllegalArgumentException("vpndetection: block-condition is a list, so "
                                + "vpndetection.block-condition." + entry + " is part of no condition. Start "
                                + "each condition with a dash, as in block-condition: [{ is_vpn: true }]");
                    }
                });
            }
        }
    }

    // As the binder reads it: the first source that has the property, its placeholders resolved. A list
    // with entries in any source is not empty: read as unset, an empty text for it in another file took
    // the whole list with it, and a block condition that should refuse was gone without a word.
    private static boolean isEmpty(ConfigurationPropertyName name, BindContext context,
            Environment environment) {
        for (ConfigurationPropertySource source : context.getSources()) {
            if (source.containsDescendantOf(name) == ConfigurationPropertyState.PRESENT) {
                return false;
            }
        }
        for (ConfigurationPropertySource source : context.getSources()) {
            ConfigurationProperty property = source.getConfigurationProperty(name);
            if (property != null) {
                return environment.resolvePlaceholders(String.valueOf(property.getValue())).isBlank();
            }
        }
        return false;
    }

    // Spring binds a property however its dashes, underscores and capitals are written.
    private static String plain(String name) {
        return name.replace("-", "").replace("_", "").toLowerCase(Locale.ROOT);
    }

    // The property nearest by edit distance, or null where none is within a third of the length.
    private static String nearest(String written, Map<String, String> known) {
        String nearest = null;
        int best = written.length() / 3 + 1;
        for (Map.Entry<String, String> property : known.entrySet()) {
            int distance = distance(written, property.getKey());
            if (distance < best) {
                nearest = property.getValue();
                best = distance;
            }
        }
        return nearest;
    }

    // Levenshtein's, one row at a time.
    private static int distance(String a, String b) {
        int[] row = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            row[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            int diagonal = row[0];
            row[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int substituted = diagonal + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                diagonal = row[j];
                row[j] = Math.min(substituted, Math.min(row[j], row[j - 1]) + 1);
            }
        }
        return row[b.length()];
    }
}
