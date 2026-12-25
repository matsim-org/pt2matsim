package org.matsim.pt2matsim.tools;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.*;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.pt.transitSchedule.api.*;
import org.matsim.pt.utils.TransitScheduleValidator;
import org.matsim.vehicles.Vehicle;

import static org.junit.jupiter.api.Assertions.*;

class OnDemandRouteRetimerTest {
    private final Network network = NetworkUtils.createNetwork();
    private final TransitSchedule schedule = ScheduleTools.createSchedule();
    private final TransitScheduleFactory factory = schedule.getFactory();
    private final TransitLine line = factory.createTransitLine(Id.create("L", TransitLine.class));

    OnDemandRouteRetimerTest() {
        schedule.addTransitLine(line);
    }

    private Link link(String id, int start, int end, double length, double speed) {
        for (int i : List.of(start, end)) {
            if (!network.getNodes().containsKey(Id.createNodeId(i))) {
                network.addNode(network.getFactory().createNode(Id.createNodeId(i), new Coord(i * 100, 0)));
            }
        }
        Link link = network.getFactory().createLink(Id.createLinkId(id), network.getNodes().get(Id.createNodeId(start)),
                network.getNodes().get(Id.createNodeId(end)));
        link.setLength(length);
        link.setFreespeed(speed);
        link.setAllowedModes(Set.of("bus"));
        network.addLink(link);
        return link;
    }

    private TransitRouteStop call(String name, Link link, double arrival, double departure) {
        var id = Id.create(name, TransitStopFacility.class);
        if (!schedule.getFacilities().containsKey(id)) {
            var stop = factory.createTransitStopFacility(id, link.getCoord(), false);
            stop.setLinkId(link.getId());
            schedule.addStopFacility(stop);
        }
        return factory.createTransitRouteStop(schedule.getFacilities().get(id), arrival, departure);
    }

    private TransitRoute route(String id, List<Link> links, TransitRouteStop... calls) {
        var path = RouteUtils.createNetworkRoute(links.stream().map(Link::getId).toList());
        var route = factory.createTransitRoute(Id.create(id, TransitRoute.class), path, List.of(calls), "bus");
        var departure = factory.createDeparture(Id.create(id + "-D", Departure.class), 3600);
        departure.setVehicleId(Id.create(id + "-V", Vehicle.class));
        route.addDeparture(departure);
        line.addRoute(route);
        return route;
    }

    @Test void retimesOnlyMarkedVariantIncludingDwellAndSharedTraversal() {
        Link a = link("a", 1, 2, 900, 1);
        Link x = link("x", 2, 3, 12, 10);
        Link b = link("b", 3, 4, 23, 10);
        Link c = link("c", 4, 5, 100, 10);
        var path = List.of(a, x, b, c);
        var regular = route("regular", path, call("A", a, 0, 0), call("C", c, 60, 0));
        var mixed = route("mixed", path, call("A", a, 0, 2), call("B", b, 2, 32),
                call("B2", b, 32, 35), call("C", c, 35, 0));
        mixed.setDescription("shape");
        mixed.getAttributes().putAttribute("operator", "test");
        var stop = mixed.getStops().get(1);
        stop.setAllowBoarding(false);
        stop.setAwaitDepartureTime(true);
        stop.setMinimumStopDuration(10);
        OnDemandRouteRetimer.markOnDemand(mixed);
        OnDemandRouteRetimer.retime(schedule, network);

        assertSame(regular, line.getRoutes().get(regular.getId()));
        var updated = line.getRoutes().get(mixed.getId());
        assertSame(mixed.getRoute(), updated.getRoute());
        assertSame(mixed.getDepartures().values().iterator().next(), updated.getDepartures().values().iterator().next());
        assertEquals("test", updated.getAttributes().getAttribute("operator"));
        assertEquals("shape", updated.getDescription());
        var calls = updated.getStops();
        assertEquals(6, calls.get(1).getArrivalOffset().seconds()); // 2 + ceil(1.2 + 2.3)
        assertEquals(36, calls.get(1).getDepartureOffset().seconds());
        assertEquals(36, calls.get(2).getArrivalOffset().seconds());
        assertEquals(49, calls.getLast().getArrivalOffset().seconds());
        assertEquals(0, calls.getLast().getDepartureOffset().seconds());
        assertFalse(calls.get(1).isAllowBoarding());
        assertTrue(calls.get(1).isAwaitDepartureTime());
        assertEquals(10, calls.get(1).getMinimumStopDuration());
        assertTrue(TransitScheduleValidator.validateOffsets(schedule).isValid());
    }

