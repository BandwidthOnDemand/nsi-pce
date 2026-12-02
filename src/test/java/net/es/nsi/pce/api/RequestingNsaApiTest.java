package net.es.nsi.pce.api;

import static net.es.nsi.pce.api.PceApiClient.AGGREGATOR;
import static net.es.nsi.pce.api.PceApiClient.A_EDGE;
import static net.es.nsi.pce.api.PceApiClient.B_EDGE;
import static net.es.nsi.pce.api.PceApiClient.NSA_A;
import static net.es.nsi.pce.api.PceApiClient.NSA_B;
import static net.es.nsi.pce.api.PceApiClient.assertRoutesAcrossDomains;
import static net.es.nsi.pce.api.PceApiClient.errorCode;
import static net.es.nsi.pce.api.PceApiClient.errorDescription;
import static net.es.nsi.pce.api.PceApiClient.segmentNsas;
import static net.es.nsi.pce.api.PceApiClient.status;
import static net.es.nsi.pce.api.PceApiClient.stp;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;
import org.junit.runners.Parameterized.Parameters;

/**
 * The path is computed for the NSA that sends the request, through the real server. The DDS of this
 * triangle has the aggregator as its local NSA, and the aggregator peers with every domain; a
 * domain's uPA has no control-plane route to another domain.
 */
@RunWith(Parameterized.class)
public class RequestingNsaApiTest {
    private static final String A_TO_B = stp("domain-a", "a-to-b?vlan=1020");

    @ClassRule
    public static final PceApiClient pce = new PceApiClient("src/test/resources/config/topology-api.xml");

    @Parameters(name = "{0}")
    public static List<String> algorithms() {
        return PceApiClient.ALGORITHMS;
    }

    @Parameter
    public String algorithm;

    @Test
    public void withoutNsaIdThePathIsComputedForTheLocalNsa() throws Exception {
        assertRoutesAcrossDomains(findPath(null, A_EDGE, B_EDGE));
    }

    @Test
    public void theAggregatorAsRequestingNsaRoutesAcrossDomains() throws Exception {
        assertRoutesAcrossDomains(findPath(AGGREGATOR, A_EDGE, B_EDGE));
    }

    @Test
    public void aDomainAsRequestingNsaHasNoRouteToAnotherDomain() throws Exception {
        JsonObject reply = findPath(NSA_A, A_EDGE, B_EDGE);
        assertEquals("FAILED", status(reply));
        assertEquals("00406", errorCode(reply));
        assertTrue(errorDescription(reply), errorDescription(reply).contains(NSA_A + " to " + NSA_B));
    }

    @Test
    public void aDomainAsRequestingNsaServesItsOwnNetwork() throws Exception {
        JsonObject reply = findPath(NSA_A, A_EDGE, A_TO_B);
        assertEquals("SUCCESS", status(reply));
        assertEquals(List.of(NSA_A), segmentNsas(reply));
    }

    @Test
    public void anUnknownRequestingNsaIsRefused() throws Exception {
        JsonObject reply = findPath("urn:ogf:network:nowhere.example.net:2026:nsa", A_EDGE, B_EDGE);
        assertEquals("FAILED", status(reply));
        assertEquals("00408", errorCode(reply));
    }

    private JsonObject findPath(String nsaId, String source, String dest) throws Exception {
        return pce.findPath(algorithm, nsaId, source, dest);
    }
}
