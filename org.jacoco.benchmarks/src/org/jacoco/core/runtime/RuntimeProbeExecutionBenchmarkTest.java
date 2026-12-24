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
package org.jacoco.core.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.runtime.RuntimeProbeExecutionBenchmark.InstrumentationMode;
import org.jacoco.core.runtime.RuntimeProbeExecutionBenchmark.ThreadSeed;
import org.junit.Test;

/**
 * Verification tests for {@link RuntimeProbeExecutionBenchmark}.
 */
public class RuntimeProbeExecutionBenchmarkTest {

	@Test
	public void instrumented_and_uninstrumented_return_same_results_and_record_probe_hits()
			throws Exception {
		final Set<String> keysBefore = snapshotJacocoPropertyKeys();

		final RuntimeProbeExecutionBenchmark uninstrumented = new RuntimeProbeExecutionBenchmark();
		uninstrumented.instrumentation = InstrumentationMode.UNINSTRUMENTED;
		final RuntimeProbeExecutionBenchmark instrumented = new RuntimeProbeExecutionBenchmark();
		instrumented.instrumentation = InstrumentationMode.INSTRUMENTED;

		try {
			uninstrumented.setup();
			instrumented.setup();

			final ThreadSeed seedA1 = new ThreadSeed();
			final ThreadSeed seedB1 = new ThreadSeed();
			assertEquals(uninstrumented.tightCalls(seedA1),
					instrumented.tightCalls(seedB1));
			assertHitsAndReset(instrumented, "tightCalls");

			final ThreadSeed seedA2 = new ThreadSeed();
			final ThreadSeed seedB2 = new ThreadSeed();
			assertEquals(uninstrumented.loop(seedA2),
					instrumented.loop(seedB2));
			assertHitsAndReset(instrumented, "loop");

			final ThreadSeed seedA3 = new ThreadSeed();
			final ThreadSeed seedB3 = new ThreadSeed();
			assertEquals(uninstrumented.multiThreadedProbeWrites(seedA3),
					instrumented.multiThreadedProbeWrites(seedB3));
			assertHitsAndReset(instrumented, "multiThreadedProbeWrites");
		} finally {
			uninstrumented.tearDown();
			instrumented.tearDown();
		}

		assertEquals(keysBefore, snapshotJacocoPropertyKeys());
	}

	private static void assertHitsAndReset(
			final RuntimeProbeExecutionBenchmark benchmark,
			final String scenario) {
		final ExecutionDataStore store = new ExecutionDataStore();
		benchmark.getRuntimeData().collect(store, new SessionInfoStore(),
				false);

		assertFalse("Expected execution data for " + scenario,
				store.getContents().isEmpty());
		int totalProbes = 0;
		int hitProbes = 0;
		for (final ExecutionData data : store.getContents()) {
			final boolean[] probes = data.getProbes();
			totalProbes += probes.length;
			for (final boolean hit : probes) {
				if (hit) {
					hitProbes++;
				}
			}
		}
		benchmark.getRuntimeData().reset();
		assertTrue("Expected > 10 probes in workload, got " + totalProbes,
				totalProbes > 10);
		assertTrue("Expected at least one probe hit for " + scenario,
				hitProbes > 0);
	}

	private static Set<String> snapshotJacocoPropertyKeys() {
		final Set<String> keys = new HashSet<String>();
		for (final Object key : System.getProperties().keySet()) {
			if (key instanceof String && ((String) key).startsWith("jacoco-")) {
				keys.add((String) key);
			}
		}
		return keys;
	}

}
