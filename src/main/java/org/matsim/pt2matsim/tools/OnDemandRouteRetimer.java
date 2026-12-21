package org.matsim.pt2matsim.tools;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.utils.misc.OptionalTime;
import org.matsim.pt.transitSchedule.api.*;

/** Rebuild the offsets of GTFS routes that still contain request calls after conversion. */
public final class OnDemandRouteRetimer {
	private static final Logger log = LogManager.getLogger(OnDemandRouteRetimer.class);
	private static final String HAS_ON_DEMAND_STOPS = "pt2matsim:hasOnDemandStops";
	private static final String RETIMED = "pt2matsim:freeFlowRetimed";

	private OnDemandRouteRetimer() {}

	/** Route attributes survive both the unmapped XML round trip and creation of child stop facilities. */
	public static void markOnDemand(TransitRoute route) {
		route.getAttributes().putAttribute(HAS_ON_DEMAND_STOPS, true);
	}

	public static boolean hasOnDemandStops(TransitRoute route) {
		return Boolean.TRUE.equals(route.getAttributes().getAttribute(HAS_ON_DEMAND_STOPS));
	}

	static boolean wasRetimed(TransitRoute route) {
		return Boolean.TRUE.equals(route.getAttributes().getAttribute(RETIMED));
	}

	public static void retime(TransitSchedule schedule, Network network) {
		int routes = 0;
		int departures = 0;
		Set<Id<Link>> slowConnectors = new HashSet<>();
		for (TransitLine line : schedule.getTransitLines().values()) {
			// Stop offsets are immutable. Replace only the affected routes, retaining the actual departures.
			List<TransitRoute> affected = line.getRoutes().values().stream()
					.filter(OnDemandRouteRetimer::hasOnDemandStops).toList();
			for (TransitRoute route : affected) {
				TransitRoute replacement = rebuild(schedule.getFactory(), network, route, slowConnectors);
				line.removeRoute(route);
				line.addRoute(replacement);
				routes++;
				departures += replacement.getDepartures().size();
			}
		}
		log.info("Rebuilt free-flow stop times for {} routes with request stops ({} departures)", routes, departures);
		if (routes == 0) {
			log.warn("No routes marked for retiming. Check that GTFS conversion retained request stops and used a converter supporting {}.", HAS_ON_DEMAND_STOPS);
		}
		if (!slowConnectors.isEmpty()) {
			log.warn("Artificial connectors at or below 1 m/s used by retimed routes: {} (e.g. {}). Review artificialLinkFallbackSpeed.",
					slowConnectors.size(), slowConnectors.iterator().next());
		}
	}

	private static TransitRoute rebuild(TransitScheduleFactory factory, Network network, TransitRoute route,
			Set<Id<Link>> slowConnectors) {
		List<TransitRouteStop> calls = route.getStops();
		List<Id<Link>> path = ScheduleTools.getTransitRouteLinkIds(route);
		if (path.isEmpty() || calls.size() < 2) {
			throw new IllegalArgumentException("Cannot retime unmapped or incomplete route " + route.getId());
		}
		List<Integer> positions = ScheduleTools.stopLinkPositions(route, path);
		List<TransitRouteStop> updated = new ArrayList<>(calls.size());
		updated.add(calls.getFirst());
		double departure = calls.getFirst().getDepartureOffset().orElse(0);
		for (int i = 1; i < calls.size(); i++) {
			TransitRouteStop call = calls.get(i);
			// Stops are served at link ends. Sum the entire leg before rounding to MATSim seconds.
			double travel = 0;
			for (int j = positions.get(i - 1) + 1; j <= positions.get(i); j++) {
				Id<Link> id = path.get(j);
				Link link = network.getLinks().get(id);
				if (link == null || !(link.getFreespeed() > 0) || !Double.isFinite(link.getFreespeed())
						|| link.getLength() < 0 || !Double.isFinite(link.getLength())) {
					throw new IllegalArgumentException("Cannot compute free-flow time for route " + route.getId() + " on link " + id);
				}
				if (link.getFreespeed() <= 1 && ScheduleTools.isArtificialConnector(link)) slowConnectors.add(id);
				travel += link.getLength() / link.getFreespeed();
			}
			if (!Double.isFinite(travel)) {
				throw new IllegalArgumentException("Non-finite travel time on route " + route.getId() + " to " + call.getStopFacility().getId());
			}
			double arrival = departure + Math.ceil(travel);
			double dwell = call.getArrivalOffset().isDefined() && call.getDepartureOffset().isDefined()
					? Math.max(0, call.getDepartureOffset().seconds() - call.getArrivalOffset().seconds()) : 0;
			departure = arrival + dwell;
			// GTFS conversion uses a zero terminal departure offset. Keep that or an undefined terminal.
			OptionalTime offset = i == calls.size() - 1 && call.getDepartureOffset().orElse(0) == 0
					? call.getDepartureOffset() : OptionalTime.defined(departure);
			TransitRouteStop stop = factory.createTransitRouteStop(call.getStopFacility(), OptionalTime.defined(arrival), offset);
			stop.setAwaitDepartureTime(call.isAwaitDepartureTime());
			stop.setAllowBoarding(call.isAllowBoarding());
			stop.setAllowAlighting(call.isAllowAlighting());
			stop.setMinimumStopDuration(call.getMinimumStopDuration());
			updated.add(stop);
		}

		TransitRoute result = factory.createTransitRoute(route.getId(), route.getRoute(), updated, route.getTransportMode());
		result.setDescription(route.getDescription());
		route.getAttributes().getAsMap().forEach(result.getAttributes()::putAttribute);
		result.getAttributes().putAttribute(RETIMED, true);
		route.getDepartures().values().forEach(result::addDeparture);
		return result;
	}
}
