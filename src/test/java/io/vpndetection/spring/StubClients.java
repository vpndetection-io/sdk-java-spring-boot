package io.vpndetection.spring;

import com.sun.net.httpserver.HttpServer;
import io.vpndetection.VPNDetection;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Clients pointed at a real HTTP server on an ephemeral port.
 *
 * <p>A real server rather than a mocked HttpClient: the SDK builds its own client internally, and
 * a stub would have to reimplement enough of java.net.http to be its own source of bugs. The
 * server costs a millisecond and exercises the actual transport.
 */
final class StubClients {
    private StubClients() {}

    /** Answers every lookup with {@code body}, merged onto the address asked about. */
    static VPNDetection serving(String body, String ip) {
        String answer = body.equals("{}")
                ? "{\"ip\":\"" + ip + "\"}"
                : "{\"ip\":\"" + ip + "\"," + body.substring(1);
        return clientOn(200, answer);
    }

    /** Answers every lookup with a 500, for the fail-open path. */
    static VPNDetection failing() {
        return clientOn(500, "{\"error\":\"boom\"}");
    }

    /** Answers every lookup with {@code status}, {@code headers} and {@code body}: a spent quota's 429, say. */
    static VPNDetection answering(int status, String body, Map<String, String> headers) {
        return clientOn(status, body, headers, null);
    }

    /** Answers every lookup as not a VPN, and appends the path each one asked for to {@code paths}. */
    static VPNDetection recording(List<String> paths) {
        return clientOn(200, "{\"ip\":\"0.0.0.0\",\"is_vpn\":false}", Map.of(), paths);
    }

    /**
     * Whether the base library on the classpath is at least {@code major.minor}. The starter's CI
     * resolves its floor from Maven Central, so what a newer base adds is asserted once the floor is raised
     * to it: a spent quota's log and the ISP proxy members need 7.1.0.
     */
    static boolean baseIsAtLeast(int major, int minor) {
        try (java.io.InputStream in = VPNDetection.class.getResourceAsStream(
                "/META-INF/maven/io.vpndetection/vpndetection/pom.properties")) {
            java.util.Properties properties = new java.util.Properties();
            properties.load(in);
            String[] version = properties.getProperty("version").split("[.-]");
            int found = Integer.parseInt(version[0]);
            return found > major || (found == major && Integer.parseInt(version[1]) >= minor);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static VPNDetection clientOn(int status, String body) {
        return clientOn(status, body, Map.of(), null);
    }

    private static VPNDetection clientOn(
            int status, String body, Map<String, String> headers, List<String> paths) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            server.createContext("/", exchange -> {
                if (paths != null) {
                    paths.add(exchange.getRequestURI().getPath());
                }
                headers.forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
                exchange.getResponseHeaders().add("content-type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return VPNDetection.builder()
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                    .cacheEnabled(false)
                    .retries(0)
                    .build();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
