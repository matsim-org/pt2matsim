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

package org.matsim.pt2matsim.gtfs.lib;

/**
 * @author polettif
 */
public interface StopTime extends Comparable<StopTime> {

	/** True when boarding or alighting at this call requires a request or booking. */
	default boolean isOnDemand() {
		return false;
	}

	Stop getStop();

	Trip getTrip();

	int getArrivalTime();

	int getDepartureTime();

	Integer getSequencePosition();
}
