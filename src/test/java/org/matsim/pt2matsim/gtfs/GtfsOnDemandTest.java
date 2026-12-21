package org.matsim.pt2matsim.gtfs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.utils.TransitScheduleValidator;
import org.matsim.pt2matsim.run.Gtfs2TransitSchedule;
import org.matsim.pt2matsim.tools.ScheduleTools;
import org.matsim.pt2matsim.tools.OnDemandRouteRetimer;
import static org.junit.jupiter.api.Assertions.*;

class GtfsOnDemandTest {
    @TempDir Path feed;

    @BeforeEach void setup() throws Exception {
        Files.writeString(feed.resolve("agency.txt"), "agency_id,agency_name,agency_url,agency_timezone\n"
                + "A,Test,https://example.org,Europe/Zurich\n");
        Files.writeString(feed.resolve("stops.txt"), "stop_id,stop_name,stop_lat,stop_lon\n"
                + "a,First,47,8\nb,Middle,47.1,8\nc,Last,47.2,8\nd,Request,47.3,8\n");
        Files.writeString(feed.resolve("routes.txt"), "route_id,agency_id,route_short_name,route_long_name,route_type\n"
                + "L,A,L,Test line,3\nR,A,R,Request only,3\n");
        Files.writeString(feed.resolve("trips.txt"), "route_id,service_id,trip_id\nL,D,T\nR,D,U\n");
        Files.writeString(feed.resolve("calendar.txt"), "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n"
                + "D,1,1,1,1,1,1,1,20240101,20241231\n");
        Files.writeString(feed.resolve("stop_times.txt"), """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence,pickup_type,drop_off_type,pickup_booking_rule_id,drop_off_booking_rule_id
                T,08:00:00,08:00:00,a,1,2.0,1,,
                T,08:10:00,08:12:00,b,2,0,1,,
                T,,,d,3,,3,,
                T,08:20:00,08:20:00,c,4,1,0,,
                T,08:25:00,08:25:00,d,5,,,,rule
                U,08:00:00,08:00:00,b,1,3.0,,,
                U,08:10:00,08:10:00,c,2,,,rule,
                """);
    }

    private TransitRoute convert(boolean filter) {
        var converter = new GtfsConverter(new GtfsFeedImpl(feed.toString()));
        if (filter) converter.setIgnoreOnDemandStops(true);
        var schedule = converter.convert("20240223", "EPSG:2056");
        assertEquals(filter ? 1 : 2, schedule.getTransitLines().size());
        assertEquals(filter ? 1 : 2, converter.getAdditionalLineInfo().size());
        assertEquals(filter ? 2 : 4, schedule.getFacilities().size());
        if (filter) assertTrue(TransitScheduleValidator.validateOffsets(schedule).isValid());
        return schedule.getTransitLines().values().stream().filter(l -> l.getId().toString().equals("L"))
                .findFirst().orElseThrow().getRoutes().values().iterator().next();
    }

    @Test void filtersIndividualCallsAndPreservesAbsoluteTimes() {
        var kept = convert(false);
        assertEquals(5, kept.getStops().size());
        assertTrue(OnDemandRouteRetimer.hasOnDemandStops(kept));
        var route = convert(true);
        assertFalse(OnDemandRouteRetimer.hasOnDemandStops(route));
        assertEquals(List.of("b", "c"), route.getStops().stream().map(s -> s.getStopFacility().getId().toString()).toList());
        assertEquals(29400, route.getDepartures().values().iterator().next().getDepartureTime());
        assertEquals(120, route.getStops().get(0).getDepartureOffset().seconds());
        assertEquals(600, route.getStops().get(1).getArrivalOffset().seconds());
        assertEquals(0, route.getStops().get(1).getDepartureOffset().seconds());
    }

    @Test void shiftsFrequenciesWithoutLosingDepartures() throws Exception {
        Files.writeString(feed.resolve("frequencies.txt"), "trip_id,start_time,end_time,headway_secs,exact_times\nT,08:00:00,08:30:00,900,1\n");
        assertEquals(List.of(29400.0, 30300.0), convert(true).getDepartures().values().stream()
                .map(d -> d.getDepartureTime()).sorted().toList());
    }

    @Test void missingMetadataLeavesEveryCallInPlace() throws Exception {
        Files.writeString(feed.resolve("stop_times.txt"), """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence
                T,08:00:00,08:00:00,a,1
                T,08:10:00,08:10:00,b,2
                U,08:10:00,08:10:00,c,1
                U,08:20:00,08:20:00,d,2
                """);
        var converter = new GtfsConverter(new GtfsFeedImpl(feed.toString()));
        converter.setIgnoreOnDemandStops(true);
        var schedule = converter.convert("all", "EPSG:2056");
        assertEquals(2, schedule.getTransitLines().size());
        assertEquals(4, schedule.getFacilities().size());
    }

    @Test void keepsIdenticalRegularAndFlexibleTripsSeparateAcrossXmlConversion() throws Exception {
        Files.writeString(feed.resolve("trips.txt"), "route_id,service_id,trip_id\nL,D,T\nL,D,U\nL,D,V\n");
        Files.writeString(feed.resolve("stop_times.txt"), """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence,pickup_type
                T,08:00:00,08:00:00,a,1,0
                T,08:10:00,08:10:00,b,2,0
                U,09:00:00,09:00:00,a,1,2
                U,09:10:00,09:10:00,b,2,0
                V,10:00:00,10:00:00,a,1,2
                V,10:10:00,10:10:00,b,2,0
                """);
        String file = feed.resolve("schedule.xml.gz").toString();
        Gtfs2TransitSchedule.main(new String[]{feed.toString(), "all", "EPSG:2056", file});
        var routes = ScheduleTools.readTransitSchedule(file).getTransitLines().values().iterator().next().getRoutes();
        assertEquals(2, routes.size());
        for (var route : routes.values()) {
            var times = route.getDepartures().values().stream().map(d -> d.getDepartureTime()).sorted().toList();
            assertEquals(OnDemandRouteRetimer.hasOnDemandStops(route) ? List.of(32400.0, 36000.0) : List.of(28800.0), times);
        }
    }

    @Test void optionalFlagAlsoWorksWithoutVehicleOrInfoArguments() {
        String file = feed.resolve("schedule.xml.gz").toString();
        Gtfs2TransitSchedule.main(new String[]{feed.toString(), "all", "EPSG:2056", file, "--ignore-on-demand-stops"});
        assertEquals(1, ScheduleTools.readTransitSchedule(file).getTransitLines().size());
    }
}
