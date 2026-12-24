/*******************************************************************************
 * Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Eric Oliphant - initial API and implementation
 *
 *******************************************************************************/
package org.jacoco.core.data;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collection;

import org.junit.Test;
import org.junit.experimental.runners.Enclosed;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/**
 * Word-size boundary matrix for {@link ExecutionData#hasHits()}.
 */
@RunWith(Enclosed.class)
public class ExecutionDataHitDetectionTest {

	private static final long CLASS_ID = 0x123456789ABCDEF0L;

	private static final String CLASS_NAME = "org/jacoco/core/data/HitDetectionTarget";

	/**
	 * Dedicated test cases for empty probe arrays.
	 */
	public static class EmptyArray {

		@Test
		public void should_report_no_hits_for_empty_probe_array() {
			final ExecutionData data = new ExecutionData(CLASS_ID, CLASS_NAME,
					new boolean[0]);
			assertFalse(data.hasHits());
		}

		@Test
		public void should_report_no_hits_for_zero_probe_count_and_after_reset() {
			final ExecutionData data = new ExecutionData(CLASS_ID, CLASS_NAME,
					0);
			assertFalse(data.hasHits());
			data.reset();
			assertFalse(data.hasHits());
		}

	}

	/**
	 * Parameterized boundary matrix for all nonempty probe lengths.
	 */
	@RunWith(Parameterized.class)
	public static class NonEmptyBoundaryMatrix {

		@Parameters(name = "length={0}")
		public static Collection<Object[]> lengths() {
			return Arrays.asList(new Object[][] { { Integer.valueOf(1) },
					{ Integer.valueOf(2) }, { Integer.valueOf(7) },
					{ Integer.valueOf(8) }, { Integer.valueOf(9) },
					{ Integer.valueOf(15) }, { Integer.valueOf(16) },
					{ Integer.valueOf(17) }, { Integer.valueOf(31) },
					{ Integer.valueOf(32) }, { Integer.valueOf(33) },
					{ Integer.valueOf(63) }, { Integer.valueOf(64) },
					{ Integer.valueOf(65) }, { Integer.valueOf(1025) } });
		}

		private final int length;

		public NonEmptyBoundaryMatrix(final int length) {
			this.length = length;
		}

		@Test
		public void should_report_no_hits_when_all_probes_are_false() {
			final ExecutionData fromArray = new ExecutionData(CLASS_ID,
					CLASS_NAME, new boolean[length]);
			final ExecutionData fromCount = new ExecutionData(CLASS_ID,
					CLASS_NAME, length);
			assertFalse("Expected no hits for length " + length,
					fromArray.hasHits());
			assertFalse("Expected no hits for count " + length,
					fromCount.hasHits());
		}

		@Test
		public void should_detect_hit_at_first_position() {
			assertSingleHitDetected(0);
		}

		@Test
		public void should_detect_hit_at_middle_position() {
			assertSingleHitDetected(length / 2);
		}

		@Test
		public void should_detect_hit_at_last_position() {
			assertSingleHitDetected(length - 1);
		}

		private void assertSingleHitDetected(final int hitIndex) {
			final boolean[] probes = new boolean[length];
			final ExecutionData data = new ExecutionData(CLASS_ID, CLASS_NAME,
					probes);
			assertFalse("Expected no hits before write for length " + length,
					data.hasHits());

			probes[hitIndex] = true;
			assertTrue("Expected hit at index " + hitIndex + " for length "
					+ length, data.hasHits());

			data.reset();
			assertFalse("Expected no hits after reset at index " + hitIndex
					+ " for length " + length, data.hasHits());
			assertFalse(probes[hitIndex]);
		}

	}

}
