package net.es.nsi.pce.pf;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import net.es.nsi.pce.jaxb.topology.StpType;
import net.es.nsi.pce.pf.api.PCEData;
import net.es.nsi.pce.pf.api.PathSegment;
import net.es.nsi.pce.pf.api.StpPair;
import net.es.nsi.pce.pf.graph.GraphEdge;
import net.es.nsi.pce.pf.graph.StpEdge;
import net.es.nsi.pce.topology.model.NsiTopology;
import static net.es.nsi.pce.pf.VlanSelectionTest.findPath;
import static net.es.nsi.pce.pf.VlanSelectionTest.network;
import static net.es.nsi.pce.pf.VlanSelectionTest.none;
import static net.es.nsi.pce.pf.VlanSelectionTest.request;
import static net.es.nsi.pce.topology.model.NsiStpFactory.getVlanId;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.assertTrue;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

/**
 * A VLAN range at the ends of a request is thousands of STPs on each. These requests must finish in
 * seconds, and their end STPs must carry the VLAN of the STP next to them where the ranges allow it.
 *
 * wide.xml is a chain of label-swapping domains with every port open to 2-4095, so each domain is one
 * service domain. In vlan-loop.xml the middle domain cannot swap, so each of its VLANs is its own.
 */
public class WideVlanRangeTest {
    private static NsiTopology wide;
    private static NsiTopology vlanLoop;

    // Generous: these requests take well under a second.
    @Rule
    public Timeout timeout = Timeout.seconds(10);

    @BeforeClass
    public static void loadTopologies() throws Exception {
        wide = TopologyFixture.load("wide.xml");
        vlanLoop = TopologyFixture.load("vlan-loop.xml");
    }

    @Test
    public void routesTheWholeRangeAtBothEnds() throws Exception {
        assertCrossesTheChain("domain-a:a-edge?vlan=2-4095", "domain-c:c-edge?vlan=2-4095", none());
    }

    @Test
    public void routesRangesThatOverlapLittle() throws Exception {
        assertCrossesTheChain("domain-a:a-edge?vlan=2-2000", "domain-c:c-edge?vlan=1990-4095", none());
    }

    @Test
    public void routesAWholeRangeThroughAnEroWithoutVlan() throws Exception {
        assertCrossesTheChain("domain-a:a-edge?vlan=2-4095", "domain-c:c-edge?vlan=2-4095",
                Arrays.asList("domain-a:a-to-b"));
    }

    @Test
    public void routesAWholeRangeThroughAnEroWithARange() throws Exception {
        assertCrossesTheChain("domain-a:a-edge?vlan=2-4095", "domain-c:c-edge?vlan=2-4095",
                Arrays.asList("domain-a:a-to-b?vlan=3000-3099"));
    }

    /** Nothing forces a VLAN change at either end of a whole range, so each end STP carries its neighbour's VLAN. */
    @Test
    public void keepsTheVlanAtBothEndsOfAWholeRange() throws Exception {
        List<StpPair> segments = DijkstraPCE.getIndividualSegments(wide,
                route(wide, "domain-a:a-edge?vlan=2-4095", "domain-c:c-edge?vlan=2-4095", none()));
        assertThat(getVlanId(segments.get(0).getA()), is(getVlanId(segments.get(0).getZ())));
        assertThat(getVlanId(segments.get(2).getA()), is(getVlanId(segments.get(2).getZ())));
    }

    /** The ERO STP is in the source's domain, so the leg to it must not change VLAN. */
    @Test
    public void keepsTheVlanAtAnEroStpWithARange() throws Exception {
        List<GraphEdge> path = route(wide, "domain-a:a-edge?vlan=2-4095", "domain-c:c-edge?vlan=2-4095",
                Arrays.asList("domain-a:a-to-b?vlan=3000-3099"));
        assertThat(getVlanId(first(path)), is(getVlanId(((StpEdge) path.get(1)).getStp())));
    }

    /** The two ranges share one VLAN, and in one domain the ends must carry it. */
    @Test
    public void matchesTheOnlyVlanTwoRangesShareInOneDomain() throws Exception {
        List<StpPair> segments = DijkstraPCE.getIndividualSegments(wide,
                route(wide, "domain-a:a-edge?vlan=100-200", "domain-a:a-edge2?vlan=200-300", none()));
        assertThat(segments.size(), is(1));
        assertThat(getVlanId(segments.get(0).getA()), is(200));
        assertThat(getVlanId(segments.get(0).getZ()), is(200));
    }

    /** B cannot swap and the destination's VLAN is fixed, so the source STP chosen is the one with that VLAN. */
    @Test
    public void picksTheSourceVlanThatFitsTheDestination() throws Exception {
        List<GraphEdge> path = route(vlanLoop, "domain-a:a-edge?vlan=1000-1099", "domain-b:b-edge?vlan=1050", none());
        assertThat(getVlanId(first(path)), is(1050));
        assertThat(getVlanId(last(path)), is(1050));
    }

    /** With a range at each end the VLAN is the same at both, as B cannot change it. */
    @Test
    public void picksOneVlanAtBothEndsOfTwoRanges() throws Exception {
        List<GraphEdge> path = route(vlanLoop, "domain-a:a-edge?vlan=1000-1099", "domain-b:b-edge?vlan=1020-1030",
                none());
        int vlan = getVlanId(first(path));
        assertTrue("VLAN " + vlan + " is outside the destination's range", vlan >= 1020 && vlan <= 1030);
        assertThat(getVlanId(last(path)), is(vlan));
    }

    private static void assertCrossesTheChain(String source, String destination, List<String> ero) throws Exception {
        List<PathSegment> path = findPath(wide, new DijkstraPCE(), source, destination, ero);
        assertThat(path.stream().map(PathSegment::getNetworkId).collect(Collectors.toList()),
                is(Arrays.asList(network("domain-a"), network("domain-b"), network("domain-c"))));
    }

    /** The edges the router chose, before they are consolidated into segments. */
    private static List<GraphEdge> route(NsiTopology topology, String source, String destination, List<String> ero)
            throws Exception {
        PCEData pceData = new PolicyPCE().apply(request(topology, source, destination, ero));
        return new LoopAvoidingRouter(new Request(pceData)).route();
    }

    private static StpType first(List<GraphEdge> path) {
        return ((StpEdge) path.get(0)).getStp();
    }

    private static StpType last(List<GraphEdge> path) {
        return ((StpEdge) path.get(path.size() - 1)).getStp();
    }
}
