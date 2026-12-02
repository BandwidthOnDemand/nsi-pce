package net.es.nsi.pce.api;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.es.nsi.pce.test.TestConfig;
import org.junit.rules.ExternalResource;

/**
 * A PCE on the synthetic triangle of topology/api.xml for the length of a test class (a
 * {@code @ClassRule}), and a client that sends it findPath requests over plain HTTP and receives the
 * callbacks. Each class starts its own PCE, so what its requests leave behind in the topology does
 * not reach the golden files of ApiCharacterizationTest.
 */
final class PceApiClient extends ExternalResource {
    /** The algorithms that resolve control-plane routes, which Safnari is configured with. */
    static final List<String> ALGORITHMS = List.of("TREE", "SEQUENTIAL");

    static final String AGGREGATOR = "urn:ogf:network:aggregator.example.net:2026:nsa";
    static final String NSA_A = "urn:ogf:network:domain-a.example.net:2026:nsa";
    static final String NSA_B = "urn:ogf:network:domain-b.example.net:2026:nsa";

    private static final String PCE = "http://localhost:8400/";
    private static final String EVTS = "http://services.ogf.org/nsi/2013/12/descriptions/EVTS.A-GOLE";
    private static final String STP = "urn:ogf:network:%s.example.net:2026:topology:%s";

    static final String A_EDGE = stp("domain-a", "a-edge?vlan=1000");
    static final String B_EDGE = stp("domain-b", "b-edge?vlan=1050");

    private final String configFile;
    private final BlockingQueue<String> callbacks = new LinkedBlockingQueue<>();
    private HttpServer callbackServer;
    private String callbackUrl;
    private TestConfig testConfig;

    PceApiClient(String configFile) {
        this.configFile = configFile;
    }

    @Override
    protected void before() throws IOException {
        callbackServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        callbackServer.createContext("/callback", exchange -> {
            callbacks.add(read(exchange.getRequestBody()));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        callbackServer.start();
        callbackUrl = "http://localhost:" + callbackServer.getAddress().getPort() + "/callback";
        try {
            testConfig = new TestConfig(configFile);
        } catch (RuntimeException e) {
            callbackServer.stop(0);
            throw e;
        }
    }

    @Override
    protected void after() {
        try {
            testConfig.shutdown();
        } finally {
            callbackServer.stop(0);
        }
    }

    /** A bidirectional request for 100 Mbit/s; a null nsaId leaves the field out. Returns the callback. */
    JsonObject findPath(String algorithm, String nsaId, String source, String dest) throws Exception {
        callbacks.clear();
        String request = "{\n"
                + "  \"correlationId\": \"urn:uuid:00000000-0000-4000-8000-000000000010\",\n"
                + (nsaId == null ? "" : "  \"nsaId\": \"" + nsaId + "\",\n")
                + "  \"replyTo\": {\"url\": \"" + callbackUrl + "\", \"mediaType\": \"application/json\"},\n"
                + "  \"algorithm\": \"" + algorithm + "\",\n"
                + "  \"constraints\": [],\n"
                + "  \"serviceType\": \"" + EVTS + "\",\n"
                + "  \"p.p2ps\": [{\n"
                + "    \"capacity\": 100,\n"
                + "    \"directionality\": \"Bidirectional\",\n"
                + "    \"symmetricPath\": true,\n"
                + "    \"sourceSTP\": \"" + source + "\",\n"
                + "    \"destSTP\": \"" + dest + "\",\n"
                + "    \"parameter\": []\n"
                + "  }]\n"
                + "}";
        HttpURLConnection connection = (HttpURLConnection) new URL(PCE + "paths/find").openConnection();
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Accept", "application/json");
        connection.setDoOutput(true);
        try (OutputStream out = connection.getOutputStream()) {
            out.write(request.getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(202, connection.getResponseCode());
        String callback = callbacks.poll(30, TimeUnit.SECONDS);
        assertNotNull("no callback received", callback);
        return JsonParser.parseString(callback).getAsJsonObject();
    }

    JsonElement get(String path) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(PCE + path).openConnection();
        connection.setRequestProperty("Accept", "application/json");
        assertEquals(200, connection.getResponseCode());
        return JsonParser.parseString(read(connection.getInputStream()));
    }

    static String stp(String domain, String port) {
        return String.format(STP, domain, port);
    }

    /** A request from domain-a to domain-b succeeded and was split between the two. */
    static void assertRoutesAcrossDomains(JsonObject reply) {
        assertEquals("SUCCESS", status(reply));
        List<String> nsas = segmentNsas(reply);
        assertEquals(NSA_A, nsas.get(0));
        assertEquals(NSA_B, nsas.get(nsas.size() - 1));
    }

    /** The NSA of each segment of a successful reply, in path order. */
    static List<String> segmentNsas(JsonObject reply) {
        return reply.getAsJsonArray("path").asList().stream()
                .map(segment -> segment.getAsJsonObject().get("nsa").getAsString())
                .toList();
    }

    static String status(JsonObject reply) {
        return reply.get("status").getAsString();
    }

    static String errorCode(JsonObject reply) {
        return reply.getAsJsonObject("m.findPathError").get("code").getAsString();
    }

    static String errorDescription(JsonObject reply) {
        return reply.getAsJsonObject("m.findPathError").get("description").getAsString();
    }

    private static String read(InputStream in) throws IOException {
        try (in) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
