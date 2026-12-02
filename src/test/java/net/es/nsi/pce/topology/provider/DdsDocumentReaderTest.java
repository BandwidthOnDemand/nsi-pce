package net.es.nsi.pce.topology.provider;

import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.NotFoundException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import net.es.nsi.pce.jersey.RestClient;
import net.es.nsi.pce.schema.NsiConstants;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.fail;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * What the reader makes of the local documents of a DDS: nsi-dds without a configured nsaId answers
 * 400 on /local and has nothing local, but the documents of other NSAs are still usable, and a local
 * NSA that appears or goes away is a change.
 */
public class DdsDocumentReaderTest {
    private static final String LOCAL_NSA = "<ns0:documents xmlns:ns0=\"http://schemas.ogf.org/nsi/2014/02/discovery/types\">"
            + "<ns0:document id=\"urn:ogf:network:example.net:2026:nsa\" version=\"2026-01-01T00:00:00Z\""
            + " expires=\"2099-01-01T00:00:00Z\"><nsa>urn:ogf:network:example.net:2026:nsa</nsa>"
            + "<type>" + NsiConstants.NSI_DOC_TYPE_NSA_V1 + "</type></ns0:document></ns0:documents>";

    private HttpServer dds;
    private volatile int localStatus;
    private volatile String localBody = "";
    private RestClient restClient;
    private DdsDocumentReader subject;

    @Before
    public void startDds() throws Exception {
        dds = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        dds.createContext("/dds", exchange -> {
            boolean local = exchange.getRequestURI().getPath().contains("/local/");
            byte[] body = local ? localBody.getBytes(StandardCharsets.UTF_8) : new byte[0];
            exchange.getResponseHeaders().add("Content-Type", "application/vnd.ogf.nsi.dds.v1+xml");
            exchange.sendResponseHeaders(local ? localStatus : 200, body.length == 0 ? -1 : body.length);
            if (body.length > 0) {
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        dds.start();
        restClient = new RestClient();
        subject = new DdsDocumentReader("http://localhost:" + dds.getAddress().getPort() + "/dds",
                NsiConstants.NSI_DOC_TYPE_NSA_V1, restClient);
    }

    @After
    public void stopDds() {
        restClient.close();
        dds.stop(0);
    }

    @Test
    public void badRequestOnLocalMeansNoLocalDocuments() throws Exception {
        localStatus = 400;
        subject.get();
        assertThat(subject.getLocalDocuments().getDocument().isEmpty(), is(true));
    }

    // Only nsi-dds without an nsaId answers 400. After a 404 or 500 the old topology is better than one
    // without a local NSA.
    @Test
    public void notFoundOnLocalStillFails() throws Exception {
        assertReadFailsWith(404);
    }

    @Test
    public void otherErrorsOnLocalStillFail() throws Exception {
        assertReadFailsWith(500);
    }

    // The documents of the other NSAs are the same throughout.
    @Test
    public void aLocalNsaThatAppearsOrGoesAwayIsAChange() throws Exception {
        localStatus = 400;
        assertThat(subject.getIfModified(), nullValue());

        localStatus = 200;
        localBody = LOCAL_NSA;
        assertThat(subject.getIfModified(), notNullValue());
        assertThat(subject.getLocalDocuments().getDocument().size(), is(1));
        assertThat(subject.getIfModified(), nullValue());

        localStatus = 400;
        assertThat(subject.getIfModified(), notNullValue());
        assertThat(subject.getLocalDocuments().getDocument().isEmpty(), is(true));
    }

    private void assertReadFailsWith(int status) throws Exception {
        localStatus = status;
        try {
            subject.get();
            fail("expected the DDS error to fail the read");
        } catch (NotFoundException expected) {
            assertThat(expected.getMessage().contains("(" + status + ")"), is(true));
        }
    }
}
