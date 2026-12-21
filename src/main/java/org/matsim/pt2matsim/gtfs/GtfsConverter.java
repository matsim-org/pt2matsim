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

package org.matsim.pt2matsim.gtfs;

import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;
import org.matsim.api.core.v01.Id;
import org.matsim.core.utils.collections.Tuple;
import org.matsim.core.utils.misc.Time;
import org.matsim.pt.transitSchedule.api.*;
import org.matsim.pt2matsim.config.PublicTransitMappingStrings;
import org.matsim.pt2matsim.gtfs.lib.*;
import org.matsim.pt2matsim.tools.GtfsTools;
import org.matsim.pt2matsim.tools.ScheduleTools;
import org.matsim.pt2matsim.tools.VehicleTypeDefaults;
import org.matsim.pt2matsim.tools.debug.ScheduleCleaner;
import org.matsim.pt2matsim.tools.lib.RouteShape;
import org.matsim.vehicles.*;

import com.google.common.base.Verify;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Converts a GTFS feed to a MATSim transit schedule
 *
 * @author polettif
 */
public class GtfsConverter {

	protected final boolean AWAIT_DEPARTURE_TIME_DEFAULT = true;
	protected final boolean BLOCKS_DEFAULT = false;

	public static final String ALL_SERVICE_IDS = "all";
	public static final String DAY_WITH_MOST_TRIPS = "dayWithMostTrips";
	public static final String DAY_WITH_MOST_SERVICES = "dayWithMostServices";
	public static final String WEEK_WITH_MOST_TRIPS = "weekWithMostTrips";
	public static final String WEEK_WITH_MOST_SERVICES = "weekWithMostServices";

	public static final List<String> WEEKDAYS = List.of("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday");
	public static final String WEEKDAY_WITH_MOST_SERVICES_PATTERN = "{weekday}WithMostServices";
	public static final String WEEKDAY_WITH_MOST_TRIPS_PATTERN = "{weekday}WithMostServices";

	protected static Logger log = LogManager.getLogger(GtfsConverter.class);
	protected final GtfsFeed feed;
	protected final TransitScheduleFactory scheduleFactory = ScheduleTools.createSchedule().getFactory();

	protected TransitSchedule transitSchedule;
	protected Vehicles vehiclesContainer;
	protected Map<Id<TransitLine>, AdditionalTransitLineInfo> additionalLineInfo = new TreeMap<>();

	protected int noStopTimeTrips;
	protected int stopPairsWithoutOffset;

	private boolean useStandingRoom = false;

	public GtfsConverter(GtfsFeed gtfsFeed) {
		this.feed = gtfsFeed;
	}

	/**
	 * Sets whether standing room capacity from {@link org.matsim.pt2matsim.tools.VehicleTypeDefaults}
	 * should be included in the created vehicle types.
	 * Default is {@code false} for backward compatibility (all standing room set to 0).
	 * Set to {@code true} to use realistic standing room values.
	 */
	public void setUseStandingRoom(boolean useStandingRoom) {
		this.useStandingRoom = useStandingRoom;
	}

	/**
	 * @return the converted schedule (field, see {@link #getSchedule()}}
	 */
	public TransitSchedule convert(String serviceIdsParam, String outputCoordinateSystem) {
		convert(serviceIdsParam, outputCoordinateSystem, ScheduleTools.createSchedule(), VehicleUtils.createVehiclesContainer());
		return getSchedule();
	}


	public TransitSchedule getSchedule() {
		return this.transitSchedule;
	}

	public Vehicles getVehicles() {
		return this.vehiclesContainer;
	}
	
	public Map<Id<TransitLine>, AdditionalTransitLineInfo> getAdditionalLineInfo() {
		return this.additionalLineInfo;
	}

