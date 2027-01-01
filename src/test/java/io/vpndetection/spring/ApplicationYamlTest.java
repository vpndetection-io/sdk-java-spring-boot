package io.vpndetection.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.vpndetection.middleware.Core;
import io.vpndetection.middleware.Lookup;
import io.vpndetection.middleware.Options;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.core.env.PropertySource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.ArrayList;

/**
 * The starter configured by a real {@code application.yml}, loaded as Spring Boot loads one, so a
 * value left empty or a property misspelled reaches the binder as it would in an app.
 */
class ApplicationYamlTest {
    private static final String PEER = "45.83.91.1";

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> warnings = new CopyOnWriteArrayList<>();
    private final Handler handler = new Handler() {
        @Override
        public void publish(LogRecord record) {
            if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                warnings.add(record.getMessage());
            }
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    };
    private HttpServer server;
    private volatile int status = 200;
    private volatile String answer = "{\"ip\":\"" + PEER + "\",\"is_vpn\":true}";

    @BeforeEach
    void start() throws IOException {
        Logger.getLogger("io.vpndetection").addHandler(handler);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            requests.add(authorization + " " + exchange.getRequestURI());
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("content-type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        Logger.getLogger("io.vpndetection").removeHandler(handler);
        server.stop(0);
    }

    // Every property but base-url, which would send the request to the real API, each left empty as
    // an unset ${SOME_VARIABLE:} leaves it.
    @Test
    void anEmptyPropertyReadsAsUnset() {
        for (String name : List.of("api-key", "client-ip-header", "skip-paths", "allow-bots", "fail-closed",
                "on-missing-field", "timeout", "retries", "block-condition", "enabled")) {
            for (String empty : List.of("", " \"\"", " ${VPNDETECTION_TEST_NOBODY_SETS:}")) {
                String why = name + ":" + empty;
                run("vpndetection:\n  base-url: " + url() + "\n  " + name + ":" + empty + "\n").run(context -> {
                    assertNull(context.getStartupFailure(), why);
                    MockHttpServletRequest request = peer();
                    assertEquals(200, through(context.getBean(VPNDetectionFilter.class), request), why);
                    Lookup lookup = VPNDetectionFilter.lookup(request).orElseThrow();
                    assertEquals(PEER, lookup.ip().orElseThrow(), why);
                    assertTrue(lookup.result().isPresent(), why);
                    assertFalse(context.getBean(Core.class).isBlocking(), why);
                });
            }
        }
    }

    // application.yml leaves a list empty, as `${RULE:}` does with RULE unset, and a file over it sets
    // the entries.
    @Test
    void anEmptyListBelowOneWithEntriesDoesNotHideIt() throws IOException {
        List<PropertySource<?>> files = new ArrayList<>();
        files.addAll(new YamlPropertySourceLoader().load("prod", new ByteArrayResource(("vpndetection:\n"
                + "  block-condition:\n    - is_tor: true\n  skip-paths:\n    - /static/**\n")
                .getBytes(StandardCharsets.UTF_8))));
        files.addAll(new YamlPropertySourceLoader().load("base", new ByteArrayResource(
                "vpndetection:\n  api-key: k\n  block-condition: ${NOBODY_SETS:}\n  skip-paths:\n"
                        .getBytes(StandardCharsets.UTF_8))));
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(VPNDetectionAutoConfiguration.class))
                .withInitializer(context -> files.forEach(
                        context.getEnvironment().getPropertySources()::addLast))
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertTrue(context.getBean(Core.class).isBlocking(), "the block condition was dropped");
                    assertEquals(List.of("/static/**"),
                            context.getBean(VPNDetectionProperties.class).getSkipPaths());
                });
    }

    @Test
    void anEmptyRetriesOrFailClosedKeepsItsDefault() {
        status = 500;
        answer = "{\"error\":\"boom\"}";
        run("vpndetection:\n  api-key: k\n  base-url: " + url() + "\n  retries:\n  fail-closed:\n").run(context -> {
            assertEquals(200, through(context.getBean(VPNDetectionFilter.class), peer()), "fails open");
            assertEquals(1, requests.size(), "never retried");
        });
    }

    @Test
    void anEmptyAllowBotsSendsNoAgentAndAnEmptyKeyNoHeader() {
        run("vpndetection:\n  api-key:\n  base-url: " + url() + "\n  allow-bots:\n").run(context -> {
            MockHttpServletRequest request = peer();
            request.addHeader("User-Agent", "Googlebot/2.1");
            through(context.getBean(VPNDetectionFilter.class), request);
            assertEquals(List.of("null /" + PEER), requests);
        });
    }

    @Test
    void anEmptyEnabledKeepsTheFilterAndFalseStillTakesItOut() {
        String rule = "  api-key: k\n  base-url: " + url() + "\n  block-condition:\n    - is_vpn: true\n";
        run("vpndetection:\n  enabled:\n" + rule).run(context ->
                assertEquals(403, through(context.getBean(VPNDetectionFilter.class), peer())));
        for (String off : List.of("false", "off", "\"no\"")) {
            run("vpndetection:\n  enabled: " + off + "\n" + rule).run(context -> {
                assertNull(context.getStartupFailure(), off);
                assertTrue(context.getBeansOfType(VPNDetectionFilter.class).isEmpty(), off);
            });
        }
    }

    // An empty base URL once reached the client, which threw on every public visitor's request. The
    // request goes to a proxy that hangs up, so none reaches the real API from here.
    @Test
    void anEmptyBaseUrlIsOurApiAndFailsOpenWhenItCannotBeReached() throws IOException {
        ProxySelector before = ProxySelector.getDefault();
        List<String> asked = new CopyOnWriteArrayList<>();
        try (ServerSocket proxy = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread hangUp = new Thread(() -> {
                try (Socket socket = proxy.accept()) {
                    asked.add(new BufferedReader(new InputStreamReader(socket.getInputStream())).readLine());
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            hangUp.setDaemon(true);
            hangUp.start();
            ProxySelector.setDefault(through(proxy.getLocalPort()));
            run("vpndetection:\n  api-key: k\n  base-url:\n").run(context -> {
                MockHttpServletRequest request = peer();
                assertEquals(200, through(context.getBean(VPNDetectionFilter.class), request), "fails open");
                assertTrue(VPNDetectionFilter.lookup(request).orElseThrow().error().isPresent());
            });
        } finally {
            ProxySelector.setDefault(before);
        }
        assertEquals(List.of("CONNECT api.vpndetection.io:443 HTTP/1.1"), asked);
    }

    @Test
    void aMisspelledPropertyIsNamedAtStartupWithTheOneMeant() {
        run("vpndetection:\n  api-key: k\n  base-url: " + url() + "\n  block-conditon:\n    - is_vpn: true\n"
                + "  allow-bot: true\n  colour: red\n").run(context -> {
            assertNull(context.getStartupFailure(), "a stray property never stops an app");
            assertEquals(3, warnings.size(), warnings.toString());
            assertNamed("vpndetection.block-conditon", "Did you mean vpndetection.block-condition?");
            assertNamed("vpndetection.allow-bot", "Did you mean vpndetection.allow-bots?");
            assertNamed("vpndetection.colour", "The properties are api-key, ");
        });
    }

    @Test
    void everyPropertyHoweverItIsSpelledWarnsOfNothing() {
        run("vpndetection:\n  apiKey: k\n  base_url: " + url() + "\n  TIMEOUT: 1s\n  retries: 0\n"
                + "  block-condition:\n    - vpn: { provider: nordvpn }\n  fail-closed: false\n"
                + "  onMissingField: ignore\n  client-ip-header: X-Real-IP\n  skip-paths:\n    - /a/**\n"
                + "  enabled: true\n  allow-bots: false\n").run(context -> {
            assertNull(context.getStartupFailure());
            MockHttpServletRequest request = peer();
            request.addHeader("X-Real-IP", PEER);
            through(context.getBean(VPNDetectionFilter.class), request);
            assertEquals(List.of("Bearer k /" + PEER), requests, "the camel and underscored names bind");
            assertEquals(List.of(), warnings);
        });
    }

    // A variable is not a property somebody typed into the app's configuration: one that happens to
    // start with VPNDETECTION_ may belong to another tool.
    @Test
    void theEnvironmentsVariablesAreNotWarnedOf() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(VPNDetectionAutoConfiguration.class))
                .withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                        new SystemEnvironmentPropertySource("systemEnvironment-test", Map.of(
                                "VPNDETECTION_API_KEY", "k", "VPNDETECTION_LIVE", "1"))))
                .run(context -> assertEquals(List.of(), warnings));
    }

    // Each of these members is text the API answers in digits. From application.yml it arrives as
    // text either way, quoted or not, and a condition on it has to match.
    @Test
    void aMemberThatIsTextOfDigitsMatchesFromYaml() {
        answer = "{\"ip\":\"" + PEER + "\",\"is_carrier\":true,"
                + "\"carrier\":{\"name\":\"T-Mobile\",\"mcc\":\"310\",\"mnc\":\"260\",\"country\":\"US\","
                + "\"confidence\":\"high\"},"
                + "\"location\":{\"continent\":\"NA\",\"continent_name\":\"North America\",\"country\":\"US\","
                + "\"country_name\":\"United States\",\"timezone\":\"America/New_York\",\"currency_code\":\"USD\","
                + "\"currency_name\":\"Dollar\",\"currency_symbol\":\"$\",\"flag_emoji\":\"x\","
                + "\"flag_unicode\":\"U+1F1FA U+1F1F8\",\"postal_code\":\"10001\",\"geoname_id\":\"5128581\","
                + "\"dma_code\":\"501\"},"
                + "\"asn\":{\"asn\":9009,\"name\":\"M247\",\"domain\":\"m247.com\",\"prefix\":\"45.83.91.0/24\","
                + "\"country\":\"US\",\"rpki_status\":\"valid\"}}";
        for (String rule : List.of(
                "carrier: { mcc: \"310\" }", "carrier: { mcc: 310 }",
                "carrier: { mnc: \"260\" }", "carrier: { mnc: 260 }",
                "location: { postal_code: \"10001\" }", "location: { postal_code: 10001 }",
                "location: { geoname_id: \"5128581\" }", "location: { geoname_id: 5128581 }",
                "location: { dma_code: \"501\" }", "location: { dma_code: 501 }",
                "location: { postal_code: [\"90210\", \"10001\"] }",
                "asn: { asn: 9009 }", "asn: { asn: \"9009\" }", "asn: { asn: [64512, 9009] }",
                "asn: { asn: { gte: 9009 } }")) {
            run(blocking(rule)).run(context ->
                    assertEquals(403, through(context.getBean(VPNDetectionFilter.class), peer()), rule));
        }
        for (String rule : List.of("carrier: { mcc: \"311\" }", "location: { postal_code: 10002 }",
                "asn: { asn: [64512, 9010] }")) {
            run(blocking(rule)).run(context ->
                    assertEquals(200, through(context.getBean(VPNDetectionFilter.class), peer()), rule));
        }
    }

    @Test
    void aListInASingleAddressHeaderWarnsOnceWithoutLoggingTheAddresses() {
        run("vpndetection:\n  api-key: k\n  base-url: " + url() + "\n  client-ip-header: X-Real-IP\n")
                .run(context -> {
                    VPNDetectionFilter filter = context.getBean(VPNDetectionFilter.class);
                    for (String value : List.of("1.1.1.1, 8.8.8.8", "9.9.9.9, 8.8.8.8")) {
                        MockHttpServletRequest request = peer();
                        request.addHeader("X-Real-IP", value);
                        assertEquals(200, through(filter, request));
                        Lookup lookup = VPNDetectionFilter.lookup(request).orElseThrow();
                        assertEquals(value, lookup.ip().orElseThrow());
                        assertEquals(io.vpndetection.ErrorKind.BAD_REQUEST, lookup.error().orElseThrow().kind());
                    }
                    assertEquals(List.of(), requests);
                    assertEquals(1, warnings.size(), warnings.toString());
                    assertTrue(warnings.get(0).contains("client-ip-header"), warnings.toString());
                    assertFalse(warnings.get(0).contains("8.8.8.8"));
                    MockHttpServletRequest single = peer();
                    single.addHeader("X-Real-IP", "8.8.4.4");
                    assertEquals(200, through(filter, single));
                    assertEquals(List.of("Bearer k /8.8.4.4"), requests);
                });
    }

    @Test
    void aCoreProvidedByTheAppIgnoresTheStartersConditions() {
        run("vpndetection:\n  api-key: k\n  block-condition: { is_vpn: true }\n")
                .withBean(Core.class, () -> new Core<HttpServletRequest>(
                        new Options<HttpServletRequest>().apiKey("k"), HttpServletRequest::getRemoteAddr))
                .run(context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void aRuleWithATrueAndAFalseAlternativeOnlyBlocksATrueAnswer() {
        answer = "{\"ip\":\"" + PEER + "\",\"is_vpn\":false}";
        run(blocking("is_vpn: [true, false]")).run(context -> {
            assertEquals(200, through(context.getBean(VPNDetectionFilter.class), peer()));
            assertEquals(List.of("Bearer k /" + PEER), requests);
        });
        answer = "{\"ip\":\"" + PEER + "\",\"is_vpn\":true}";
        run(blocking("is_vpn: [true, false]")).run(context ->
                assertEquals(403, through(context.getBean(VPNDetectionFilter.class), peer())));
    }

    // Written as a map, without the dash, a condition bound to nothing and every visitor got through.
    @Test
    void aBlockConditionThatIsNoListStopsTheStart() {
        for (String written : List.of("\n    is_vpn: true", " { is_vpn: true }",
                "\n    location:\n      country: SE")) {
            run("vpndetection:\n  api-key: k\n  block-condition:" + written + "\n")
                    .run(context -> assertRefused(context.getStartupFailure(), "dash", written));
        }
        for (String property : List.of("vpndetection.block_condition.is_vpn=true",
                "vpndetection.block-condition[is_vpn]=true")) {
            new WebApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(VPNDetectionAutoConfiguration.class))
                    .withPropertyValues("vpndetection.api-key=k", property)
                    .run(context -> assertRefused(context.getStartupFailure(), "dash", property));
        }
        inEnvironment(Map.of("VPNDETECTION_BLOCKCONDITION_IS_VPN", "true"))
                .run(context -> assertRefused(context.getStartupFailure(), "dash", "a variable"));
    }

    @Test
    void aBlockConditionThatIsAListStartsHoweverItIsNumbered() {
        for (String property : List.of("vpndetection.block-condition[0].is_vpn=true",
                "vpndetection.block_condition[0].is_vpn=true")) {
            new WebApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(VPNDetectionAutoConfiguration.class))
                    .withPropertyValues("vpndetection.api-key=k", property)
                    .run(context -> assertTrue(context.getBean(Core.class).isBlocking(), property));
        }
    }

    // YAML reads NO (Norway) as false and ON (Ontario) as true. Beside another term the false was
    // ignored, so the condition refused visitors from every country.
    @Test
    void aTrueOrFalseForACountryOrRegionStopsTheStart() {
        for (String rule : List.of("is_vpn: true\n      location: { country: NO }",
                "location: { country: [NO] }", "location: { region_code: ON }", "asn: { country: no }",
                "company: { country: off }", "location: { continent: yes }",
                "location: [{ country: NO }, { country: SE }]")) {
            run(blocking(rule)).run(context ->
                    assertRefused(context.getStartupFailure(), "quote", rule));
        }
        for (String rule : List.of("location: { country: \"NO\" }", "location: { region_code: \"ON\" }")) {
            run(blocking(rule)).run(context -> assertNull(context.getStartupFailure(), rule));
        }
    }

    private static void assertRefused(Throwable failure, String says, String why) {
        assertNotNull(failure, "started with " + why);
        String messages = "";
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages += cause.getMessage() + "\n";
        }
        assertTrue(messages.contains(says), why + ": " + messages);
    }

    private static WebApplicationContextRunner inEnvironment(Map<String, Object> variables) {
        return new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(VPNDetectionAutoConfiguration.class))
                .withInitializer(context -> context.getEnvironment().getPropertySources()
                        .addFirst(new SystemEnvironmentPropertySource("test-systemEnvironment", variables)));
    }

    private String blocking(String rule) {
        return "vpndetection:\n  api-key: k\n  base-url: " + url() + "\n  block-condition:\n    - " + rule + "\n";
    }

    private void assertNamed(String property, String hint) {
        assertTrue(warnings.stream().anyMatch(w -> w.contains(property + ",") && w.contains(hint)),
                property + " " + hint + " in " + warnings);
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static WebApplicationContextRunner run(String yaml) {
        return new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(VPNDetectionAutoConfiguration.class))
                .withInitializer(context -> {
                    try {
                        context.getEnvironment().getPropertySources().addFirst(new YamlPropertySourceLoader()
                                .load("application.yml", new ByteArrayResource(yaml.getBytes(StandardCharsets.UTF_8)))
                                .get(0));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
    }

    private static MockHttpServletRequest peer() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
        request.setRemoteAddr(PEER);
        return request;
    }

    private static int through(VPNDetectionFilter filter, MockHttpServletRequest request) {
        MockHttpServletResponse response = new MockHttpServletResponse();
        try {
            filter.doFilter(request, response, new MockFilterChain());
        } catch (Exception e) {
            throw new AssertionError("the filter threw: " + e, e);
        }
        return response.getStatus();
    }

    private static ProxySelector through(int port) {
        return new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                InetSocketAddress proxy = new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
                return List.of(new Proxy(Proxy.Type.HTTP, proxy));
            }

            @Override
            public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
        };
    }
}
