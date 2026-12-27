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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.jacoco.core.internal.flow.ProbeLayoutInfo;
import org.jacoco.core.runtime.CollectionOutcome;
import org.jacoco.core.runtime.DeliveryOutcome;
import org.jacoco.core.runtime.EvidenceCompleteness;
import org.jacoco.core.runtime.ExecutionDataSnapshot;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.UncertaintyScope;
import org.junit.jupiter.api.Test;

/**
 * JUnit Jupiter unit tests strengthening mutation coverage across the touched
 * runtime and data collection classes.
 */
class RuntimeCollectionMutationTest {

	@Test
	void probe_scanner_factory_and_fallback_loop_detect_hits()
			throws Exception {
		final Class<?> scannerClass = Class
				.forName("org.jacoco.core.data.ProbeScanner");
		final Method create = scannerClass.getDeclaredMethod("create",
				String.class);
		create.setAccessible(true);
		final Method hasHits = scannerClass.getDeclaredMethod("hasHits",
				boolean[].class);
		hasHits.setAccessible(true);

		final Object java21Scanner = create.invoke(null,
				"org.jacoco.core.data.ProbeScannerJava21");
		assertNotNull(java21Scanner);
		assertEquals("org.jacoco.core.data.ProbeScannerJava21",
				java21Scanner.getClass().getName());

		final Object fallback = create.invoke(null,
				"org.jacoco.core.data.NonExistentScannerForMutationTest");
		assertNotNull(fallback);
		assertEquals(scannerClass, fallback.getClass());
		assertEquals(Boolean.FALSE,
				hasHits.invoke(fallback, new Object[] { new boolean[0] }));
		assertEquals(Boolean.FALSE,
				hasHits.invoke(fallback, new Object[] { new boolean[32] }));

		final boolean[] probes = new boolean[32];
		probes[31] = true;
		assertEquals(Boolean.TRUE,
				hasHits.invoke(fallback, new Object[] { probes }));

		final InvocationTargetException badType = assertThrows(
				InvocationTargetException.class,
				() -> create.invoke(null, String.class.getName()));
		assertInstanceOf(IllegalStateException.class, badType.getCause());
		assertInstanceOf(ClassCastException.class,
				badType.getCause().getCause());
	}

	@Test
	void runtime_data_session_id_and_legacy_collect_paths() {
		final RuntimeData data = new RuntimeData();
		assertEquals("<none>", data.getSessionId());
		data.setSessionId("session-legacy");
		assertEquals("session-legacy", data.getSessionId());

		final boolean[] probes = data
				.getExecutionData(Long.valueOf(10L), "com/example/Legacy", 3)
				.getProbes();
		probes[1] = true;

		final ExecutionDataStore noResetStore = new ExecutionDataStore();
		final SessionInfoStore noResetSessions = new SessionInfoStore();
		data.collect(noResetStore, noResetSessions, false);
		assertEquals(1, noResetSessions.getInfos().size());
		assertEquals("session-legacy",
				noResetSessions.getInfos().get(0).getId());
		assertNotNull(noResetStore.get(10L));
		assertTrue(probes[1]);

		final ExecutionDataStore resetStore = new ExecutionDataStore();
		final SessionInfoStore resetSessions = new SessionInfoStore();
		data.collect(resetStore, resetSessions, true);
		assertEquals(1, resetSessions.getInfos().size());
		assertNotNull(resetStore.get(10L));
		assertFalse(probes[1]);

		// Exercise upstream Object.equals probe-access bridge on RuntimeData.
		final Object[] args = new Object[] { Long.valueOf(10L),
				"com/example/Legacy", Integer.valueOf(3) };
		assertFalse(data.equals(args));
		assertSame(probes, args[0]);
		assertTrue(data.equals(data));
		assertFalse(data.equals("other"));
	}

	@Test
	void collect_hits_and_reset_delivers_snapshot_and_records_runtime_exception() {
		final RuntimeData data = new RuntimeData();
		data.setSessionId("session-fused");
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(20L), "com/example/Fused", 4)
				.getProbes();
		probes[2] = true;

		final ExecutionDataStore delivered = new ExecutionDataStore();
		final SessionInfoStore sessions = new SessionInfoStore();
		final CollectionOutcome ok = data.collectHitsAndReset(delivered,
				sessions, true, UncertaintyScope.INVOCATION);