    @Test void traversesLoopAndCanRetimeAfterNetworkRepairWithoutSpeedFeedback() {
        var a = link("a", 1, 2, 10, 10);
        var b = link("b", 2, 3, 100, 10);
        var back = link("back", 3, 2, 20, 10);
        b.setAllowedModes(Set.of("artificial"));
        var route = route("loop", List.of(a, b, back, b), call("A", a, 0, 0),
                call("B", b, 60, 60), call("B", b, 120, 0));
        OnDemandRouteRetimer.markOnDemand(route);
        OnDemandRouteRetimer.retime(schedule, network);
        assertEquals(22, line.getRoutes().get(route.getId()).getStops().getLast().getArrivalOffset().seconds());
        ScheduleTools.setFreeSpeedBasedOnSchedule(network, schedule, Set.of("artificial"));
        assertEquals(10, b.getFreespeed());
        back.setFreespeed(5);
        OnDemandRouteRetimer.retime(schedule, network);
        assertEquals(24, line.getRoutes().get(route.getId()).getStops().getLast().getArrivalOffset().seconds());
    }

    @Test void honorsReturnToTerminalOnOriginLinkEvenWithDistinctStopIds() {
        var out = link("out", 1, 2, 100, 10);
        var back = link("back", 2, 1, 150, 10);
        var route = route("circle", List.of(out, back, out), call("A", out, 0, 0), call("B", out, 0, 0));
        OnDemandRouteRetimer.markOnDemand(route);
        OnDemandRouteRetimer.retime(schedule, network);
        assertEquals(25, line.getRoutes().get(route.getId()).getStops().getLast().getArrivalOffset().seconds());
    }

    @Test void distinctStopsCannotShareOneTraversalEvenWithIdenticalTimes() {
        var a = link("a", 1, 2, 100, 10);
        var b = link("b", 2, 3, 100, 10);
        var c = link("c", 3, 4, 100, 10);
        var second = call("B2", c, 10, 10);
        second.getStopFacility().setLinkId(b.getId());
        var route = route("collapsed", List.of(a, b, c), call("A", a, 0, 0), call("B", b, 10, 10),
                second, call("C", c, 20, 0));
        OnDemandRouteRetimer.markOnDemand(route);
        var ex = assertThrows(IllegalArgumentException.class, () -> OnDemandRouteRetimer.retime(schedule, network));
        assertTrue(ex.getMessage().contains("B2"));
        assertSame(route, line.getRoutes().get(route.getId()));
    }

    @Test void separateVisitsWithDifferentIdsUseTheReturnTraversal() {
        var a = link("a", 1, 2, 100, 10);
        var b = link("b", 2, 3, 100, 10);
        var back = link("back", 3, 2, 150, 10);
        var c = link("c", 3, 4, 100, 10);
        var route = route("return", List.of(a, b, back, b, c), call("A", a, 0, 0),
                call("B", b, 10, 10), call("B2", b, 70, 70), call("C", c, 80, 0));
        OnDemandRouteRetimer.markOnDemand(route);
        OnDemandRouteRetimer.retime(schedule, network);
        assertEquals(35, line.getRoutes().get(route.getId()).getStops().get(2).getArrivalOffset().seconds());
    }

    @Test void rejectsMissingAndImpassableLinksWithRouteContext() {
        var a = link("a", 1, 2, 10, 10);
        var b = link("b", 2, 3, 10, 0);
        var route = route("broken", List.of(a, b), call("A", a, 0, 0), call("B", b, 1, 0));
        OnDemandRouteRetimer.markOnDemand(route);
        var error = assertThrows(IllegalArgumentException.class, () -> OnDemandRouteRetimer.retime(schedule, network));
        assertTrue(error.getMessage().contains("broken"));
        assertSame(route, line.getRoutes().get(route.getId()));
        route.getStops().getLast().getStopFacility().setLinkId(Id.createLinkId("absent"));
        assertThrows(IllegalArgumentException.class, () -> OnDemandRouteRetimer.retime(schedule, network));
    }
}
