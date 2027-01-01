package io.vpndetection.spring;

import io.vpndetection.middleware.Core;
import io.vpndetection.middleware.Options;
import io.vpndetection.middleware.RequestView;
import io.vpndetection.middleware.Selectors;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindHandlerAdvisor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * Wires the filter from {@code application.yml}.
 *
 * <p>Every bean is {@code @ConditionalOnMissingBean}, so defining your own selector, core or
 * filter replaces ours rather than colliding with it - which is how anything the YAML cannot
 * express (a callable selector, a custom refusal) is done.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Conditional(VPNDetectionAutoConfiguration.Enabled.class)
@EnableConfigurationProperties(VPNDetectionProperties.class)
public class VPNDetectionAutoConfiguration {
    private static final System.Logger LOG = System.getLogger("io.vpndetection");

    private static final Selectors<HttpServletRequest> SELECTORS =
            new Selectors<>(VPNDetectionAutoConfiguration::requestView);

    /** {@code vpndetection.enabled}: on where it is unset or empty, and otherwise only where it is true. */
    static final class Enabled implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String enabled = context.getEnvironment().getProperty("vpndetection.enabled");
            return enabled == null || enabled.isBlank() || "true".equalsIgnoreCase(enabled);
        }
    }

    // Static, so the binder can have it before it binds the properties.
    @Bean
    static ConfigurationPropertiesBindHandlerAdvisor vpndetectionEmptyPropertiesAreUnset(
            Environment environment) {
        return PropertyChecks.onBind(environment);
    }

    @Bean
    SmartInitializingSingleton vpndetectionUnknownProperties(Environment environment) {
        return () -> PropertyChecks.unknown(environment)
                .forEach(message -> LOG.log(System.Logger.Level.WARNING, message));
    }

    // An application that supplies its own Core reads no block-condition property. Check the list
    // only for our Core. This bean comes first so the condition sees only a Core supplied by the app.
    @Bean
    @ConditionalOnMissingBean(Core.class)
    static ConfigurationPropertiesBindHandlerAdvisor vpndetectionConditionList() {
        return PropertyChecks.checkConditionList();
    }

    /**
     * What a selector reads of a request. A header sent on several lines is one comma-separated
     * list in order (RFC 9110 section 5.3), where {@code getHeader} returns the first line alone:
     * a visitor's own {@code X-Forwarded-For} line would stand in front of the one a proxy added.
     */
    static RequestView requestView(HttpServletRequest request) {
        return new RequestView(name -> joinedHeader(request, name), request::getRemoteAddr);
    }

    private static String joinedHeader(HttpServletRequest request, String name) {
        Enumeration<String> lines = request.getHeaders(name);
        if (lines == null) {
            return request.getHeader(name);
        }
        List<String> values = Collections.list(lines);
        return values.isEmpty() ? null : String.join(", ", values);
    }

    /**
     * {@code getRemoteAddr}, the socket peer, unless a header is named.
     *
     * <p>The servlet API has no trusted-proxy setting of its own. Spring Boot's
     * {@code server.forward-headers-strategy=native} is the answer for a chain you trust: on
     * Tomcat it believes {@code X-Forwarded-For} only from an internal proxy, and it rewrites
     * {@code getRemoteAddr} before this ever runs - so setting it makes this default correct
     * rather than being something to work around. {@code framework} takes the header's
     * left-most entry, which the visitor writes.
     */
    @Bean
    @ConditionalOnMissingBean(name = "vpndetectionIpSelector")
    public Function<HttpServletRequest, String> vpndetectionIpSelector(
            VPNDetectionProperties properties) {
        String header = properties.getClientIpHeader();
        if (header == null) {
            return SELECTORS.defaultSelector();
        }
        Function<HttpServletRequest, String> select = SELECTORS.header(header);
        AtomicBoolean warned = new AtomicBoolean();
        return request -> {
            String address = select.apply(request);
            // The application decides which proxy to trust. Keep the header value out of the log.
            if (address != null && address.indexOf(',') >= 0 && warned.compareAndSet(false, true)) {
                LOG.log(System.Logger.Level.WARNING, "vpndetection: client-ip-header needs one address. "
                        + "A list of addresses cannot be looked up. Have your proxy send one address "
                        + "or supply your own vpndetectionIpSelector.");
            }
            return address;
        };
    }

    @Bean
    @ConditionalOnMissingBean
    public Core<HttpServletRequest> vpndetectionCore(
            VPNDetectionProperties properties,
            Function<HttpServletRequest, String> vpndetectionIpSelector) {
        Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                .apiKey(apiKey(properties.getApiKey()))
                .baseUrl(properties.getBaseUrl())
                .timeout(properties.getTimeout())
                .retries(properties.getRetries())
                .failClosed(properties.isFailClosed())
                .onMissingField(properties.getOnMissingField())
                .allowBots(properties.isAllowBots())
                .ipSelector(vpndetectionIpSelector);
        if (properties.getBlockCondition() != null) {
            options.blockCondition(Conditions.typed(properties.getBlockCondition()));
        }
        List<String> skip = properties.getSkipPaths();
        if (!skip.isEmpty()) {
            AntPathMatcher matcher = new AntPathMatcher();
            options.skip(request -> {
                String path = routedPath(request);
                return path != null && skip.stream().anyMatch(pattern -> matcher.match(pattern, path));
            });
        }
        return new Core<>(options, SELECTORS.defaultSelector(), request -> request.getHeader("User-Agent"));
    }

    /**
     * The path a skip pattern is matched against: the one the container routed the request by,
     * decoded and normalized, without path parameters, after the application's context path.
     *
     * <p>Null, which no pattern matches, where the URI as sent holds a {@code .}, {@code ..} or empty
     * segment, an encoded slash, a backslash or a broken percent-escape. Spring MVC routes by the URI
     * as sent and the container by what it resolves to, so {@code /signup/../static/x} is served by a
     * {@code /signup/**} handler under a path that reads as static.
     */
    static String routedPath(HttpServletRequest request) {
        String[] segments = request.getRequestURI().split("/", -1);
        for (int i = 0; i < segments.length; i++) {
            // Empty before the leading slash and after a trailing one, and a doubled slash elsewhere.
            if (isAmbiguous(segments[i], i == 0 || i == segments.length - 1)) {
                return null;
            }
        }
        // The application's own context path: the request's holds whatever X-Forwarded-Prefix says,
        // which a visitor can write, under Spring's forwarded-header handling.
        String context = request.getServletContext().getContextPath();
        String rest = request.getPathInfo();
        return context + request.getServletPath() + (rest == null ? "" : rest);
    }

    // Whether a segment of the URI as sent lets the path be read as another one.
    private static boolean isAmbiguous(String segment, boolean atAnEnd) {
        int parameters = segment.indexOf(';');
        String name;
        try {
            name = StringUtils.uriDecode(
                    parameters < 0 ? segment : segment.substring(0, parameters), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // A server refuses one in the request line, but a forwarded prefix can carry it here.
            return true;
        }
        return name.isEmpty() && !atAnEnd || name.equals(".") || name.equals("..") || name.contains("/")
                || name.contains("\\") || name.toLowerCase(Locale.ROOT).contains("%2f");
    }

    /**
     * The configured key, or none.
     *
     * <p>Spring's binder leaves a placeholder it cannot resolve as written, so
     * {@code ${VPNDETECTION_API_KEY}} with the variable unset arrives as that text, which the API
     * refuses on every lookup while the filter fails open and flags nobody. No key contains
     * {@code ${}, so one that does is an unset variable: it goes out as no key, and startup says
     * which variable. Refusing to start instead would make a missing key the app's outage.
     */
    static String apiKey(String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        if (configured.contains("${")) {
            LOG.log(System.Logger.Level.WARNING, "vpndetection: api-key is " + configured
                    + ", a placeholder nothing resolved, so it is not sent as a key. Set the "
                    + "variable it names");
            return null;
        }
        return configured;
    }

    @Bean
    @ConditionalOnMissingBean
    public VPNDetectionFilter vpndetectionFilter(Core<HttpServletRequest> vpndetectionCore) {
        return new VPNDetectionFilter(vpndetectionCore, VPNDetectionFilter::refuse);
    }

    /**
     * Registered high, so a blocked request is refused before Spring Security's chain (order -100
     * unless {@code spring.security.filter.order} says otherwise) and the dispatcher do any work
     * for it: a blocked visitor gets the refusal where a signed-out one would be asked to sign in.
     */
    @Bean
    @ConditionalOnMissingBean(name = "vpndetectionFilterRegistration")
    public FilterRegistrationBean<VPNDetectionFilter> vpndetectionFilterRegistration(
            VPNDetectionFilter vpndetectionFilter) {
        FilterRegistrationBean<VPNDetectionFilter> registration =
                new FilterRegistrationBean<>(vpndetectionFilter);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        return registration;
    }
}
