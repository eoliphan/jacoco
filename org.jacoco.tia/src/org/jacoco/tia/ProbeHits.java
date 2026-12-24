/*******************************************************************************
 * Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Erich Oliphant - initial API and implementation
 *
 *******************************************************************************/
package org.jacoco.tia;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.jacoco.core.data.ExecutionData;

/**
 * Immutable Java 21 snapshot of recorded probe hits for a single class from
 * JaCoCo {@link ExecutionData}.
 *
 * @param classId
 *            class identifier from {@link ExecutionData#getId()}
 * @param className
 *            VM class name from {@link ExecutionData#getName()}
 * @param probeCount
 *            total number of probes in the class probe layout
 * @param hitProbeIds
 *            ordered list of probe IDs that recorded a hit
 */
public record ProbeHits(long classId, String className, int probeCount,
		List<Integer> hitProbeIds) {

	/**
	 * Validates the snapshot fields and copies the hit probe IDs defensively.
	 */
	public ProbeHits {
		Objects.requireNonNull(className, "className must not be null");
		Objects.requireNonNull(hitProbeIds, "hitProbeIds must not be null");
		if (probeCount < 0) {
			throw new IllegalArgumentException(
					"probeCount must not be negative: " + probeCount);
		}
		hitProbeIds = List.copyOf(hitProbeIds);
	}

	/**
	 * Extracts the recorded probe hits from the given {@link ExecutionData}.
	 *
	 * @param executionData
	 *            execution data for a single class
	 * @return immutable probe hits snapshot
	 */
	public static ProbeHits from(final ExecutionData executionData) {
		Objects.requireNonNull(executionData, "executionData must not be null");
		final boolean[] probes = executionData.getProbes();
		final List<Integer> hits = new ArrayList<>();
		for (int probeId = 0; probeId < probes.length; probeId++) {
			if (probes[probeId]) {
				hits.add(Integer.valueOf(probeId));
			}
		}
		return new ProbeHits(executionData.getId(), executionData.getName(),
				probes.length, hits);
	}

	/**
	 * Returns whether any probe recorded a hit.
	 *
	 * @return {@code true} if at least one probe was hit
	 */
	public boolean hasHits() {
		return !hitProbeIds.isEmpty();
	}

}
