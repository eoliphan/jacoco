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
package org.jacoco.core.test.validation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IBundleCoverage;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.test.InstrumentingLoader;
import org.jacoco.core.test.TargetLoader;
import org.junit.Test;

/**
 * Unit tests for entry-probe configuration and canonical coverage snapshot
 * formatting in {@link ValidationTestBase}.
 */
public class ValidationTestBaseEntryProbesTest {

	public static class SnapshotTarget {
		public static int branch(final boolean flag) {
			if (flag) {
				return 10;
			}
			return 20;
		}
	}

	@Test
	public void should_parse_entry_probes_flag_strictly() {
		assertFalse(ValidationTestBase.parseEntryProbesFlag(null));
		assertFalse(ValidationTestBase.parseEntryProbesFlag(""));
		assertFalse(ValidationTestBase.parseEntryProbesFlag("  "));
		assertFalse(ValidationTestBase.parseEntryProbesFlag("false"));
		assertTrue(ValidationTestBase.parseEntryProbesFlag("true"));

		try {
			ValidationTestBase.parseEntryProbesFlag("yes");
			fail("Expected IllegalArgumentException for invalid flag");
		} catch (final IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("yes"));
		}
	}

	@Test
	public void should_format_identical_standard_coverage_with_entry_probes_off_and_on()
			throws Exception {
		final String offSnapshot = runAndFormat(false);
		final String onSnapshot = runAndFormat(true);

		assertTrue(offSnapshot.contains("entryProbes=false\n"));
		assertTrue(onSnapshot.contains("entryProbes=true\n"));

		final String marker = "---COVERAGE---\n";
		final int offIdx = offSnapshot.indexOf(marker);
		final int onIdx = onSnapshot.indexOf(marker);
		assertTrue(offIdx > 0);
		assertTrue(onIdx > 0);
		assertEquals(offSnapshot.substring(offIdx),
				onSnapshot.substring(onIdx));
	}

	private String runAndFormat(final boolean entryProbes) throws Exception {
		final InstrumentingLoader loader = new InstrumentingLoader(
				SnapshotTarget.class, entryProbes);
		final Class<?> cls = loader.loadClass(SnapshotTarget.class.getName());
		assertEquals(Integer.valueOf(10), cls.getMethod("branch", boolean.class)
				.invoke(null, Boolean.TRUE));
		final ExecutionDataStore store = loader.collect();

		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		for (final ExecutionData data : store.getContents()) {
			final byte[] bytes = TargetLoader.getClassDataAsBytes(
					SnapshotTarget.class.getClassLoader(), data.getName());
			analyzer.analyzeClass(bytes, data.getName());
		}
		final IBundleCoverage bundle = builder.getBundle("SnapshotTargetTest");
		return ValidationTestBase.formatCoverageSnapshot(
				"org.jacoco.core.test.validation.SnapshotTargetTest",
				entryProbes, store, bundle);
	}

}
