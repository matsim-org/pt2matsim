/* *********************************************************************** *
 * project: org.matsim.*
 * *********************************************************************** *
 *                                                                         *
 * copyright       : (C) 2016 by the members listed in the COPYING,        *
 *                   LICENSE and WARRANTY file.                            *
 * email           : info at matsim dot org                                *
 *                                                                         *
 * *********************************************************************** *
 *                                                                         *
 *   This program is free software; you can redistribute it and/or modify  *
 *   it under the terms of the GNU General Public License as published by  *
 *   the Free Software Foundation; either version 2 of the License, or     *
 *   (at your option) any later version.                                   *
 *   See also COPYING, LICENSE and WARRANTY file                           *
 *                                                                         *
 * *********************************************************************** */

package org.matsim.pt2matsim.tools;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.LogManager;
import org.matsim.pt2matsim.lanes.TurnRestrictedPathFinder;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.pt.transitSchedule.api.*;
import org.matsim.pt2matsim.config.PublicTransitMappingConfigGroup;
import org.matsim.pt2matsim.config.PublicTransitMappingStrings;
import org.matsim.pt2matsim.mapping.linkCandidateCreation.LinkCandidate;
import org.matsim.pt2matsim.mapping.pseudoRouter.ArtificialLinkImpl;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Provides some static tools for PTMapper.
 *
 * @author polettif
 */
public final class PTMapperTools {

	protected static Logger log = LogManager.getLogger(PTMapperTools.class);

	private PTMapperTools() {
	}

	/**
	 * @return the linkIds of the links in path
	 */
	public static List<Id<Link>> getLinkIdsFromPath(LeastCostPathCalculator.Path path) {
		return path.links.stream().map(Link::getId).collect(Collectors.toList());
	}

	/** Two facilities can describe one vehicle visit. Keep both calls, but traverse the link once. */
	public static boolean sameVisit(TransitRoute route, TransitRouteStop a, TransitRouteStop b) {
		TransitStopFacility first = a.getStopFacility();
		TransitStopFacility second = b.getStopFacility();
		return !first.getId().equals(second.getId())
				&& first.getCoord().equals(second.getCoord())
				&& a.getDepartureOffset().isDefined()
				&& a.getDepartureOffset().equals(b.getArrivalOffset())
				// A route with no movement needs separate handling by the schedule producer.
				&& route.getStops().stream().anyMatch(s -> !first.getCoord().equals(s.getStopFacility().getCoord()));
	}

	/**
	 * Assigns links that are present in both sets to the set belonging to the closer coordinate.
	 *
	 * @return true if sets have been modified
	 */
	public static boolean separateLinks(Coord coordA, Set<Link> linkSetA, Coord coordB, Set<Link> linkSetB) {
		Set<Link> removeFromA = new HashSet<>();
		Set<Link> removeFromB = new HashSet<>();

		for(Link linkA : linkSetA) {
			for(Link linkB : linkSetB) {
				if(linkA.getId().equals(linkB.getId())) {

					if(!linkA.getFromNode().equals(linkB.getFromNode())) {
						throw new IllegalArgumentException("10000");
					}

					double distA = CoordUtils.distancePointLinesegment(linkA.getFromNode().getCoord(), linkA.getToNode().getCoord(), coordA);
					double distB = CoordUtils.distancePointLinesegment(linkA.getFromNode().getCoord(), linkA.getToNode().getCoord(), coordB);
					if(distA > distB) {
						removeFromA.add(linkA);
					} else {
						removeFromB.add(linkB);
					}
				}
			}
		}
		removeFromA.forEach(linkSetA::remove);
		removeFromB.forEach(linkSetB::remove);

		return (removeFromA.size() > 0 && removeFromB.size() > 0);
	}


	/**
	 * Checks for each child stop facility if the link before or after is closer to the facility
	 * than its referenced link. If so, the child stop facility is replaced with the one closer
	 * to the facility coordinates. Only replacements preserving stop order along the network route are accepted.
	 * The legacy matching mode skips routes with repeated stops.
	 *
	 * @return the number of child stop facilities pulled
	 */
	public static int pullChildStopFacilitiesTogether(TransitSchedule schedule, Network network) {
		return pullChildStopFacilitiesTogether(schedule, network, Set.of());
	}

