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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.runtime.RuntimeData;

import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;

/**
 * jqwik property tests for {@link ExecutionData#hasHits()} and
 * {@link RuntimeData#collectHitsAndReset} across probe array lengths 0 through
 * 4096 (and multi-chunk arrays above 4096).
 */
class RuntimeDataCollectHitsAndResetProperties {

	@Property(tries = 300)
	void all_false_arrays_from_0_to_4096_have_no_hits_and_are_skipped(
			@ForAll @IntRange(min = 0, max = 4096) final int length) {
		final RuntimeData runtimeData = new RuntimeData();
		runtimeData.setSessionId("cold-" + length);
		final ExecutionData live = runtimeData.getExecutionData(
				Long.valueOf(10_000L + length), "com/example/Cold" + length,
				length);
		final boolean[] liveProbes = live.getProbes();

		assertFalse(live.hasHits());

		final ExecutionDataStore consumerStore = new ExecutionDataStore();
		final SessionInfoStore sessions = new SessionInfoStore();
		runtimeData.collectHitsAndReset(consumerStore, sessions);

		assertTrue(consumerStore.getContents().isEmpty());
		assertEquals(1, sessions.getInfos().size());
		assertEquals("cold-" + length, sessions.getInfos().get(0).getId());
		assertSame(liveProbes,
				runtimeData
						.getExecutionData(Long.valueOf(10_000L + length),
								"com/example/Cold" + length, length)
						.getProbes());
	}

	@Property(tries = 300)
	void single_hit_at_any_position_from_length_1_to_4096_is_detected_and_cleared(
			@ForAll @IntRange(min = 1, max = 4096) final int length,
			@ForAll @IntRange(min = 0, max = 4095) final int rawIndex) {
		final int hitIndex = rawIndex % length;
		final RuntimeData runtimeData = new RuntimeData();
		final long classId = 20_000L + length;
		final String className = "com/example/SingleHit" + length;
		final ExecutionData live = runtimeData
				.getExecutionData(Long.valueOf(classId), className, length);
		final boolean[] liveProbes = live.getProbes();

		assertFalse(live.hasHits());
		liveProbes[hitIndex] = true;
		assertTrue(live.hasHits());

		final boolean[] expected = new boolean[length];
		expected[hitIndex] = true;

		final ExecutionDataStore consumerStore = new ExecutionDataStore();
		final SessionInfoStore sessions = new SessionInfoStore();
		runtimeData.collectHitsAndReset(consumerStore, sessions);

		assertEquals(1, consumerStore.getContents().size());
		final ExecutionData snapshot = consumerStore.get(classId);
		assertNotNull(snapshot);
		assertNotSame(liveProbes, snapshot.getProbes());
		assertArrayEquals(expected, snapshot.getProbes());
		assertSame(liveProbes, runtimeData
				.getExecutionData(Long.valueOf(classId), className, length)
				.getProbes());
		assertFalse(live.hasHits());
		assertFalse(liveProbes[hitIndex]);

		// Retained snapshot stays stable after later writes and Resets.
		Arrays.fill(liveProbes, true);
		runtimeData.reset();
		assertArrayEquals(expected, snapshot.getProbes());
	}