	/**
	 * Converts the loaded gtfs data to the given matsim transit schedule
	 * <ol>
	 * <li>generate transitStopFacilities from gtfsStops</li>
	 * <li>Create a transitLine for each Route</li>
	 * <li>Generate a transitRoute for each trip</li>
	 * <li>Get the stop sequence of the trip</li>
	 * <li>Calculate departures from stopTimes or frequencies</li>
	 * <li>add transitRoute to the transitLine and thus to the schedule</li>
	 * </ol>
	 */
	public void convert(String serviceIdsParam, String transformation, TransitSchedule schedule, Vehicles vehicles) {
		log.info("#####################################");
		log.info("Converting to MATSim transit schedule");

		// transform feed
		this.feed.transform(transformation);

		// get sample date
		Tuple<LocalDate, LocalDate> dateRange = getExtractDateRange(serviceIdsParam);
		if(dateRange != null) log.info("    Extracting schedule from date " + dateRange.getFirst() + " to " + dateRange.getSecond());

		// generate TransitStopFacilities from gtfsStops and add them to the schedule
		createStopFacilities(schedule);

		// create transfers
		createTransfers(schedule);

		// Creating TransitLines from routes and TransitRoutes from trips
		createTransitLines(schedule, dateRange);

		// combine TransitRoutes with identical stop/time sequences, add departures
		combineTransitRoutes(schedule);

		// clean the schedule
		cleanSchedule(schedule);
		
		// add departure info to attributes (needs to be done after cleaning to account for merging of lines/routes)
		addDepartureInfoToAttributes(schedule);

		// create default vehicles
		createVehicles(schedule, vehicles);

		// statistics
		int counterLines = 0;
		int counterRoutes = 0;
		for(TransitLine transitLine : schedule.getTransitLines().values()) {
			counterLines++;
			counterRoutes += transitLine.getRoutes().size();
		}
		log.info("    Created " + counterRoutes + " routes on " + counterLines + " lines.");
		if(dateRange != null) log.info("    Dates " + dateRange.getFirst() + " to " + dateRange.getSecond());
		log.info("... GTFS converted to an unmapped MATSIM Transit Schedule");
		log.info("#########################################################");

		this.transitSchedule = schedule;
		this.vehiclesContainer = vehicles;
	}

	protected void createStopFacilities(TransitSchedule schedule) {
		for(Stop stop : this.feed.getStops().values()) {
			TransitStopFacility stopFacility = createStopFacility(stop);
			if(stopFacility != null) {
				schedule.addStopFacility(stopFacility);
			}
		}
	}

	protected void createTransfers(TransitSchedule schedule) {
		MinimalTransferTimes minimalTransferTimes = schedule.getMinimalTransferTimes();

		for(Transfer transfer : feed.getTransfers()) {
			GtfsDefinitions.TransferType type = transfer.getTransferType();
			// not possible: no transfer; linked trips (in-seat, reboard) belong to trips, not to the stop pair
			if(type.equals(GtfsDefinitions.TransferType.TRANSFER_NOT_POSSIBLE)
					|| type.equals(GtfsDefinitions.TransferType.LINKED_TRIP_TRANSFER_IN_SEAT)
					|| type.equals(GtfsDefinitions.TransferType.LINKED_TRIP_TRANSFER_REBOARD)) {
				continue;
			}
			Id<TransitStopFacility> fromStop = Id.create(transfer.getFromStopId(), TransitStopFacility.class);
			Id<TransitStopFacility> toStop = Id.create(transfer.getToStopId(), TransitStopFacility.class);

			// Note: Timed transfer points (type 1) cannot be represented with minimalTransferTimes only
			double minTransferTime = 0;
			if(type.equals(GtfsDefinitions.TransferType.REQUIRES_MIN_TRANSFER_TIME)) {
				minTransferTime = transfer.getMinTransferTime();
			}
			// several rules for a stop pair keep the longest time, whatever the order of the transfers
			double existing = minimalTransferTimes.get(fromStop, toStop);
			if(Double.isNaN(existing) || minTransferTime > existing) {
				minimalTransferTimes.set(fromStop, toStop, minTransferTime);
			}
		}
	}

