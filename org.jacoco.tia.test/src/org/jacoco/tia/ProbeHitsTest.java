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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.jacoco.core.data.ExecutionData;
import org.junit.jupiter.api.Test;

/**
 * JUnit Jupiter unit tests for {@link ProbeHits}.
 */
class ProbeHitsTest {

	@Test
	void extracts_hit_probe_ids_and_stays_stable_after_reset() {
		final boolean[] probes = new boolean[] { false, true, false, true };
		final ExecutionData data = new ExecutionData(0x1234L,
				"com/example/Sample", probes);

		final ProbeHits snapshot = ProbeHits.from(data);
		data.reset();

		assertEquals(0x1234L, snapshot.classId());
		assertEquals("com/example/Sample", snapshot.className());
		assertEquals(4, snapshot.probeCount());
		assertEquals(List.of(1, 3), snapshot.hitProbeIds());
		assertTrue(snapshot.hasHits());
		assertFalse(data.hasHits());
	}

}
