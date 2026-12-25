package org.matsim.pt2matsim.lanes;

import java.util.*;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.*;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.pt.transitSchedule.api.*;
import org.matsim.pt2matsim.config.*;
import org.matsim.pt2matsim.osm.LaneConversionReport;
import org.matsim.pt2matsim.tools.*;

/** Repairs mapped stop-to-stop legs using full restriction history and retaining every stop. */
public final class MappedTransitRouteRepair {
    private MappedTransitRouteRepair() { }

    public static void repair(Network routingNetwork, Network mappedNetwork, TransitSchedule schedule,
            PublicTransitMappingConfigGroup config, LaneConversionReport report) {
        repairPaths(routingNetwork, mappedNetwork, schedule, config.getTravelCostType(), config.getMaxTravelCostFactor(), report);
        ScheduleTools.assignScheduleModesToLinks(schedule, mappedNetwork);
        ScheduleTools.setFreeSpeedBasedOnSchedule(mappedNetwork, schedule, config.getScheduleFreespeedModes(),
                config.getArtificialLinkFallbackSpeeds());
        if (config.getRetimeOnDemandRoutes()) OnDemandRouteRetimer.retime(schedule, mappedNetwork);
    }

    /** Check the complete route before cleanup, speed estimation or retiming. */
    public static void repairPaths(Network network, TransitSchedule schedule,
            PublicTransitMappingConfigGroup.TravelCostType costType, double maxCostFactor, LaneConversionReport report) {
        repairPaths(network, network, schedule, costType, maxCostFactor, report);
    }

    private static void repairPaths(Network routingNetwork, Network mappedNetwork, TransitSchedule schedule,
            PublicTransitMappingConfigGroup.TravelCostType costType, double maxCostFactor, LaneConversionReport report) {
        for (var line : schedule.getTransitLines().values()) for (var route : line.getRoutes().values()) {
            if (route.getRoute() == null) continue;
            List<Id<Link>> path = ScheduleTools.getTransitRouteLinkIds(route);
            int repairs = 0;
            while (true) {
                var violation = TurnRestrictedPathFinder.firstViolation(routingNetwork, path, route.getTransportMode());
                if (violation == null) break;
                int badEnd = violation.end();
                if (++repairs > 1000) throw new IllegalStateException("Cannot converge on legal route " + route.getId());
                List<Integer> positions = ScheduleTools.stopLinkPositions(route, path);
                int leg = -1;
                for (int i = 0; i + 1 < positions.size(); i++)
                    if (positions.get(i) < badEnd && positions.get(i + 1) >= badEnd) { leg = i; break; }
                if (leg < 0) throw new IllegalStateException("Restriction outside stop legs on route " + route.getId());
                // Changing the departure may be impossible if the stop lies on
                // a restricted via-way. Try its approach too, keeping the fixed
                // continuation through the end of the offending sequence.
                int repairLeg = leg;
                List<Id<Link>> replacement = null;
                for (int candidate = leg; candidate >= 0 && positions.get(candidate + 1) > violation.start(); candidate--) {
                    int start = positions.get(candidate), end = positions.get(candidate + 1);
                    if (start == end) continue;
                    var origin = route.getStops().get(candidate);
                    var destination = route.getStops().get(candidate + 1);
                    double minCost = PTMapperTools.calcMinTravelCost(origin, destination, costType);
                    if (minCost == 0) minCost = CoordUtils.calcEuclideanDistance(
                            origin.getStopFacility().getCoord(), destination.getStopFacility().getCoord()) / 10;
                    replacement = TurnRestrictedPathFinder.find(routingNetwork, path.subList(0, start + 1),
                            path.subList(end, Math.max(end, badEnd) + 1), route.getTransportMode(), costType, maxCostFactor * minCost);
                    if (replacement != null) {
                        repairLeg = candidate;
                        break;
                    }
                }
                int start = positions.get(repairLeg), end = positions.get(repairLeg + 1);
                Link from = routingNetwork.getLinks().get(path.get(start));
                Link to = routingNetwork.getLinks().get(path.get(end));
                String context = "line=" + line.getId() + "; route=" + route.getId() + "; mode=" + route.getTransportMode()
                        + "; stopLeg=" + repairLeg + "; to=" + to.getId()
                        + "; prohibited=" + path.subList(violation.start(), badEnd + 1);
                if (replacement == null) {
                    Link connector = connector(routingNetwork, from, to, route.getTransportMode());
                    replacement = List.of(connector.getId());
                    report.add("restrictionRepairArtificialLegs", "", from.getId(), context + "; no legal path within configured cost bound");
                } else report.add("restrictionRepairReroutedLegs", "", from.getId(), context);
                List<Id<Link>> repaired = new ArrayList<>(path.subList(0, start + 1));
                repaired.addAll(replacement); repaired.addAll(path.subList(end, path.size())); path = repaired;
            }
            if (repairs > 0) {
                ScheduleTools.stopLinkPositions(route, path);
                route.setRoute(RouteUtils.createNetworkRoute(path));
                report.add("restrictionRepairedTransitRoutes", "", "", "line=" + line.getId() + "; route=" + route.getId());
            }
            if (routingNetwork == mappedNetwork) continue;
            // Restore physical links used by detours that the mapper previously cleaned away.
            for (Id<Link> id : path) if (!mappedNetwork.getLinks().containsKey(id)) {
                Link source = routingNetwork.getLinks().get(id);
                for (Node node : List.of(source.getFromNode(), source.getToNode())) if (!mappedNetwork.getNodes().containsKey(node.getId()))
                    mappedNetwork.addNode(mappedNetwork.getFactory().createNode(node.getId(), node.getCoord()));
                Link copy = mappedNetwork.getFactory().createLink(id, mappedNetwork.getNodes().get(source.getFromNode().getId()), mappedNetwork.getNodes().get(source.getToNode().getId()));
                copy.setLength(source.getLength()); copy.setCapacity(source.getCapacity()); copy.setFreespeed(source.getFreespeed());
                copy.setNumberOfLanes(source.getNumberOfLanes()); copy.setAllowedModes(new HashSet<>(source.getAllowedModes()));
                source.getAttributes().getAsMap().forEach(copy.getAttributes()::putAttribute);
                mappedNetwork.addLink(copy);
                report.add("restoredRouteLinks", "", id, "Physical detour or new restriction-repair connector");
            }
        }
    }

    private static Link connector(Network network, Link from, Link to, String mode) {
        Id<Link> id = Id.createLinkId("ptRestrictionRepair:" + from.getId() + ":" + to.getId());
        Link link = network.getLinks().get(id);
        if (link == null) {
            link = network.getFactory().createLink(id, from.getToNode(), to.getFromNode());
            link.setLength(Math.max(1, CoordUtils.calcEuclideanDistance(from.getToNode().getCoord(), to.getFromNode().getCoord())));
            link.setNumberOfLanes(1); link.setCapacity(9999); link.setFreespeed(10);
            link.setAllowedModes(Set.of(PublicTransitMappingStrings.ARTIFICIAL_LINK_MODE, mode));
            network.addLink(link);
        } else {
            Set<String> modes = new HashSet<>(link.getAllowedModes()); modes.add(mode); link.setAllowedModes(modes);
        }
        return link;
    }
}
