package net.es.nsi.pce.api;

import static net.es.nsi.pce.api.PceApiClient.AGGREGATOR;
import static net.es.nsi.pce.api.PceApiClient.A_EDGE;
import static net.es.nsi.pce.api.PceApiClient.B_EDGE;
import static net.es.nsi.pce.api.PceApiClient.NSA_A;
import static net.es.nsi.pce.api.PceApiClient.NSA_B;
import static net.es.nsi.pce.api.PceApiClient.segmentNsas;
import static net.es.nsi.pce.api.PceApiClient.status;
import static org.junit.Assert.assertEquals;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.ClassRule;
import org.junit.Test;

/**
 * CHAIN splits or forwards a request by the networks of the local NSA, so it is the algorithm that
 * depends on the local networks of the requesting NSA. The aggregator, the local NSA of this DDS,
 * has no network; a domain's uPA has its own.
 */
public class RequestingNsaChainApiTest {
    @ClassRule
    public static final PceApiClient pce = new PceApiClient("src/test/resources/config/topology-api.xml");

    // Domain-b is reached through the peer with the lowest cost.
    @Test
    public void aDomainAsRequestingNsaSplitsTheRouteAtItsOwnNetwork() throws Exception {
        assertEquals(List.of(NSA_A, NSA_B), route(NSA_A));
    }

    // Neither network is local, so the whole request goes to the NSA that reaches them.
    @Test
    public void theAggregatorForwardsTheWholeRequestToTheDomain() throws Exception {
        assertEquals(List.of(NSA_A), route(null));
        assertEquals(List.of(NSA_A), route(AGGREGATOR));
    }

    private static List<String> route(String nsaId) throws Exception {
        JsonObject reply = pce.findPath("CHAIN", nsaId, A_EDGE, B_EDGE);
        assertEquals("SUCCESS", status(reply));
        return segmentNsas(reply);
    }
}