	/**
	 * @return null if stop should not be converted
	 */
	protected TransitStopFacility createStopFacility(Stop stop) {
		Id<TransitStopFacility> id = createStopFacilityId(stop);
		TransitStopFacility stopFacility = this.scheduleFactory.createTransitStopFacility(id, stop.getCoord(), BLOCKS_DEFAULT);
		stopFacility.setName(stop.getName());
		if(stop.getParentStationId() != null) {
			stopFacility.setStopAreaId(Id.create(stop.getParentStationId(), TransitStopArea.class));
		}
		if(stop.getPlatformCode() != null) {
			stopFacility.getAttributes().putAttribute(PublicTransitMappingStrings.STOP_FACILITY_ATTRIBUTE_PLATFORM_CODE, stop.getPlatformCode());
		}
		return stopFacility;
	}

	protected void createTransitLines(TransitSchedule schedule, Tuple<LocalDate, LocalDate> dateRange) {
		// info
		log.info("    Creating TransitLines from routes and TransitRoutes from trips...");

		// write dates into departures if we work with more than one day
		boolean writeDepartureDate = dateRange != null && !dateRange.getFirst().equals(dateRange.getSecond());

		for(Route gtfsRoute : this.feed.getRoutes().values()) {
			// create a MATSim TransitLine for each Route
			TransitLine newTransitLine = createTransitLine(gtfsRoute);
			if(newTransitLine != null) {
				schedule.addTransitLine(newTransitLine);

				// create TransitRoute for each trip
				for(Trip trip : gtfsRoute.getTrips().values()) {
					// check if the trip actually runs on the extract date
					Set<LocalDate> serviceDates = GtfsTools.getMatchingServiceDates(dateRange, trip.getService());
					if (serviceDates.size() > 0) {
						LocalDate referenceDate = dateRange != null ? dateRange.getFirst() : serviceDates.iterator().next();
						TransitRoute transitRoute = createTransitRoute(trip, schedule.getFacilities(), referenceDate, serviceDates, writeDepartureDate);
						if(transitRoute != null) {
							newTransitLine.addRoute(transitRoute);
						}
					}
				}
			}
		}

		if(noStopTimeTrips > 0) {
			log.warn(noStopTimeTrips + " trips without stop times were not converted");
		}
		if(stopPairsWithoutOffset > 0) {
			log.warn(stopPairsWithoutOffset + " trips contain stops with equal departure times.");
		}
	}

	/**
	 * @return null if route should not be converted
	 */
	protected TransitLine createTransitLine(Route gtfsRoute) {
		Id<TransitLine> id = createTransitLineId(gtfsRoute);
		TransitLine line = this.scheduleFactory.createTransitLine(id);
		line.setName(gtfsRoute.getShortName());
		AdditionalTransitLineInfo info = new AdditionalTransitLineInfo(gtfsRoute);
		additionalLineInfo.put(id, info);
		return line;
	}

