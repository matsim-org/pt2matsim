package org.matsim.pt2matsim.gtfs;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Id;
import org.matsim.core.utils.geometry.transformations.TransformationFactory;
import org.matsim.pt.transitSchedule.api.MinimalTransferTimes;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * Minimal transfer times from transfers.txt: only rules for a whole stop pair, the longest of several.
 */
class GtfsTransfersTest {

	@TempDir
	Path folder;

	@Test
	void rulesForSingleRoutesOrTripsDoNotApplyToTheWholeStopPair() throws IOException {
		MinimalTransferTimes times = convert(
				"from_stop_id,to_stop_id,transfer_type,min_transfer_time,from_route_id,to_route_id,from_trip_id,to_trip_id",
				"stop1,stop2,2,600,lineA,,,",
				"stop2,stop1,2,600,,,trip1,",
				"stop3,stop4,2,120,,,,");
		Assertions.assertTrue(Double.isNaN(times.get(id("stop1"), id("stop2"))));
		Assertions.assertTrue(Double.isNaN(times.get(id("stop2"), id("stop1"))));
		Assertions.assertEquals(120, times.get(id("stop3"), id("stop4")), 1e-9);
	}

	@Test
	void severalRulesForAStopPairKeepTheLongestTime() throws IOException {
		MinimalTransferTimes times = convert(
				"from_stop_id,to_stop_id,transfer_type,min_transfer_time",
				"stop1,stop2,2,60", "stop1,stop2,2,300", "stop1,stop2,0,",
				"stop2,stop1,0,", "stop2,stop1,2,180");
		Assertions.assertEquals(300, times.get(id("stop1"), id("stop2")), 1e-9);
		Assertions.assertEquals(180, times.get(id("stop2"), id("stop1")), 1e-9);
	}

	@Test
	void linkedTripsAreNoTransfersBetweenStops() throws IOException {
		MinimalTransferTimes times = convert(
				"from_stop_id,to_stop_id,transfer_type,min_transfer_time,from_route_id,to_route_id,from_trip_id,to_trip_id",
				"stop3,stop3,4,,,,trip1,trip2",
				"stop4,stop4,5,,,,trip1,trip2",
				"stop1,stop1,3,,,,,");
		Assertions.assertTrue(Double.isNaN(times.get(id("stop3"), id("stop3"))));
		Assertions.assertTrue(Double.isNaN(times.get(id("stop4"), id("stop4"))));
		Assertions.assertTrue(Double.isNaN(times.get(id("stop1"), id("stop1"))));
	}

	private MinimalTransferTimes convert(String... transfers) throws IOException {
		Path feed = Files.createDirectories(folder.resolve("feed"));
		try (Stream<Path> files = Files.list(Path.of("test", "gtfs-feed-min"))) {
			for (Path file : files.filter(Files::isRegularFile).toList()) {
				Files.copy(file, feed.resolve(file.getFileName()));
			}
		}
		Files.write(feed.resolve("transfers.txt"), List.of(transfers), StandardCharsets.UTF_8);
		GtfsConverter converter = new GtfsConverter(new GtfsFeedImpl(feed.toString() + "/"));
		return converter.convert(GtfsConverter.ALL_SERVICE_IDS, TransformationFactory.CH1903_LV03_Plus)
				.getMinimalTransferTimes();
	}

	private static Id<TransitStopFacility> id(String stop) {
		return Id.create(stop, TransitStopFacility.class);
	}
}
