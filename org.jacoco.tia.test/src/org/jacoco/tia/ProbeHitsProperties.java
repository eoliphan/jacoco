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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.jacoco.core.data.ExecutionData;

import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.Size;

/**
 * jqwik property checks for {@link ProbeHits}.
 */
class ProbeHitsProperties {

	@Property
	void hit_probe_ids_match_execution_data_and_survive_reset(
			@ForAll final long classId,
			@ForAll @Size(max = 64) final boolean[] probes) {
		final boolean[] copy = probes.clone();
		final ExecutionData data = new ExecutionData(classId,
				"com/example/PropertyTarget", probes);

		final ProbeHits snapshot = ProbeHits.from(data);
		data.reset();

		assertEquals(classId, snapshot.classId());
		assertEquals(copy.length, snapshot.probeCount());
		assertEquals(containsTrue(copy), snapshot.hasHits());

		final List<Integer> hitProbeIds = snapshot.hitProbeIds();
		for (int i = 0; i < hitProbeIds.size(); i++) {
			final int probeId = hitProbeIds.get(i).intValue();
			assertTrue(probeId >= 0 && probeId < copy.length);
			assertTrue(copy[probeId]);
			if (i > 0) {
				assertTrue(hitProbeIds.get(i - 1).intValue() < probeId);
			}
		}

		int expectedHits = 0;
		for (final boolean hit : copy) {
			if (hit) {
				expectedHits++;
			}
		}
		assertEquals(expectedHits, hitProbeIds.size());
	}

	private static boolean containsTrue(final boolean[] probes) {
		for (final boolean hit : probes) {
			if (hit) {
				return true;
			}
		}
		return false;
	}

}
