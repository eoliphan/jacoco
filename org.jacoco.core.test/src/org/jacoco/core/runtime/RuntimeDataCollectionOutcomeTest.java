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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.ISessionInfoVisitor;
import org.jacoco.core.data.SessionInfo;
import org.jacoco.core.data.SessionInfoStore;
import org.junit.Before;
import org.junit.Test;

/**
 * Unit tests for snapshot retention, quiescence reporting, and explicit
 * collection and delivery outcomes on {@link RuntimeData}.
 */
public class RuntimeDataCollectionOutcomeTest {

	private static final long TIMEOUT_SECONDS = 5L;

	private RuntimeData data;

	@Before
	public void setup() {
		data = new RuntimeData();
	}

	@Test
	public void should_retain_snapshot_until_acknowledged_and_report_complete_when_quiescent() {
		data.setSessionId("quiescent-ok");
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(100L), "TargetA", 3).getProbes();
		probes[1] = true;

		final ExecutionDataSnapshot snapshot = data.captureHitsAndReset(true);

		assertEquals(1L, snapshot.getId());
		assertEquals("quiescent-ok", snapshot.getSessionInfo().getId());
		assertTrue(snapshot.isQuiescent());
		assertTrue(snapshot.isFromCleanInterval());
		assertTrue(snapshot.hasHits());
		assertEquals(1, snapshot.getHitClassCount());
		assertEquals(UncertaintyScope.JVM, snapshot.getScope());
		assertArrayEquals(new boolean[] { false, false, false }, probes);

		// Snapshot stays retained in RuntimeData across subsequent writes and
		// resets until resolved.
		assertSame(snapshot, data.getPendingSnapshot(snapshot.getId()));
		assertEquals(1, data.getPendingSnapshots().size());
		probes[0] = true;
		data.reset();
		assertArrayEquals(new boolean[] { false, true, false },
				snapshot.getExecutionData().get(0).getProbes());

		final ExecutionDataStore deliveredStore = new ExecutionDataStore();
		final SessionInfoStore deliveredSessions = new SessionInfoStore();
		snapshot.accept(deliveredStore, deliveredSessions);
		assertEquals(1, deliveredStore.getContents().size());
		assertArrayEquals(new boolean[] { false, true, false },
				deliveredStore.get(100L).getProbes());
		assertEquals("quiescent-ok",
				deliveredSessions.getInfos().get(0).getId());

		final CollectionOutcome outcome = data
				.acknowledgeDelivery(snapshot.getId());

