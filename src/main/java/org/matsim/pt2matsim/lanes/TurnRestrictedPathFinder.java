package org.matsim.pt2matsim.lanes;

import java.util.*;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.*;
import org.matsim.core.network.NetworkUtils;
import org.matsim.pt2matsim.config.PublicTransitMappingConfigGroup.TravelCostType;
import org.matsim.pt2matsim.config.PublicTransitMappingStrings;
import org.matsim.pt2matsim.tools.PTMapperTools;

/** Bounded Dijkstra with restriction-prefix states, including the destination link. */
public final class TurnRestrictedPathFinder {
    private TurnRestrictedPathFinder() { }

    private record State(Id<Node> node, Set<List<Id<Link>>> pending) { }
    private record Label(State state, double cost, Label previous, Link via) { }

    private static Set<List<Id<Link>>> advance(Network network, Set<List<Id<Link>>> pending, Id<Link> id, String mode) {
        Set<List<Id<Link>>> next = new HashSet<>();
        for (var sequence : pending) if (sequence.getFirst().equals(id)) {
            if (sequence.size() == 1) return null;
            next.add(List.copyOf(sequence.subList(1, sequence.size())));
        }
        Link link = network.getLinks().get(id);
        if (link != null) {
            var restrictions = NetworkUtils.getDisallowedNextLinks(link);
            if (restrictions != null) next.addAll(restrictions.getDisallowedLinkSequences(mode));
        }
        return Set.copyOf(next);
    }

    /** Check only sequences introduced by extending an existing route at one end. */
    public static boolean allowsExtension(Network network, List<Id<Link>> path, String mode, boolean prepend) {
        return firstViolation(network, path, mode, prepend ? 1 : path.size(), prepend ? 0 : path.size() - 1) == null;
    }

    record Violation(int start, int end) { }

    static Violation firstViolation(Network network, List<Id<Link>> path, String mode) {
        return firstViolation(network, path, mode, path.size(), 0);
    }

    static int firstForbiddenEnd(Network network, List<Id<Link>> path, String mode) {
        Violation violation = firstViolation(network, path, mode);
        return violation == null ? -1 : violation.end();
    }

    // Match contiguous sequences directly. Stop boundaries never clear the restriction history.
    private static Violation firstViolation(Network network, List<Id<Link>> path, String mode, int starts, int minEnd) {
        int first = path.size(), start = -1;
        for (int i = 0; i < starts && i < first; i++) {
            Link link = network.getLinks().get(path.get(i));
            if (link == null) throw new IllegalArgumentException("Missing route link " + path.get(i));
            var rules = NetworkUtils.getDisallowedNextLinks(link);
            if (rules == null) continue;
            for (var sequence : rules.getDisallowedLinkSequences(mode)) {
                int end = i + sequence.size();
                if (end < minEnd || end >= first || sequence.isEmpty()) continue;
                if (path.subList(i + 1, end + 1).equals(sequence)) {
                    start = i;
                    first = end;
                }
            }
        }
        return start < 0 ? null : new Violation(start, first);
    }

    private static boolean accepts(Network network, Set<List<Id<Link>>> pending, List<Id<Link>> continuation, String mode) {
        for (Id<Link> id : continuation) {
            pending = advance(network, pending, id, mode);
            if (pending == null) return false;
        }
        return true;
    }

    /** History includes the source stop link. Continuation starts with the target
     * stop link and can extend past it to constrain the next departure. */
    static List<Id<Link>> find(Network network, List<Id<Link>> history, List<Id<Link>> continuation, String mode,
            TravelCostType costType, double maxCost) {
        Link target = network.getLinks().get(continuation.getFirst());
        Set<List<Id<Link>>> pending = Set.of();
        for (Id<Link> id : history) {
            pending = advance(network, pending, id, mode);
            if (pending == null) throw new IllegalArgumentException("Route prefix already violates a restriction");
        }
        Link source = network.getLinks().get(history.getLast());
        if (source == null || target == null) return null;
        State start = new State(source.getToNode().getId(), pending);
        var queue = new PriorityQueue<Label>(Comparator.comparingDouble(Label::cost));
        var costs = new HashMap<State, Double>();
        costs.put(start, 0.0); queue.add(new Label(start, 0, null, null));
        while (!queue.isEmpty()) {
            Label label = queue.poll();
            if (label.cost > costs.getOrDefault(label.state, Double.POSITIVE_INFINITY)) continue;
            if (label.cost > maxCost) return null;
            if (label.state.node.equals(target.getFromNode().getId())
                    && accepts(network, label.state.pending, continuation, mode)) {
                List<Id<Link>> result = new ArrayList<>();
                for (Label at = label; at.via != null; at = at.previous) result.add(at.via.getId());
                Collections.reverse(result); return result;
            }
            for (Link link : network.getNodes().get(label.state.node).getOutLinks().values()) {
                if (!link.getAllowedModes().contains(mode)
                        || link.getAllowedModes().contains(PublicTransitMappingStrings.ARTIFICIAL_LINK_MODE)) continue;
                var nextPending = advance(network, label.state.pending, link.getId(), mode);
                if (nextPending == null) continue;
                double cost = label.cost + PTMapperTools.calcTravelCost(link, costType);
                if (!Double.isFinite(cost) || cost > maxCost) continue;
                State next = new State(link.getToNode().getId(), nextPending);
                if (cost < costs.getOrDefault(next, Double.POSITIVE_INFINITY)) {
                    costs.put(next, cost); queue.add(new Label(next, cost, label, link));
                }
            }
        }
        return null;
    }
}
