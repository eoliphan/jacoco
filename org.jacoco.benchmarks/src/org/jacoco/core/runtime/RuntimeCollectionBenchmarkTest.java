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
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataReader;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.ISessionInfoVisitor;
import org.jacoco.core.data.SessionInfo;
import org.jacoco.core.data.SessionInfoStore;
import org.junit.Test;

/**
 * Verification tests for {@link RuntimeCollectionBenchmark}.
 */
public class RuntimeCollectionBenchmarkTest {

	@Test
	public void serialized_collection_emits_only_hit_classes_and_resets_all_20000_classes()
			throws Exception {
		final RuntimeCollectionBenchmark benchmark = new RuntimeCollectionBenchmark();
		benchmark.classCount = 20000;
		benchmark.probesPerClass = 32;
		benchmark.hitClassCount = 20;
		benchmark.setup();

		assertEquals(20000, countLoadedClasses(benchmark.getRuntimeData()));

		// First invocation: mark 20 hit classes, collect with reset.
		benchmark.markHits();
		final byte[] firstExec = benchmark.collectAndResetSerialized();
		final ExecutionDataStore decodedFirst = decode(firstExec);
		assertEquals(20, decodedFirst.getContents().size());

		// Immediately collecting again without markHits must see zero hits.
		final byte[] emptyExec = benchmark.collectAndResetSerialized();
		final ExecutionDataStore decodedEmpty = decode(emptyExec);
		assertEquals(0, decodedEmpty.getContents().size());

		// Re-marking hits on the next invocation reproduces the same hit count.
		benchmark.markHits();
		final byte[] secondExec = benchmark.collectAndResetSerialized();
		final ExecutionDataStore decodedSecond = decode(secondExec);
		assertEquals(20, decodedSecond.getContents().size());
	}

	@Test
	public void zero_hit_classes_produces_empty_collection_across_20000_classes()
			throws Exception {
		final RuntimeCollectionBenchmark benchmark = new RuntimeCollectionBenchmark();
		benchmark.classCount = 20000;
		benchmark.probesPerClass = 32;
		benchmark.hitClassCount = 0;
		benchmark.setup();

		benchmark.markHits();
		final byte[] exec = benchmark.collectAndResetSerialized();
		assertEquals(0, decode(exec).getContents().size());
	}

	@Test
	public void visitor_collection_counts_hit_classes_and_resets_probes()
			throws Exception {
		final RuntimeCollectionBenchmark benchmark = new RuntimeCollectionBenchmark();
		benchmark.classCount = 20000;
		benchmark.probesPerClass = 32;
		benchmark.hitClassCount = 200;
		benchmark.setup();

		benchmark.markHits();
		final int[] sessionCount = new int[1];
		final int[] deliveredHits = new int[1];
		final int hits = benchmark
				.collectAndResetWithHitScan(new IExecutionDataVisitor() {
					public void visitClassExecution(final ExecutionData data) {
						assertTrue(data.hasHits());
						deliveredHits[0]++;
					}
				}, new ISessionInfoVisitor() {
					public void visitSessionInfo(final SessionInfo info) {
						sessionCount[0]++;
					}
				});

		assertEquals(200, hits);
		assertEquals(200, deliveredHits[0]);
		assertEquals(1, sessionCount[0]);

		// Verify reset cleared all probes.
		final int afterReset = benchmark
				.collectAndResetWithHitScan(new IExecutionDataVisitor() {
					public void visitClassExecution(final ExecutionData data) {
						// unused
					}
				}, new ISessionInfoVisitor() {
					public void visitSessionInfo(final SessionInfo info) {
						// unused
					}
				});
		assertEquals(0, afterReset);
	}

	private static int countLoadedClasses(final RuntimeData runtimeData) {
		final int[] count = new int[1];
		runtimeData.collect(new IExecutionDataVisitor() {
			public void visitClassExecution(final ExecutionData data) {
				count[0]++;
			}
		}, new SessionInfoStore(), false);
		return count[0];
	}

	private static ExecutionDataStore decode(final byte[] execBytes)
			throws IOException {
		final ExecutionDataStore store = new ExecutionDataStore();
		final SessionInfoStore sessions = new SessionInfoStore();
		final ExecutionDataReader reader = new ExecutionDataReader(
				new ByteArrayInputStream(execBytes));
		reader.setExecutionDataVisitor(store);
		reader.setSessionInfoVisitor(sessions);
		reader.read();
		assertEquals(1, sessions.getInfos().size());
		return store;
	}

}
