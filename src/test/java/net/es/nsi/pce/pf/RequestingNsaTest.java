package net.es.nsi.pce.pf;

import jakarta.ws.rs.WebApplicationException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import net.es.nsi.pce.jaxb.path.FindPathAlgorithmType;
import net.es.nsi.pce.path.api.Exceptions;
import net.es.nsi.pce.pf.api.PCEData;
import net.es.nsi.pce.pf.api.PCEModule;
import net.es.nsi.pce.topology.model.NsiTopology;
import net.es.nsi.pce.topology.provider.TopologyProvider;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.sameInstance;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.fail;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The NSA that sends a path request is the local NSA for that request; the local NSA the DDS
 * reports is only the default.
 */
public class RequestingNsaTest {
    private static final String AGGREGATOR = "urn:ogf:network:aggregator.example.net:2026:nsa";
    private static final String NSA_A = "urn:ogf:network:domain-a.example.net:2026:nsa";
    private static final String NETWORK_A = "urn:ogf:network:domain-a.example.net:2026:topology";

    private static NsiTopology topology;

    private final List<NsiTopology> seen = new ArrayList<>();
    private PathfinderCore subject;

    @BeforeClass
    public static void loadTopology() throws Exception {
        topology = TopologyFixture.load("vlan-loop.xml");
    }

    @Before
    public void setupSubject() {
        subject = pathfinderCore(topology);
    }

    @Test
    public void requestNsaIsTheLocalNsa() {
        find(NSA_A);

        NsiTopology used = seen.get(0);
        assertThat(used.getLocalNsaId(), is(NSA_A));
        assertThat(used.getLocalNetworks(), is(Collections.singletonList(NETWORK_A)));
        assertThat(used.getStpMap().size(), is(topology.getStpMap().size()));
    }

    @Test
    public void requestNsaDoesNotChangeTheSharedTopology() {
        find(NSA_A);

        assertThat(seen.get(0), not(sameInstance(topology)));
        assertThat(topology.getLocalNsaId(), is(AGGREGATOR));
        assertThat(topology.getLocalNetworks().isEmpty(), is(true));
    }

    @Test
    public void requestNsaMatchesIgnoringCaseAndKeepsTheDocumentId() {
        find(NSA_A.toUpperCase(Locale.ROOT));

        assertThat(seen.get(0).getLocalNsaId(), is(NSA_A));
    }

    @Test
    public void withoutRequestNsaTheDdsLocalNsaIsUsed() {
        find(null);
        find("");

        assertThat(seen.get(0), is(sameInstance(topology)));
        assertThat(seen.get(1), is(sameInstance(topology)));
    }

    @Test
    public void unknownRequestNsaIsRefused() {
        assertRefused("00408", "urn:ogf:network:unknown.example.net:2026:nsa");
    }

    @Test
    public void noRequestNsaAndNoLocalNsaIsRefused() {
        subject = pathfinderCore(new NsiTopology());
        assertRefused("00407", null);
    }

    private void assertRefused(String code, String nsaId) {
        try {
            find(nsaId);
            fail("expected the request to be refused");
        } catch (WebApplicationException e) {
            assertThat(e.getResponse().getStatus(), is(404));
            assertThat(Exceptions.getFindPathErrorType(e).get().getCode(), is(code));
        }
        assertThat(seen.isEmpty(), is(true));
    }

    private void find(String nsaId) {
        subject.findPath(FindPathAlgorithmType.TREE, Collections.emptySet(), Collections.emptyList(), nsaId);
    }

    private PathfinderCore pathfinderCore(NsiTopology provided) {
        TopologyProvider provider = mock(TopologyProvider.class);
        when(provider.getTopology()).thenReturn(provided);

        PCEModule recorder = (PCEData pceData) -> {
            seen.add(pceData.getTopology());
            return pceData;
        };
        SequentialPCE pce = new SequentialPCE();
        pce.setModuleList(Collections.singletonList(recorder));
        return new PathfinderCore(provider, pce, pce, pce);
    }
}
