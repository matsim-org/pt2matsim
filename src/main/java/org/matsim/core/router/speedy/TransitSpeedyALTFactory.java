package org.matsim.core.router.speedy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;

import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Person;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.LeastCostPathCalculatorFactory;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;
import org.matsim.vehicles.Vehicle;

/**
 * Mapper-local adapter for MATSim 2027.0-2026w25. Package access is needed for
 * SpeedyGraph's state lookup and heap. No MATSim class is replaced.
 * Both unrestricted and restricted networks use the same inclusive cost
 * bound and goal semantics as Eqasim SpeedyALT. Graph topology and minimum
 * link costs must be stable for the lifetime of the mapper.
 */
public final class TransitSpeedyALTFactory implements LeastCostPathCalculatorFactory {
    private final Map<Network, Prepared> prepared = new IdentityHashMap<>();

    @Override
    public LeastCostPathCalculator createPathCalculator(Network network, TravelDisutility cost, TravelTime time) {
        return new Router(prepare(network, cost), cost, time);
    }

    private synchronized Prepared prepare(Network network, TravelDisutility cost) {
        Prepared shared = prepared.get(network);
        if (shared == null || !shared.matches(network, cost)) {
            shared = new Prepared(network, cost);
            prepared.put(network, shared);
        }
        return shared;
    }

    private static final class Prepared {
        final SpeedyGraph graph;
        final TransitLandmarks landmarks;
        final TravelDisutility minimumCosts;
        final int[] nextApproach;

        Prepared(Network network, TravelDisutility cost) {
            graph = SpeedyGraphBuilder.build(network, null);
            minimumCosts = cost;
            landmarks = new TransitLandmarks(graph, cost);
            // Link every colored state to the other approaches at its physical
            // node. Internal indexes can differ from the MATSim node IDs.
            nextApproach = new int[graph.nodeCount];
            Arrays.fill(nextApproach, -1);
            for (int state = 0; state < graph.nodeCount; state++) {
                int original = graph.getNodeIndex(graph.getNode(state));
                if (original == state) continue;
                nextApproach[state] = nextApproach[original];
                nextApproach[original] = state;
            }
        }

        boolean matches(Network network, TravelDisutility cost) {
            if (minimumCosts == cost) return true;
            for (Link link : network.getLinks().values()) {
                if (Double.compare(minimumCosts.getLinkMinimumTravelDisutility(link),
                        cost.getLinkMinimumTravelDisutility(link)) != 0) return false;
            }
            return true;
        }
    }

    /** Each mapping worker has its own queue and labels. */
    private static final class Router implements LeastCostPathCalculator {
        private final Prepared shared;
        private final SpeedyGraph graph;
        private final TravelDisutility cost;
        private final TravelTime time;
        private final SpeedyGraph.LinkIterator edges;
        private final DAryMinHeap queue;
        private final int[] seen, incoming, previous;
        private final double[] costs, times, destinationFrom, destinationTo;
        private int query;

        Router(Prepared shared, TravelDisutility cost, TravelTime time) {
            this.shared = shared;
            graph = shared.graph;
            this.cost = cost;
            this.time = time;
            edges = graph.getOutLinkIterator();
            queue = new DAryMinHeap(graph.nodeCount, 6);
            seen = new int[graph.nodeCount];
            incoming = new int[graph.nodeCount];
            previous = new int[graph.nodeCount];
            costs = new double[graph.nodeCount];
            times = new double[graph.nodeCount];
            destinationFrom = new double[shared.landmarks.count];
            destinationTo = new double[shared.landmarks.count];
        }

        @Override
        public Path calcLeastCostPath(Node from, Node to, double departure, Person person, Vehicle vehicle) {
            return search(graph.getNodeIndex(from), to, null, departure, person, vehicle, Double.POSITIVE_INFINITY);
        }

        @Override
        public Path calcLeastCostPath(Link from, Link to, double departure, Person person, Vehicle vehicle) {
            return calcLeastCostPath(from, to, departure, person, vehicle, Double.POSITIVE_INFINITY);
        }

