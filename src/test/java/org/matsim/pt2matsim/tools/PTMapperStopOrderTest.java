package org.matsim.pt2matsim.tools;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.*;
import org.matsim.api.core.v01.network.*;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.pt.transitSchedule.api.*;
import static org.junit.jupiter.api.Assertions.*;

class PTMapperStopOrderTest {
    @Test void closerReferencesCannotReverseTwoConsecutiveStops() {
        Fixture f = fixture(0, 4, new int[]{0,1,2,4}, new double[][]{{-15,0},{10,8},{8,0},{28,10}});
        assertTrue(ordered(f.route));
        // Both proposed moves would collapse physically distinct stops onto one traversal.
        assertEquals(0, PTMapperTools.pullChildStopFacilitiesTogether(f.schedule, f.network));
        assertEquals(List.of(0, 1, 2, 4), ScheduleTools.stopLinkPositions(f.route, ScheduleTools.getTransitRouteLinkIds(f.route)));
        // Also stays valid through the mapper's fixed-point passes.
        for (int i=0;i<10;i++) {
            int changed=PTMapperTools.pullChildStopFacilitiesTogether(f.schedule,f.network);
            assertTrue(ordered(f.route));
            if(changed==0) return;
        }
        fail("Pulling should converge");
    }

    @Test void closerLinkMustNotAbsorbThePreviousOrNextStop() {
        for (double[][] coords : List.of(
                new double[][]{{-15,0},{10,2},{10,9},{28,10}},
                new double[][]{{-15,0},{2,0},{9,0},{28,10}})) {
            Fixture f = fixture(0, 4, new int[]{0,1,2,4}, coords);
            assertEquals(0, PTMapperTools.pullChildStopFacilitiesTogether(f.schedule, f.network));
            assertEquals(List.of(0, 1, 2, 4),
                    ScheduleTools.stopLinkPositions(f.route, ScheduleTools.getTransitRouteLinkIds(f.route)));
        }
    }

    @Test void projectedStopsUseTheDownstreamServicePoint() {
        // L2 runs through the stop, but ends 9 m beyond it. L1 ends only 1 m away.
        for (int start : List.of(1,2)) {
            Fixture f = fixture(0,4,new int[]{0,start,4},new double[][]{{-15,0},{10,1},{28,10}});
            assertEquals(start-1, PTMapperTools.pullChildStopFacilitiesTogether(f.schedule, f.network, Set.of("bus")));
            assertEquals("L1", f.route.getStops().get(1).getStopFacility().getLinkId().toString());
            assertEquals(0, PTMapperTools.pullChildStopFacilitiesTogether(f.schedule, f.network, Set.of("bus")));
        }
    }

    @Test void projectedStopOnALoopCanMoveWithoutChangingRepeatedCalls() {
        Fixture f = fixture(0,4,new int[]{0,2,4},new double[][]{{-15,0},{10,1},{28,10}});
        TransitStopFacility first = f.route.getStops().getFirst().getStopFacility();
        TransitStopFacility last = f.route.getStops().getLast().getStopFacility();
        var id = ScheduleTools.createChildStopFacilityId(ScheduleTools.createParentStopFacilityId(first), last.getLinkId());
        var returning = f.schedule.getFactory().createTransitStopFacility(id, first.getCoord(), false);
        returning.setLinkId(last.getLinkId());
        f.schedule.addStopFacility(returning);
        f.route.getStops().getLast().setStopFacility(returning);
        assertTrue(ScheduleTools.routeHasStopSequenceLoop(f.route));
        assertEquals(1, PTMapperTools.pullChildStopFacilitiesTogether(f.schedule, f.network, Set.of("bus")));
        assertEquals("L1", f.route.getStops().get(1).getStopFacility().getLinkId().toString());
        assertSame(first, f.route.getStops().getFirst().getStopFacility());
        assertSame(returning, f.route.getStops().getLast().getStopFacility());
    }

    @Test void legitimateInteriorImprovementStillWorks() {
        Fixture f = fixture(0,4,new int[]{0,1,4},new double[][]{{-15,0},{10,5},{28,10}});
        assertTrue(PTMapperTools.pullChildStopFacilitiesTogether(f.schedule,f.network)>0);
        assertEquals("L2",f.route.getStops().get(1).getStopFacility().getLinkId().toString());
        assertTrue(ordered(f.route));
    }

    @Test void endpointImprovementsExtendThePathAndKeepOrder() {
        Fixture f = fixture(1,3,new int[]{1,2,3},new double[][]{{-15,0},{10,5},{28,10}});
        PTMapperTools.pullChildStopFacilitiesTogether(f.schedule,f.network);
        assertEquals("L0",f.route.getRoute().getStartLinkId().toString());
        assertEquals("L4",f.route.getRoute().getEndLinkId().toString());
        assertTrue(ordered(f.route));
    }

