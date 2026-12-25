package org.matsim.pt2matsim.osm;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.turnRestrictions.DisallowedNextLinksUtils;
import org.matsim.pt2matsim.config.OsmConverterConfigGroup;
import org.matsim.pt2matsim.osm.lib.OsmDataImpl;
import org.matsim.pt2matsim.osm.lib.OsmFileReader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExplicitBusAccessTest {
    @TempDir Path temp;

    private Network convert(boolean preserve) throws Exception {
        // A connected mainland and an isolated local service with a directional exception.
        Path file = temp.resolve("island.osm");
        Files.writeString(file, """
                <osm version="0.6">
                  <node id="1" lon="0" lat="0"/><node id="2" lon="0.001" lat="0"/>
                  <node id="3" lon="0.002" lat="0"/><node id="4" lon="0.003" lat="0"/>
                  <node id="5" lon="0.004" lat="0"/><node id="6" lon="0.005" lat="0"/>
                  <node id="10" lon="0" lat="0.01"/><node id="11" lon="0.001" lat="0.01"/>
                  <node id="12" lon="0.002" lat="0.01"/><node id="13" lon="0.003" lat="0.01"/>
                  <node id="14" lon="0.004" lat="0.01"/>
                  <way id="1"><nd ref="1"/><nd ref="2"/><nd ref="3"/><nd ref="4"/><nd ref="5"/><nd ref="6"/>
                    <tag k="highway" v="residential"/></way>
                  <way id="10"><nd ref="10"/><nd ref="11"/><tag k="highway" v="pedestrian"/>
                    <tag k="motor_vehicle" v="no"/><tag k="psv" v="yes"/><tag k="bus:backward" v="no"/></way>
                  <way id="11"><nd ref="11"/><nd ref="12"/><tag k="highway" v="residential"/>
                    <tag k="vehicle" v="no"/><tag k="bus" v="designated"/></way>
                  <way id="12"><nd ref="12"/><nd ref="13"/><tag k="highway" v="residential"/>
                    <tag k="vehicle" v="no"/><tag k="bus" v="yes"/></way>
                  <way id="13"><nd ref="13"/><nd ref="14"/><tag k="highway" v="residential"/></way>
                  <relation id="50"><member type="way" ref="10" role="from"/>
                    <member type="way" ref="11" role="via"/><member type="way" ref="12" role="to"/>
                    <tag k="type" v="restriction"/><tag k="restriction" v="no_straight_on"/></relation>
                </osm>
                """);
        var data = new OsmDataImpl();
        new OsmFileReader(data).readFile(file.toString());
        var config = new OsmConverterConfigGroup();
        config.addParameterSet(new OsmConverterConfigGroup.OsmWayParams(
                "highway", "residential", 1, 10, 1, 1500, false, Set.of("car", "bus", "taxi")));
        for (String mode : List.of("car", "bus", "taxi")) {
            config.addParameterSet(new OsmConverterConfigGroup.RoutableSubnetworkParams(mode, Set.of(mode)));
        }
        config.setKeepPaths(true);
        config.setRespectVehicleAccess(true);
        config.setOutputCoordinateSystem("EPSG:3857");
        config.parseTurnRestrictions = true;
        assertFalse(config.getPreserveExplicitBusAccess());
        config.addParam("preserveExplicitBusAccess", Boolean.toString(preserve));
        var converter = new OsmMultimodalNetworkConverter(data);
        converter.convert(config);
        return converter.getNetwork();
    }

    private static Link find(Network net, int from, int to) {
        return net.getLinks().values().stream().filter(l ->
                l.getFromNode().getId().toString().equals(Integer.toString(from))
                && l.getToNode().getId().toString().equals(Integer.toString(to))).findFirst().orElse(null);
    }

    @Test
    void keepsOnlyPermittedDirectionsAndCompleteBusRestrictions() throws Exception {
        Network before = convert(false);
        Network after = convert(true);
        assertEquals(Set.of("pt"), find(before, 10, 11).getAllowedModes());
        assertEquals(find(before, 1, 2).getAllowedModes(), find(after, 1, 2).getAllowedModes());
        assertNull(find(after, 11, 10), "bus:backward=no overrides psv=yes");
        assertNull(find(after, 13, 14), "ordinary isolated road must still be cleaned");
        Link from = find(after, 10, 11), via = find(after, 11, 12), to = find(after, 12, 13);
        for (Link link : List.of(from, via, to)) {
            assertEquals(Set.of("bus", "pt"), link.getAllowedModes());
        }
        assertTrue(NetworkUtils.getDisallowedNextLinks(from).getDisallowedLinkSequences("bus")
                .contains(List.of(via.getId(), to.getId())));
        assertTrue(DisallowedNextLinksUtils.isValid(after));
    }
}
