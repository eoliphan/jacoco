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
package org.jacoco.tia.benchmark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;

import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.jacoco.core.internal.flow.ProbeLayoutInfo;
import org.jacoco.core.runtime.RuntimeData;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.util.CheckClassAdapter;

/**
 * Verification tests for {@link EntryProbeInstrumentationBenchmark}.
 */
public class EntryProbeInstrumentationBenchmarkTest {

	@Test
	public void core_corpus_instruments_deterministically_and_passes_bytecode_checks()
			throws Exception {
		verifyCorpus("CORE", 150);
	}

	@Test
	public void synthetic_512_corpus_instruments_deterministically_and_passes_bytecode_checks()
			throws Exception {
		verifyCorpus("SYNTHETIC_512", 512);
	}

	@Test(expected = IllegalArgumentException.class)
	public void unknown_corpus_is_rejected() throws Exception {
		final EntryProbeInstrumentationBenchmark benchmark = new EntryProbeInstrumentationBenchmark();
		benchmark.corpus = "UNKNOWN_CORPUS";
		benchmark.setup();
	}

	private static void verifyCorpus(final String corpusName,
			final int minExpectedClasses) throws Exception {
		final EntryProbeInstrumentationBenchmark benchmark = new EntryProbeInstrumentationBenchmark();
		benchmark.corpus = corpusName;
		benchmark.setup();
		try {
			final EntryProbeInstrumentationBenchmark.CorpusStats stats = benchmark
					.measureCorpusStats();
			assertTrue(
					"Expected at least " + minExpectedClasses + " classes, got "
							+ stats.classCount,
					stats.classCount >= minExpectedClasses);
			assertTrue(stats.interfaceCount >= 0);
			assertTrue(stats.formatLine().contains(corpusName));
			assertTrue(stats.rawBytes > 100000L);
			assertTrue(stats.singlePassInstrumentedBytes > stats.rawBytes);
			assertTrue(
					"Expected two-pass entry-probe bytecode to exceed single-pass bytecode",
					stats.twoPassInstrumentedBytes > stats.singlePassInstrumentedBytes);
			assertTrue(stats.standardProbes > 0);
			assertTrue(stats.entryProbes > 0);
			assertEquals(stats.standardProbes + stats.entryProbes,
					stats.totalProbes);

			final List<byte[]> singlePassFirst = new ArrayList<byte[]>(
					stats.classCount);
			final List<byte[]> singlePassSecond = new ArrayList<byte[]>(
					stats.classCount);
			final List<byte[]> twoPassFirst = new ArrayList<byte[]>(
					stats.classCount);
			final List<byte[]> twoPassSecond = new ArrayList<byte[]>(
					stats.classCount);

			final RuntimeData singlePassData = new RuntimeData();
			final RuntimeData twoPassData = new RuntimeData();

			final long singleBytes1 = benchmark.runInstrumentation(false, null,
					singlePassFirst::add);
			final long singleBytes2 = benchmark.runInstrumentation(false,
					singlePassData, singlePassSecond::add);
			final long twoBytes1 = benchmark.runInstrumentation(true, null,
					twoPassFirst::add);
			final long twoBytes2 = benchmark.runInstrumentation(true,
					twoPassData, twoPassSecond::add);

			assertEquals(stats.singlePassInstrumentedBytes, singleBytes1);
			assertEquals(singleBytes1, singleBytes2);
			assertEquals(stats.twoPassInstrumentedBytes, twoBytes1);
			assertEquals(twoBytes1, twoBytes2);
			assertEquals(stats.classCount, singlePassFirst.size());
			assertEquals(stats.classCount, twoPassFirst.size());

			int observedStandard = 0;
			int observedEntry = 0;
			for (int i = 0; i < stats.classCount; i++) {
				assertArrayEquals(
						"Single-pass bytecode must be deterministic and invariant to layout observer",
						singlePassFirst.get(i), singlePassSecond.get(i));
				assertArrayEquals(
						"Two-pass bytecode must be deterministic and invariant to layout observer",
						twoPassFirst.get(i), twoPassSecond.get(i));

				final long classId = benchmark.getClassId(i);
				final ProbeLayoutInfo noneLayout = singlePassData
						.getProbeLayout(classId);
				final ProbeLayoutInfo selectiveLayout = twoPassData
						.getProbeLayout(classId);
				assertNotNull("Missing NONE ProbeLayoutInfo at " + i,
						noneLayout);
				assertNotNull("Missing SELECTIVE ProbeLayoutInfo at " + i,
						selectiveLayout);
				assertEquals(EntryProbePolicy.NONE,
						noneLayout.getEntryProbePolicy());
				assertEquals(EntryProbePolicy.SELECTIVE,
						selectiveLayout.getEntryProbePolicy());
				assertEquals(0, noneLayout.getEntryProbeCount());
				assertEquals(noneLayout.getStandardProbeCount(),
						selectiveLayout.getStandardProbeCount());
				assertEquals(
						selectiveLayout.getStandardProbeCount()
								+ selectiveLayout.getEntryProbeCount(),
						selectiveLayout.getTotalProbeCount());
				observedStandard += selectiveLayout.getStandardProbeCount();
				observedEntry += selectiveLayout.getEntryProbeCount();

				verifyWithCheckClassAdapter(singlePassFirst.get(i));
				verifyWithCheckClassAdapter(twoPassFirst.get(i));
			}

			assertEquals(stats.standardProbes, observedStandard);
			assertEquals(stats.entryProbes, observedEntry);
		} finally {
			benchmark.tearDown();
		}
	}

	private static void verifyWithCheckClassAdapter(final byte[] classBytes) {
		final ClassReader reader = new ClassReader(classBytes);
		final StringWriter errors = new StringWriter();
		CheckClassAdapter.verify(reader, false, new PrintWriter(errors));
		assertEquals("CheckClassAdapter reported verification errors", "",
				errors.toString());
	}

}
