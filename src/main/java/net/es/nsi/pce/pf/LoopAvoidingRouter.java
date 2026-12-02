package net.es.nsi.pce.pf;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.es.nsi.pce.jaxb.path.DirectionalityType;
import net.es.nsi.pce.jaxb.topology.StpType;
import net.es.nsi.pce.path.api.Exceptions;
import net.es.nsi.pce.pf.graph.EdgeTrasnsformer;
import net.es.nsi.pce.pf.graph.GraphEdge;
import net.es.nsi.pce.pf.route.Route;
import net.es.nsi.pce.pf.route.StpTypeBundle;
import net.es.nsi.pce.topology.model.NsiStpFactory;
import net.es.nsi.pce.topology.model.NsiTopology;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Routes all legs of a request together, so the VLAN chosen where one leg ends fits the leg after it.
 *
 * Each ERO STP splits a request into legs. The per-leg router in DijkstraPCE picks the VLAN at an ERO
 * point at random; a domain that cannot swap labels may then only reach the next VLAN by leaving and
 * re-entering it. Here a leg never goes out and back through one port, which gives a segment the uPA
 * refuses, and complete paths are ranked by:
 *
 *   1. fewest re-entries into a network through another port, a last resort for changing a VLAN;
 *   2. fewest hops;
 *   3. fewest VLAN changes between consecutive STPs, so the source VLAN is kept where it can be.
 *
 * Re-entry is only counted within a leg. A path that leaves a network at one ERO STP and comes back
 * at a later one is a hairpin the requester asked for.
 */
final class LoopAvoidingRouter {
    private static final Logger LOG = LoggerFactory.getLogger(LoopAvoidingRouter.class);

    private final NsiTopology topology;
    private final DirectionalityType directionality;
    private final EdgeTrasnsformer weights;
    private final List<Route> routes;

    LoopAvoidingRouter(Request request) {
        this.topology = request.getNsiTopology();
        this.directionality = request.getDirectionality();
        this.weights = new EdgeTrasnsformer(request.getPceData());
        this.routes = request.getRo().getRoutes();
    }

    List<GraphEdge> route() {
        List<Partial> partials = new ArrayList<>();
        partials.add(Partial.EMPTY);
        for (int i = 0; i < routes.size(); i++) {
            Route route = routes.get(i);
            partials = extend(partials, route, i == routes.size() - 1);
            if (partials.isEmpty()) {
                throw Exceptions.noPathFound("No path found using provided criteria sourceStp="
                        + route.getBundleA().getSimpleStp().getId() + ", and destStp="
                        + route.getBundleZ().getSimpleStp().getId());
            }
        }
        Partial best = partials.stream().min(Partial.RANKING).get();
        LOG.info("route: {} hops, {} re-entries, {} VLAN changes",
                best.edges.size(), best.reentries, best.vlanChanges);
        return best.edges;
    }

    /**
     * Extends each partial path with each viable route for the next leg. Only the best partial path
     * per leg end is kept: the next leg depends on where this one ends, not on how it got there.
     */
    private List<Partial> extend(List<Partial> partials, Route route, boolean lastLeg) {
        // One graph for the whole leg, holding the start STPs of every partial path.
        Map<Partial, StpTypeBundle> sources = new LinkedHashMap<>();
        StpTypeBundle allSources = new StpTypeBundle();
        for (Partial partial : partials) {
            StpTypeBundle source = partial.end
                    .map(end -> StpTypeBundle.getPeerBundle(topology, end, directionality).orNull())
                    .orElse(route.getBundleA());
            if (!source.isEmpty()) {
                sources.put(partial, source);
                source.values().forEach(allSources::addStpType);
            }
        }
        if (sources.isEmpty()) {
            return new ArrayList<>();
        }
        LegGraph graph = new LegGraph(allSources, route.getBundleZ(), weights, topology);
        List<StpClass> ends = StpClass.group(graph, route.getBundleZ());

        Map<String, Partial> bestPerEnd = new HashMap<>();
        sources.forEach((partial, source) -> extendOne(graph, partial, StpClass.group(graph, source), ends, lastLeg)
                .forEach(next -> bestPerEnd.merge(next.end.get().getId(), next, Partial::better)));
        return new ArrayList<>(bestPerEnd.values());
    }

