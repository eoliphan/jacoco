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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashMap;
import java.util.Map;

import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassLayoutProvenance;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionStatus;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEntryProbePolicy;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.ISessionInfoVisitor;
import org.jacoco.core.data.SessionInfo;
import org.jacoco.core.internal.flow.ProbeLayoutInfo;
import org.junit.Test;

/**
 * Verification tests for {@link TiaSpiCollectionBenchmark} and
 * {@link TiaSpiZeroExecVerification}.
 */
public class TiaSpiCollectionBenchmarkTest {

	@Test
	public void spi_and_stock_paths_deliver_identical_hits_and_reset_semantics()
			throws Exception {
		final int[] hitCounts = new int[] { 0, 20, 200 };
		for (int i = 0; i < hitCounts.length; i++) {
			final int expectedHits = hitCounts[i];
			final TiaSpiCollectionBenchmark benchmark = new TiaSpiCollectionBenchmark();
			benchmark.classCount = 20000;
			benchmark.probesPerClass = 32;
			benchmark.hitClassCount = expectedHits;
			benchmark.probeHitPercent = 25;
			benchmark.setup();

			// 1. Collect via stock IAgent.getExecutionData(true) + decode.
			benchmark.markHits();
			final Map<Long, ClassHitRecord> stockHits = new HashMap<Long, ClassHitRecord>();
			final String[] stockSessionId = new String[1];
			final int stockCount = benchmark.runStockGetExecutionDataAndDecode(
					new IExecutionDataVisitor() {
						public void visitClassExecution(
								final ExecutionData data) {
							stockHits.put(Long.valueOf(data.getId()),
									new ClassHitRecord(data.getId(),
											data.getName(),
											data.getProbes().clone()));
						}
					}, new ISessionInfoVisitor() {
						public void visitSessionInfo(final SessionInfo info) {
							stockSessionId[0] = info.getId();
						}
					});
			assertEquals(expectedHits, stockCount);
			assertEquals(expectedHits, stockHits.size());
			assertEquals("tia-spi-collection-session", stockSessionId[0]);

			// Verify stock reset cleared all live probes via raw benchmark
			// method and decoded helper.
			final byte[] emptyExec = benchmark.stockAgentGetExecutionData();
			assertTrue("Expected .exec header bytes", emptyExec.length >= 5);
			assertEquals(0x01, emptyExec[0]);
			assertEquals((byte) 0xC0, emptyExec[1]);
			assertEquals((byte) 0xC0, emptyExec[2]);
			final int stockAfterReset = benchmark
					.runStockGetExecutionDataAndDecode(
							new IExecutionDataVisitor() {
								public void visitClassExecution(
										final ExecutionData data) {
									fail("Unexpected hit after stock reset: "
											+ data.getName());
								}
							}, new ISessionInfoVisitor() {
								public void visitSessionInfo(
										final SessionInfo info) {
									// unused
								}
							});
			assertEquals(0, stockAfterReset);

			// 2. Re-mark identical hits and collect via TIA SPI.
			benchmark.markHits();
			final Map<Long, ClassHitRecord> spiHits = new HashMap<Long, ClassHitRecord>();
			final int[] lifecycle = new int[2];
			final TiaCollectionOutcome outcome = benchmark
					.runTiaSpiCollectHitsAndReset(new ITiaEvidenceListener() {
						public void onCollectionStart(
								final TiaEvidenceMetadata metadata) {
							lifecycle[0]++;
							assertEquals("tia-spi-collection-session",
									metadata.getSessionId());
							assertEquals(expectedHits,
									metadata.getHitClassCount());
						}

						public void onClassHits(final long classId,
								final String className, final boolean[] probes,
								final TiaClassLayoutProvenance provenance) {
							assertTrue("Expected available provenance",
									provenance.hasFingerprint());
							assertEquals(TiaEntryProbePolicy.NONE,
									provenance.getEntryProbePolicy());
							assertEquals(32, provenance.getProbeCount());
							assertEquals(
									ProbeLayoutInfo.CURRENT_FINGERPRINT_VERSION,
									provenance.getFingerprintVersion());
							assertNotNull(provenance.getFingerprint());
							spiHits.put(Long.valueOf(classId),
									new ClassHitRecord(classId, className,
											probes));
						}

						public void onCollectionEnd(
								final TiaEvidenceMetadata metadata) {
							lifecycle[1]++;
						}
					});

			assertEquals(1, lifecycle[0]);
			assertEquals(1, lifecycle[1]);
			assertEquals(TiaCollectionStatus.COMPLETE,
					outcome.getCollectionStatus());
			assertEquals(TiaDeliveryOutcome.DELIVERED,
					outcome.getDeliveryOutcome());
			assertEquals(TiaEvidenceCompleteness.COMPLETE,
					outcome.getCompleteness());
			assertEquals(expectedHits > 0, outcome.hasHits());
			assertTrue(benchmark.getTiaAgent().getPendingSnapshots().isEmpty());
			assertEquals(expectedHits, spiHits.size());

			// Verify bit-for-bit parity of classId, className, and probe bits.
			assertEquals(stockHits.keySet(), spiHits.keySet());
			for (final Map.Entry<Long, ClassHitRecord> entry : stockHits
					.entrySet()) {
				final ClassHitRecord expected = entry.getValue();
				final ClassHitRecord actual = spiHits.get(entry.getKey());
				assertNotNull(actual);
				assertEquals(expected.classId, actual.classId);
				assertEquals(expected.className, actual.className);
				assertArrayEquals(expected.probes, actual.probes);
			}

			// Verify SPI reset cleared all live probes.
			final TiaCollectionOutcome secondOutcome = benchmark
					.runTiaSpiCollectHitsAndReset(new ITiaEvidenceListener() {
						public void onCollectionStart(
								final TiaEvidenceMetadata metadata) {
							assertEquals(0, metadata.getHitClassCount());
						}

						public void onClassHits(final long classId,
								final String className, final boolean[] probes,
								final TiaClassLayoutProvenance provenance) {
							fail("Unexpected hit after SPI reset: "
									+ className);
						}

						public void onCollectionEnd(
								final TiaEvidenceMetadata metadata) {
							// unused
						}
					});
			assertFalse(secondOutcome.hasHits());
			assertTrue(benchmark.getTiaAgent().getPendingSnapshots().isEmpty());
		}
	}

