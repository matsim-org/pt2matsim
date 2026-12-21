package org.matsim.pt2matsim.config;

import java.util.Set;

import org.matsim.api.core.v01.network.Link;
import org.matsim.core.config.ReflectiveConfigGroup;
import org.matsim.core.utils.collections.CollectionUtils;
import org.matsim.pt.transitSchedule.api.TransitRoute;

/**
 * Parameterset that define which network transport modes the router
 * can use for each schedule transport mode. If no networkModes are set, the
 * transit route is mapped artificially<p/>
 * <p>
 * Network transport modes are the ones in {@link Link#getAllowedModes()}, schedule
 * transport modes are from {@link TransitRoute#getTransportMode()}.
 **/
public class TransportModeParameterSet extends ReflectiveConfigGroup{
	
	static public final String GROUP_NAME = "transportModeAssignment";

	private static final String SCHEDULE_MODE = "scheduleMode";
	private static final String NETWORK_MODES = "networkModes";
	private static final String NUMBER_LINK_CANDIDATES = "nLinkThreshold";
	private static final String MAXIMUM_SEARCH_DISTANCE = "maxLinkCandidateDistance";
	private static final String IMPOSE_STRICT_LINK_RULE = "strictLinkRule";

	private String scheduleMode;
	private Set<String> networkModes;
	private int numberOfLinkCandidates = 6;
	private double maximumSearchDistance = 90;
	private boolean imposeStrictLinksRule = false;
	private double artificialLinkFallbackSpeed;

	/** Metres per second for artificial connectors without a usable schedule. Zero disables the fallback. */
	@StringGetter("artificialLinkFallbackSpeed")
	public double getArtificialLinkFallbackSpeed() {
		return artificialLinkFallbackSpeed;
	}

	@StringSetter("artificialLinkFallbackSpeed")
	public void setArtificialLinkFallbackSpeed(double speed) {
		if (!Double.isFinite(speed) || speed < 0) {
			throw new IllegalArgumentException("artificialLinkFallbackSpeed must be finite and non-negative (m/s)");
		}
		artificialLinkFallbackSpeed = speed;
	}

	public TransportModeParameterSet() {
		super(GROUP_NAME);
	}
	
	public TransportModeParameterSet(String scheduleMode) {
		super(GROUP_NAME);
		this.scheduleMode = scheduleMode;
	}

	@StringGetter(SCHEDULE_MODE)
	public String getScheduleMode() {
		return scheduleMode;
	}

	@StringSetter(SCHEDULE_MODE)
	public void setScheduleMode(String scheduleMode) {
		this.scheduleMode = scheduleMode;
	}

	@StringGetter(NETWORK_MODES)
	public String getNetworkModesStr() {
		return CollectionUtils.setToString(networkModes);
	}

	@StringSetter(NETWORK_MODES)
	public void setNetworkModesStr(String networkModesStr) {
		this.networkModes = CollectionUtils.stringToSet(networkModesStr);
	}
	
	public void setNetworkModes(Set<String> networkModes) {
		this.networkModes = Set.copyOf(networkModes);
	}

	public Set<String> getNetworkModes() {
		return this.networkModes;
	}
	
	@StringGetter(NUMBER_LINK_CANDIDATES)
	public int getNumberOfLinkCandidates() {
		return numberOfLinkCandidates;
	}
	
	@StringSetter(NUMBER_LINK_CANDIDATES)
	public void setNumberOfLinkCandidates(int numberOfLinkCandidates) {
		this.numberOfLinkCandidates = numberOfLinkCandidates;
	}
	
	@StringGetter(MAXIMUM_SEARCH_DISTANCE)
	public double getMaximumSearchDistance() {
		return maximumSearchDistance;
	}
	
	@StringSetter(MAXIMUM_SEARCH_DISTANCE)
	public void setMaximumSearchDistance(double maximumSearchDistance) {
		this.maximumSearchDistance = maximumSearchDistance;
	}
	@StringGetter(IMPOSE_STRICT_LINK_RULE)
	public boolean getImposeStrictLinksRule() {
		return imposeStrictLinksRule;
	}
	@StringSetter(IMPOSE_STRICT_LINK_RULE)
	public void setImposeStrictLinksRule(boolean imposeStrictLinksRule) {
		this.imposeStrictLinksRule = imposeStrictLinksRule;
	}

}
