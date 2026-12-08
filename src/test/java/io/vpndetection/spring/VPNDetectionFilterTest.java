package io.vpndetection.spring;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.vpndetection.middleware.Bound;
import io.vpndetection.middleware.Condition;
import io.vpndetection.middleware.Core;
import io.vpndetection.middleware.Lookup;
import io.vpndetection.middleware.Options;
import io.vpndetection.middleware.RequestView;
import io.vpndetection.middleware.Selectors;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The filter, driven through a real servlet filter chain, plus the shared corpus.
 *
 * <p>A MockHttpServletRequest reports 127.0.0.1, which is a bogon and is answered locally without
 * a request. Anything that needs a served answer therefore has to arrive wearing a public address,
 * through a selector.
 */
class VPNDetectionFilterTest {
    private static final String PUBLIC_IP = "45.83.91.1";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> BOUND_KEYS = Set.of("gte", "gt", "lte", "lt");
    private static JsonNode middleware;

    @BeforeAll
    static void loadCorpus() throws IOException {
        middleware = MAPPER.readTree(
                Files.readString(Path.of("testdata", "testdata.json"))).get("middleware");
    }

    private static final Selectors<HttpServletRequest> SELECTORS = new Selectors<>(
            request -> new RequestView(request::getHeader, request::getRemoteAddr));

    private static Core<HttpServletRequest> coreServing(String body, String ip) {
        Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                .client(StubClients.serving(body, ip))
                .ipSelector(request -> ip);
        return new Core<>(options, SELECTORS.defaultSelector());
    }