	@Test
	public void supports_representative_hit_class_and_probe_densities()
			throws Exception {
		final int[] hitClassCounts = new int[] { 0, 20, 200, 2000, 10000 };
		for (int i = 0; i < hitClassCounts.length; i++) {
			final TiaSpiCollectionBenchmark benchmark = new TiaSpiCollectionBenchmark();
			benchmark.classCount = 20000;
			benchmark.probesPerClass = 32;
			benchmark.hitClassCount = hitClassCounts[i];
			benchmark.probeHitPercent = 25;
			benchmark.setup();
			benchmark.markHits();

			final int[] delivered = new int[1];
			final TiaCollectionOutcome outcome = benchmark
					.runTiaSpiCollectHitsAndReset(new ITiaEvidenceListener() {
						public void onCollectionStart(
								final TiaEvidenceMetadata metadata) {
							// unused
						}

						public void onClassHits(final long classId,
								final String className, final boolean[] probes,
								final TiaClassLayoutProvenance provenance) {
							delivered[0]++;
						}

						public void onCollectionEnd(
								final TiaEvidenceMetadata metadata) {
							// unused
						}
					});
			assertEquals(hitClassCounts[i], delivered[0]);
			assertEquals(hitClassCounts[i],
					outcome.getMetadata().getHitClassCount());
		}

		final int[] probePercents = new int[] { 5, 25, 75, 100 };
		int previousMarked = 0;
		for (int i = 0; i < probePercents.length; i++) {
			final TiaSpiCollectionBenchmark benchmark = new TiaSpiCollectionBenchmark();
			benchmark.classCount = 500;
			benchmark.probesPerClass = 32;
			benchmark.hitClassCount = 10;
			benchmark.probeHitPercent = probePercents[i];
			benchmark.setup();
			final int marked = benchmark.getMarkedProbesPerHitClass();
			assertTrue(
					"Expected monotonically increasing marked probe count: "
							+ marked + " > " + previousMarked,
					marked > previousMarked);
			previousMarked = marked;

			benchmark.markHits();
			benchmark.runTiaSpiCollectHitsAndReset(new ITiaEvidenceListener() {
				public void onCollectionStart(
						final TiaEvidenceMetadata metadata) {
					// unused
				}

				public void onClassHits(final long classId,
						final String className, final boolean[] probes,
						final TiaClassLayoutProvenance provenance) {
					int trueCount = 0;
					for (int p = 0; p < probes.length; p++) {
						if (probes[p]) {
							trueCount++;
						}
					}
					assertEquals(marked, trueCount);
				}

				public void onCollectionEnd(
						final TiaEvidenceMetadata metadata) {
					// unused
				}
			});
		}
	}

	@Test
	public void spi_path_performs_zero_exec_encoding_or_decoding()
			throws Exception {
		final String summary = TiaSpiZeroExecVerification
				.verifyNoExecCodecOnSpiPath(2000, 32, 20);
		assertTrue(summary, summary.contains("0 .exec codec classes loaded"));
		assertTrue(summary,
				summary.contains("org.jacoco.core.data.ExecutionDataWriter"));
	}

	@Test
	public void validates_invalid_parameters() throws Exception {
		assertSetupFails(-1, 32, 0, 25);
		assertSetupFails(10, 0, 0, 25);
		assertSetupFails(10, 32, -1, 25);
		assertSetupFails(10, 32, 11, 25);
		assertSetupFails(10, 32, 5, 0);
		assertSetupFails(10, 32, 5, 101);
		assertZeroExecFails(-1, 32, 0);
		assertZeroExecFails(10, 0, 0);
		assertZeroExecFails(10, 32, -1);
		assertZeroExecFails(10, 32, 11);
	}

	private static void assertZeroExecFails(final int classCount,
			final int probesPerClass, final int hitClassCount)
			throws Exception {
		try {
			TiaSpiZeroExecVerification.verifyNoExecCodecOnSpiPath(classCount,
					probesPerClass, hitClassCount);
			fail("Expected IllegalArgumentException");
		} catch (final IllegalArgumentException expected) {
			// expected
		}
	}

	private static void assertSetupFails(final int classCount,
			final int probesPerClass, final int hitClassCount,
			final int probeHitPercent) throws Exception {
		final TiaSpiCollectionBenchmark benchmark = new TiaSpiCollectionBenchmark();
		benchmark.classCount = classCount;
		benchmark.probesPerClass = probesPerClass;
		benchmark.hitClassCount = hitClassCount;
		benchmark.probeHitPercent = probeHitPercent;
		try {
			benchmark.setup();
			fail("Expected IllegalArgumentException");
		} catch (final IllegalArgumentException expected) {
			// expected
		}
	}

	private static final class ClassHitRecord {

		final long classId;
		final String className;
		final boolean[] probes;

		ClassHitRecord(final long classId, final String className,
				final boolean[] probes) {
			this.classId = classId;
			this.className = className;
			this.probes = probes;
		}

	}

}