		assertTrue(ok.isDelivered());
		assertTrue(ok.isComplete());
		assertNull(ok.getAffectedScope());
		assertNull(ok.getFailure());
		assertEquals(1, delivered.getContents().size());
		assertArrayEquals(new boolean[] { false, false, true, false },
				delivered.get(20L).getProbes());
		assertEquals(1, sessions.getInfos().size());
		assertEquals("session-fused", sessions.getInfos().get(0).getId());
		assertEquals(1, ok.getSnapshot().getHitClassCount());
		assertTrue(ok.getSnapshot().toString()
				.contains("ExecutionDataSnapshot[id=1"));
		assertTrue(ok.toString().contains("CollectionOutcome[snapshotId=1"));

		// RuntimeException thrown by visitor records FAILED_UNCERTAIN with
		// cause.
		probes[0] = true;
		final IllegalStateException boom = new IllegalStateException("boom");
		final IExecutionDataVisitor failingVisitor = ed -> {
			throw boom;
		};
		final CollectionOutcome failed = data.collectHitsAndReset(
				failingVisitor, new SessionInfoStore(), true,
				UncertaintyScope.CONTAINER);
		assertNotNull(failed);
		assertEquals(DeliveryOutcome.FAILED_UNCERTAIN,
				failed.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.UNKNOWN, failed.getCompleteness());
		assertEquals(UncertaintyScope.CONTAINER, failed.getAffectedScope());
		assertSame(boom, failed.getFailure());
		assertTrue(data.getPendingSnapshots().isEmpty());
	}

	@Test
	void clean_interval_transitions_and_scope_widening_and_one_arg_failure_recorders() {
		final RuntimeData data = new RuntimeData();
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(30L), "com/example/Interval", 2)
				.getProbes();

		// 1. Non-quiescent collection widens INVOCATION to JVM and marks next
		// interval unclean.
		probes[0] = true;
		final ExecutionDataSnapshot s1 = data.captureHitsAndReset(false,
				UncertaintyScope.INVOCATION);
		assertTrue(s1.isFromCleanInterval());
		assertFalse(s1.isQuiescent());
		final CollectionOutcome o1 = data.acknowledgeDelivery(s1.getId());
		assertEquals(UncertaintyScope.JVM, o1.getAffectedScope());

		// 2. Subsequent quiescent collection from an unclean interval still
		// reports fromCleanInterval=false and widens INVOCATION to JVM, while
		// preserving broader TEST_RUN.
		final ExecutionDataSnapshot s2 = data.captureHitsAndReset(true,
				UncertaintyScope.INVOCATION);
		assertFalse(s2.isFromCleanInterval());
		assertTrue(s2.isQuiescent());
		final CollectionOutcome o2 = data.acknowledgeDelivery(s2.getId());
		assertEquals(UncertaintyScope.JVM, o2.getAffectedScope());

		// 3. After quiescent s2, interval is clean again.
		final ExecutionDataSnapshot s3 = data.captureHitsAndReset(true,
				UncertaintyScope.TEST_RUN);
		assertTrue(s3.isFromCleanInterval());
		final CollectionOutcome o3 = data.recordKnownLoss(s3.getId());
		assertNotNull(o3);
		assertEquals(DeliveryOutcome.FAILED_KNOWN_LOSS,
				o3.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.INCOMPLETE, o3.getCompleteness());
		assertEquals(UncertaintyScope.TEST_RUN, o3.getAffectedScope());
		assertNull(o3.getFailure());

		// 4. Non-quiescent collection with TEST_RUN keeps TEST_RUN (never
		// narrows to JVM).
		final ExecutionDataSnapshot s4 = data.captureHitsAndReset(false,
				UncertaintyScope.TEST_RUN);
		final CollectionOutcome o4 = data.recordUncertainDelivery(s4.getId());
		assertNotNull(o4);
		assertEquals(DeliveryOutcome.FAILED_UNCERTAIN, o4.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.UNKNOWN, o4.getCompleteness());
		assertEquals(UncertaintyScope.TEST_RUN, o4.getAffectedScope());
		assertNull(o4.getFailure());

		// 5. Explicit cause propagation on 2-arg recordKnownLoss: s5 follows
		// non-quiescent s4 so its unclean interval widens CONTAINER to JVM;
		// s6 starts clean and preserves CONTAINER.
		final ExecutionDataSnapshot s5 = data.captureHitsAndReset(true,
				UncertaintyScope.CONTAINER);
		assertFalse(s5.isFromCleanInterval());
		final IOException ioe = new IOException("io-loss");
		final CollectionOutcome o5 = data.recordKnownLoss(s5.getId(), ioe);
		assertSame(ioe, o5.getFailure());
		assertEquals(UncertaintyScope.JVM, o5.getAffectedScope());

		final ExecutionDataSnapshot s6 = data.captureHitsAndReset(true,
				UncertaintyScope.CONTAINER);
		assertTrue(s6.isFromCleanInterval());
		final CollectionOutcome o6 = data.recordKnownLoss(s6.getId(), ioe);
		assertSame(ioe, o6.getFailure());
		assertEquals(UncertaintyScope.CONTAINER, o6.getAffectedScope());
	}

	@Test
	void execution_data_and_store_compatibility_merge_subtract_and_accept() {
		final ExecutionData a = new ExecutionData(100L, "com/example/A",
				new boolean[] { true, false, false });
		final ExecutionData b = new ExecutionData(100L, "com/example/A",
				new boolean[] { false, true, false });
		a.merge(b);
		assertArrayEquals(new boolean[] { true, true, false }, a.getProbes());

		a.merge(b, false);
		assertArrayEquals(new boolean[] { true, false, false }, a.getProbes());

		final ExecutionData incompatible = new ExecutionData(100L,
				"com/example/Wrong", new boolean[] { true, false, false });
		assertThrows(IllegalStateException.class, () -> a.merge(incompatible));
		assertTrue(a.toString().contains("ExecutionData[name=com/example/A"));

		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(200L, "com/example/S",
				new boolean[] { true, false }));
		store.put(new ExecutionData(200L, "com/example/S",
				new boolean[] { false, true }));
		assertTrue(store.contains("com/example/S"));
		assertFalse(store.contains("com/example/Missing"));
		assertArrayEquals(new boolean[] { true, true },
				store.get(200L).getProbes());

		assertThrows(IllegalStateException.class,
				() -> store.get(Long.valueOf(200L), "com/example/Other", 2));

		final ExecutionDataStore sub = new ExecutionDataStore();
		sub.put(new ExecutionData(200L, "com/example/S",
				new boolean[] { true, false }));
		sub.put(new ExecutionData(201L, "com/example/Absent",
				new boolean[] { true }));
		store.subtract(sub);
		assertArrayEquals(new boolean[] { false, true },
				store.get(200L).getProbes());

		final ExecutionDataStore accepted = new ExecutionDataStore();
		store.accept(accepted);
		assertEquals(1, accepted.getContents().size());
		assertArrayEquals(new boolean[] { false, true },
				accepted.get(200L).getProbes());
	}

	@Test
	void runtime_data_probe_layout_recording_and_conflict_handling() {
		final RuntimeData data = new RuntimeData();
		assertNull(data.getProbeLayout(999L));
		assertThrows(NullPointerException.class,
				() -> data.recordProbeLayout(null));

		final ProbeLayoutInfo first = new ProbeLayoutInfo(42L,
				"com/example/LayoutTarget", 3, 0, EntryProbePolicy.NONE, 1,
				"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
		data.recordProbeLayout(first);
		assertSame(first, data.getProbeLayout(42L));
		assertNull(data.getProbeLayout(43L));

		// Identical re-recording preserves the recorded layout.
		final ProbeLayoutInfo identical = new ProbeLayoutInfo(42L,
				"com/example/LayoutTarget", 3, 0, EntryProbePolicy.NONE, 1,
				"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
		data.recordProbeLayout(identical);
		assertEquals(first, data.getProbeLayout(42L));

		// Independent classId remains unaffected by another class's conflict.
		final ProbeLayoutInfo other = new ProbeLayoutInfo(43L,
				"com/example/OtherTarget", 2, 1, EntryProbePolicy.SELECTIVE, 1,
				"fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210");
		data.recordProbeLayout(other);
		assertSame(other, data.getProbeLayout(43L));

		// Conflicting layout for the same classId fails closed to null.
		final ProbeLayoutInfo conflicting = new ProbeLayoutInfo(42L,
				"com/example/LayoutTarget", 3, 1, EntryProbePolicy.SELECTIVE, 1,
				"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
		data.recordProbeLayout(conflicting);
		assertNull(data.getProbeLayout(42L));

		// Subsequent recording cannot clear ambiguity.
		data.recordProbeLayout(first);
		assertNull(data.getProbeLayout(42L));
		assertSame(other, data.getProbeLayout(43L));
	}

}