	@Property(tries = 300)
	void arbitrary_sparse_and_dense_patterns_from_0_to_4096_match_reference(
			@ForAll @IntRange(min = 0, max = 4096) final int length,
			@ForAll @Size(max = 64) final List<@IntRange(min = 0, max = 4096) Integer> offsets,
			@ForAll final boolean invertPattern) {
		final RuntimeData runtimeData = new RuntimeData();
		final long classId = 30_000L + length;
		final String className = "com/example/Pattern" + length;
		final ExecutionData live = runtimeData
				.getExecutionData(Long.valueOf(classId), className, length);
		final boolean[] liveProbes = live.getProbes();

		if (invertPattern) {
			Arrays.fill(liveProbes, true);
		}
		if (length > 0) {
			for (final Integer offset : offsets) {
				final int idx = offset.intValue() % length;
				liveProbes[idx] = !invertPattern;
			}
		}

		final boolean[] expected = liveProbes.clone();
		final boolean expectedHasHits = referenceHasHits(expected);

		assertEquals(expectedHasHits, live.hasHits());

		final ExecutionDataStore consumerStore = new ExecutionDataStore();
		final SessionInfoStore sessions = new SessionInfoStore();
		runtimeData.collectHitsAndReset(consumerStore, sessions);

		assertEquals(1, sessions.getInfos().size());
		if (expectedHasHits) {
			assertEquals(1, consumerStore.getContents().size());
			final ExecutionData snapshot = consumerStore.get(classId);
			assertNotNull(snapshot);
			assertNotSame(liveProbes, snapshot.getProbes());
			assertArrayEquals(expected, snapshot.getProbes());

			// Mutate live array and reset; snapshot must remain identical.
			if (length > 0) {
				liveProbes[0] = !expected[0];
			}
			runtimeData.reset();
			assertArrayEquals(expected, snapshot.getProbes());
		} else {
			assertTrue(consumerStore.getContents().isEmpty());
			assertNull(consumerStore.get(classId));
		}

		// After collection, live array identity is preserved and all probes are
		// false.
		assertSame(liveProbes, runtimeData
				.getExecutionData(Long.valueOf(classId), className, length)
				.getProbes());
		assertFalse(referenceHasHits(liveProbes));
		assertFalse(live.hasHits());
	}

	@Property(tries = 100)
	void multi_chunk_arrays_above_4096_detect_hits_in_every_chunk(
			@ForAll @IntRange(min = 4097, max = 8250) final int length,
			@ForAll @IntRange(min = 0, max = 8249) final int rawIndex) {
		final int hitIndex = rawIndex % length;
		final RuntimeData runtimeData = new RuntimeData();
		final long classId = 40_000L + length;
		final String className = "com/example/Large" + length;
		final ExecutionData live = runtimeData
				.getExecutionData(Long.valueOf(classId), className, length);
		final boolean[] liveProbes = live.getProbes();

		assertFalse(live.hasHits());
		liveProbes[hitIndex] = true;
		assertTrue(live.hasHits());

		final ExecutionDataStore consumerStore = new ExecutionDataStore();
		runtimeData.collectHitsAndReset(consumerStore, new SessionInfoStore());

		final ExecutionData snapshot = consumerStore.get(classId);
		assertNotNull(snapshot);
		assertTrue(snapshot.getProbes()[hitIndex]);
		assertFalse(liveProbes[hitIndex]);
		assertFalse(live.hasHits());
		assertSame(liveProbes, runtimeData
				.getExecutionData(Long.valueOf(classId), className, length)
				.getProbes());
	}