		assertNull(data.getPendingSnapshot(snapshot.getId()));
		assertTrue(data.getPendingSnapshots().isEmpty());
		assertSame(snapshot, outcome.getSnapshot());
		assertEquals(DeliveryOutcome.DELIVERED, outcome.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.COMPLETE, outcome.getCompleteness());
		assertNull(outcome.getAffectedScope());
		assertNull(outcome.getFailure());
		assertTrue(outcome.isDelivered());
		assertTrue(outcome.isComplete());
		assertTrue(outcome.hasHits());
		assertTrue(outcome.isQuiescent());
	}

	@Test
	public void should_report_unknown_completeness_when_caller_did_not_establish_quiescence() {
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(101L), "TargetB", 2).getProbes();
		probes[0] = true;

		final ExecutionDataSnapshot snapshot = data.captureHitsAndReset(false,
				UncertaintyScope.INVOCATION);
		final CollectionOutcome outcome = data
				.acknowledgeDelivery(snapshot.getId());

		assertTrue(outcome.isDelivered());
		assertFalse(outcome.isComplete());
		assertFalse(outcome.isQuiescent());
		assertEquals(DeliveryOutcome.DELIVERED, outcome.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.UNKNOWN, outcome.getCompleteness());
		assertEquals(UncertaintyScope.JVM, outcome.getAffectedScope());
		assertNull(outcome.getFailure());
		assertArrayEquals(new boolean[] { true, false },
				outcome.getSnapshot().getExecutionData().get(0).getProbes());
	}

	@Test
	public void should_record_known_loss_as_incomplete_for_affected_scope_and_keep_snapshot_on_outcome() {
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(102L), "TargetC", 2).getProbes();
		probes[1] = true;

		final ExecutionDataSnapshot snapshot = data.captureHitsAndReset(true,
				UncertaintyScope.INVOCATION);
		final IOException cause = new IOException("disk full");

		final CollectionOutcome outcome = data.recordKnownLoss(snapshot.getId(),
				cause);

		assertNull(data.getPendingSnapshot(snapshot.getId()));
		assertTrue(data.getPendingSnapshots().isEmpty());
		assertSame(snapshot, outcome.getSnapshot());
		assertFalse(outcome.isDelivered());
		assertFalse(outcome.isComplete());
		assertEquals(DeliveryOutcome.FAILED_KNOWN_LOSS,
				outcome.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.INCOMPLETE,
				outcome.getCompleteness());
		assertEquals(UncertaintyScope.INVOCATION, outcome.getAffectedScope());
		assertSame(cause, outcome.getFailure());
		assertArrayEquals(new boolean[] { false, true },
				outcome.getSnapshot().getExecutionData().get(0).getProbes());
	}

	@Test
	public void should_record_uncertain_delivery_as_unknown_for_affected_scope() {
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(103L), "TargetD", 2).getProbes();
		probes[0] = true;

		final ExecutionDataSnapshot snapshot = data.captureHitsAndReset(true,
				UncertaintyScope.CONTAINER);
		final IOException cause = new IOException("connection reset");

		final CollectionOutcome outcome = data
				.recordUncertainDelivery(snapshot.getId(), cause);

		assertNull(data.getPendingSnapshot(snapshot.getId()));
		assertSame(snapshot, outcome.getSnapshot());
		assertFalse(outcome.isDelivered());
		assertFalse(outcome.isComplete());
		assertEquals(DeliveryOutcome.FAILED_UNCERTAIN,
				outcome.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.UNKNOWN, outcome.getCompleteness());
		assertEquals(UncertaintyScope.CONTAINER, outcome.getAffectedScope());
		assertSame(cause, outcome.getFailure());
	}

	@Test
	public void should_reject_double_resolution_and_unknown_snapshot_ids() {
		final ExecutionDataSnapshot snapshot = data.captureHitsAndReset(true);
		assertNotNull(data.acknowledgeDelivery(snapshot.getId()));

		try {
			data.acknowledgeDelivery(snapshot.getId());
			fail("IllegalStateException expected");
		} catch (final IllegalStateException expected) {
			// expected
		}
		try {
			data.recordKnownLoss(999L);
			fail("IllegalStateException expected");
		} catch (final IllegalStateException expected) {
			// expected
		}
		try {
			data.recordUncertainDelivery(999L);
			fail("IllegalStateException expected");
		} catch (final IllegalStateException expected) {
			// expected
		}
	}

	@Test
	public void should_distinguish_successful_zero_hit_collection_from_failed_collection() {
		data.setSessionId("zero-hit-session");
		data.getExecutionData(Long.valueOf(200L), "ColdTarget", 8);

		final ExecutionDataStore okStore = new ExecutionDataStore();
		final SessionInfoStore okSessions = new SessionInfoStore();
		final CollectionOutcome emptySuccess = data.collectHitsAndReset(okStore,
				okSessions, true);

		assertTrue(emptySuccess.isDelivered());
		assertTrue(emptySuccess.isComplete());
		assertFalse(emptySuccess.hasHits());
		assertEquals(DeliveryOutcome.DELIVERED,
				emptySuccess.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.COMPLETE,
				emptySuccess.getCompleteness());
		assertNull(emptySuccess.getAffectedScope());
		assertNull(emptySuccess.getFailure());
		assertTrue(okStore.getContents().isEmpty());
		assertEquals(1, okSessions.getInfos().size());
		assertTrue(data.getPendingSnapshots().isEmpty());

		// A consumer failure on a zero-hit collection must never look like an
		// empty success.
		final RuntimeException failure = new RuntimeException(
				"session sink failed");
		final CollectionOutcome emptyFailure = data.collectHitsAndReset(
				new ExecutionDataStore(), new ISessionInfoVisitor() {
					public void visitSessionInfo(final SessionInfo info) {
						throw failure;
					}
				}, true, UncertaintyScope.INVOCATION);

		assertFalse(emptyFailure.isDelivered());
		assertFalse(emptyFailure.isComplete());
		assertFalse(emptyFailure.hasHits());
		assertEquals(DeliveryOutcome.FAILED_UNCERTAIN,
				emptyFailure.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.UNKNOWN,
				emptyFailure.getCompleteness());
		assertEquals(UncertaintyScope.INVOCATION,
				emptyFailure.getAffectedScope());
		assertSame(failure, emptyFailure.getFailure());
		assertTrue(data.getPendingSnapshots().isEmpty());

		// Known loss and uncertain delivery on a zero-hit collection report
		// INCOMPLETE and UNKNOWN respectively, never COMPLETE.
		final ExecutionDataSnapshot zeroSnap = data.captureHitsAndReset(true,
				UncertaintyScope.INVOCATION);
		final CollectionOutcome knownLossEmpty = data
				.recordKnownLoss(zeroSnap.getId());
		assertFalse(knownLossEmpty.isDelivered());
		assertFalse(knownLossEmpty.isComplete());
		assertFalse(knownLossEmpty.hasHits());
		assertEquals(DeliveryOutcome.FAILED_KNOWN_LOSS,
				knownLossEmpty.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.INCOMPLETE,
				knownLossEmpty.getCompleteness());
		assertEquals(UncertaintyScope.INVOCATION,
				knownLossEmpty.getAffectedScope());
		assertNull(knownLossEmpty.getFailure());

		final ExecutionDataSnapshot zeroSnapUncertain = data
				.captureHitsAndReset(true, UncertaintyScope.INVOCATION);
		final CollectionOutcome uncertainEmpty = data
				.recordUncertainDelivery(zeroSnapUncertain.getId());
		assertFalse(uncertainEmpty.isDelivered());
		assertFalse(uncertainEmpty.isComplete());
		assertFalse(uncertainEmpty.hasHits());
		assertEquals(DeliveryOutcome.FAILED_UNCERTAIN,
				uncertainEmpty.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.UNKNOWN,
				uncertainEmpty.getCompleteness());
		assertEquals(UncertaintyScope.INVOCATION,
				uncertainEmpty.getAffectedScope());
		assertNull(uncertainEmpty.getFailure());
	}

	@Test
	public void should_keep_snapshot_available_and_record_failure_when_consumer_throws_after_clear() {
		data.setSessionId("failing-consumer");
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(201L), "HotTarget", 4)
				.getProbes();
		probes[0] = true;
		probes[3] = true;

		final RuntimeException consumerFailure = new RuntimeException(
				"I/O write failed");
		final CollectionOutcome outcome = data
				.collectHitsAndReset(new IExecutionDataVisitor() {
					public void visitClassExecution(final ExecutionData ed) {
						throw consumerFailure;
					}
				}, new SessionInfoStore(), true, UncertaintyScope.INVOCATION);

		// Live probes were cleared, failure was recorded (not an empty
		// success), and the immutable snapshot is still available on the
		// outcome for recovery.
		assertArrayEquals(new boolean[] { false, false, false, false }, probes);
		assertFalse(outcome.isDelivered());
		assertFalse(outcome.isComplete());
		assertTrue(outcome.hasHits());
		assertEquals(DeliveryOutcome.FAILED_UNCERTAIN,
				outcome.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.UNKNOWN, outcome.getCompleteness());
		assertEquals(UncertaintyScope.INVOCATION, outcome.getAffectedScope());
		assertSame(consumerFailure, outcome.getFailure());
		assertTrue(data.getPendingSnapshots().isEmpty());

		// Later mutations and reset do not corrupt the snapshot preserved on
		// the failed outcome.
		probes[1] = true;
		data.reset();
		final ExecutionDataStore recovered = new ExecutionDataStore();
		final SessionInfoStore recoveredSessions = new SessionInfoStore();
		outcome.getSnapshot().accept(recovered, recoveredSessions);
		assertEquals(1, recovered.getContents().size());
		assertArrayEquals(new boolean[] { true, false, false, true },
				recovered.get(201L).getProbes());
		assertEquals("failing-consumer",
				recoveredSessions.getInfos().get(0).getId());
	}

	@Test
	public void should_retain_pending_snapshot_for_retry_when_two_arg_consumer_or_error_fails() {
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(202L), "RetryTarget", 3)
				.getProbes();
		probes[2] = true;

		try {
			data.collectHitsAndReset(new IExecutionDataVisitor() {
				public void visitClassExecution(final ExecutionData ed) {
					throw new RuntimeException("transient failure");
				}
			}, new SessionInfoStore());
			fail("RuntimeException expected");
		} catch (final RuntimeException expected) {
			// expected
		}

		// Live array was cleared, but snapshot remains pending in RuntimeData.
		assertFalse(probes[2]);
		assertEquals(1, data.getPendingSnapshots().size());
		final ExecutionDataSnapshot retained = data.getPendingSnapshots()
				.iterator().next();
		assertArrayEquals(new boolean[] { false, false, true },
				retained.getExecutionData().get(0).getProbes());

		// Retry delivery to a healthy consumer and acknowledge.
		final ExecutionDataStore retryStore = new ExecutionDataStore();
		retained.accept(retryStore, new SessionInfoStore());
		assertArrayEquals(new boolean[] { false, false, true },
				retryStore.get(202L).getProbes());
		final CollectionOutcome retryOutcome = data
				.acknowledgeDelivery(retained.getId());
		assertTrue(retryOutcome.isDelivered());
		assertEquals(EvidenceCompleteness.UNKNOWN,
				retryOutcome.getCompleteness());
		assertTrue(data.getPendingSnapshots().isEmpty());

		// On java.lang.Error during 3-arg collectHitsAndReset, Error propagates
		// and snapshot stays retained in pendingSnapshots.
		probes[0] = true;
		final Error fatal = new AssertionError("fatal consumer error");
		try {
			data.collectHitsAndReset(new IExecutionDataVisitor() {
				public void visitClassExecution(final ExecutionData ed) {
					throw fatal;
				}
			}, new SessionInfoStore(), true);
			fail("Error expected");
		} catch (final Error caught) {
			assertSame(fatal, caught);
		}
		assertEquals(1, data.getPendingSnapshots().size());
		final ExecutionDataSnapshot retainedOnError = data.getPendingSnapshots()
				.iterator().next();
		final CollectionOutcome recorded = data
				.recordKnownLoss(retainedOnError.getId(), fatal);
		assertEquals(EvidenceCompleteness.INCOMPLETE,
				recorded.getCompleteness());
		assertTrue(data.getPendingSnapshots().isEmpty());
	}

	@Test
	public void should_preserve_broader_scope_and_validate_null_arguments_without_clearing() {
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(203L), "ScopeTarget", 2)
				.getProbes();
		probes[0] = true;

		try {
			data.captureHitsAndReset(true, null);
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
			// expected
		}
		try {
			data.collectHitsAndReset(null, new SessionInfoStore(), true);
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
			// expected
		}
		try {
			data.collectHitsAndReset(new ExecutionDataStore(), null, true);
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
			// expected
		}
		try {
			data.collectHitsAndReset(new ExecutionDataStore(),
					new SessionInfoStore(), true, null);
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
			// expected
		}
		assertTrue(probes[0]);

		// TEST_RUN scope stays TEST_RUN (not narrowed to JVM) when
		// non-quiescent.
		final CollectionOutcome runOutcome = data.collectHitsAndReset(
				new ExecutionDataStore(), new SessionInfoStore(), false,
				UncertaintyScope.TEST_RUN);
		assertEquals(EvidenceCompleteness.UNKNOWN,
				runOutcome.getCompleteness());
		assertEquals(UncertaintyScope.TEST_RUN, runOutcome.getAffectedScope());

		// Snapshot accept null guards
		try {
			runOutcome.getSnapshot().accept(null, new SessionInfoStore());
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
			// expected
		}
		try {
			runOutcome.getSnapshot().accept(new ExecutionDataStore(), null);
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
			// expected
		}

		assertTrue(runOutcome.getSnapshot().toString()
				.contains("ExecutionDataSnapshot["));
		assertTrue(runOutcome.toString().contains("CollectionOutcome["));
	}

	@Test
	public void should_preserve_observed_hit_and_report_unknown_when_write_races_between_copy_and_clear()
			throws Exception {
		final CountDownLatch copiedEntry = new CountDownLatch(1);
		final CountDownLatch racingWriteDone = new CountDownLatch(1);
		final AtomicBoolean injectedRace = new AtomicBoolean(false);

		final RuntimeData racingData = new RuntimeData() {
			@Override
			List<ExecutionData> collectStoreHitsAndReset() {
				final List<ExecutionData> snapshots = new ArrayList<ExecutionData>();
				for (final ExecutionData entry : store.getContents()) {
					if (entry.hasHits()) {
						final boolean[] copy = entry.getProbes().clone();
						if (injectedRace.compareAndSet(false, true)) {
							copiedEntry.countDown();
							awaitLatch(racingWriteDone);
						}
						entry.reset();
						snapshots.add(new ExecutionData(entry.getId(),
								entry.getName(), copy));
					}
				}
				return snapshots.isEmpty()
						? Collections.<ExecutionData> emptyList()
						: snapshots;
			}
		};

		final boolean[] probes = racingData
				.getExecutionData(Long.valueOf(300L), "CopyClearRace", 2)
				.getProbes();
		// Probe 0 is visible before collection starts.
		probes[0] = true;

		final ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			final Future<Void> writer = executor.submit(new Callable<Void>() {
				public Void call() throws Exception {
					assertTrue(copiedEntry.await(TIMEOUT_SECONDS,
							TimeUnit.SECONDS));
					// Force probe 1 write right between copy and clear.
					probes[1] = true;
					racingWriteDone.countDown();
					return null;
				}
			});

			final ExecutionDataStore consumerStore = new ExecutionDataStore();
			final SessionInfoStore sessions = new SessionInfoStore();
			final CollectionOutcome outcome = racingData.collectHitsAndReset(
					consumerStore, sessions, false,
					UncertaintyScope.INVOCATION);
			writer.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

			// Agrees with specs/tia_runtime.qnt
			// (bufferedWriteFlushesMidCollectRaceTest /
			// racing_write_unknown.itf.json):
			// - Observed hit (probe 0) is preserved in the snapshot.
			// - Racing write (probe 1) was wiped by reset.
			// - Outcome is DELIVERED with UNKNOWN completeness (never COMPLETE)
			// and affected scope widened to JVM.
			assertTrue(outcome.isDelivered());
			assertFalse(outcome.isComplete());
			assertFalse(outcome.isQuiescent());
			assertTrue(outcome.getSnapshot().isFromCleanInterval());
			assertEquals(DeliveryOutcome.DELIVERED,
					outcome.getDeliveryOutcome());
			assertEquals(EvidenceCompleteness.UNKNOWN,
					outcome.getCompleteness());
			assertEquals(UncertaintyScope.JVM, outcome.getAffectedScope());
			assertNull(outcome.getFailure());
			assertArrayEquals(new boolean[] { true, false },
					consumerStore.get(300L).getProbes());
			assertArrayEquals(new boolean[] { false, false }, probes);

			// Next quiescent collection sees no residual hits, but records that
			// the interval did not start cleanly after the non-quiescent reset.
			final ExecutionDataStore nextStore = new ExecutionDataStore();
			final CollectionOutcome nextOutcome = racingData
					.collectHitsAndReset(nextStore, new SessionInfoStore(),
							true, UncertaintyScope.INVOCATION);
			assertTrue(nextOutcome.isDelivered());
			assertTrue(nextOutcome.isComplete());
			assertFalse(nextOutcome.hasHits());
			assertFalse(nextOutcome.getSnapshot().isFromCleanInterval());
			assertEquals(UncertaintyScope.JVM, nextOutcome.getAffectedScope());
		} finally {
			racingWriteDone.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	public void should_preserve_observed_hits_and_carry_post_scan_write_into_next_interval_with_uncertainty()
			throws Exception {
		final CountDownLatch firstEntryScanned = new CountDownLatch(1);
		final CountDownLatch postScanWriteDone = new CountDownLatch(1);
		final AtomicBoolean injectedPostScanWrite = new AtomicBoolean(false);
		final AtomicReference<ExecutionData> firstScannedEntry = new AtomicReference<ExecutionData>();

		final RuntimeData racingData = new RuntimeData() {
			@Override
			List<ExecutionData> collectStoreHitsAndReset() {
				final List<ExecutionData> snapshots = new ArrayList<ExecutionData>();
				for (final ExecutionData entry : store.getContents()) {
					if (entry.hasHits()) {
						final boolean[] copy = entry.getProbes().clone();
						entry.reset();
						snapshots.add(new ExecutionData(entry.getId(),
								entry.getName(), copy));
						if (injectedPostScanWrite.compareAndSet(false, true)) {
							firstScannedEntry.set(entry);
							firstEntryScanned.countDown();
							awaitLatch(postScanWriteDone);
						}
					}
				}
				return snapshots.isEmpty()
						? Collections.<ExecutionData> emptyList()
						: snapshots;
			}
		};

		final boolean[] probesA = racingData
				.getExecutionData(Long.valueOf(310L), "ScannedFirstA", 2)
				.getProbes();
		final boolean[] probesB = racingData
				.getExecutionData(Long.valueOf(311L), "ScannedSecondB", 2)
				.getProbes();
		probesA[0] = true;
		probesB[0] = true;

		final ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			final Future<Void> writer = executor.submit(new Callable<Void>() {
				public Void call() throws Exception {
					assertTrue(firstEntryScanned.await(TIMEOUT_SECONDS,
							TimeUnit.SECONDS));
					// Force a write to the entry that was already scanned and
					// cleared while the second entry is still pending scan.
					firstScannedEntry.get().getProbes()[1] = true;
					postScanWriteDone.countDown();
					return null;
				}
			});

			final ExecutionDataStore firstStore = new ExecutionDataStore();
			final CollectionOutcome firstOutcome = racingData
					.collectHitsAndReset(firstStore, new SessionInfoStore(),
							false, UncertaintyScope.INVOCATION);
			writer.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

			// First collection preserves both observed hits and reports UNKNOWN
			// completeness at JVM scope.
			assertTrue(firstOutcome.isDelivered());
			assertFalse(firstOutcome.isComplete());
			assertEquals(EvidenceCompleteness.UNKNOWN,
					firstOutcome.getCompleteness());
			assertEquals(UncertaintyScope.JVM, firstOutcome.getAffectedScope());
			assertEquals(2, firstStore.getContents().size());
			assertArrayEquals(new boolean[] { true, false },
					firstStore.get(310L).getProbes());
			assertArrayEquals(new boolean[] { true, false },
					firstStore.get(311L).getProbes());

			// The post-scan write remains in the live array for the next
			// interval.
			final ExecutionData scannedFirst = firstScannedEntry.get();
			assertNotNull(scannedFirst);
			assertArrayEquals(new boolean[] { false, true },
					scannedFirst.getProbes());

			// Next quiescent collection captures the residual hit, clears live
			// probes completely, and marks the interval as non-clean with
			// JVM-scoped origin uncertainty (matching tia_runtime.qnt
			// fromCleanInterval / tia_runtime_attribution.qnt
			// hasUnquiescedResidual).
			final ExecutionDataStore secondStore = new ExecutionDataStore();
			final CollectionOutcome secondOutcome = racingData
					.collectHitsAndReset(secondStore, new SessionInfoStore(),
							true, UncertaintyScope.INVOCATION);
			assertTrue(secondOutcome.isDelivered());
			assertTrue(secondOutcome.isComplete());
			assertFalse(secondOutcome.getSnapshot().isFromCleanInterval());
			assertEquals(UncertaintyScope.JVM,
					secondOutcome.getAffectedScope());
			assertEquals(1, secondStore.getContents().size());
			assertArrayEquals(new boolean[] { false, true },
					secondStore.get(scannedFirst.getId()).getProbes());
			assertArrayEquals(new boolean[] { false, false },
					scannedFirst.getProbes());

			// Once a quiescent collection finishes, the subsequent interval
			// starts clean again.
			final CollectionOutcome thirdOutcome = racingData
					.collectHitsAndReset(new ExecutionDataStore(),
							new SessionInfoStore(), true,
							UncertaintyScope.INVOCATION);
			assertTrue(thirdOutcome.isComplete());
			assertTrue(thirdOutcome.getSnapshot().isFromCleanInterval());
			assertNull(thirdOutcome.getAffectedScope());
			assertFalse(thirdOutcome.hasHits());
		} finally {
			postScanWriteDone.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	public void should_preserve_observed_hits_and_report_unknown_during_concurrent_racing_collection()
			throws Exception {
		final boolean[] observedProbes = data
				.getExecutionData(Long.valueOf(400L), "ObservedTarget", 4)
				.getProbes();
		final boolean[] racingProbes = data
				.getExecutionData(Long.valueOf(401L), "RacingTarget", 64)
				.getProbes();

		final AtomicBoolean stop = new AtomicBoolean(false);
		final CountDownLatch writerRunning = new CountDownLatch(1);
		final ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			final Future<Void> writer = executor.submit(new Callable<Void>() {
				public Void call() {
					int idx = 0;
					writerRunning.countDown();
					while (!stop.get()) {
						racingProbes[idx % racingProbes.length] = true;
						idx++;
					}
					return null;
				}
			});
			assertTrue(writerRunning.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

			for (int cycle = 0; cycle < 50; cycle++) {
				observedProbes[cycle % observedProbes.length] = true;
				final ExecutionDataStore consumerStore = new ExecutionDataStore();
				final CollectionOutcome outcome = data.collectHitsAndReset(
						consumerStore, new SessionInfoStore(), false);

				assertTrue(outcome.isDelivered());
				assertFalse(outcome.isComplete());
				assertEquals(EvidenceCompleteness.UNKNOWN,
						outcome.getCompleteness());
				assertEquals(UncertaintyScope.JVM, outcome.getAffectedScope());
				final ExecutionData observed = consumerStore.get(400L);
				assertNotNull(observed);
				assertTrue(observed.getProbes()[cycle % observedProbes.length]);
			}

			stop.set(true);
			writer.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
			assertTrue(data.getPendingSnapshots().isEmpty());
		} finally {
			stop.set(true);
			executor.shutdownNow();
		}
	}

	@Test
	public void should_allow_lookup_and_reset_while_snapshot_is_pending_delivery() {
		final boolean[] probes1 = data
				.getExecutionData(Long.valueOf(500L), "PendingTarget1", 2)
				.getProbes();
		probes1[0] = true;

		final ExecutionDataSnapshot snap1 = data.captureHitsAndReset(true);
		assertSame(snap1, data.getPendingSnapshot(snap1.getId()));

		// While snap1 is pending delivery, another class lookup, probe write,
		// standalone reset, and a second capture all succeed without mutating
		// snap1.
		final boolean[] probes2 = data
				.getExecutionData(Long.valueOf(501L), "PendingTarget2", 2)
				.getProbes();
		probes2[1] = true;
		data.reset();
		probes2[0] = true;

		final ExecutionDataSnapshot snap2 = data.captureHitsAndReset(true);
		assertEquals(2, data.getPendingSnapshots().size());
		assertArrayEquals(new boolean[] { true, false },
				snap1.getExecutionData().get(0).getProbes());
		assertArrayEquals(new boolean[] { true, false },
				snap2.getExecutionData().get(0).getProbes());

		final CollectionOutcome out1 = data.acknowledgeDelivery(snap1.getId());
		final CollectionOutcome out2 = data.acknowledgeDelivery(snap2.getId());
		assertTrue(out1.isComplete());
		assertTrue(out2.isComplete());
		assertTrue(data.getPendingSnapshots().isEmpty());
	}

	private static void awaitLatch(final CountDownLatch latch) {
		try {
			assertTrue("Timed out waiting for forced race latch",
					latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
		} catch (final InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new AssertionError(e);
		}
	}

}