    @Test void endpointImprovementsCannotIntroduceProhibitedTurns() {
        Fixture f = fixture(1,3,new int[]{1,2,3},new double[][]{{-15,0},{10,5},{28,10}});
        NetworkUtils.addDisallowedNextLinks(f.network.getLinks().get(Id.createLinkId("L0")), "bus",
                List.of(Id.createLinkId("L1")));
        NetworkUtils.addDisallowedNextLinks(f.network.getLinks().get(Id.createLinkId("L1")), "bus",
                List.of(Id.createLinkId("L2"), Id.createLinkId("L3"), Id.createLinkId("L4")));
        assertEquals(0, PTMapperTools.pullChildStopFacilitiesTogether(f.schedule, f.network));
        assertEquals("L1", f.route.getRoute().getStartLinkId().toString());
        assertEquals("L3", f.route.getRoute().getEndLinkId().toString());
        assertTrue(ordered(f.route));
    }

    @Test void secondExtensionSeesFirstExtensionAndRespectsMode() {
        Fixture f = fixture(1,3,new int[]{1,2,3},new double[][]{{-15,0},{10,5},{28,10}});
        Link approach = f.network.getLinks().get(Id.createLinkId("L0"));
        NetworkUtils.addDisallowedNextLinks(approach, "car", List.of(Id.createLinkId("L1")));
        NetworkUtils.addDisallowedNextLinks(approach, "bus", List.of(Id.createLinkId("L1"),
                Id.createLinkId("L2"), Id.createLinkId("L3"), Id.createLinkId("L4")));
        assertEquals(1, PTMapperTools.pullChildStopFacilitiesTogether(f.schedule, f.network));
        assertEquals("L0", f.route.getRoute().getStartLinkId().toString());
        assertEquals("L3", f.route.getRoute().getEndLinkId().toString());
        assertEquals(0, PTMapperTools.pullChildStopFacilitiesTogether(f.schedule, f.network));
        assertTrue(ordered(f.route));
    }

    private record Fixture(Network network,TransitSchedule schedule,TransitRoute route) {}
    private static Fixture fixture(int first,int last,int[] stopLinks,double[][] stopCoords) {
        Network n=NetworkUtils.createNetwork();
        double[][] xy={{-20,0},{0,0},{10,0},{10,10},{20,10},{30,10}};
        List<Node> nodes=new ArrayList<>();List<Id<Link>> ids=new ArrayList<>();
        for(int i=0;i<xy.length;i++) {
            Node node=n.getFactory().createNode(Id.createNodeId("N"+i),new Coord(xy[i][0],xy[i][1]));n.addNode(node);nodes.add(node);
        }
        for(int i=0;i+1<xy.length;i++) {
            Link l=n.getFactory().createLink(Id.createLinkId("L"+i),nodes.get(i),nodes.get(i+1));
            l.setLength(10);l.setFreespeed(10);l.setCapacity(1000);l.setNumberOfLanes(1);l.setAllowedModes(Set.of("bus"));n.addLink(l);ids.add(l.getId());
        }
        TransitSchedule s=ScheduleTools.createSchedule();var factory=s.getFactory();List<TransitRouteStop> stops=new ArrayList<>();
        for(int i=0;i<stopLinks.length;i++) {
            String parent="stop"+i;Id<TransitStopFacility> id=ScheduleTools.createChildStopFacilityId(Id.create(parent,TransitStopFacility.class),ids.get(stopLinks[i]));
            TransitStopFacility stop=factory.createTransitStopFacility(id,new Coord(stopCoords[i][0],stopCoords[i][1]),false);
            stop.setLinkId(ids.get(stopLinks[i]));stop.setName(parent);s.addStopFacility(stop);stops.add(factory.createTransitRouteStop(stop,i*60,i*60));
        }
        TransitRoute r=factory.createTransitRoute(Id.create("route",TransitRoute.class),RouteUtils.createNetworkRoute(ids.subList(first,last+1)),stops,"bus");
        TransitLine line=factory.createTransitLine(Id.create("line",TransitLine.class));line.addRoute(r);s.addTransitLine(line);return new Fixture(n,s,r);
    }
    private static boolean ordered(TransitRoute route) {
        var path=ScheduleTools.getTransitRouteLinkIds(route);int cursor=0;
        for(var stop:route.getStops()) {
            while(cursor<path.size()&&!path.get(cursor).equals(stop.getStopFacility().getLinkId()))cursor++;
            if(cursor==path.size())return false;
        }
        return true;
    }
}