	/**
	 * @return null if route should not be converted
	 */
	protected TransitRoute createTransitRoute(Trip trip, Map<Id<TransitStopFacility>, TransitStopFacility> stopFacilities, LocalDate referenceDate, Set<LocalDate> serviceDates, boolean writeDepartureDate) {
		Id<RouteShape> shapeId = trip.getShape() != null ? trip.getShape().getId() : null;

		if(trip.getStopTimes().size() <= 1) {
			noStopTimeTrips++;
			return null;
		}

		// Get the stop sequence (with arrivalOffset and departureOffset) of the trip.
		List<TransitRouteStop> transitRouteStops = new ArrayList<>();

		// create transit route stops
		boolean hasStopPairsWithoutOffset = false;
		int prevStopDepartureTime = -1;
		for(StopTime stopTime : trip.getStopTimes()) {
			TransitRouteStop newTransitRouteStop = createTransitRouteStop(stopTime, trip, stopFacilities);
			transitRouteStops.add(newTransitRouteStop);

			if(stopTime.getDepartureTime() == prevStopDepartureTime) {
				hasStopPairsWithoutOffset = true;
			}
			prevStopDepartureTime = stopTime.getDepartureTime();
		}
		if(hasStopPairsWithoutOffset) stopPairsWithoutOffset++;

		// Calculate departures from frequencies (if available)
		TransitRoute transitRoute;
		if(trip.getFrequencies().size() > 0) {
			transitRoute = this.scheduleFactory.createTransitRoute(createTransitRouteId(trip), null, transitRouteStops, trip.getRoute().getRouteType().name);

			for(Frequency frequency : trip.getFrequencies()) {
				for(int t = frequency.getStartTime(); t < frequency.getEndTime(); t += frequency.getHeadWaySecs()) {
					for (LocalDate serviceDate : serviceDates) {
						int serviceDateOffset = getServiceDateOffset(serviceDate, referenceDate);
						Departure newDeparture = this.scheduleFactory.createDeparture(createDepartureId(transitRoute, t, serviceDate, writeDepartureDate), t + serviceDateOffset);
						transitRoute.addDeparture(newDeparture);
					}
				}
			}
		} else {
			// Calculate departures from stopTimes
			int routeStartTime = trip.getStopTimes().first().getDepartureTime();

			transitRoute = this.scheduleFactory.createTransitRoute(createTransitRouteId(trip), null, transitRouteStops, trip.getRoute().getRouteType().name);
			
			for (LocalDate serviceDate : serviceDates) {
				int serviceDateOffset = getServiceDateOffset(serviceDate, referenceDate);
				Departure newDeparture = this.scheduleFactory.createDeparture(createDepartureId(transitRoute, routeStartTime, serviceDate, writeDepartureDate), routeStartTime + serviceDateOffset);
				transitRoute.addDeparture(newDeparture);
			}
		}
		if(shapeId != null) ScheduleTools.setShapeId(transitRoute, trip.getShape().getId());
		return transitRoute;
	}

	private int getServiceDateOffset(LocalDate serviceDate, LocalDate referenceDate) {
		return (int) referenceDate.datesUntil(serviceDate).count() * 24 * 3600;
	}

	protected TransitRouteStop createTransitRouteStop(StopTime stopTime, Trip trip, Map<Id<TransitStopFacility>, TransitStopFacility> stopFacilities) {
		double arrivalOffset = 0, departureOffset = 0;

		// Departures are anchored to the first stop's departure time, including
		// frequency-based trips. Use the same origin for every route-stop offset.
		int routeStartTime = trip.getStopTimes().first().getDepartureTime();
		int firstSequencePos = trip.getStopTimes().first().getSequencePosition();
		int lastSequencePos = trip.getStopTimes().last().getSequencePosition();

		// add arrivalOffset time if current stopTime is not on the first stop of the route
		if(!stopTime.getSequencePosition().equals(firstSequencePos)) {
			arrivalOffset = stopTime.getArrivalTime() - routeStartTime;
		}

		// Preserve GTFS dwell time at stops where the vehicle departs. Keep the
		// terminal departure offset at zero for downstream simulation compatibility.
		if (!stopTime.getSequencePosition().equals(lastSequencePos)) {
			departureOffset = stopTime.getDepartureTime() - routeStartTime;
		}

		TransitStopFacility stopFacility = stopFacilities.get(createStopFacilityId(stopTime.getStop()));

		TransitRouteStop newTransitRouteStop = this.scheduleFactory.createTransitRouteStop(stopFacility, arrivalOffset, departureOffset);
		newTransitRouteStop.setAwaitDepartureTime(AWAIT_DEPARTURE_TIME_DEFAULT);
		return newTransitRouteStop;
	}

	protected void combineTransitRoutes(TransitSchedule schedule) {
		ScheduleCleaner.combineIdenticalTransitRoutes(schedule);
	}

	protected void cleanSchedule(TransitSchedule schedule) {
		ScheduleCleaner.removeNotUsedStopFacilities(schedule);
		ScheduleCleaner.removeNotUsedMinimalTransferTimes(schedule);
	}
	
	protected void addDepartureInfoToAttributes(TransitSchedule schedule) {
		for (TransitLine transitLine : schedule.getTransitLines().values()) {
			AdditionalTransitLineInfo info = additionalLineInfo.get(transitLine.getId());
			for (TransitRoute transitRoute : transitLine.getRoutes().values()) {
				info.countRoute(transitRoute.getDepartures().size());
			}
		}
	}

