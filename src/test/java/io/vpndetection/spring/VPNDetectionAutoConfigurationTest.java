package io.vpndetection.spring;

import com.sun.net.httpserver.HttpServer;
import io.vpndetection.middleware.Core;
import io.vpndetection.middleware.Lookup;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The starter driven the way its README documents it: from application.yml.
 *
 * <p>Every other test builds its condition as Java values, which is how a block condition that
 * only ever arrives as strings from the binder passed a green suite while blocking nobody.
 */
class VPNDetectionAutoConfigurationTest {
    private static final String PUBLIC_IP = "45.83.91.1";

    private static HttpServer serving(String body) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            byte[] bytes = ("{\"ip\":\"" + PUBLIC_IP + "\"," + body.substring(1))
                    .getBytes(StandardCharsets.UTF_8);
            server.createContext("/", exchange -> {
                exchange.getResponseHeaders().add("content-type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static WebApplicationContextRunner runner(HttpServer server, String... condition) {
        String[] properties = new String[condition.length + 3];
        properties[0] = "vpndetection.api-key=k";
        properties[1] = "vpndetection.base-url=http://127.0.0.1:" + server.getAddress().getPort();
        properties[2] = "vpndetection.client-ip-header=X-Real-IP";
        System.arraycopy(condition, 0, properties, 3, condition.length);
        return new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(VPNDetectionAutoConfiguration.class))
                .withPropertyValues(properties);
    }

    private static int statusThrough(VPNDetectionFilter filter) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Real-IP", PUBLIC_IP);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    // From a public peer, which a bogon would pass vacuously, and with the agent the origin was sent
    // asserted, since a stub's fixed verdict proves nothing about it: only a crawler's is sent.
    @Test
    void allowBotsFromYamlSendsTheRequestsAgentAndLetsAVerifiedCrawlerThrough() throws Exception {
        String googlebot = "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)";
        List<String> queries = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            queries.add(String.valueOf(query));
            String verdict = query == null ? "" : query.contains("Googlebot")
                    ? ",\"user_agent\":{\"agent\":\"Googlebot\",\"kind\":\"bot\",\"verdict\":\"verified\"}"
                    : ",\"user_agent\":{\"agent\":\"curl\",\"kind\":\"tool\",\"verdict\":\"not_bot\"}";
            byte[] bytes = ("{\"ip\":\"" + PUBLIC_IP + "\",\"is_vpn\":false,\"is_bot\":true" + verdict + "}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("content-type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            runner(server, "vpndetection.block-condition[0].is_bot=true", "vpndetection.allow-bots=true")
                    .run(context -> {
                        VPNDetectionFilter filter = context.getBean(VPNDetectionFilter.class);
                        assertEquals(200, statusThrough(filter, googlebot), "a verified crawler passes");
                        assertEquals(403, statusThrough(filter, "curl/8.0"), "an agent no crawler sends is not sent, and refused");
                        assertEquals(403, statusThrough(filter, null), "no header sends none");
                    });
            runner(server, "vpndetection.block-condition[0].is_bot=true").run(context ->
                    assertEquals(403, statusThrough(context.getBean(VPNDetectionFilter.class), googlebot),
                            "off by default"));
        } finally {
            server.stop(0);
        }
        // curl's request and the one with no header both look up the address with no agent, which
        // the second answers from the cache; the context with allowBots off looks it up again.
        assertEquals(List.of("user_agent=Mozilla%2F5.0%20%28compatible%3B%20Googlebot%2F2.1%3B%20%2Bhttp%3A%2F%2F"
                + "www.google.com%2Fbot.html%29", "null", "null"), queries);
    }

    private static int statusThrough(VPNDetectionFilter filter, String userAgent) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Real-IP", PUBLIC_IP);
        if (userAgent != null) {
            request.addHeader("User-Agent", userAgent);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    @Test
    void aFlagConditionFromYamlBlocks() {
        HttpServer server = serving("{\"is_vpn\":true}");
        try {
            runner(server, "vpndetection.block-condition[0].is_vpn=true").run(context -> {
                assertTrue(context.getBean(Core.class).isBlocking());
                assertEquals(403, statusThrough(context.getBean(VPNDetectionFilter.class)),
                        "a block-condition written in application.yml has to actually block");
            });
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aNumericBoundFromYamlBlocks() {
        HttpServer server = serving("{\"is_vpn\":false,\"is_resproxy\":true,\"resproxy\":{\"hits\":7}}");
        try {
            runner(server,
                    "vpndetection.block-condition[0].is_resproxy=true",
                    "vpndetection.block-condition[0].resproxy.hits.gte=7").run(context ->
                    assertEquals(403, statusThrough(context.getBean(VPNDetectionFilter.class)),
                            "gte on the bound itself has to match, not just above it"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aBoundThatMissesLeavesTheVisitorThrough() {
        HttpServer server = serving("{\"is_vpn\":false,\"is_resproxy\":true,\"resproxy\":{\"hits\":7}}");
        try {
            runner(server,
                    "vpndetection.block-condition[0].is_resproxy=true",
                    "vpndetection.block-condition[0].resproxy.hits.gt=7").run(context -> {
                MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
                request.setRemoteAddr("127.0.0.1");
                request.addHeader("X-Real-IP", PUBLIC_IP);
                MockHttpServletResponse response = new MockHttpServletResponse();
                context.getBean(VPNDetectionFilter.class).doFilter(request, response, new MockFilterChain());
                assertEquals(200, response.getStatus(), "gt on the bound must not match, or it is being ignored");
                assertTrue(VPNDetectionFilter.lookup(request).orElseThrow().result().isPresent(),
                        "the visitor was never looked up");
            });
        } finally {
            server.stop(0);
        }
    }

    // YAML 1.1 reads an unquoted NO as false: the binder hands the list over as {false, SE}.
    @Test
    void anUnquotedNorwayInAYamlListFailsTheStartAndAQuotedOneBlocks() {
        HttpServer server = serving("{\"is_vpn\":false,\"location\":{\"continent\":\"EU\","
                + "\"continent_name\":\"Europe\",\"country\":\"NO\",\"country_name\":\"Norway\","
                + "\"timezone\":\"Europe/Oslo\",\"currency_code\":\"NOK\",\"currency_name\":\"Krone\","
                + "\"currency_symbol\":\"kr\",\"flag_emoji\":\"x\",\"flag_unicode\":\"U+1F1F3 U+1F1F4\"}}");
        try {
            runner(server, "vpndetection.block-condition[0].location.country[0]=false",
                    "vpndetection.block-condition[0].location.country[1]=SE").run(context -> {
                assertNotNull(context.getStartupFailure(), "Norway read as false has to be refused, not dropped");
                assertTrue(rootCause(context.getStartupFailure()).getMessage().contains("NO"),
                        rootCause(context.getStartupFailure()).getMessage());
            });
            runner(server, "vpndetection.block-condition[0].location.country[0]=true",
                    "vpndetection.block-condition[0].location.country[1]=SE").run(context ->
                    assertNotNull(context.getStartupFailure(), "a true beside text is refused the same way"));
            runner(server, "vpndetection.block-condition[0].location.country[0]=NO",
                    "vpndetection.block-condition[0].location.country[1]=SE").run(context -> {
                assertNull(context.getStartupFailure());
                assertEquals(403, statusThrough(context.getBean(VPNDetectionFilter.class)));
            });
            // A lone NO is the same slip, and already a condition that constrains nothing.
            runner(server, "vpndetection.block-condition[0].location.country=false").run(context ->
                    assertNotNull(context.getStartupFailure()));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aStringMemberFromYamlStillCompares() {
        HttpServer server = serving("{\"is_vpn\":true,\"vpn\":{\"provider\":\"nordvpn\"}}");
        try {
            runner(server,
                    "vpndetection.block-condition[0].is_vpn=true",
                    "vpndetection.block-condition[0].vpn.provider=NordVPN").run(context ->
                    assertEquals(403, statusThrough(context.getBean(VPNDetectionFilter.class)),
                            "a provider slug stays a string, and compares without case"));
        } finally {
            server.stop(0);
        }
    }

    // YAML's `confidence: [high, medium]` reaches the binder as these indexed names, which it hands
    // over as the map {0=high, 1=medium}; read as a nested condition, that matched no visitor.
    @Test
    void aListValueFromYamlMatchesAnyOfItsEntries() {
        HttpServer server = serving("{\"is_vpn\":true,\"vpn\":{\"confidence\":\"high\"}}");
        try {
            runner(server,
                    "vpndetection.block-condition[0].is_vpn=true",
                    "vpndetection.block-condition[0].vpn.confidence[0]=high",
                    "vpndetection.block-condition[0].vpn.confidence[1]=medium").run(context ->
                    assertEquals(403, statusThrough(context.getBean(VPNDetectionFilter.class)),
                            "a list written in application.yml is any-of, as the README says"));
            runner(server,
                    "vpndetection.block-condition[0].is_vpn=true",
                    "vpndetection.block-condition[0].vpn.confidence[0]=low",
                    "vpndetection.block-condition[0].vpn.confidence[1]=medium").run(context ->
                    assertEquals(200, statusThrough(context.getBean(VPNDetectionFilter.class)),
                            "a list none of whose entries is served must not block"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aSkippedPathIsNeverLookedUp() {
        List<String> asked = new CopyOnWriteArrayList<>();
        HttpServer server;
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        byte[] bytes = ("{\"ip\":\"" + PUBLIC_IP + "\",\"is_vpn\":true}").getBytes(StandardCharsets.UTF_8);
        server.createContext("/", exchange -> {
            asked.add(exchange.getRequestURI().getPath());
            exchange.getResponseHeaders().add("content-type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            runner(server,
                    "vpndetection.block-condition[0].is_vpn=true",
                    "vpndetection.skip-paths[0]=/actuator/**").run(context -> {
                VPNDetectionFilter filter = context.getBean(VPNDetectionFilter.class);
                MockHttpServletRequest skipped = new MockHttpServletRequest("GET", "/actuator/health");
                // As a server sets it, which is what a pattern is matched against.
                skipped.setServletPath("/actuator/health");
                skipped.setRemoteAddr("127.0.0.1");
                skipped.addHeader("X-Real-IP", PUBLIC_IP);
                MockHttpServletResponse response = new MockHttpServletResponse();
                filter.doFilter(skipped, response, new MockFilterChain());
                assertEquals(200, response.getStatus(), "a skipped path is let through");
                assertEquals(List.of(), asked, "a skipped path must never be looked up");
                assertEquals(403, statusThrough(filter), "a path not skipped is still checked");
                assertEquals(1, asked.size());
            });
        } finally {
            server.stop(0);
        }
    }

    // The README's whole configuration is the key. Every other test here also sets a base URL and a
    // client-address header, so none would see a starter that cannot start without them.
    @Test
    void theReadmesConfigurationAloneStartsTheFilter() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(VPNDetectionAutoConfiguration.class))
                .withPropertyValues("vpndetection.api-key=k")
                .run(context -> {
                    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
                    MockHttpServletResponse response = new MockHttpServletResponse();
                    context.getBean(VPNDetectionFilter.class).doFilter(request, response, new MockFilterChain());
                    assertEquals(200, response.getStatus());
                    // The mock's 127.0.0.1 is a bogon, answered with no request leaving the test.
                    assertTrue(VPNDetectionFilter.lookup(request).orElseThrow().result().orElseThrow().isBogon());
                });
    }

    // A starter that dropped the key would pass without this: it starts, a loopback peer is a
    // bogon, and a 401 fails open.
    @Test
    void theReadmesKeyGoesOutForThePublicPeerAndAForgedHeaderIsIgnored() {
        List<String> sent = new CopyOnWriteArrayList<>();
        HttpServer server = recordingAuthorization(sent);
        try {
            new WebApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(VPNDetectionAutoConfiguration.class))
                    .withPropertyValues("vpndetection.api-key=k",
                            "vpndetection.base-url=http://127.0.0.1:" + server.getAddress().getPort())
                    .run(context -> {
                        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
                        request.setRemoteAddr(PUBLIC_IP);
                        request.addHeader("X-Forwarded-For", "1.1.1.1");
                        MockHttpServletResponse response = new MockHttpServletResponse();
                        context.getBean(VPNDetectionFilter.class).doFilter(request, response, new MockFilterChain());
                        assertEquals(200, response.getStatus());
                        assertEquals(List.of("Bearer k"), sent, "the configured key has to reach the API");
                        Lookup lookup = VPNDetectionFilter.lookup(request).orElseThrow();
                        assertEquals(PUBLIC_IP, lookup.ip().orElseThrow(), "the default is the socket peer, never the header");
                        assertFalse(lookup.result().orElseThrow().isBogon());
                    });
        } finally {
            server.stop(0);
        }
    }

    // A condition on the ISP proxy members, written as the README writes one, from YAML, matches a
    // served ISP proxy, the any-of list on its confidence included.
    @Test
    void anIspproxyConditionFromYamlBlocksAnIspProxy() {
        HttpServer server = serving("{\"is_vpn\":false,\"is_ispproxy\":true,\"ispproxy\":{\"provider\":\"brightdata\","
                + "\"provider_name\":\"Bright Data\",\"first_seen\":\"2026-12-03\",\"last_seen\":\"2026-12-04\","
                + "\"confidence\":\"medium\"}}");
        try {
            runner(server, "vpndetection.block-condition[0].is_ispproxy=true",
                    "vpndetection.block-condition[0].ispproxy.confidence[0]=high",
                    "vpndetection.block-condition[0].ispproxy.confidence[1]=medium").run(context ->
                    assertEquals(403, statusThrough(context.getBean(VPNDetectionFilter.class))));
            runner(server, "vpndetection.block-condition[0].ispproxy.confidence=low").run(context ->
                    assertEquals(200, statusThrough(context.getBean(VPNDetectionFilter.class))));
        } finally {
            server.stop(0);
        }
    }

    // A proxy that adds a line of its own leaves two X-Forwarded-For lines, one list (RFC 9110 section
    // 5.3), and getHeader returns the first, the visitor's. The selector the property builds is handed
    // both lines in order, so a selector counting from the right sees the proxy's entry.
    @Test
    @SuppressWarnings("unchecked")
    void aRepeatedClientIpHeaderReachesTheSelectorAsOneList() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(VPNDetectionAutoConfiguration.class))
                .withPropertyValues("vpndetection.api-key=k", "vpndetection.client-ip-header=X-Forwarded-For")
                .run(context -> {
                    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
                    request.addHeader("X-Forwarded-For", "146.70.116.130");
                    request.addHeader("X-Forwarded-For", PUBLIC_IP);
                    Function<HttpServletRequest, String> selector =
                            context.getBean("vpndetectionIpSelector", Function.class);

                    assertEquals("146.70.116.130, " + PUBLIC_IP, selector.apply(request));
                });
    }

    @Test
    void aKeyPlaceholderNothingResolvedGoesOutAsNoKeyAndSaysSo() {
        List<String> warnings = new CopyOnWriteArrayList<>();
        Handler handler = capturing(warnings);
        List<String> sent = new CopyOnWriteArrayList<>();
        HttpServer server = recordingAuthorization(sent);
        try {
            keyed(server, "${VPNDETECTION_TEST_KEY_NOBODY_SETS}").run(context -> {
                assertEquals(200, statusThrough(context.getBean(VPNDetectionFilter.class)));
                assertEquals(List.of("none"), sent,
                        "an unset variable must not go out as its own placeholder text");
                assertTrue(warnings.stream().anyMatch(w -> w.contains("VPNDETECTION_TEST_KEY_NOBODY_SETS")),
                        "the unset variable has to be named at startup, got " + warnings);
            });
        } finally {
            Logger.getLogger("io.vpndetection").removeHandler(handler);
            server.stop(0);
        }
    }

    @Test
    void aBlankKeyGoesOutAsNoKeyAndAnyWarningNamesTheProperty() {
        List<String> warnings = new CopyOnWriteArrayList<>();
        Handler handler = capturing(warnings);
        List<String> sent = new CopyOnWriteArrayList<>();
        HttpServer server = recordingAuthorization(sent);
        try {
            keyed(server, "${VPNDETECTION_TEST_KEY_NOBODY_SETS:}").run(context -> {
                assertEquals(200, statusThrough(context.getBean(VPNDetectionFilter.class)));
                assertEquals(List.of("none"), sent, "a blank key is no key, never a bare Bearer");
                // The SDK may say once that there is no key, and nothing else is wrong here.
                assertTrue(warnings.size() <= 1
                        && warnings.stream().allMatch(w -> w.contains("vpndetection.api-key")),
                        warnings.toString());
            });
        } finally {
            Logger.getLogger("io.vpndetection").removeHandler(handler);
            server.stop(0);
        }
    }

    @Test
    void aConditionThatConstrainsNothingRefusesToStart() {
        HttpServer server = serving("{\"is_vpn\":true}");
        try {
            runner(server, "vpndetection.block-condition[0].is_vpn=false").run(context -> {
                assertNotNull(context.getStartupFailure(),
                        "a condition with no terms left blocks everybody, so the context must fail");
                assertTrue(rootCause(context.getStartupFailure()) instanceof IllegalArgumentException);
            });
        } finally {
            server.stop(0);
        }
    }

    // Answers every lookup and records the Authorization header each one carried, "none" for none.
    private static HttpServer recordingAuthorization(List<String> sent) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            byte[] bytes = ("{\"ip\":\"" + PUBLIC_IP + "\",\"is_vpn\":false}")
                    .getBytes(StandardCharsets.UTF_8);
            server.createContext("/", exchange -> {
                String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                sent.add(authorization == null ? "none" : authorization);
                exchange.getResponseHeaders().add("content-type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static WebApplicationContextRunner keyed(HttpServer server, String apiKey) {
        return new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(VPNDetectionAutoConfiguration.class))
                .withPropertyValues(
                        "vpndetection.api-key=" + apiKey,
                        "vpndetection.base-url=http://127.0.0.1:" + server.getAddress().getPort(),
                        "vpndetection.client-ip-header=X-Real-IP");
    }

    private static Handler capturing(List<String> warnings) {
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warnings.add(record.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger.getLogger("io.vpndetection").addHandler(handler);
        return handler;
    }

    private static Throwable rootCause(Throwable thrown) {
        Throwable cause = thrown;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }
}