        @Override
        public Path calcLeastCostPath(Link from, Link to, double departure, Person person, Vehicle vehicle, double maxCost) {
            var restrictions = graph.getTurnRestrictions().orElse(null);
            var replacement = restrictions == null ? null : restrictions.replacedLinks.get(from.getId());
            int start = replacement == null ? graph.getNodeIndex(from.getToNode())
                    : graph.getInternalIndex(replacement.toColoredNode.index());
            return search(start, to.getFromNode(), to, departure, person, vehicle, maxCost);
        }

        private Path search(int start, Node target, Link exit, double departure, Person person, Vehicle vehicle, double maxCost) {
            if (Double.isNaN(maxCost)) throw new IllegalArgumentException("maxCost must be a number");
            if (maxCost < 0) return null;
            if (++query == 0) {
                Arrays.fill(seen, 0);
                query = 1;
            }
            int goal = graph.getNodeIndex(target);
            Arrays.fill(destinationFrom, Double.POSITIVE_INFINITY);
            Arrays.fill(destinationTo, Double.NEGATIVE_INFINITY);
            boolean reachableGoal = false;
            for (int state = goal; state >= 0; state = shared.nextApproach[state]) {
                if (exit != null && !canEnter(state, exit)) continue;
                shared.landmarks.includeGoal(state, destinationFrom, destinationTo);
                reachableGoal = true;
            }
            if (!reachableGoal) return null;
            queue.clear();
            // A one-sided infinite landmark difference proves no finite path to any
            // eligible approach. Infinite queue keys also destroy best-first order.
            double initial = shared.landmarks.estimate(start, destinationFrom, destinationTo);
            if (initial == Double.POSITIVE_INFINITY) return null;
            queue.insert(start, initial);
            costs[start] = 0;
            times[start] = departure;
            previous[start] = -1;
            seen[start] = query;
            while (!queue.isEmpty()) {
                int state = queue.poll();
                if (graph.getNode(state) == graph.getNode(goal) && (exit == null || canEnter(state, exit))) {
                    return path(state, departure);
                }
                edges.reset(state);
                while (edges.next()) {
                    int next = edges.getToNodeIndex();
                    Link link = graph.getLink(edges.getLinkIndex());
                    double value = costs[state] + cost.getLinkTravelDisutility(link, times[state], person, vehicle);
                    // Subtracting long landmark distances can round up. Always
                    // bound the actual disutility and use ALT for queue ordering.
                    if (value > maxCost || (seen[next] == query && value >= costs[next])) continue;
                    double estimate = shared.landmarks.estimate(next, destinationFrom, destinationTo);
                    if (estimate == Double.POSITIVE_INFINITY) continue;
                    if (seen[next] == query) queue.decreaseKey(next, value + estimate);
                    else queue.insert(next, value + estimate);
                    seen[next] = query;
                    previous[next] = state;
                    incoming[next] = edges.getLinkIndex();
                    costs[next] = value;
                    times[next] = times[state] + time.getLinkTravelTime(link, times[state], person, vehicle);
                }
            }
            return null;
        }

        private boolean canEnter(int state, Link destination) {
            if (graph.getTurnRestrictions().isEmpty()) return true;
            edges.reset(state);
            while (edges.next()) {
                if (graph.getLink(edges.getLinkIndex()).getId().equals(destination.getId())) return true;
            }
            return false;
        }

        private Path path(int end, double departure) {
            var nodes = new ArrayList<Node>();
            var links = new ArrayList<Link>();
            for (int state = end; state >= 0; state = previous[state]) {
                nodes.add(graph.getNode(state));
                if (previous[state] >= 0) links.add(graph.getLink(incoming[state]));
            }
            Collections.reverse(nodes);
            Collections.reverse(links);
            return new Path(nodes, links, times[end] - departure, costs[end]);
        }
    }
}