	/** For modes split at projected stops, compare the actual service points at link ends. */
	public static int pullChildStopFacilitiesTogether(TransitSchedule schedule, Network network, Set<String> splitModes) {
		int nPulled = 0;
		for(TransitLine line : schedule.getTransitLines().values()) {
			for(TransitRoute transitRoute : line.getRoutes().values()) {
				boolean projected = splitModes.contains(transitRoute.getTransportMode());
				boolean hasStopLoop = ScheduleTools.routeHasStopSequenceLoop(transitRoute);
				if (transitRoute.getRoute() == null || (hasStopLoop && !projected)) continue;

				List<TransitRouteStop> stops = transitRoute.getStops();
				List<Id<Link>> path = ScheduleTools.getTransitRouteLinkIds(transitRoute);
				List<Link> links = NetworkTools.getLinksFromIds(network, path);
				List<Integer> positions = ScheduleTools.stopLinkPositions(transitRoute, path);
				Set<Id<TransitStopFacility>> repeated = new HashSet<>();
				if (hasStopLoop) {
					// A loop at one stop must not disable correction of unrelated stops.
					Set<Id<TransitStopFacility>> seen = new HashSet<>();
					for (TransitRouteStop stop : stops) {
						Id<TransitStopFacility> id = ScheduleTools.createParentStopFacilityId(stop.getStopFacility());
						if (!seen.add(id)) repeated.add(id);
					}
				}

				if (!hasStopLoop) {
					TransitStopFacility first = stops.getFirst().getStopFacility();
					Link start = links.getFirst();
					Set<Link> incoming = NetworkTools.filterLinkSetExactlyByModes(start.getFromNode().getInLinks().values(), start.getAllowedModes());
					double firstDist = CoordUtils.calcEuclideanDistance(first.getCoord(), start.getFromNode().getCoord());
					incoming.removeIf(l -> CoordUtils.calcEuclideanDistance(first.getCoord(), l.getFromNode().getCoord()) > firstDist);
					Id<Link> before = useCloserRefLinkForChildStopFacility(schedule, network, transitRoute, first, incoming, path, projected);
					if (before != null) {
						path.addFirst(before);
						nPulled++;
					}
				}

				// Positions refer to the original link list, even if the first stop extended the path.
				for (int j = 1; j < stops.size() - 1; j++) {
					TransitStopFacility facility = stops.get(j).getStopFacility();
					if (hasStopLoop && repeated.contains(ScheduleTools.createParentStopFacilityId(facility))) continue;
					int i = positions.get(j);
					if (i == 0 || i == links.size() - 1) continue;
					List<Link> candidates = new ArrayList<>(2);
					if (!(links.get(i - 1) instanceof ArtificialLinkImpl)) candidates.add(links.get(i - 1));
					if (!(links.get(i + 1) instanceof ArtificialLinkImpl)) candidates.add(links.get(i + 1));
					if (useCloserRefLinkForChildStopFacility(schedule, network, transitRoute, facility, candidates, path, projected) != null) nPulled++;
				}

				if (!hasStopLoop) {
					Link end = links.getLast();
					Set<Link> outgoing = NetworkTools.filterLinkSetExactlyByModes(end.getToNode().getOutLinks().values(), end.getAllowedModes());
					Id<Link> after = useCloserRefLinkForChildStopFacility(schedule, network, transitRoute, stops.getLast().getStopFacility(), outgoing, path, projected);
					if (after != null) {
						path.addLast(after);
						nPulled++;
					}
					transitRoute.setRoute(RouteUtils.createNetworkRoute(path));
				}
			}
		}
		return nPulled;
	}