	protected Id<TransitLine> createTransitLineId(Route gtfsRoute) {
		String id = gtfsRoute.getId();
		return Id.create(id, TransitLine.class);
	}

	protected Id<TransitRoute> createTransitRouteId(Trip trip) {
		return Id.create(trip.getId(), TransitRoute.class);
	}

	protected Id<TransitStopFacility> createStopFacilityId(Stop stop) {
		return Id.create(stop.getId(), TransitStopFacility.class);
	}

	protected Id<Departure> createDepartureId(TransitRoute route, int time, LocalDate date, boolean writeDate) {
		String str = route.getId().toString() + (writeDate ? "_" + formatDate(date) : "") + "_" + Time.writeTime(time, "HH:mm:ss");
		return Id.create(str, Departure.class);
	}

	private String formatDate(LocalDate date) {
		return String.format("%04d-%02d-%02d", date.getYear(), date.getMonthValue(), date.getDayOfMonth());
	}

	protected void createVehicles(TransitSchedule schedule, Vehicles vehicles) {
		VehiclesFactory vf = vehicles.getFactory();
		Map<VehicleTypeDefaults.Type, VehicleType> vehicleTypes = new HashMap<>();

		long vehId = 0;
		for(TransitLine line : schedule.getTransitLines().values()) {
			Route gtfsRoute = feed.getRoutes().get(line.getId().toString());
			VehicleTypeDefaults.Type resolvedType = resolveVehicleType(gtfsRoute);

			// create vehicle type for each resolved type
			if(!vehicleTypes.containsKey(resolvedType)) {
				VehicleType defaultVehicleType = ScheduleTools.createDefaultVehicleType(resolvedType.name, resolvedType);
				vehicles.addVehicleType(defaultVehicleType);
				vehicleTypes.put(resolvedType, defaultVehicleType);
			}

			VehicleType vehicleType = vehicleTypes.get(resolvedType);
			for(TransitRoute route : line.getRoutes().values()) {
				// create a vehicle for each departure
				for(Departure departure : route.getDepartures().values()) {
					String vehicleId = "veh_" + vehId++ + "_" + route.getTransportMode().replace(" ", "_");
					Vehicle veh = vf.createVehicle(Id.create(vehicleId, Vehicle.class), vehicleType);
					vehicles.addVehicle(veh);
					departure.setVehicleId(veh.getId());
				}
			}
		}

		if(!useStandingRoom) {
			for(VehicleType vehicleType : vehicles.getVehicleTypes().values()) {
				vehicleType.getCapacity().setStandingRoom(0);
			}
		}
	}

	/**
	 * Resolves the {@link VehicleTypeDefaults.Type} for a GTFS route.
	 * Tries to match the alphabetic prefix of {@code route_short_name} against
	 * the {@link VehicleTypeDefaults.Type} enum, guarded by route type compatibility.
	 * Falls back to the base route type (e.g. RAIL, BUS, TRAM).
	 *
	 * <p>Note: The current prefix-matching logic and vehicle type defaults are heavily
	 * based on German/DACH transit naming conventions (e.g. ICE, RE, RB, S-Bahn).
	 * A more generic, country-agnostic approach is desirable - issues and/or PRs to
	 * improve support for other countries' conventions are very welcome.</p>
	 *
	 * <p>Can be overridden to implement custom vehicle type resolution logic.</p>
	 */
	protected VehicleTypeDefaults.Type resolveVehicleType(Route gtfsRoute) {
		String shortName = gtfsRoute.getShortName();
		GtfsDefinitions.RouteType baseType = gtfsRoute.getRouteType();

		if(shortName != null && !shortName.isEmpty()) {
			// Extract alphabetic prefix: "ICE 28" -> "ICE", "S1" -> "S", "RE5" -> "RE"
			String prefix = shortName.replaceAll("[^A-Za-z].*", "").toUpperCase();
			if(!prefix.isEmpty()) {
				try {
					VehicleTypeDefaults.Type candidate = VehicleTypeDefaults.Type.valueOf(prefix);
					if(isCompatible(candidate.transportMode, baseType)) {
						return candidate;
					}
				} catch(IllegalArgumentException ignored) {
					// No matching entry in VehicleTypeDefaults
				}
			}
		}

		// Fall back to base route type
		String defVehType = gtfsRoute.getExtendedRouteType().routeType.name
				.toUpperCase().replace(" ", "_");
		try {
			return VehicleTypeDefaults.Type.valueOf(defVehType);
		} catch(IllegalArgumentException e) {
			return VehicleTypeDefaults.Type.OTHER;
		}
	}