    private static MockHttpServletResponse run(VPNDetectionFilter filter, MockHttpServletRequest request)
            throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return response;
    }

    private static MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
        request.setRemoteAddr("127.0.0.1");
        return request;
    }

    @Test
    void enrichesTheRequestAndLeavesTheDecisionToTheApp() throws Exception {
        Core<HttpServletRequest> core = coreServing("{\"is_vpn\":true}", PUBLIC_IP);
        VPNDetectionFilter filter = new VPNDetectionFilter(core, VPNDetectionFilter::refuse);
        MockHttpServletRequest request = request();

        assertEquals(200, run(filter, request).getStatus());
        Lookup lookup = VPNDetectionFilter.lookup(request).orElseThrow();
        assertEquals(java.util.Optional.of(true), lookup.result().orElseThrow().isVpn());
        assertEquals(PUBLIC_IP, lookup.ip().orElseThrow());
    }

    @Test
    void blocksWhenTheConditionMatchesAndTheChainNeverRuns() throws Exception {
        Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                .client(StubClients.serving("{\"is_vpn\":true}", PUBLIC_IP))
                .ipSelector(request -> PUBLIC_IP)
                .blockCondition(Map.of("is_vpn", true));
        VPNDetectionFilter filter = new VPNDetectionFilter(
                new Core<>(options, SELECTORS.defaultSelector()), VPNDetectionFilter::refuse);

        AtomicBoolean reached = new AtomicBoolean();
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                reached.set(true);
            }
        };
        filter.doFilter(request(), response, chain);

        assertEquals(403, response.getStatus());
        assertEquals("{\"error\":\"access denied\"}", response.getContentAsString());
        assertFalse(reached.get(), "the chain answered a blocked request");
    }

    @Test
    void aPrivateClientAddressIsAnsweredLocallyAndNeverBlocks() throws Exception {
        Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                .client(StubClients.serving("{\"is_vpn\":true}", PUBLIC_IP))
                .blockCondition(Map.of("is_vpn", true))
                .onWarn(message -> { });
        VPNDetectionFilter filter = new VPNDetectionFilter(
                new Core<>(options, SELECTORS.defaultSelector()), VPNDetectionFilter::refuse);
        MockHttpServletRequest request = request();

        assertEquals(200, run(filter, request).getStatus(),
                "local development must not lock you out of your own app");
        assertTrue(VPNDetectionFilter.lookup(request).orElseThrow().result().orElseThrow().isBogon());
    }

    // The servlet API has no trusted-proxy setting, so the default really is the socket peer and
    // a forwarded header is a forgery until something upstream rewrote getRemoteAddr.
    @Test
    void aForgedXForwardedForIsIgnoredByDefault() throws Exception {
        Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                .client(StubClients.serving("{\"is_vpn\":true}", PUBLIC_IP))
                .onWarn(message -> { });
        VPNDetectionFilter filter = new VPNDetectionFilter(
                new Core<>(options, SELECTORS.defaultSelector()), VPNDetectionFilter::refuse);

        MockHttpServletRequest request = request();
        request.addHeader("X-Forwarded-For", PUBLIC_IP);
        run(filter, request);
        assertEquals("127.0.0.1", VPNDetectionFilter.lookup(request).orElseThrow().ip().orElseThrow());

        Options<HttpServletRequest> viaHeader = new Options<HttpServletRequest>()
                .client(StubClients.serving("{\"is_vpn\":true}", PUBLIC_IP))
                .ipSelector(SELECTORS.forwardedFor(0));
        VPNDetectionFilter explicit = new VPNDetectionFilter(
                new Core<>(viaHeader, SELECTORS.defaultSelector()), VPNDetectionFilter::refuse);
        MockHttpServletRequest forged = request();
        forged.addHeader("X-Forwarded-For", PUBLIC_IP);
        run(explicit, forged);
        assertEquals(PUBLIC_IP, VPNDetectionFilter.lookup(forged).orElseThrow().ip().orElseThrow());
    }

    // A proxy that adds a line of its own rather than appending to the visitor's leaves two
    // X-Forwarded-For lines, which are one list (RFC 9110 section 5.3): getHeader returns the first,
    // the visitor's, so through 4.0.0 a forged line chose the address looked up. A MockHttpServletRequest
    // carries two lines as a container does, and getHeader returns the first of them here too.
    @Test
    void aRepeatedXForwardedForIsOneListAndDepthOnePicksTheProxysEntry() throws Exception {
        List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
        Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                .client(StubClients.recording(asked))
                .ipSelector(new Selectors<>(VPNDetectionAutoConfiguration::requestView).forwardedFor(1));
        VPNDetectionFilter filter = new VPNDetectionFilter(
                new Core<>(options, SELECTORS.defaultSelector()), VPNDetectionFilter::refuse);

        MockHttpServletRequest request = request();
        request.addHeader("X-Forwarded-For", "146.70.116.130");
        request.addHeader("X-Forwarded-For", PUBLIC_IP);
        assertEquals("146.70.116.130", request.getHeader("X-Forwarded-For"), "the mock carries two lines");
        assertEquals(2, java.util.Collections.list(request.getHeaders("X-Forwarded-For")).size());
        run(filter, request);

        assertEquals(PUBLIC_IP, VPNDetectionFilter.lookup(request).orElseThrow().ip().orElseThrow());
        assertEquals(List.of("/" + PUBLIC_IP), asked, "the proxy's entry is the address looked up");
    }

    @Test
    void skipLeavesTheRequestUntouched() throws Exception {
        Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                .client(StubClients.serving("{\"is_vpn\":true}", PUBLIC_IP))
                .ipSelector(request -> PUBLIC_IP)
                .blockCondition(Map.of("is_vpn", true))
                .skip(request -> true);
        VPNDetectionFilter filter = new VPNDetectionFilter(
                new Core<>(options, SELECTORS.defaultSelector()), VPNDetectionFilter::refuse);
        MockHttpServletRequest request = request();

        assertEquals(200, run(filter, request).getStatus());
        assertTrue(VPNDetectionFilter.lookup(request).isEmpty());
    }

    @Test
    void aFailingLookupLetsTheVisitorThrough() throws Exception {
        Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                .client(StubClients.failing())
                .ipSelector(request -> PUBLIC_IP)
                .blockCondition(Map.of("is_vpn", true));
        VPNDetectionFilter filter = new VPNDetectionFilter(
                new Core<>(options, SELECTORS.defaultSelector()), VPNDetectionFilter::refuse);
        MockHttpServletRequest request = request();

        assertEquals(200, run(filter, request).getStatus());
        assertTrue(VPNDetectionFilter.lookup(request).orElseThrow().error().isPresent());
    }

    // A capped lookup is a failed one: the client raised quota_exceeded, so nothing is attached and no
    // condition is evaluated. The request passes unless fail-closed refuses it, and the failure is
    // logged at error level, naming quota_exceeded.
    @Test
    void aCappedLookupFailsOpenWithNothingAttachedAndFailClosedRefusesIt() throws Exception {
        JsonNode capped = middleware.get("capped");
        String body = MAPPER.writeValueAsString(capped.get("body"));
        String ip = capped.get("body").get("ip").asText();
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger("io.vpndetection");
        List<java.util.logging.LogRecord> logged = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                logged.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        logger.addHandler(handler);
        try {
            for (boolean failClosed : new boolean[] {false, true}) {
                Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                        .client(StubClients.serving(body, ip))
                        .ipSelector(request -> ip)
                        .blockCondition(toConditions(capped.get("condition")))
                        .failClosed(failClosed)
                        // A condition on is_vpn would be a plan gap against the basics, and throw if evaluated.
                        .onMissingField(Options.OnMissingField.THROW);
                VPNDetectionFilter filter = new VPNDetectionFilter(
                        new Core<>(options, SELECTORS.defaultSelector()), VPNDetectionFilter::refuse);
                MockHttpServletRequest request = request();

                String why = "fail-closed " + failClosed;
                assertEquals(failClosed ? 403 : 200, run(filter, request).getStatus(), why);
                Lookup lookup = VPNDetectionFilter.lookup(request).orElseThrow();
                assertTrue(lookup.result().isEmpty(), why + ": nothing is attached");
                assertEquals(io.vpndetection.ErrorKind.QUOTA_EXCEEDED, lookup.error().orElseThrow().kind(), why);
            }
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals(2, logged.size(), "each middleware logs its first capped lookup");
        for (java.util.logging.LogRecord record : logged) {
            assertEquals(java.util.logging.Level.SEVERE, record.getLevel());
            assertTrue(record.getMessage().contains("quota_exceeded"), record.getMessage());
        }
    }

    // A key past its quota is a 429 with no answer: the same failed lookup as a capped one, with the
    // status the API sent, and the same line in the log. The log is the core's, so the assertion on it
    // waits for the floor that has it.
    @Test
    void aSpentQuotaFailsOpenWithNothingAttachedAndFailClosedRefusesIt() throws Exception {
        JsonNode spent = middleware.get("quotaSpent");
        int status = spent.get("status").asInt();
        Map<String, String> headers = new java.util.LinkedHashMap<>();
        spent.get("headers").fields().forEachRemaining(e -> headers.put(e.getKey(), e.getValue().asText()));
        String body = MAPPER.writeValueAsString(spent.get("body"));
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger("io.vpndetection");
        List<java.util.logging.LogRecord> logged = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                logged.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        logger.addHandler(handler);
        try {
            for (boolean failClosed : new boolean[] {false, true}) {
                Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                        .client(StubClients.answering(status, body, headers))
                        .ipSelector(request -> PUBLIC_IP)
                        .blockCondition(toConditions(spent.get("condition")))
                        .failClosed(failClosed)
                        .onMissingField(Options.OnMissingField.THROW);
                VPNDetectionFilter filter = new VPNDetectionFilter(
                        new Core<>(options, SELECTORS.defaultSelector()), VPNDetectionFilter::refuse);

                String why = "fail-closed " + failClosed;
                for (int i = 0; i < 3; i++) {
                    MockHttpServletRequest request = request();
                    assertEquals(failClosed ? 403 : 200, run(filter, request).getStatus(), why);
                    Lookup lookup = VPNDetectionFilter.lookup(request).orElseThrow();
                    assertTrue(lookup.result().isEmpty(), why + ": nothing is attached");
                    assertEquals(io.vpndetection.ErrorKind.QUOTA_EXCEEDED, lookup.error().orElseThrow().kind(), why);
                    assertEquals(status, lookup.error().orElseThrow().statusCode().orElseThrow(), why);
                }
            }
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals(2, logged.size(), "each middleware logs its first refused lookup, once for 3 requests");
        for (java.util.logging.LogRecord record : logged) {
            assertEquals(java.util.logging.Level.SEVERE, record.getLevel());
            assertTrue(record.getMessage().contains("quota_exceeded"), record.getMessage());
        }
    }

    // Only a quota_exceeded writes that line.
    @Test
    void aFailureThatIsNotQuotaExceededWritesNoQuotaLine() throws Exception {
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger("io.vpndetection");
        List<java.util.logging.LogRecord> logged = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                logged.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        logger.addHandler(handler);
        try {
            Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                    .client(StubClients.failing())
                    .ipSelector(request -> PUBLIC_IP)
                    .blockCondition(Map.of("is_vpn", true));
            VPNDetectionFilter filter = new VPNDetectionFilter(
                    new Core<>(options, SELECTORS.defaultSelector()), VPNDetectionFilter::refuse);
            MockHttpServletRequest request = request();

            assertEquals(200, run(filter, request).getStatus());
            assertEquals(io.vpndetection.ErrorKind.SERVER_ERROR,
                    VPNDetectionFilter.lookup(request).orElseThrow().error().orElseThrow().kind());
        } finally {
            logger.removeHandler(handler);
        }
        assertTrue(logged.stream().noneMatch(record -> record.getMessage().contains("quota_exceeded")),
                "a server error is not a spent quota: " + logged);
    }

    @Test
    void corpusConditionsThroughTheFilter() throws Exception {
        for (JsonNode c : middleware.get("conditions")) {
            String why = c.get("name").asText() + ": " + c.get("why").asText();
            String ip = c.has("bogon") ? c.get("bogon").asText() : c.get("body").get("ip").asText();
            String body = c.has("bogon") ? "{}" : MAPPER.writeValueAsString(c.get("body"));

            List<String> warnings = new ArrayList<>();
            Options<HttpServletRequest> options = new Options<HttpServletRequest>()
                    .client(StubClients.serving(body, ip))
                    .ipSelector(request -> ip)
                    .blockCondition(toConditions(c.get("condition")))
                    .onWarn(warnings::add);
            VPNDetectionFilter filter = new VPNDetectionFilter(
                    new Core<>(options, SELECTORS.defaultSelector()), VPNDetectionFilter::refuse);

            MockHttpServletRequest request = request();
            int status = run(filter, request).getStatus();
            assertEquals(c.get("expect").get("blocked").asBoolean() ? 403 : 200, status, why);
            // A case expecting no block is also what a filter that did nothing leaves: so the answer
            // it attached has to be there, for the address that was looked up.
            Lookup attached = VPNDetectionFilter.lookup(request).orElseThrow(
                    () -> new AssertionError(why + ": the filter attached no answer"));
            assertEquals(ip, attached.ip().orElseThrow(), why);

            long reported = warnings.stream().filter(w -> w.contains("does not include")).count();
            assertEquals(c.get("expect").get("missing").isEmpty() ? 0 : 1, reported, why);
        }
    }

    @Test
    void corpusRefusesAConditionThatConstrainsNothing() {
        for (JsonNode c : middleware.get("invalidConditions")) {
            String why = c.get("name").asText() + ": " + c.get("why").asText();
            assertThrows(IllegalArgumentException.class,
                    () -> Condition.validate(toConditions(c.get("condition"))), why);
        }
    }

    private static List<Map<String, Object>> toConditions(JsonNode raw) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (raw.isArray()) {
            raw.forEach(entry -> out.add(toCondition(entry)));
        } else {
            out.add(toCondition(raw));
        }
        return out;
    }

    private static Map<String, Object> toCondition(JsonNode raw) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        raw.fields().forEachRemaining(e -> out.put(e.getKey(), toValue(e.getValue())));
        return out;
    }

    private static Object toValue(JsonNode raw) {
        if (raw.isArray()) {
            List<Object> any = new ArrayList<>();
            raw.forEach(entry -> any.add(toValue(entry)));
            return any;
        }
        if (raw.isObject()) {
            if (isBound(raw)) {
                Bound bound = null;
                var names = raw.fieldNames();
                while (names.hasNext()) {
                    String key = names.next();
                    double value = raw.get(key).asDouble();
                    bound = switch (key) {
                        case "gte" -> bound == null ? Bound.gte(value) : bound.andGte(value);
                        case "gt" -> bound == null ? Bound.gt(value) : bound.andGt(value);
                        case "lte" -> bound == null ? Bound.lte(value) : bound.andLte(value);
                        default -> bound == null ? Bound.lt(value) : bound.andLt(value);
                    };
                }
                return bound;
            }
            return toCondition(raw);
        }
        if (raw.isBoolean()) {
            return raw.asBoolean();
        }
        if (raw.isNumber()) {
            return raw.numberValue();
        }
        if (raw.isNull()) {
            return null;
        }
        return raw.asText();
    }

    private static boolean isBound(JsonNode raw) {
        if (raw.isEmpty()) {
            return false;
        }
        var names = raw.fieldNames();
        while (names.hasNext()) {
            if (!BOUND_KEYS.contains(names.next())) {
                return false;
            }
        }
        return true;
    }
}