	/**
	 * If a link of <tt>comparingLinks</tt> is closer to the stop facility than
	 * its currently referenced link, the closest link is used.
	 *
	 * @return The id of the new closest link or <tt>null</tt> if the existing ref link
	 * was used.
	 */
	private static Id<Link> useCloserRefLinkForChildStopFacility(TransitSchedule schedule, Network network, TransitRoute transitRoute, TransitStopFacility stopFacility, Collection<? extends Link> comparingLinks, List<Id<Link>> routeLinks, boolean projected) {
		Link currentLink = network.getLinks().get(stopFacility.getLinkId());
		double minDist = stopDistance(stopFacility, currentLink, projected);
		Link minLink = null;

		for(Link comparingLink : comparingLinks) {
			double distCompare = stopDistance(stopFacility, comparingLink, projected);
			if (distCompare < minDist && validStopMove(network, transitRoute, routeLinks, stopFacility, comparingLink.getId())) {
				minDist = distCompare;
				minLink = comparingLink;
			}
		}

		if(minLink != null) {
			TransitStopFacility newChildStopFacility;
			Id<TransitStopFacility> parentId = ScheduleTools.createParentStopFacilityId(stopFacility);
			Id<TransitStopFacility> newChildStopFacilityId = ScheduleTools.createChildStopFacilityId(parentId, minLink.getId());
			if(schedule.getFacilities().containsKey(newChildStopFacilityId)) {
				newChildStopFacility = schedule.getFacilities().get(newChildStopFacilityId);
			} else {
				newChildStopFacility = schedule.getFactory().createTransitStopFacility(newChildStopFacilityId, stopFacility.getCoord(), false);
				newChildStopFacility.setName(stopFacility.getName());
				newChildStopFacility.setStopAreaId(stopFacility.getStopAreaId());
				newChildStopFacility.setLinkId(minLink.getId());
				schedule.addStopFacility(newChildStopFacility);
			}
			transitRoute.getStop(stopFacility).setStopFacility(newChildStopFacility);
			return minLink.getId();
		} else {
			return null;
		}
	}

	// A segment can pass right by a stop while ending hundreds of metres beyond it.
	// Splitting places the intended boarding point at the downstream node.
	private static double stopDistance(TransitStopFacility facility, Link link, boolean projected) {
		return projected ? CoordUtils.calcEuclideanDistance(facility.getCoord(), link.getToNode().getCoord())
				: CoordTools.distanceStopFacilityToLink(facility, link);
	}

	/** A closer stop reference must remain reachable in the timetable's stop order. */
	private static boolean validStopMove(Network network, TransitRoute route, List<Id<Link>> routeLinks,
			TransitStopFacility facility, Id<Link> replacement) {
		TransitRouteStop replacedStop = route.getStop(facility);
		List<Id<Link>> proposed = new ArrayList<>(routeLinks);
		// Endpoint moves extend the route; interior moves keep the existing path.
		boolean first = replacedStop == route.getStops().getFirst();
		if (first || replacedStop == route.getStops().getLast()) {
			if (first) proposed.addFirst(replacement);
			else proposed.add(replacement);
			if (!TurnRestrictedPathFinder.allowsExtension(network, proposed, route.getTransportMode(), first)) return false;
		}
		return ScheduleTools.acceptsStopLink(route, proposed, replacedStop, replacement);
	}

	public static void setLogLevels() {
		Configurator.setLevel(LogManager.getLogger(org.matsim.core.router.Dijkstra.class).getName(), Level.ERROR); // suppress no route found warnings
		Configurator.setLevel(LogManager.getLogger(Network.class).getName(), Level.WARN);
		Configurator.setLevel(LogManager.getLogger(org.matsim.core.network.filter.NetworkFilterManager.class).getName(), Level.WARN);
		Configurator.setLevel(LogManager.getLogger(org.matsim.core.router.util.PreProcessDijkstra.class).getName(), Level.WARN);
		Configurator.setLevel(LogManager.getLogger(org.matsim.core.router.util.PreProcessDijkstra.class).getName(), Level.WARN);
		Configurator.setLevel(LogManager.getLogger(org.matsim.core.router.util.PreProcessEuclidean.class).getName(), Level.WARN);
		Configurator.setLevel(LogManager.getLogger(org.matsim.core.router.util.PreProcessLandmarks.class).getName(), Level.WARN);
	}

	/**
	 * Calculates the travel cost (distance or time based on travelCostType)
	 */
	public static double calcMinTravelCost(TransitRouteStop fromTransitRouteStop, TransitRouteStop toTransitRouteStop, PublicTransitMappingConfigGroup.TravelCostType travelCostType) {
		double travelTime = (toTransitRouteStop.getArrivalOffset().seconds() - fromTransitRouteStop.getDepartureOffset().seconds());
		double beelineDistance = CoordUtils.calcEuclideanDistance(fromTransitRouteStop.getStopFacility().getCoord(), toTransitRouteStop.getStopFacility().getCoord());

		if(travelCostType.equals(PublicTransitMappingConfigGroup.TravelCostType.travelTime)) {
			return travelTime;
		} else {
			return beelineDistance;
		}
	}

