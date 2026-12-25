# PT2MATSim

[![Status Maven Test](https://github.com/matsim-org/pt2matsim/actions/workflows/maven-test.yml/badge.svg)](https://github.com/matsim-org/pt2matsim/actions/workflows/maven-test.yml)

PT2MATSim is a package to convert public transit data from GTFS, HAFAS or OSM to a completely mapped MATSim schedule.

![Mapping example](doc/mapping-example.png)

There are multiple public transit schedule data formats, widely used formats are [GTFS](https://gtfs.org/) and HAFAS. Numerous GTFS feeds are
publicly available (see [mobilitydatabase.org](https://mobilitydatabase.org) or [transit.land](http://www.transit.land)), otherwise 
these files have to be obtained from the public transit agency.[^1] 

[^1]: The Swiss public transit schedule is available in GTFS and HAFAS format via [opentransportdata.swiss](https://opentransportdata.swiss). Note: only HAFAS currently supports chained trips (Durchbindungen).

Public transit data feeds can be converted to unmapped transit schedules using the classes [`Gtfs2Transitschedule`](https://github.com/matsim-org/pt2matsim/wiki/Creating-an-unmapped-MATSim-transit-schedule#from-gtfs)
or [`Hafas2TransitSchedule`](https://github.com/matsim-org/pt2matsim/wiki/Creating-an-unmapped-MATSim-transit-schedule#from-hafas).[^2] 
PT2MATSim also provides tools to create a multimodal network from OSM with [`Osm2MultimodalNetwork`](https://github.com/matsim-org/pt2matsim/wiki/Creating-a-multimodal-network-(Osm2MultimodalNetwork)).

[^2]: It is possible to convert public transit information from OpenStreetMap files (_Osm2TransitSchedule_). 
However, OSM currently does not contain any temporal information, the accuracy of the schedule data varies and is usually not sufficient to be used for simulations.

The HAFAS converter can optionally convert the MATSim network directly from HRDF *Realgraph* files if they are provided in the source directory (`STRECKENPT` and `KANTEN`).

Unmapped transit schedules lack information on the links used by vehicles and only contain the stop sequence
for transit routes. Generating these links (i.e. the path a vehicle takes on a network) is called "mapping", a process
done by the [`PublicTransitMapper`](https://github.com/matsim-org/pt2matsim/wiki/Mapping-a-MATSim-schedule-to-a-MATSim-network-(Public-Transit-Mapper)). 
It [implements an algorithm](https://github.com/matsim-org/pt2matsim/wiki/PTMapper-algorithm-and-config-parameters) 
that uses an abstract graph to calculate the least cost path for a transit route with the constraint 
that the path must contain a so called link candidate for every stop. The result is a mapped transit schedule and a modified network.

Tools to validate and rudimentarily edit the mapped schedule are also part of the package.

### Request stops and artificial links

GTFS conversion keeps all calls by default. Append `--ignore-on-demand-stops` after the positional arguments to
`Gtfs2TransitSchedule`, or call `GtfsConverter.setIgnoreOnDemandStops(true)` before conversion.

```sh
java -cp "$JAR" org.matsim.pt2matsim.run.Gtfs2TransitSchedule \
  gtfs/ dayWithMostServices EPSG:2056 schedule.xml.gz vehicles.xml.gz --ignore-on-demand-stops
```

The option removes a call from its trip when either `pickup_type` or `drop_off_type` is 2 (contact the agency)
or 3 (coordinate with the driver), or the call has a pickup or drop-off booking rule ID. A value of 1 alone
means pickup or drop-off is unavailable. Missing fields leave a call unchanged. The filter applies to the entire
call, including calls with a request in just one direction of passenger exchange. Other trips can still serve the
same stop. Trips left with fewer than two calls are skipped. The converter logs counts and warns when a line
loses all service. It preserves the timing of retained stops, including frequency-based trips.

The mapper can keep consecutive, simultaneous facilities at identical coordinates on one traversal of a shared
road link. It uses the last call's departure to compute the time available for the following segment.
In a `transportModeAssignment` parameter set, `artificialLinkFallbackSpeed` is an optional speed in m/s
(zero by default). For example, `8.33` represents approximately 30 km/h. The mapper only raises speeds of
eligible artificial connectors with no positive travel-time estimate across any route. When several modes
share a connector, the largest configured fallback applies. Real roads and stop loops are excluded from this
fallback. A fallback cannot resolve a timetable that assigns zero time between distant stops.

### Isolated streets with explicit bus access

In the OSM converter, enable both `respectVehicleAccess` and `preserveExplicitBusAccess`
to retain local bus services outside the main connected bus network. The latter defaults to
`false`. The bus subnetwork must include `bus` among its source modes. Only previously
allowed directions with effective `bus` or `psv` access of `yes` or `designated` qualify.
A specific restriction such as `bus:backward=no` still overrides `psv=yes`. The converter
preserves complete bus turn restrictions on the retained streets. Other modes follow
their usual connectivity checks. Bus routers must handle disconnected components.

### Optional free-flow timetable for request stops

To simulate every listed call, run `Gtfs2TransitSchedule` without `--ignore-on-demand-stops`. In
the `PublicTransitMapping` module of the mapper configuration, enable

```xml
<param name="retimeOnDemandRoutes" value="true" />
```

The default is `false`. The Java equivalent is `config.setRetimeOnDemandRoutes(true)`. Regenerate
the unmapped schedule once with this version of the converter. It tags routes that retain at least
one request stop with `pt2matsim:hasOnDemandStops` and keeps regular trips separate when grouping
identical stop sequences. Untagged services keep their published offsets, even on the same line.

After mapping finalizes the path and link speeds, the mapper rebuilds **all** stop times of each
tagged route. It keeps the initial departure, vehicle assignments and scheduled dwell times. It
sums link length divided by free speed from the end of the previous stop link through the end of
the next one and rounds up once per leg to whole seconds. Calls on a shared traversal add no driving
time. The mapper marks the result with `pt2matsim:freeFlowRetimed`. Lane reconciliation with the same
configuration repeats the calculation after any detours.

This models a fixed service visiting every listed stop. It can lengthen trips substantially and
change connections. It does not simulate bookings, guarantee transfers or reschedule vehicles.
Check slow artificial connectors before using the result.

### Package Workflow

[The wiki contains information on how to run the converters and mappers.](https://github.com/matsim-org/pt2matsim/wiki)

![pt2matsim workflow](doc/pt2matsim_workflow.jpg)

### Binaries

Releases are available on [repo.matsim.org](https://repo.matsim.org/service/rest/repository/browse/matsim/org/matsim/pt2matsim/). Run the _-shaded.jar_ for standalone usage.

To include pt2matsim in your own maven project, add this snippet to your pom.xml:

    <repositories>
        <repository>
            <id>pt2matsim</id>
            <url>https://repo.matsim.org/repository/matsim/</url>
        </repository>
    </repositories>

    <dependencies>
        <dependency>
            <groupId>org.matsim</groupId>
            <artifactId>pt2matsim</artifactId>
            <version>26.6</version>
        </dependency>
    </dependencies>

The master branch contains the snapshot version with the latest changes. Clone the git repository to use it.
