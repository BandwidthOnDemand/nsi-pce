package net.es.nsi.pce.api;

import static net.es.nsi.pce.api.PceApiClient.AGGREGATOR;
import static net.es.nsi.pce.api.PceApiClient.A_EDGE;
import static net.es.nsi.pce.api.PceApiClient.B_EDGE;
import static net.es.nsi.pce.api.PceApiClient.assertRoutesAcrossDomains;
import static net.es.nsi.pce.api.PceApiClient.errorCode;
import static net.es.nsi.pce.api.PceApiClient.status;
import static org.junit.Assert.assertEquals;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;
import org.junit.runners.Parameterized.Parameters;

/**
 * A DDS with no local NSA, such as nsi-dds without an nsaId, through the real server: the topology
 * still loads, a path request has to name the NSA it is for, and there is no reachability to
 * advertise. The same triangle as ApiCharacterizationTest, whose DDS does have a local NSA.
 */
@RunWith(Parameterized.class)
public class NoLocalNsaTest {
    @ClassRule
    public static final PceApiClient pce = new PceApiClient("src/test/resources/config/topology-api-no-local.xml");

    @Parameters(name = "{0}")
    public static List<String> algorithms() {
        return PceApiClient.ALGORITHMS;
    }

    @Parameter
    public String algorithm;

    @Test
    public void topologyLoadsWithoutLocalNsa() throws Exception {
        assertEquals("Completed", pce.get("management/status/topology").getAsJsonObject().get("status").getAsString());
        // The aggregator and its three domains, none of them local.
        assertEquals(4, pce.get("topology/nsas").getAsJsonArray().size());
    }

    @Test
    public void findPathWithoutNsaIdIsRefused() throws Exception {
        JsonObject reply = pce.findPath(algorithm, null, A_EDGE, B_EDGE);
        assertEquals("FAILED", status(reply));
        assertEquals("00407", errorCode(reply));
    }

    @Test
    public void findPathWithNsaIdSucceeds() throws Exception {
        assertRoutesAcrossDomains(pce.findPath(algorithm, AGGREGATOR, A_EDGE, B_EDGE));
    }

    @Test
    public void thereIsNoReachabilityToAdvertise() throws Exception {
        assertEquals(0, pce.get("reachability").getAsJsonObject().getAsJsonArray("reachability").size());
    }
}
