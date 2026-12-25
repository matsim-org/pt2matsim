package org.matsim.pt2matsim.tools;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.pt.transitSchedule.api.*;
import org.matsim.pt2matsim.config.PublicTransitMappingConfigGroup;
import static org.junit.jupiter.api.Assertions.*;

class ArtificialLinkSpeedTest {
    private final Network network = NetworkUtils.createNetwork();
    private final TransitSchedule schedule = ScheduleTools.createSchedule();
    private final TransitScheduleFactory factory = schedule.getFactory();

    private Link link(int i, String mode) {
        for (int j = i; j <= i + 1; j++) {
            if (!network.getNodes().containsKey(Id.createNodeId(j))) {
                network.addNode(network.getFactory().createNode(Id.createNodeId(j), new Coord(j * 100, 0)));
            }
        }
        var link = network.getFactory().createLink(Id.createLinkId(i), network.getNodes().get(Id.createNodeId(i)),
                network.getNodes().get(Id.createNodeId(i + 1)));
        link.setLength(100);
        link.setAllowedModes(Set.of(mode));
        link.setFreespeed(1);
        network.addLink(link);
        return link;
    }

    private TransitRouteStop call(String name, Link link, double arrival, double departure) {
        var facility = factory.createTransitStopFacility(Id.create(name, TransitStopFacility.class), link.getCoord(), false);
        facility.setLinkId(link.getId());
        return factory.createTransitRouteStop(facility, arrival, departure);
    }

    private void route(String id, List<Link> links, TransitRouteStop... calls) {
        var line = factory.createTransitLine(Id.create(id, TransitLine.class));
        var path = RouteUtils.createNetworkRoute(links.stream().map(Link::getId).toList());
        line.addRoute(factory.createTransitRoute(Id.create(id, TransitRoute.class), path, List.of(calls), "bus"));
        schedule.addTransitLine(line);
    }

    @Test void continuesAfterTwoCallsOnOneLinkUsingLastDeparture() {
        var a = link(1, "bus");
        var b = link(2, "bus");
        var c = link(3, "artificial");
        route("L", List.of(a, b, c), call("A", a, 0, 0), call("B", b, 20, 20),
                call("B2", b, 20, 30), call("C", c, 40, 0));
        ScheduleTools.setFreeSpeedBasedOnSchedule(network, schedule, Set.of("artificial"));
        assertEquals(11, c.getFreespeed());
    }

    @Test void fallbackIsOptInAndOnlyForArtificialLinksWithoutAnyValidEstimate() {
        var a = link(1, "bus");
        var b = link(2, "artificial");
        var c = link(3, "artificial");
        var d = link(4, "bus");
        route("L", List.of(a, b, c, d), call("A", a, 0, 0), call("B", b, 0, 0),
                call("C", c, 0, 0), call("D", d, 0, 0));
        route("slow", List.of(a, b), call("A", a, 0, 0), call("B", b, 200, 0));
        var modes = Set.of("artificial", "bus");
        ScheduleTools.setFreeSpeedBasedOnSchedule(network, schedule, modes);
        ScheduleTools.setFreeSpeedBasedOnSchedule(network, schedule, modes, Map.of("rail", 20.0));
        assertEquals(1, c.getFreespeed());
        ScheduleTools.setFreeSpeedBasedOnSchedule(network, schedule, modes, Map.of("bus", 8.33));
        assertEquals(8.33, c.getFreespeed());
        assertEquals(1, b.getFreespeed());
        assertEquals(1, d.getFreespeed());
    }

    @Test void repeatedVisitToSameFacilityStillTraversesTheLoop() {
        var a = link(1, "bus");
        var b = link(2, "artificial");
        var c = link(3, "artificial");
        var back = network.getFactory().createLink(Id.createLinkId("back"), b.getToNode(), b.getFromNode());
        back.setLength(100);
        back.setFreespeed(1);
        back.setAllowedModes(Set.of("artificial"));
        network.addLink(back);
        route("L", List.of(a, b, back, b, c), call("A", a, 0, 0), call("B", b, 20, 20),
                call("B", b, 60, 60), call("C", c, 70, 0));
        ScheduleTools.setFreeSpeedBasedOnSchedule(network, schedule, Set.of("artificial"));
        assertEquals(6, back.getFreespeed());
        assertEquals(11, c.getFreespeed());
    }

    @Test void returnToDifferentTerminalOnOriginLinkUsesTheWholeLoopForSpeed() {
        var a = link(1, "bus");
        var back = network.getFactory().createLink(Id.createLinkId("back"), a.getToNode(), a.getFromNode());
        back.setLength(100);
        back.setFreespeed(1);
        back.setAllowedModes(Set.of("artificial"));
        network.addLink(back);
        route("circle", List.of(a, back, a), call("origin", a, 0, 0), call("terminal", a, 20, 0));
        ScheduleTools.setFreeSpeedBasedOnSchedule(network, schedule, Set.of("artificial"));
        assertEquals(11, back.getFreespeed());
    }

    @Test void mapperConfigRoundTrips(@TempDir Path temp) {
        var config = PublicTransitMappingConfigGroup.createDefaultConfig();
        assertTrue(config.getArtificialLinkFallbackSpeeds().isEmpty());
        var bus = config.getParameterSetForMode("bus");
        assertThrows(IllegalArgumentException.class, () -> bus.setArtificialLinkFallbackSpeed(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> bus.setArtificialLinkFallbackSpeed(-1));
        bus.setArtificialLinkFallbackSpeed(8.33);
        String file = temp.resolve("map.xml").toString();
        config.writeToFile(file);
        assertEquals(Map.of("bus", 8.33), PublicTransitMappingConfigGroup.loadConfig(file).getArtificialLinkFallbackSpeeds());
    }
}
