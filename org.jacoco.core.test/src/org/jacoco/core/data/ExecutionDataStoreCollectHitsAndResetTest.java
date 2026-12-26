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
package org.jacoco.core.data;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Before;
import org.junit.Test;

/**
 * Unit tests for {@link ExecutionDataStore#collectHitsAndReset()}.
 */
public class ExecutionDataStoreCollectHitsAndResetTest {

	private ExecutionDataStore store;

	@Before
	public void setup() {
		store = new ExecutionDataStore();
	}

	@Test
	public void should_return_empty_list_when_store_is_empty() {
		final List<ExecutionData> snapshots = store.collectHitsAndReset();
		assertTrue(snapshots.isEmpty());
	}

	@Test
	public void should_skip_unhit_classes_and_preserve_live_probe_arrays() {
		final boolean[] emptyProbes = store
				.get(Long.valueOf(1000), "EmptyClass", 0).getProbes();
		final boolean[] coldProbes = store
				.get(Long.valueOf(1001), "ColdClass", 64).getProbes();

		final List<ExecutionData> snapshots = store.collectHitsAndReset();

		assertTrue(snapshots.isEmpty());
		assertSame(emptyProbes, store.get(1000).getProbes());
		assertSame(coldProbes, store.get(1001).getProbes());
		assertFalse(store.get(1001).hasHits());
	}

	@Test
	public void should_copy_hit_classes_clear_live_arrays_in_place_and_keep_snapshots_stable() {
		final boolean[] hotProbes = store.get(Long.valueOf(2000), "HotClass", 4)
				.getProbes();
		final boolean[] coldProbes = store
				.get(Long.valueOf(2001), "ColdClass", 4).getProbes();
		hotProbes[1] = true;
		hotProbes[3] = true;

		final List<ExecutionData> snapshots = store.collectHitsAndReset();

		assertEquals(1, snapshots.size());
		final ExecutionData snapshot = snapshots.get(0);
		assertEquals(2000L, snapshot.getId());
		assertEquals("HotClass", snapshot.getName());
		assertArrayEquals(new boolean[] { false, true, false, true },
				snapshot.getProbes());

		// Live arrays are never replaced; hot array is cleared in place.
		assertSame(hotProbes, store.get(2000).getProbes());
		assertSame(coldProbes, store.get(2001).getProbes());
		assertNotSame(hotProbes, snapshot.getProbes());
		assertArrayEquals(new boolean[] { false, false, false, false },
				hotProbes);
		assertArrayEquals(new boolean[] { false, false, false, false },
				coldProbes);

		// Subsequent writes and resets must not mutate the retained snapshot.
		hotProbes[0] = true;
		hotProbes[2] = true;
		store.reset();
		hotProbes[0] = true;
		assertArrayEquals(new boolean[] { false, true, false, true },
				snapshot.getProbes());

		// Next fused collection sees only the new hit.
		final List<ExecutionData> nextSnapshots = store.collectHitsAndReset();
		assertEquals(1, nextSnapshots.size());
		assertArrayEquals(new boolean[] { true, false, false, false },
				nextSnapshots.get(0).getProbes());
		assertArrayEquals(new boolean[] { false, true, false, true },
				snapshot.getProbes());
	}

	@Test
	public void should_detect_and_clear_hits_for_lengths_beyond_4096() {
		final int[] lengths = new int[] { 4095, 4096, 4097, 8192, 8193 };
		for (int i = 0; i < lengths.length; i++) {
			final int len = lengths[i];
			final ExecutionDataStore localStore = new ExecutionDataStore();
			final boolean[] probes = localStore
					.get(Long.valueOf(3000L + i), "LargeClass" + i, len)
					.getProbes();

			// Cold pass
			assertTrue(localStore.collectHitsAndReset().isEmpty());

			// Hit in first chunk, at boundary, and at very last index
			final int[] positions = new int[] { 0, len / 2, len - 1 };
			for (int p = 0; p < positions.length; p++) {
				final int pos = positions[p];
				probes[pos] = true;
				final List<ExecutionData> snapshots = localStore
						.collectHitsAndReset();
				assertEquals(1, snapshots.size());
				final boolean[] copy = snapshots.get(0).getProbes();
				assertEquals(len, copy.length);
				assertTrue(copy[pos]);
				assertFalse(probes[pos]);
				assertSame(probes, localStore.get(3000L + i).getProbes());
			}
			assertTrue(localStore.collectHitsAndReset().isEmpty());
		}
	}

}