    /**
     * The best extension of one partial path to each end. STPs of one service domain are reached by
     * the same legs, so domains are paired rather than STPs, shortest unconstrained path first. Once a
     * pair is routed without re-entry, a pair whose unconstrained path is already longer cannot rank
     * better and is skipped: for that end on earlier legs, where a longer route to another end may
     * still suit the next leg, and for every end on the last leg.
     */
    private List<Partial> extendOne(LegGraph graph, Partial partial, List<StpClass> sources, List<StpClass> ends,
            boolean lastLeg) {
        List<DomainPair> pairs = new ArrayList<>();
        for (StpClass source : sources) {
            for (StpClass end : ends) {
                DomainPair.of(graph, source, end).ifPresent(pairs::add);
            }
        }
        pairs.sort(Comparator.comparingInt(pair -> pair.length));

        Map<String, Partial> bestPerEnd = new HashMap<>();
        Map<String, Integer> cleanPerEnd = new HashMap<>();
        int cleanAnyEnd = Integer.MAX_VALUE;
        for (DomainPair pair : pairs) {
            List<StpType> open = lastLeg ? pair.end.stps : pair.end.stps.stream()
                    .filter(z -> pair.length <= cleanPerEnd.getOrDefault(z.getId(), Integer.MAX_VALUE))
                    .collect(Collectors.toList());
            if (open.isEmpty() || lastLeg && pair.length > cleanAnyEnd) {
                continue;
            }
            Optional<List<GraphEdge>> template = graph.leg(pair.a, pair.z);
            if (!template.isPresent()) {
                continue;
            }
            int legSize = template.get().size();
            for (StpType z : lastLeg ? bestEnds(graph, pair, template.get()) : open) {
                Optional<Partial> next = bestExtension(graph, partial, pair.source, z);
                if (next.isPresent()) {
                    bestPerEnd.merge(z.getId(), next.get(), Partial::better);
                    if (next.get().reentries == partial.reentries) {
                        cleanPerEnd.merge(z.getId(), legSize, Math::min);
                        cleanAnyEnd = Math.min(cleanAnyEnd, legSize);
                    }
                }
            }
        }
        return new ArrayList<>(bestPerEnd.values());
    }

    /**
     * The ends worth extending on the last leg: only one ranks best, and the legs to the ends of a
     * pair differ in whether the end's label matches the STP before it.
     */
    private static List<StpType> bestEnds(LegGraph graph, DomainPair pair, List<GraphEdge> template) {
        List<StpType> stps = graph.stps(template);
        Optional<StpType> matching = stps.size() > 2
                ? pair.end.withLabelOf(stps.get(stps.size() - 2))
                // Within one domain the end must match the start.
                : pair.source.stps.stream().flatMap(a -> pair.end.withLabelOf(a).stream()).findFirst();
        return Stream.concat(Stream.of(pair.z), matching.stream()).collect(Collectors.toList());
    }

    /**
     * The better of two source STPs for the extension to end z: the one whose label matches the STP the
     * leg goes to next, and any other. After the first leg a source is a single STP, the peer of the
     * last end, so no other term of the ranking varies.
     */
    private static Optional<Partial> bestExtension(LegGraph graph, Partial partial, StpClass sources, StpType z) {
        StpType any = sources.other(z);
        if (any == null) {
            return Optional.empty();
        }
        return graph.leg(any, z).flatMap(template ->
                Stream.concat(Stream.of(any), sources.withLabelOf(graph.stps(template).get(1)).stream())
                        .flatMap(a -> graph.leg(a, z).stream())
                        .map(leg -> partial.extend(graph, leg))
                        .min(Partial.RANKING));
    }