	private static boolean isCompatible(GtfsDefinitions.RouteType vehicleMode,
			GtfsDefinitions.RouteType routeType) {
		if(vehicleMode == routeType) {
			return true;
		}
		// U-Bahn (SUBWAY) often coded as RAIL in German GTFS
		if(vehicleMode == GtfsDefinitions.RouteType.SUBWAY
				&& routeType == GtfsDefinitions.RouteType.RAIL) {
			return true;
		}
		return false;
	}

	/**
	 * @return The date from which services and thus trips should be extracted
	 */
	protected Tuple<LocalDate, LocalDate> getExtractDateRange(String param) {
		for (String weekday : WEEKDAYS) {
			if (param.equals(WEEKDAY_WITH_MOST_SERVICES_PATTERN.replace("{weekday}", weekday))) {
				log.info("    Using service IDs of the " + weekday + " with the most services.");
				LocalDate date = GtfsTools.getDayWithMostServices(feed, DayOfWeek.valueOf(weekday.toUpperCase()));
				return Tuple.of(date, date); 
			}

			if (param.equals(WEEKDAY_WITH_MOST_TRIPS_PATTERN.replace("{weekday}", weekday))) {
				log.info("    Using service IDs of the " + weekday + " with the most trips.");
				LocalDate date = GtfsTools.getDayWithMostTrips(feed, DayOfWeek.valueOf(weekday.toUpperCase()));
				return Tuple.of(date, date);
			}
		}

		switch(param) {
			case ALL_SERVICE_IDS: {
				log.warn("    Using all trips is not recommended");
				log.info("... Using all service IDs");
				return null;
			}

			case DAY_WITH_MOST_SERVICES: {
				log.info("    Using service IDs of the day with the most services (" + DAY_WITH_MOST_SERVICES + ").");
				LocalDate date = GtfsTools.getDayWithMostServices(feed, null);
				return Tuple.of(date, date);
			}

			case DAY_WITH_MOST_TRIPS: {
				log.info("    Using service IDs of the day with the most trips (" + DAY_WITH_MOST_TRIPS + ").");
				LocalDate date = GtfsTools.getDayWithMostTrips(feed, null);
				return Tuple.of(date, date);
			}

			case WEEK_WITH_MOST_SERVICES: {
				log.info("    Using service IDs of the week with the most services (" + WEEK_WITH_MOST_SERVICES + ").");
				return GtfsTools.getWeekWithMostServices(feed);
			}

			case WEEK_WITH_MOST_TRIPS: {
				log.info("    Using service IDs of the week with the most trips (" + WEEK_WITH_MOST_TRIPS + ").");
				return GtfsTools.getWeekWithMostTrips(feed);
			}

			default: {
				LocalDate startDate;
				LocalDate endDate;

				if (!param.contains("-")) {
					startDate = endDate = parseDate(param);
				} else {
					String[] parts = param.split("-");
					Verify.verify(parts.length == 2, "Invalid date range format YYYYMMDD-YYYMMDD: " + param);
					startDate = parseDate(parts[0]);
					endDate = parseDate(parts[1]);
				}

				return Tuple.of(startDate, endDate);
			}
		}
	}

	private LocalDate parseDate(String date) {
		try {
			return LocalDate.of(Integer.parseInt(date.substring(0, 4)), Integer.parseInt(date.substring(4, 6)), Integer.parseInt(date.substring(6, 8)));
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("Invalid date format YYYYMMDD: " + date);
		}
	}
}
