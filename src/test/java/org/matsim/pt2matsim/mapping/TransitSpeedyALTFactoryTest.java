package org.matsim.pt2matsim.mapping;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.*;
import org.matsim.api.core.v01.population.Person;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.speedy.TransitSpeedyALTFactory;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.vehicles.Vehicle;

import static org.junit.jupiter.api.Assertions.*;

class TransitSpeedyALTFactoryTest {
    private final Network network = NetworkUtils.createNetwork();
    private final TravelDisutility distance = new TravelDisutility() {
        public double getLinkMinimumTravelDisutility(Link link) { return link.getLength(); }
        public double getLinkTravelDisutility(Link link, double t, Person p, Vehicle v) { return link.getLength(); }
    };

    private Node node(String name, double x, double y) {
        return NetworkUtils.createAndAddNode(network, Id.createNodeId(name), new Coord(x, y));
    }

    private Link link(Node a, Node b, double length) {
        Link link = NetworkUtils.createAndAddLink(network, Id.createLinkId(a.getId() + "-" + b.getId()),
                a, b, length, 10, 1000, 1);
        link.setAllowedModes(Set.of("bus"));
        return link;
    }

    @Test void boundedSearchChecksTheExitForEveryArrivalState() {
        Node l = node("L", 0, 0), a = node("A", -10, 10), b = node("B", 0, 10);
        Node c = node("C", 10, 10), d = node("D", 20, 10);
        link(l, a, 20);
        Link start = link(a, b, 10), approach = link(b, c, 10);
        Link allowed = link(c, d, 10), forbidden = link(c, l, 15);
        Link dl = link(d, l, 100), lc = link(l, c, 50);
        NetworkUtils.addDisallowedNextLinks(approach, "bus", List.of(forbidden.getId()));
        var factory = new TransitSpeedyALTFactory();
        var router = factory.createPathCalculator(network, distance, (edge, t, p, v) -> edge.getLength() / 10);
        assertNull(router.calcLeastCostPath(start, allowed, 0, null, null, 9));
        assertEquals(10, router.calcLeastCostPath(start, allowed, 0, null, null, 10).travelCost);
        assertNull(router.calcLeastCostPath(approach, forbidden, 0, null, null, 0));
        assertTrue(router.calcLeastCostPath(approach, allowed, 0, null, null, 0).links.isEmpty());
        assertNull(router.calcLeastCostPath(start, forbidden, 0, null, null, 169));
        var detour = router.calcLeastCostPath(start, forbidden, 100, null, null, 170);
        assertEquals(List.of(approach, allowed, dl, lc), detour.links);
        assertEquals(170, detour.travelCost);
        assertEquals(17.0, detour.travelTime);
        assertEquals(List.of(b, c, d, l, c), detour.nodes);
        assertEquals(10, router.calcLeastCostPath(b, c, 0, null, null).travelCost);
        assertEquals(170, router.calcLeastCostPath(start, forbidden, 0, null, null).travelCost);
    }

    // Mirror Eqasim's TestDestinationLinkRestrictions on an unrestricted graph.
    @Test void unrestrictedBoundUsesActualCostDespiteLandmarkRoundoff() {
        Node a = node("round-a", 0, 0), b = node("round-b", 1, 0);
        Node c = node("round-c", 2, 0), d = node("round-d", 3, 0);
        Link start = link(a, b, 100_000), via = link(b, c, 0.1), target = link(c, d, 1);
        assertTrue(start.getLength() + via.getLength() - start.getLength() > via.getLength());
        var router = new TransitSpeedyALTFactory().createPathCalculator(network, distance, (l, t, p, v) -> l.getLength());
        assertNull(router.calcLeastCostPath(start, target, 0, null, null, Math.nextDown(0.1)));
        assertEquals(List.of(via), router.calcLeastCostPath(start, target, 0, null, null, 0.1).links);
        assertNull(router.calcLeastCostPath(start, via, 0, null, null, -1));
        assertThrows(IllegalArgumentException.class, () -> router.calcLeastCostPath(start, target, 0, null, null, Double.NaN));
    }

    @Test void disconnectedTargetDoesNotExpandInfinitePriorityStates() {
        Node a = node("island-a", 0, 0), b = node("island-b", 1, 0);
        Node c = node("island-c", 2, 0), d = node("island-d", 3, 0), x = node("island-x", 4, 0);
        Link start = link(a, b, 1), via = link(b, c, 1), target = link(d, x, 1);
        link(c, b, 1);
        var calculator = new TransitSpeedyALTFactory().createPathCalculator(network, distance,
                (l, t, p, v) -> { throw new AssertionError("No edge should be explored"); });
        assertNull(calculator.calcLeastCostPath(start, target, 0, null, null, 100));
        assertTrue(calculator.calcLeastCostPath(start, via, 0, null, null, 0).links.isEmpty());
    }

    @Test void switchingCostModelsCannotReuseIncompatibleLandmarkDistances() {
        Node a = node("a", 0, 0), b = node("b", 1, 0), c = node("c", 2, 0), d = node("d", 3, 0);
        Node x = node("x", 1, 1);
        Link start = link(a, b, 1), direct = link(b, c, 1), target = link(c, d, 1);
        Link first = link(b, x, 10), second = link(x, c, 10);
        var cost = new TravelDisutility() {
            public double getLinkMinimumTravelDisutility(Link l) { return l == direct ? 5 : 1; }
            public double getLinkTravelDisutility(Link l, double t, Person p, Vehicle v) {
                return getLinkMinimumTravelDisutility(l);
            }
        };
        var factory = new TransitSpeedyALTFactory();
        var byDistance = factory.createPathCalculator(network, distance, (l, t, p, v) -> 1);
        var byCost = factory.createPathCalculator(network, cost, (l, t, p, v) -> 1);
        assertEquals(List.of(first, second), byCost.calcLeastCostPath(start, target, 0, null, null).links);
        assertEquals(List.of(direct), byDistance.calcLeastCostPath(start, target, 0, null, null).links);
    }

    @Test void restrictionMayBeginOnStartLinkAndEndOnDestination() {
        Node a = node("a", 0, 0), b = node("b", 1, 0), c = node("c", 2, 0), d = node("d", 3, 0);
        Link start = link(a, b, 1), via = link(b, c, 1), target = link(c, d, 1);
        NetworkUtils.addDisallowedNextLinks(start, "bus", List.of(via.getId(), target.getId()));
        var router = new TransitSpeedyALTFactory().createPathCalculator(network, distance, (edge, t, p, v) -> 1);
        assertNull(router.calcLeastCostPath(start, target, 0, null, null));
        assertEquals(1, router.calcLeastCostPath(b, c, 0, null, null).travelCost);
        assertTrue(router.calcLeastCostPath(via, target, 0, null, null, 0).links.isEmpty());
    }
}
