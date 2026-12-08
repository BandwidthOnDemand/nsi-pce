package net.es.nsi.pce.topology.notification;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import net.es.nsi.pce.jersey.RestServer;
import net.es.nsi.pce.schema.NsiConstants;
import net.es.nsi.pce.test.DdsFixtures;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertThat;
import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.jersey.grizzly2.httpserver.GrizzlyHttpServerFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * The DDS deletes a subscription when a notification is not answered with 202 at once, so whatever is
 * sent has to get 202 and ask for a run. Without a subscription the answer is 404.
 */
public class DdsNotificationServiceTest {
    private static final String SUBSCRIPTION_ID = "6ef76678-0e49-4dbb-b79e-cd1989e1905f";
    private static final String DDS_XML = NsiConstants.NSI_DDS_V1_XML;

    private final AtomicInteger notifications = new AtomicInteger();
    private volatile String subscriptionId = SUBSCRIPTION_ID;

    private HttpServer server;
    private String url;

    @Before
    public void startServer() throws Exception {
        int port = DdsFixtures.freePort();
        url = "http://localhost:" + port + "/dds/notifications";

        DdsNotificationService.setReceiver(new NotificationReceiver() {
            @Override
            public String getSubscriptionId() {
                return subscriptionId;
            }

            @Override
            public void notificationReceived() {
                notifications.incrementAndGet();
            }
        });

        // The configuration of the real server, which also scans the test callback of the old test client.
        server = GrizzlyHttpServerFactory.createHttpServer(URI.create("http://localhost:" + port + "/"),
                RestServer.getConfig("net.es.nsi.pce"));
    }

    @After
    public void stopServer() {
        DdsNotificationService.setReceiver(null);
        server.shutdownNow();
    }

    @Test
    public void aCompressedNotificationIsAcceptedAndAsksForARun() throws Exception {
        assertAcceptedAndRun(gzip(notification(SUBSCRIPTION_ID)), "gzip", DDS_XML, 1);
    }

    @Test
    public void anUncompressedNotificationIsAcceptedAndAsksForARun() throws Exception {
        assertAcceptedAndRun(notification(SUBSCRIPTION_ID), null, DDS_XML, 1);
    }

    @Test
    public void aBodyThatIsNotCompressedDespiteTheHeaderIsAccepted() throws Exception {
        assertAcceptedAndRun(notification(SUBSCRIPTION_ID), "gzip", DDS_XML, 1);
    }

    @Test
    public void aBodyThatIsNotXmlIsAcceptedAndStillAsksForARun() throws Exception {
        assertAcceptedAndRun("this is not a notification".getBytes(StandardCharsets.UTF_8), null, "text/plain", 1);
        assertAcceptedAndRun(gzip("neither is this".getBytes(StandardCharsets.UTF_8)), "gzip", DDS_XML, 2);
        assertAcceptedAndRun(new byte[0], null, DDS_XML, 3);
    }

    @Test
    public void aNotificationOfAnotherSubscriptionStillAsksForARun() throws Exception {
        assertAcceptedAndRun(gzip(notification("another-subscription")), "gzip", DDS_XML, 1);
    }

    @Test
    public void aNotificationBeforeTheSubscriptionIsKnownStillAsksForARun() throws Exception {
        subscriptionId = null;
        assertAcceptedAndRun(gzip(notification(SUBSCRIPTION_ID)), "gzip", DDS_XML, 1);
    }

    @Test
    public void aBodyOverTheLimitIsAcceptedAndStillAsksForARun() throws Exception {
        assertAcceptedAndRun(new byte[DdsNotificationService.MAX_BODY_BYTES + 1], null, DDS_XML, 1);
    }

    // A few KB of compressed zeros that would be 33 MB of XML.
    @Test
    public void aCompressedBodyThatGrowsOverTheLimitIsAcceptedAndStillAsksForARun() throws Exception {
        assertAcceptedAndRun(gzip(new byte[DdsNotificationService.MAX_DECODED_BYTES + 1]), "gzip", DDS_XML, 1);
    }

    @Test
    public void withoutASubscriptionTheAnswerIs404AndNothingRuns() throws Exception {
        DdsNotificationService.setReceiver(null);

        assertThat(post(gzip(notification(SUBSCRIPTION_ID)), "gzip", DDS_XML), is(404));
        assertThat(notifications.get(), is(0));
    }

    private void assertAcceptedAndRun(byte[] body, String contentEncoding, String contentType, int expectedRuns) throws Exception {
        assertThat(post(body, contentEncoding, contentType), is(202));
        assertThat(notifications.get(), is(expectedRuns));
    }

    private int post(byte[] body, String contentEncoding, String contentType) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", contentType)
                .POST(BodyPublishers.ofByteArray(body));
        if (contentEncoding != null) {
            request.header("Content-Encoding", contentEncoding);
        }
        // nsi-dds speaks HTTP/1.1. The default client first asks for an upgrade to HTTP/2, which holds the body back.
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        return client.send(request.build(), BodyHandlers.ofString()).statusCode();
    }

    private static byte[] notification(String id) throws Exception {
        return DdsFixtures.notificationXml(id, DdsFixtures.PROVIDER).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] gzip(byte[] bytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(bytes);
        }
        return out.toByteArray();
    }
}