    /** The STPs of one service domain. */
    private static final class StpClass {
        final List<StpType> stps = new ArrayList<>();
        private Map<List<String>, StpType> byLabel;

        static List<StpClass> group(LegGraph graph, StpTypeBundle bundle) {
            Map<String, StpClass> classes = new LinkedHashMap<>();
            for (StpType stp : bundle.values()) {
                classes.computeIfAbsent(graph.domainId(stp), domain -> new StpClass()).stps.add(stp);
            }
            return new ArrayList<>(classes.values());
        }

        /** An STP other than the given one, or null. */
        StpType other(StpType stp) {
            return stps.stream().filter(candidate -> !candidate.getId().equals(stp.getId())).findFirst().orElse(null);
        }

        /** An STP with the label of the given one. */
        Optional<StpType> withLabelOf(StpType stp) {
            if (byLabel == null) {
                byLabel = new HashMap<>();
                stps.forEach(member -> byLabel.putIfAbsent(NsiStpFactory.labelKey(member.getLabel()), member));
            }
            return Optional.ofNullable(byLabel.get(NsiStpFactory.labelKey(stp.getLabel())));
        }
    }

    /** A source and an end service domain, each represented by one of its STPs, and the length between them. */
    private static final class DomainPair {
        final StpClass source;
        final StpClass end;
        final StpType a;
        final StpType z;
        final int length;

        private DomainPair(StpClass source, StpClass end, StpType a, StpType z, int length) {
            this.source = source;
            this.end = end;
            this.a = a;
            this.z = z;
            this.length = length;
        }

        static Optional<DomainPair> of(LegGraph graph, StpClass source, StpClass end) {
            StpType a = source.stps.get(0);
            StpType z = end.other(a);
            if (z == null) {
                z = end.stps.get(0);
                a = source.other(z);
                if (a == null) {
                    return Optional.empty();
                }
            }
            int length = graph.shortestLength(a, z);
            return length < 0 ? Optional.empty() : Optional.of(new DomainPair(source, end, a, z, length));
        }
    }

    /** A path through the legs routed so far, with the counts the ranking compares. */
    private static final class Partial {
        static final Partial EMPTY = new Partial(new ArrayList<>(), Optional.empty(), 0, 0);
        // VLAN changes are a sum over neighbouring STPs, which the choice of end STPs in extendOne relies on.
        static final Comparator<Partial> RANKING = Comparator.<Partial>comparingInt(p -> p.reentries)
                .thenComparingInt(p -> p.edges.size())
                .thenComparingInt(p -> p.vlanChanges);

        final List<GraphEdge> edges;
        final Optional<StpType> end;
        final int reentries;
        final int vlanChanges;

        Partial(List<GraphEdge> edges, Optional<StpType> end, int reentries, int vlanChanges) {
            this.edges = edges;
            this.end = end;
            this.reentries = reentries;
            this.vlanChanges = vlanChanges;
        }

        Partial extend(LegGraph graph, List<GraphEdge> leg) {
            List<StpType> stps = graph.stps(leg);
            List<StpType> sequence = new ArrayList<>();
            end.ifPresent(sequence::add);
            sequence.addAll(stps);
            int changes = 0;
            for (int i = 1; i < sequence.size(); i++) {
                changes += NsiStpFactory.labelEquals(sequence.get(i).getLabel(), sequence.get(i - 1).getLabel()) ? 0 : 1;
            }

            List<GraphEdge> joined = new ArrayList<>(edges);
            joined.addAll(leg);
            return new Partial(joined, Optional.of(stps.get(stps.size() - 1)),
                    reentries + LegGraph.reentries(stps).size(), vlanChanges + changes);
        }

        static Partial better(Partial x, Partial y) {
            return RANKING.compare(x, y) <= 0 ? x : y;
        }
    }
}