	@Property(tries = 150)
	void mixed_hot_and_cold_classes_preserve_identities_and_snapshot_stability(
			@ForAll @Size(min = 1, max = 16) final List<@IntRange(min = 0, max = 4096) Integer> lengths,
			@ForAll @Size(min = 1, max = 16) final List<Boolean> hotFlags) {
		final RuntimeData runtimeData = new RuntimeData();
		runtimeData.setSessionId("mixed-session");

		final Map<Long, boolean[]> liveArrays = new HashMap<>();
		final Map<Long, boolean[]> expectedHits = new HashMap<>();

		for (int i = 0; i < lengths.size(); i++) {
			final int len = lengths.get(i).intValue();
			final long classId = 50_000L + i;
			final String name = "com/example/Mixed" + i;
			final boolean[] probes = runtimeData
					.getExecutionData(Long.valueOf(classId), name, len)
					.getProbes();
			liveArrays.put(Long.valueOf(classId), probes);

			final boolean shouldHit = hotFlags.get(i % hotFlags.size())
					.booleanValue() && len > 0;
			if (shouldHit) {
				probes[0] = true;
				probes[len - 1] = true;
				expectedHits.put(Long.valueOf(classId), probes.clone());
			}
		}

		final ExecutionDataStore consumerStore = new ExecutionDataStore();
		final SessionInfoStore sessions = new SessionInfoStore();
		runtimeData.collectHitsAndReset(consumerStore, sessions);

		assertEquals(1, sessions.getInfos().size());
		assertEquals("mixed-session", sessions.getInfos().get(0).getId());
		assertEquals(expectedHits.size(), consumerStore.getContents().size());

		for (int i = 0; i < lengths.size(); i++) {
			final int len = lengths.get(i).intValue();
			final long classId = 50_000L + i;
			final String name = "com/example/Mixed" + i;
			final boolean[] live = liveArrays.get(Long.valueOf(classId));

			assertSame(live,
					runtimeData
							.getExecutionData(Long.valueOf(classId), name, len)
							.getProbes());
			assertFalse(referenceHasHits(live));

			final boolean[] expected = expectedHits.get(Long.valueOf(classId));
			if (expected != null) {
				final ExecutionData delivered = consumerStore.get(classId);
				assertNotNull(delivered);
				assertNotSame(live, delivered.getProbes());
				assertArrayEquals(expected, delivered.getProbes());
			} else {
				assertNull(consumerStore.get(classId));
			}
		}

		// Overwrite all live arrays and reset; retained snapshots stay intact.
		for (final boolean[] live : liveArrays.values()) {
			Arrays.fill(live, true);
		}
		runtimeData.reset();
		for (final Map.Entry<Long, boolean[]> entry : expectedHits.entrySet()) {
			assertArrayEquals(entry.getValue(),
					consumerStore.get(entry.getKey().longValue()).getProbes());
		}
	}

	@Example
	void java21_probe_scanner_is_active_in_tia_fork_mode() throws Exception {
		final Class<?> scannerClass = Class
				.forName("org.jacoco.core.data.ProbeScanner");
		final Field instanceField = scannerClass.getDeclaredField("INSTANCE");
		instanceField.setAccessible(true);
		final Object instance = instanceField.get(null);
		assertNotNull(instance);
		assertEquals("org.jacoco.core.data.ProbeScannerJava21",
				instance.getClass().getName());
	}

	@Example
	void boundary_matrix_lengths_cover_word_vector_and_chunk_edges() {
		final int[] lengths = new int[] { 0, 1, 2, 7, 8, 9, 15, 16, 17, 31, 32,
				33, 63, 64, 65, 127, 128, 129, 255, 256, 257, 1024, 1025, 4095,
				4096, 4097, 8192, 8193 };
		for (final int len : lengths) {
			final RuntimeData runtimeData = new RuntimeData();
			final long classId = 60_000L + len;
			final String name = "com/example/Boundary" + len;
			final ExecutionData live = runtimeData
					.getExecutionData(Long.valueOf(classId), name, len);
			final boolean[] probes = live.getProbes();

			assertFalse(live.hasHits());
			final ExecutionDataStore coldStore = new ExecutionDataStore();
			runtimeData.collectHitsAndReset(coldStore, new SessionInfoStore());
			assertTrue(coldStore.getContents().isEmpty());

			if (len > 0) {
				final int[] indices = new int[] { 0, len / 2, len - 1 };
				for (final int idx : indices) {
					probes[idx] = true;
					assertTrue(live.hasHits());
					final ExecutionDataStore hitStore = new ExecutionDataStore();
					runtimeData.collectHitsAndReset(hitStore,
							new SessionInfoStore());
					final ExecutionData snap = hitStore.get(classId);
					assertNotNull(snap);
					assertNotSame(probes, snap.getProbes());
					assertTrue(snap.getProbes()[idx]);
					assertFalse(probes[idx]);
					assertFalse(live.hasHits());
				}
			}
		}
	}

	private static boolean referenceHasHits(final boolean[] probes) {
		for (final boolean p : probes) {
			if (p) {
				return true;
			}
		}
		return false;
	}

}