	public static double calcTravelCost(Link link, PublicTransitMappingConfigGroup.TravelCostType travelCostType) {
		return (travelCostType.equals(PublicTransitMappingConfigGroup.TravelCostType.travelTime) ? link.getLength() / link.getFreespeed() : link.getLength());
	}
	
	/**
	 * "De-spaces" link IDs as pt2matsim may create stop-based links, with spaces
	 * included in their names. This can happen as GTFS allows spaces in stop IDs.
	 * However, this confuses MATSim as routes are usually encoded as
	 * space-separated lists. In order to fix the problem of inconsistent routes,
	 * this functions replaces spaces with a special replacement.
	 */
	public static Id<Link> despaceLinkId(Id<Link> id) {
		return Id.create(id.toString().replace(" ", PublicTransitMappingStrings.SPACE_REPLACEMENT), Link.class);
	}

	public static Id<Link> createArtificialLinkId(LinkCandidate fromLinkCandidate, LinkCandidate toLinkCandidate) {
		if(fromLinkCandidate.isLoopLink()) {
			return despaceLinkId(Id.createLinkId(PublicTransitMappingStrings.PREFIX_ARTIFICIAL + fromLinkCandidate.getStop().getStopFacility().getId() + "_" + toLinkCandidate.getLink().getId()));
		} else if(toLinkCandidate.isLoopLink()) {
			return despaceLinkId(Id.createLinkId(PublicTransitMappingStrings.PREFIX_ARTIFICIAL + fromLinkCandidate.getLink().getId() + "_" + toLinkCandidate.getStop().getStopFacility().getId()));
		} else {
			return despaceLinkId(Id.createLinkId(PublicTransitMappingStrings.PREFIX_ARTIFICIAL + fromLinkCandidate.getLink().getId() + "_" + toLinkCandidate.getLink().getId()));
		}
	}

	public static Id<Link> createArtificialLinkId(TransitStopFacility stopFacility) {
		return despaceLinkId(Id.createLinkId(PublicTransitMappingStrings.PREFIX_ARTIFICIAL + stopFacility.getId()));
	}

	/**
	 * Creates a node and dummy/loop link on the coordinate of the stop facility and
	 * adds both to the network. The stop facility is NOT referenced.
	 *
	 * @return the new link or the existing link if it's already present in the network
	 */
	public static Link createArtificialStopFacilityLink(TransitStopFacility stopFacility, Network network, String prefix, double freespeed, Set<String> transportModes) {
		Id<Link> dummyLinkId = createArtificialLinkId(stopFacility);

		Link dummyLink = network.getLinks().get(dummyLinkId);
		if(dummyLink != null) {
			return dummyLink;
		} else {
			Node dummyNode = NetworkUtils.createNode(Id.createNodeId(prefix + stopFacility.getId()), stopFacility.getCoord());
			network.addNode(dummyNode);
			dummyLink = NetworkUtils.createLink(dummyLinkId, dummyNode, dummyNode, network, 10, freespeed, 9999, 1);
			dummyLink.setAllowedModes(transportModes);
			network.addLink(dummyLink);

			return dummyLink;
		}
	}

	/**
	 * Adds transfers for all child stop facilities
	 */
	public static void addTransfersForChildStopFacilities(TransitSchedule schedule) {
		Map<Id<TransitStopFacility>, Set<TransitStopFacility>> parentChilds = new HashMap<>();

		for(TransitStopFacility transitStopFacility : schedule.getFacilities().values()) {
			Set<TransitStopFacility> childSet = parentChilds.computeIfAbsent(ScheduleTools.createParentStopFacilityId(transitStopFacility), k -> new HashSet<>());
			childSet.add(transitStopFacility);
		}

		MinimalTransferTimes mininmalTransferTimes = schedule.getMinimalTransferTimes();
		for(Set<TransitStopFacility> entry : parentChilds.values()) {
			for(TransitStopFacility from : entry) {
				for(TransitStopFacility to : entry) {
					if(!from.equals(to)) {
						mininmalTransferTimes.set(from.getId(), to.getId(), 0);
					}
				}
			}
		}
	}
}