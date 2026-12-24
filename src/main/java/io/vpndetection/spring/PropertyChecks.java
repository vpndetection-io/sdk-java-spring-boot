package io.vpndetection.spring;

import org.springframework.boot.context.properties.ConfigurationPropertiesBindHandlerAdvisor;
import org.springframework.boot.context.properties.bind.AbstractBindHandler;
import org.springframework.boot.context.properties.bind.BindContext;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.core.env.Environment;

/** What the properties under {@code vpndetection} are read as before they reach the filter. */
final class PropertyChecks {
    private static final ConfigurationPropertyName PREFIX = ConfigurationPropertyName.of("vpndetection");

    private PropertyChecks() {}

    /**
     * A property left empty is one left unset. {@code ${SOME_VARIABLE:}} leaves one empty when the
     * variable is not set, and bound as written it stopped the app, or broke every request.
     */
    static ConfigurationPropertiesBindHandlerAdvisor emptyIsUnset(Environment environment) {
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

    // As the binder reads it: the first source that has the property, its placeholders resolved.
    private static boolean isEmpty(ConfigurationPropertyName name, BindContext context,
            Environment environment) {
        for (ConfigurationPropertySource source : context.getSources()) {
            ConfigurationProperty property = source.getConfigurationProperty(name);
            if (property != null) {
                return environment.resolvePlaceholders(String.valueOf(property.getValue())).isBlank();
            }
        }
        return false;
    }
}
