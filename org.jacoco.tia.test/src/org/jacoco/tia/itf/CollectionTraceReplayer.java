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
package org.jacoco.tia.itf;

import static org.jacoco.tia.itf.RuntimeReplaySupport.changedVariables;
import static org.jacoco.tia.itf.RuntimeReplaySupport.createProbeFixture;
import static org.jacoco.tia.itf.RuntimeReplaySupport.createTiaAgent;
import static org.jacoco.tia.itf.RuntimeReplaySupport.decodeCompleteness;
import static org.jacoco.tia.itf.RuntimeReplaySupport.decodeDeliveryOutcome;
import static org.jacoco.tia.itf.RuntimeReplaySupport.decodeIntSet;
import static org.jacoco.tia.itf.RuntimeReplaySupport.decodeProbeHitSet;
import static org.jacoco.tia.itf.RuntimeReplaySupport.extractLiveHits;
import static org.jacoco.tia.itf.RuntimeReplaySupport.extractSnapshotHits;
import static org.jacoco.tia.itf.RuntimeReplaySupport.requireChangedSubset;
import static org.jacoco.tia.itf.RuntimeReplaySupport.requireSchemaVars;
import static org.jacoco.tia.itf.RuntimeReplaySupport.setDifference;
import static org.jacoco.tia.itf.RuntimeReplaySupport.singleElement;
import static org.jacoco.tia.itf.RuntimeReplaySupport.variantTag;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassHits;
import org.jacoco.agent.rt.TiaClassLayoutProvenance;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaCollectionStatus;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.agent.rt.TiaEvidenceSnapshot;
import org.jacoco.agent.rt.TiaUncertaintyScope;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.itf.RuntimeReplaySupport.ModelProbeHit;
import org.jacoco.tia.itf.RuntimeReplaySupport.ProbeFixture;

/**
 * Replays Quint/Apalache ITF traces from {@code specs/tia_runtime.qnt} (#25)
 * and the rejected-design counterexample model
 * {@code specs/tia_runtime_dirty_init.qnt} against the real {@link RuntimeData}
 * and {@link ITiaAgent} SPI.
 */
final class CollectionTraceReplayer {

	private static final String RUN_ID = "collection-trace-replay";

	private static final Set<String> RUNTIME_REQUIRED_VARS = Set.of("sessionId",
			"loadedClasses", "liveProbes", "writers", "collector", "resetter",
			"consumer", "storeLockHolder", "consumerLockHolder",
			"pendingSnapshots", "createdIds", "resolvedIds",
			"immutableSnapshotHits", "lastDelivery", "cleanInterval",
			"justCompletedQuiescentReset");

	private static final Set<String> DIRTY_INIT_REQUIRED_VARS = Set.of(
			"loadedClasses", "dirtyClasses", "liveProbes", "writerPhase",
			"cachedClasses", "cachedBeforeReset", "writeBuffer",
			"nextSnapshotId", "snapshots", "cleanInterval",
			"justCompletedQuiescentReset");

	private CollectionTraceReplayer() {
	}

	/**
	 * Replays a {@code tia_runtime} ITF trace through {@link RuntimeData} and
	 * {@link ITiaAgent}, asserting observed hits, session metadata, pending
	 * snapshot retention, live probe reclamation, scope, and completeness after
	 * each relevant step.
	 *
	 * @param trace
	 *            decoded {@code tia_runtime} ITF trace
	 * @return ordered list of mapped action names executed during replay
	 */
	static List<String> replayRuntimeTrace(final ItfTrace trace) {
		Objects.requireNonNull(trace, "trace must not be null");
		requireSchemaVars(trace, RUNTIME_REQUIRED_VARS, "tia_runtime");

		final ProbeMappingCache cache = new ProbeMappingCache();
		final Map<Integer, ProbeFixture> fixtures = Map.of(Integer.valueOf(1),
				createProbeFixture("org/jacoco/tia/itf/ReplayClass1", 2, cache),
				Integer.valueOf(2), createProbeFixture(
						"org/jacoco/tia/itf/ReplayClass2", 2, cache));
		final Map<Long, Integer> classIdToModelClass = new LinkedHashMap<>();
		for (final Map.Entry<Integer, ProbeFixture> e : fixtures.entrySet()) {
			classIdToModelClass.put(Long.valueOf(e.getValue().classId()),
					e.getKey());
		}

		final RuntimeData runtimeData = new RuntimeData();
		final ITiaAgent agent = createTiaAgent(runtimeData, "jvm-1", false);
		final ItfState initial = trace.state(0);
		agent.setSessionId(sessionName(initial.value("sessionId").asInt()));

		final Map<Integer, boolean[]> liveArrays = new LinkedHashMap<>();
		final Map<Integer, Map<Integer, boolean[]>> writerCachedArrays = new LinkedHashMap<>();
		final Map<Integer, Map<Integer, boolean[]>> writerLastCachedArrays = new LinkedHashMap<>();
		final List<ModelProbeHit> deferredPostCollectFlushes = new ArrayList<>();
		final List<String> executedActions = new ArrayList<>();

		TiaEvidenceSnapshot activeDeliverySnapshot = null;
		Set<ModelProbeHit> listenerObservedHits = null;

		assertEquals(Set.of(), decodeIntSet(initial.value("loadedClasses")),
				"State 0 loadedClasses must start empty");
		assertEquals(Set.of(), decodeProbeHitSet(initial.value("liveProbes")),
				"State 0 liveProbes must start empty");

		for (int i = 1;i<trace.size();i++) {
			final ItfState prev = trace.state(i - 1);
			final ItfState curr = trace.state(i);
			final RuntimeAction action = classifyRuntimeAction(prev, curr, i);
			executedActions.add(action.describe());

			switch (action) {
			case SetSessionId(final int newSid) -> {
				agent.setSessionId(sessionName(newSid));
				assertEquals(sessionName(newSid), agent.getSessionId(),
						"Step " + i + ": sessionId mismatch");
			}
			case WriterRequestLookup ignored -> {
				// Pre-lock lookup intent; store state unchanged.
			}
			case WriterCompleteLookup(final int writerId, final int cls) -> {
				final ProbeFixture fixture = fixtureFor(fixtures, cls);
				if (!liveArrays.containsKey(Integer.valueOf(cls))) {
					runtimeData.recordProbeLayout(fixture.layoutInfo());
				}
				final boolean[] probes = runtimeData
						.getExecutionData(Long.valueOf(fixture.classId()),
								fixture.vmClassName(), fixture.totalProbes())
						.getProbes();
				liveArrays.put(Integer.valueOf(cls), probes);
				writerCachedArrays
						.computeIfAbsent(Integer.valueOf(writerId),
								k -> new LinkedHashMap<>())
						.put(Integer.valueOf(cls), probes);
				writerLastCachedArrays
						.computeIfAbsent(Integer.valueOf(writerId),
								k -> new LinkedHashMap<>())
						.put(Integer.valueOf(cls), probes);
				assertEquals(decodeIntSet(curr.value("loadedClasses")),
						liveArrays.keySet(),
						"Step " + i + ": loaded classes mismatch");
			}
			case WriterEnterLoadedClass(final int writerId, final int cls) -> {
				final boolean[] existing = liveArrays.get(Integer.valueOf(cls));
				assertNotNull(existing, "Step " + i
						+ ": lock-free entry requires already-loaded class "
						+ cls);
				writerCachedArrays
						.computeIfAbsent(Integer.valueOf(writerId),
								k -> new LinkedHashMap<>())
						.put(Integer.valueOf(cls), existing);
				writerLastCachedArrays
						.computeIfAbsent(Integer.valueOf(writerId),
								k -> new LinkedHashMap<>())
						.put(Integer.valueOf(cls), existing);
			}
			case WriterBufferProbeWrite ignored -> {
				// Weak-memory buffered write: not yet flushed to boolean[].
				assertEquals(decodeProbeHitSet(curr.value("liveProbes")),
						extractLiveHits(liveArrays, fixtures), "Step " + i
								+ ": buffered write must not appear in liveProbes before flush");
			}
			case WriterFlushProbeWrite(final int writerId, final ModelProbeHit hit) -> {
				final boolean[] cached = lookupCachedArray(writerCachedArrays,
						writerLastCachedArrays, writerId, hit.cls());
				assertSame(liveArrays.get(Integer.valueOf(hit.cls())), cached,
						"Step " + i
								+ ": writer must write through cached live probe array reference");
				final ItfValue.RecordVal prevCollector = prev.value("collector")
						.asRecord();
				final String colPhase = variantTag(prevCollector.field("phase"),
						"collector.phase");
				final Set<Integer> remaining = decodeIntSet(
						prevCollector.field("remainingClasses"));
				final int clearingClass = prevCollector.field("clearingClass")
						.asInt();

				if ("CClearing".equals(colPhase)
						&& hit.cls() == clearingClass) {
					// Racing flush landed between read and clear of this class:
					// it was missed by scan and wiped by in-place clear.
				} else if (("CScanning".equals(colPhase)
						|| "CClearing".equals(colPhase))
						&& !remaining.contains(Integer.valueOf(hit.cls()))) {
					// Flush landed after this class was already cleared:
					// apply immediately after fused captureHitsAndReset.
					deferredPostCollectFlushes.add(hit);
				} else {
					final ProbeFixture fixture = fixtureFor(fixtures,
							hit.cls());
					cached[fixture.indexOf(hit.probe())] = true;
					assertEquals(decodeProbeHitSet(curr.value("liveProbes")),
							extractLiveHits(liveArrays, fixtures), "Step " + i
									+ ": flushed probe must be visible in liveProbes");
				}
			}
			case WriterExitFrame(final int writerId) -> {
				final Map<Integer, boolean[]> active = writerCachedArrays
						.get(Integer.valueOf(writerId));
				if (active != null) {
					active.clear();
				}
			}
			case CollectRequestLock ignored -> {
				// Pre-lock collector wait.
			}
			case CollectAcquireLock ignored -> {
				// Lock acquired; scan begins.
			}
			case CollectScanClass ignored -> {
				// Single-pass scan occurs atomically inside
				// captureHitsAndReset.
			}
			case CollectClearClass ignored -> {
				// Single-pass clear occurs atomically inside
				// captureHitsAndReset.
			}
			case CollectFinishAndReleaseLock(final long expectedSnapId, final boolean wasQuiescent, final boolean fromCleanInterval) -> {
				final TiaCollectionRequest req = TiaCollectionRequest.builder()
						.quiescent(wasQuiescent).scope(TiaUncertaintyScope.JVM)
						.testRunId(RUN_ID).build();
				final TiaEvidenceSnapshot snap = agent.captureHitsAndReset(req);

				for (final ModelProbeHit deferred : deferredPostCollectFlushes) {
					final ProbeFixture fixture = fixtureFor(fixtures,
							deferred.cls());
					liveArrays.get(Integer.valueOf(deferred.cls()))[fixture
							.indexOf(deferred.probe())] = true;
				}
				deferredPostCollectFlushes.clear();

				assertEquals(expectedSnapId, snap.getSnapshotId(),
						"Step " + i + ": snapshot ID mismatch");
				assertEquals(wasQuiescent, snap.getMetadata().isQuiescent(),
						"Step " + i + ": snapshot quiescence mismatch");
				assertEquals(fromCleanInterval,
						snap.getMetadata().isFromCleanInterval(),
						"Step " + i + ": snapshot fromCleanInterval mismatch");
				assertEquals(sessionName(curr.value("sessionId").asInt()),
						snap.getMetadata().getSessionId(),
						"Step " + i + ": snapshot sessionId mismatch");

				final ItfValue.RecordVal expectedSnapRec = findSnapshotById(
						curr.value("pendingSnapshots"), expectedSnapId, i);
				final Set<ModelProbeHit> expectedSnapHits = decodeProbeHitSet(
						expectedSnapRec.field("hits"));
				final Set<ModelProbeHit> actualSnapHits = extractSnapshotHits(
						snap, classIdToModelClass, fixtures);
				assertEquals(expectedSnapHits, actualSnapHits,
						"Step " + i + ": captured snapshot hits mismatch");

				// Verify unhit classes were skipped from snapshot classHits.
				final Set<Integer> expectedHitClasses = new LinkedHashSet<>();
				for (final ModelProbeHit h : expectedSnapHits) {
					expectedHitClasses.add(Integer.valueOf(h.cls()));
				}
				assertEquals(expectedHitClasses.size(), snap.getHitClassCount(),
						"Step " + i
								+ ": unhit classes must be skipped from snapshot");

				assertPendingSnapshotsMatch(agent, curr, classIdToModelClass,
						fixtures, i);
				assertEquals(decodeProbeHitSet(curr.value("liveProbes")),
						extractLiveHits(liveArrays, fixtures),
						"Step " + i + ": live probes after reset mismatch");
				if (curr.value("justCompletedQuiescentReset").asBoolean()) {
					assertTrue(extractLiveHits(liveArrays, fixtures).isEmpty(),
							"Step " + i
									+ ": quiescent reset must leave zero stale bits");
				}
			}
			case ResetRequestLock ignored -> {
				// Pre-lock reset wait.
			}
			case ResetAcquireLock ignored -> {
				// Reset lock acquired.
			}
			case ResetClearAndReleaseLock ignored -> {
				runtimeData.reset();
				assertEquals(decodeProbeHitSet(curr.value("liveProbes")),
						extractLiveHits(liveArrays, fixtures),
						"Step " + i + ": live probes after reset() mismatch");
				assertPendingSnapshotsMatch(agent, curr, classIdToModelClass,
						fixtures, i);
			}
			case ConsumerStartDelivery(final long snapId) -> {
				activeDeliverySnapshot = agent.getPendingSnapshot(snapId);
				assertNotNull(activeDeliverySnapshot, "Step " + i
						+ ": pending snapshot " + snapId
						+ " must remain retained until delivery completes");
				final List<TiaClassHits> observedByListener = new ArrayList<>();
				activeDeliverySnapshot.accept(new ITiaEvidenceListener() {
					@Override
					public void onCollectionStart(
							final TiaEvidenceMetadata metadata) {
						assertEquals(snapId, metadata.getSnapshotId());
					}

					@Override
					public void onClassHits(final long classId,
							final String className, final boolean[] probes,
							final TiaClassLayoutProvenance layoutProvenance) {
						observedByListener.add(new TiaClassHits(classId,
								className, probes, layoutProvenance));
					}

					@Override
					public void onCollectionEnd(
							final TiaEvidenceMetadata metadata) {
						assertEquals(snapId, metadata.getSnapshotId());
					}
				});
				final TiaEvidenceSnapshot deliveredView = new TiaEvidenceSnapshot(
						activeDeliverySnapshot.getMetadata(),
						observedByListener);
				listenerObservedHits = extractSnapshotHits(deliveredView,
						classIdToModelClass, fixtures);
				final Set<ModelProbeHit> expectedActiveHits = decodeProbeHitSet(
						curr.value("consumer").asRecord().field("activeSnap")
								.asRecord().field("hits"));
				assertEquals(expectedActiveHits, listenerObservedHits,
						"Step " + i + ": listener observed hits mismatch");
			}
			case ConsumerRequestLookup ignored -> {
				// Consumer callback requesting lookup under ConsumerLock.
			}
			case ConsumerCompleteLookup(final int cls) -> {
				final ProbeFixture fixture = fixtureFor(fixtures, cls);
				if (!liveArrays.containsKey(Integer.valueOf(cls))) {
					runtimeData.recordProbeLayout(fixture.layoutInfo());
				}
				final boolean[] probes = runtimeData
						.getExecutionData(Long.valueOf(fixture.classId()),
								fixture.vmClassName(), fixture.totalProbes())
						.getProbes();
				liveArrays.put(Integer.valueOf(cls), probes);
				assertEquals(decodeIntSet(curr.value("loadedClasses")),
						liveArrays.keySet(), "Step " + i
								+ ": loadedClasses mismatch after consumer callback lookup");
			}
			case ConsumerFinishSuccess(final long snapId) -> {
				assertNotNull(activeDeliverySnapshot,
						"Step " + i + ": missing active delivery snapshot");
				final TiaCollectionOutcome outcome = agent
						.acknowledgeDelivery(snapId);
				assertDeliveryOutcomeMatches(outcome, curr,
						TiaDeliveryOutcome.DELIVERED, listenerObservedHits,
						classIdToModelClass, fixtures, i);
				assertPendingSnapshotsMatch(agent, curr, classIdToModelClass,
						fixtures, i);
				activeDeliverySnapshot = null;
				listenerObservedHits = null;
			}
			case ConsumerFailKnownLoss(final long snapId) -> {
				assertNotNull(activeDeliverySnapshot,
						"Step " + i + ": missing active delivery snapshot");
				final TiaCollectionOutcome outcome = agent.recordKnownLoss(
						snapId, new IOException("trace-known-loss"));
				assertDeliveryOutcomeMatches(outcome, curr,
						TiaDeliveryOutcome.FAILED_KNOWN_LOSS,
						listenerObservedHits, classIdToModelClass, fixtures, i);
				assertPendingSnapshotsMatch(agent, curr, classIdToModelClass,
						fixtures, i);
				activeDeliverySnapshot = null;
				listenerObservedHits = null;
			}
			case ConsumerFailUncertain(final long snapId) -> {
				assertNotNull(activeDeliverySnapshot,
						"Step " + i + ": missing active delivery snapshot");
				final TiaCollectionOutcome outcome = agent
						.recordUncertainDelivery(snapId,
								new IOException("trace-uncertain-delivery"));
				assertDeliveryOutcomeMatches(outcome, curr,
						TiaDeliveryOutcome.FAILED_UNCERTAIN,
						listenerObservedHits, classIdToModelClass, fixtures, i);
				assertPendingSnapshotsMatch(agent, curr, classIdToModelClass,
						fixtures, i);
				activeDeliverySnapshot = null;
				listenerObservedHits = null;
			}
			}
		}

		return List.copyOf(executedActions);
	}

	/**
	 * Replays a rejected-design counterexample trace from
	 * {@code specs/tia_runtime_dirty_init.qnt} against real {@link RuntimeData}
	 * and {@link ITiaAgent}, proving the Java implementation does NOT reproduce
	 * the counterexample's hit loss or stale probe reclamation violation.
	 *
	 * @param trace
	 *            decoded {@code tia_runtime_dirty_init} ITF trace
	 * @return ordered list of mapped action names executed during replay
	 */
	static List<String> replayRejectedDirtyInitTrace(final ItfTrace trace) {
		Objects.requireNonNull(trace, "trace must not be null");
		requireSchemaVars(trace, DIRTY_INIT_REQUIRED_VARS,
				"tia_runtime_dirty_init");

		final ProbeMappingCache cache = new ProbeMappingCache();
		final ProbeFixture class1 = createProbeFixture(
				"org/jacoco/tia/itf/DirtyInitTarget1", 2, cache);
		final Map<Integer, ProbeFixture> fixtures = Map.of(Integer.valueOf(1),
				class1);
		final Map<Long, Integer> classIdToModelClass = Map
				.of(Long.valueOf(class1.classId()), Integer.valueOf(1));

		final RuntimeData runtimeData = new RuntimeData();
		final ITiaAgent agent = createTiaAgent(runtimeData, "jvm-dirty-init",
				false);
		agent.setSessionId("session-dirty-init");

		final Map<Integer, boolean[]> liveArrays = new LinkedHashMap<>();
		boolean[] cachedFrameArray = null;
		final List<String> executedActions = new ArrayList<>();
		boolean sawRejectedViolationPrevented = false;

		for (int i = 1;i<trace.size();i++) {
			final ItfState prev = trace.state(i - 1);
			final ItfState curr = trace.state(i);
			final DirtyInitAction action = classifyDirtyInitAction(prev, curr,
					i);
			executedActions.add(action.describe());

			switch (action) {
			case WriterAccessArray(final int cls) -> {
				final ProbeFixture fixture = fixtureFor(fixtures, cls);
				if (!liveArrays.containsKey(Integer.valueOf(cls))) {
					runtimeData.recordProbeLayout(fixture.layoutInfo());
				}
				cachedFrameArray = runtimeData
						.getExecutionData(Long.valueOf(fixture.classId()),
								fixture.vmClassName(), fixture.totalProbes())
						.getProbes();
				liveArrays.put(Integer.valueOf(cls), cachedFrameArray);
			}
			case DirtyInitBufferWrite ignored -> {
				// Buffered in store buffer; not yet visible.
			}
			case DirtyInitFlushWrite(final ModelProbeHit hit) -> {
				assertNotNull(cachedFrameArray,
						"Step " + i + ": cached probe array must exist");
				final ProbeFixture fixture = fixtureFor(fixtures, hit.cls());
				// Write directly through the cached boolean[] reference WITHOUT
				// re-calling getExecutionData (reproducing the cached-frame
				// write across Reset that broke dirty-at-$jacocoInit).
				cachedFrameArray[fixture.indexOf(hit.probe())] = true;
			}
			case DirtyInitExitFrame ignored -> {
				// Frame exits; buffered writes (if any) still target the cached
				// array reference on flush.
			}
			case CollectDirtyAndReset(final long snapId) -> {
				final ItfValue snapVal = curr.value("snapshots").asMap()
						.get(ItfValue.of(snapId));
				if (snapVal == null) {
					throw new UnmappedTraceActionException("Step " + i
							+ ": missing snapshot " + snapId + " in snapshots");
				}
				final ItfValue.RecordVal traceSnap = snapVal.asRecord();
				final boolean wasQuiescent = traceSnap.field("wasQuiescent")
						.asBoolean();
				final Set<ModelProbeHit> visibleAtStart = decodeProbeHitSet(
						traceSnap.field("visibleAtStart"));
				final Set<ModelProbeHit> rejectedHits = decodeProbeHitSet(
						traceSnap.field("hits"));
				final Set<ModelProbeHit> rejectedLiveAfter = decodeProbeHitSet(
						curr.value("liveProbes"));

				final List<TiaClassHits> delivered = new ArrayList<>();
				final TiaCollectionOutcome outcome = agent.collectHitsAndReset(
						TiaCollectionRequest.builder().quiescent(wasQuiescent)
								.scope(TiaUncertaintyScope.JVM)
								.testRunId("rejected-dirty-init-replay")
								.build(),
						new ITiaEvidenceListener() {
							@Override
							public void onCollectionStart(
									final TiaEvidenceMetadata metadata) {
							}

							@Override
							public void onClassHits(final long classId,
									final String className,
									final boolean[] probes,
									final TiaClassLayoutProvenance layout) {
								delivered.add(new TiaClassHits(classId,
										className, probes, layout));
							}

							@Override
							public void onCollectionEnd(
									final TiaEvidenceMetadata metadata) {
							}
						});

				assertTrue(outcome.isCollectionSucceeded());
				assertTrue(outcome.isDelivered());
				final TiaEvidenceSnapshot deliveredSnap = new TiaEvidenceSnapshot(
						outcome.getMetadata(), delivered);
				final Set<ModelProbeHit> actualHits = extractSnapshotHits(
						deliveredSnap, classIdToModelClass, fixtures);
				final Set<ModelProbeHit> actualLiveAfter = extractLiveHits(
						liveArrays, fixtures);

				// Our implementation MUST preserve both invariants that the
				// rejected dirty-init model violated:
				if (wasQuiescent) {
					// 1. quiescentCollectionLossless holds
					assertEquals(visibleAtStart, actualHits, "Step " + i
							+ ": Java implementation must capture all visible hits at quiescent collection");
					// 2. quiescentReclamation holds (zero stale bits)
					assertEquals(Set.of(), actualLiveAfter, "Step " + i
							+ ": Java implementation must leave zero stale probe bits after quiescent reset");
					assertEquals(TiaEvidenceCompleteness.COMPLETE,
							outcome.getCompleteness());

					if (!rejectedHits.equals(visibleAtStart)
							|| !rejectedLiveAfter.isEmpty()) {
						sawRejectedViolationPrevented = true;
						assertFalse(actualHits.equals(rejectedHits), "Step " + i
								+ ": Java implementation reproduced the rejected dirty-init hit loss");
						assertFalse(actualLiveAfter.equals(rejectedLiveAfter),
								"Step " + i
										+ ": Java implementation reproduced the rejected dirty-init stale bit");
					}
				} else {
					assertEquals(visibleAtStart, actualHits, "Step " + i
							+ ": non-quiescent collection must capture visible hits");
					assertEquals(TiaEvidenceCompleteness.UNKNOWN,
							outcome.getCompleteness());
				}
			}
			}
		}

		assertTrue(sawRejectedViolationPrevented,
				"Rejected dirty-init trace did not reach a counterexample step violating losslessness/reclamation");
		return List.copyOf(executedActions);
	}

	// =========================================================================
	// Assertions
	// =========================================================================

	private static void assertPendingSnapshotsMatch(final ITiaAgent agent,
			final ItfState state, final Map<Long, Integer> classIdToModelClass,
			final Map<Integer, ProbeFixture> fixtures, final int stepIndex) {
		final Set<ItfValue> tracePending = state.value("pendingSnapshots")
				.asSet();
		final Map<Long, Set<ModelProbeHit>> expectedPending = new LinkedHashMap<>();
		for (final ItfValue elem : tracePending) {
			final ItfValue.RecordVal rec = elem.asRecord();
			expectedPending.put(Long.valueOf(rec.field("id").asLong()),
					decodeProbeHitSet(rec.field("hits")));
		}

		final Map<Long, Set<ModelProbeHit>> actualPending = new LinkedHashMap<>();
		for (final TiaEvidenceSnapshot snap : agent.getPendingSnapshots()) {
			actualPending.put(Long.valueOf(snap.getSnapshotId()),
					extractSnapshotHits(snap, classIdToModelClass, fixtures));
		}
		assertEquals(expectedPending, actualPending,
				"Step " + stepIndex + ": pendingSnapshots mismatch");

		final Map<ItfValue, ItfValue> immutableHits = state
				.value("immutableSnapshotHits").asMap();
		for (final Map.Entry<Long, Set<ModelProbeHit>> e : expectedPending
				.entrySet()) {
			final ItfValue traceImmutable = immutableHits
					.get(ItfValue.of(e.getKey().longValue()));
			assertNotNull(traceImmutable,
					"Step " + stepIndex
							+ ": missing immutableSnapshotHits entry for "
							+ e.getKey());
			assertEquals(decodeProbeHitSet(traceImmutable), e.getValue(),
					"Step " + stepIndex
							+ ": pending snapshot diverged from immutableSnapshotHits");
		}
	}

	private static void assertDeliveryOutcomeMatches(
			final TiaCollectionOutcome outcome, final ItfState curr,
			final TiaDeliveryOutcome expectedDelivery,
			final Set<ModelProbeHit> listenerObservedHits,
			final Map<Long, Integer> classIdToModelClass,
			final Map<Integer, ProbeFixture> fixtures, final int stepIndex) {
		final ItfValue.RecordVal lastDelivery = curr.value("lastDelivery")
				.asRecord();
		final long expectedId = lastDelivery.field("id").asLong();
		final int expectedSession = lastDelivery.field("sessionId").asInt();
		final boolean expectedQuiescent = lastDelivery.field("wasQuiescent")
				.asBoolean();
		final Set<ModelProbeHit> expectedHits = decodeProbeHitSet(
				lastDelivery.field("hits"));
		final TiaDeliveryOutcome traceDelivery = decodeDeliveryOutcome(
				lastDelivery.field("outcome"), "lastDelivery.outcome");
		final TiaEvidenceCompleteness expectedCompleteness = decodeCompleteness(
				lastDelivery.field("completeness"),
				"lastDelivery.completeness");

		assertEquals(expectedDelivery, traceDelivery,
				"Step " + stepIndex + ": trace delivery outcome mismatch");
		assertEquals(expectedDelivery, outcome.getDeliveryOutcome(),
				"Step " + stepIndex + ": SPI delivery outcome mismatch");
		assertEquals(expectedCompleteness, outcome.getCompleteness(),
				"Step " + stepIndex + ": SPI completeness mismatch");
		assertEquals(expectedId, outcome.getMetadata().getSnapshotId(),
				"Step " + stepIndex + ": delivered snapshotId mismatch");
		assertEquals(sessionName(expectedSession),
				outcome.getMetadata().getSessionId(),
				"Step " + stepIndex + ": delivered sessionId mismatch");
		assertEquals(expectedQuiescent, outcome.isQuiescent(),
				"Step " + stepIndex + ": delivered quiescence mismatch");

		assertNotNull(outcome.getSnapshot(), "Step " + stepIndex
				+ ": snapshot must remain accessible on outcome");
		final Set<ModelProbeHit> actualHits = extractSnapshotHits(
				outcome.getSnapshot(), classIdToModelClass, fixtures);
		assertEquals(expectedHits, actualHits,
				"Step " + stepIndex + ": outcome snapshot hits mismatch");
		assertEquals(expectedHits, listenerObservedHits,
				"Step " + stepIndex + ": listener hits mismatch");

		if (expectedCompleteness == TiaEvidenceCompleteness.COMPLETE
				&& outcome.getMetadata().isFromCleanInterval()) {
			assertNull(outcome.getAffectedScope(), "Step " + stepIndex
					+ ": clean complete outcome must have null affectedScope");
			assertEquals(TiaCollectionStatus.COMPLETE,
					outcome.getCollectionStatus());
		} else {
			assertEquals(TiaUncertaintyScope.JVM, outcome.getAffectedScope(),
					"Step " + stepIndex
							+ ": non-clean or non-complete outcome must scope to JVM");
		}
	}

	private static boolean[] lookupCachedArray(
			final Map<Integer, Map<Integer, boolean[]>> activeCached,
			final Map<Integer, Map<Integer, boolean[]>> lastCached,
			final int writerId, final int cls) {
		final Map<Integer, boolean[]> active = activeCached
				.get(Integer.valueOf(writerId));
		if (active != null && active.containsKey(Integer.valueOf(cls))) {
			return active.get(Integer.valueOf(cls));
		}
		final Map<Integer, boolean[]> last = lastCached
				.get(Integer.valueOf(writerId));
		if (last != null && last.containsKey(Integer.valueOf(cls))) {
			return last.get(Integer.valueOf(cls));
		}
		throw new IllegalStateException("Writer " + writerId
				+ " has no cached probe array for class " + cls);
	}

	private static ProbeFixture fixtureFor(
			final Map<Integer, ProbeFixture> fixtures, final int cls) {
		final ProbeFixture fixture = fixtures.get(Integer.valueOf(cls));
		if (fixture == null) {
			throw new UnmappedTraceActionException(
					"Unmapped class identifier in trace: " + cls);
		}
		return fixture;
	}

	private static ItfValue.RecordVal findSnapshotById(
			final ItfValue pendingSnapshots, final long snapId,
			final int stepIndex) {
		for (final ItfValue elem : pendingSnapshots.asSet()) {
			final ItfValue.RecordVal rec = elem.asRecord();
			if (rec.field("id").asLong() == snapId) {
				return rec;
			}
		}
		throw new AssertionError("Step " + stepIndex + ": expected snapshot id "
				+ snapId + " in pendingSnapshots");
	}

	private static String sessionName(final int sid) {
		return "session-" + sid;
	}

	// =========================================================================
	// Strict Action Classification: tia_runtime
	// =========================================================================

	private sealed interface RuntimeAction {
		String describe();
	}

	private record SetSessionId(int newSid) implements RuntimeAction {
		@Override
		public String describe() {
			return "setSessionId(" + newSid + ")";
		}
	}

	private record WriterRequestLookup(int writerId,
			int cls) implements RuntimeAction {
		@Override
		public String describe() {
			return "writerRequestLookup(" + writerId + "," + cls + ")";
		}
	}

	private record WriterCompleteLookup(int writerId,
			int cls) implements RuntimeAction {
		@Override
		public String describe() {
			return "writerCompleteLookup(" + writerId + "," + cls + ")";
		}
	}

	private record WriterEnterLoadedClass(int writerId,
			int cls) implements RuntimeAction {
		@Override
		public String describe() {
			return "writerEnterLoadedClass(" + writerId + "," + cls + ")";
		}
	}

	private record WriterBufferProbeWrite(int writerId,
			ModelProbeHit hit) implements RuntimeAction {
		@Override
		public String describe() {
			return "writerBufferProbeWrite(" + writerId + "," + hit.cls() + ","
					+ hit.probe() + ")";
		}
	}

	private record WriterFlushProbeWrite(int writerId,
			ModelProbeHit hit) implements RuntimeAction {
		@Override
		public String describe() {
			return "writerFlushProbeWrite(" + writerId + "," + hit.cls() + ","
					+ hit.probe() + ")";
		}
	}

	private record WriterExitFrame(int writerId) implements RuntimeAction {
		@Override
		public String describe() {
			return "writerExitFrame(" + writerId + ")";
		}
	}

	private record CollectRequestLock() implements RuntimeAction {
		@Override
		public String describe() {
			return "collectRequestLock";
		}
	}

	private record CollectAcquireLock() implements RuntimeAction {
		@Override
		public String describe() {
			return "collectAcquireLock";
		}
	}

	private record CollectScanClass(int cls) implements RuntimeAction {
		@Override
		public String describe() {
			return "collectScanClass(" + cls + ")";
		}
	}

	private record CollectClearClass(int cls) implements RuntimeAction {
		@Override
		public String describe() {
			return "collectClearClass(" + cls + ")";
		}
	}

	private record CollectFinishAndReleaseLock(long snapshotId,
			boolean wasQuiescent,
			boolean fromCleanInterval) implements RuntimeAction {
		@Override
		public String describe() {
			return "collectFinishAndReleaseLock(" + snapshotId + ")";
		}
	}

	private record ResetRequestLock() implements RuntimeAction {
		@Override
		public String describe() {
			return "resetRequestLock";
		}
	}

	private record ResetAcquireLock() implements RuntimeAction {
		@Override
		public String describe() {
			return "resetAcquireLock";
		}
	}

	private record ResetClearAndReleaseLock() implements RuntimeAction {
		@Override
		public String describe() {
			return "resetClearAndReleaseLock";
		}
	}

	private record ConsumerStartDelivery(
			long snapshotId) implements RuntimeAction {
		@Override
		public String describe() {
			return "consumerStartDelivery(" + snapshotId + ")";
		}
	}

	private record ConsumerRequestLookup(int cls) implements RuntimeAction {
		@Override
		public String describe() {
			return "consumerRequestLookup(" + cls + ")";
		}
	}

	private record ConsumerCompleteLookup(int cls) implements RuntimeAction {
		@Override
		public String describe() {
			return "consumerCompleteLookup(" + cls + ")";
		}
	}

	private record ConsumerFinishSuccess(
			long snapshotId) implements RuntimeAction {
		@Override
		public String describe() {
			return "consumerFinishSuccess(" + snapshotId + ")";
		}
	}

	private record ConsumerFailKnownLoss(
			long snapshotId) implements RuntimeAction {
		@Override
		public String describe() {
			return "consumerFailKnownLoss(" + snapshotId + ")";
		}
	}

	private record ConsumerFailUncertain(
			long snapshotId) implements RuntimeAction {
		@Override
		public String describe() {
			return "consumerFailUncertain(" + snapshotId + ")";
		}
	}

	private static RuntimeAction classifyRuntimeAction(final ItfState prev,
			final ItfState curr, final int stepIndex) {
		final Set<String> changed = changedVariables(prev, curr);
		if (changed.isEmpty()) {
			throw new UnmappedTraceActionException("Step " + stepIndex
					+ " in tia_runtime trace is a stuttering no-op with no state change");
		}

		final List<RuntimeAction> matches = new ArrayList<>();

		// 1. setSessionId
		if (!prev.value("sessionId").equals(curr.value("sessionId"))) {
			requireChangedSubset(changed, Set.of("sessionId"), stepIndex,
					"setSessionId");
			matches.add(new SetSessionId(curr.value("sessionId").asInt()));
		}

		// 2. Collector transitions
		final ItfValue.RecordVal prevCol = prev.value("collector").asRecord();
		final ItfValue.RecordVal currCol = curr.value("collector").asRecord();
		final String prevColPhase = variantTag(prevCol.field("phase"),
				"prev.collector.phase");
		final String currColPhase = variantTag(currCol.field("phase"),
				"curr.collector.phase");
		validateCollectorPhase(prevColPhase, stepIndex);
		validateCollectorPhase(currColPhase, stepIndex);

		if ("CIdle".equals(prevColPhase)
				&& "CWaitingStore".equals(currColPhase)) {
			requireChangedSubset(changed, Set.of("collector"), stepIndex,
					"collectRequestLock");
			matches.add(new CollectRequestLock());
		} else if ("CWaitingStore".equals(prevColPhase)
				&& "CScanning".equals(currColPhase)) {
			requireChangedSubset(changed,
					Set.of("collector", "storeLockHolder"), stepIndex,
					"collectAcquireLock");
			matches.add(new CollectAcquireLock());
		} else if ("CScanning".equals(prevColPhase)
				&& "CClearing".equals(currColPhase)) {
			requireChangedSubset(changed, Set.of("collector"), stepIndex,
					"collectScanClass");
			matches.add(new CollectScanClass(
					currCol.field("clearingClass").asInt()));
		} else if ("CScanning".equals(prevColPhase)
				&& "CScanning".equals(currColPhase)
				&& !prevCol.field("remainingClasses")
						.equals(currCol.field("remainingClasses"))) {
			requireChangedSubset(changed,
					Set.of("collector", "seenUnhitClassSkipped"), stepIndex,
					"collectScanClass(unhit)");
			final Set<Integer> removed = setDifference(
					decodeIntSet(prevCol.field("remainingClasses")),
					decodeIntSet(currCol.field("remainingClasses")));
			matches.add(new CollectScanClass(
					singleElement(removed, "scanned unhit class").intValue()));
		} else if ("CClearing".equals(prevColPhase)
				&& "CScanning".equals(currColPhase)) {
			requireChangedSubset(changed,
					Set.of("collector", "liveProbes", "writers"), stepIndex,
					"collectClearClass");
			matches.add(new CollectClearClass(
					prevCol.field("clearingClass").asInt()));
		} else if ("CScanning".equals(prevColPhase)
				&& "CIdle".equals(currColPhase)) {
			requireChangedSubset(changed,
					Set.of("collector", "storeLockHolder", "writers",
							"nextSnapshotId", "pendingSnapshots", "createdIds",
							"immutableSnapshotHits", "allSnapshotsLossless",
							"cleanInterval", "executedInInterval",
							"justCompletedQuiescentReset",
							"seenResetDuringDelivery"),
					stepIndex, "collectFinishAndReleaseLock");
			final long snapId = prev.value("nextSnapshotId").asLong();
			matches.add(new CollectFinishAndReleaseLock(snapId,
					prevCol.field("wasQuiescent").asBoolean(),
					prevCol.field("fromCleanInterval").asBoolean()));
		}

		// 3. Resetter transitions
		final ItfValue.RecordVal prevRes = prev.value("resetter").asRecord();
		final ItfValue.RecordVal currRes = curr.value("resetter").asRecord();
		final String prevResPhase = variantTag(prevRes.field("phase"),
				"prev.resetter.phase");
		final String currResPhase = variantTag(currRes.field("phase"),
				"curr.resetter.phase");
		validateResetterPhase(prevResPhase, stepIndex);
		validateResetterPhase(currResPhase, stepIndex);

		if ("RIdle".equals(prevResPhase)
				&& "RWaitingStore".equals(currResPhase)) {
			requireChangedSubset(changed, Set.of("resetter"), stepIndex,
					"resetRequestLock");
			matches.add(new ResetRequestLock());
		} else if ("RWaitingStore".equals(prevResPhase)
				&& "RResetting".equals(currResPhase)) {
			requireChangedSubset(changed, Set.of("resetter", "storeLockHolder"),
					stepIndex, "resetAcquireLock");
			matches.add(new ResetAcquireLock());
		} else if ("RResetting".equals(prevResPhase)
				&& "RIdle".equals(currResPhase)) {
			requireChangedSubset(changed,
					Set.of("resetter", "storeLockHolder", "liveProbes",
							"writers", "cleanInterval", "executedInInterval",
							"justCompletedQuiescentReset",
							"seenResetDuringDelivery"),
					stepIndex, "resetClearAndReleaseLock");
			matches.add(new ResetClearAndReleaseLock());
		}

		// 4. Consumer transitions
		final ItfValue.RecordVal prevCons = prev.value("consumer").asRecord();
		final ItfValue.RecordVal currCons = curr.value("consumer").asRecord();
		final String prevConsPhase = variantTag(prevCons.field("phase"),
				"prev.consumer.phase");
		final String currConsPhase = variantTag(currCons.field("phase"),
				"curr.consumer.phase");
		validateConsumerPhase(prevConsPhase, stepIndex);
		validateConsumerPhase(currConsPhase, stepIndex);

		if ("ConsIdle".equals(prevConsPhase)
				&& "ConsBusy".equals(currConsPhase)) {
			requireChangedSubset(changed,
					Set.of("consumer", "consumerLockHolder"), stepIndex,
					"consumerStartDelivery");
			final long snapId = currCons.field("activeSnap").asRecord()
					.field("id").asLong();
			matches.add(new ConsumerStartDelivery(snapId));
		} else if ("ConsBusy".equals(prevConsPhase)
				&& "ConsWaitingStore".equals(currConsPhase)) {
			requireChangedSubset(changed, Set.of("consumer"), stepIndex,
					"consumerRequestLookup");
			matches.add(new ConsumerRequestLookup(
					currCons.field("lookupClass").asInt()));
		} else if ("ConsWaitingStore".equals(prevConsPhase)
				&& "ConsBusy".equals(currConsPhase)) {
			requireChangedSubset(changed,
					Set.of("consumer", "loadedClasses",
							"seenLookupDuringDelivery"),
					stepIndex, "consumerCompleteLookup");
			matches.add(new ConsumerCompleteLookup(
					prevCons.field("lookupClass").asInt()));
		} else if ("ConsBusy".equals(prevConsPhase)
				&& "ConsIdle".equals(currConsPhase)) {
			requireChangedSubset(changed,
					Set.of("consumer", "consumerLockHolder", "pendingSnapshots",
							"resolvedIds", "lastDelivery"),
					stepIndex, "consumerFinish");
			final long snapId = prevCons.field("activeSnap").asRecord()
					.field("id").asLong();
			final TiaDeliveryOutcome outcome = decodeDeliveryOutcome(
					curr.value("lastDelivery").asRecord().field("outcome"),
					"step " + stepIndex + " lastDelivery.outcome");
			switch (outcome) {
			case DELIVERED -> matches.add(new ConsumerFinishSuccess(snapId));
			case FAILED_KNOWN_LOSS ->
				matches.add(new ConsumerFailKnownLoss(snapId));
			case FAILED_UNCERTAIN ->
				matches.add(new ConsumerFailUncertain(snapId));
			default -> throw new UnmappedTraceActionException(
					"Unmapped consumer delivery outcome at step " + stepIndex
							+ ": " + outcome);
			}
		}

		// 5. Writer transitions (only when not already matched by a collector
		// or
		// resetter action that updates writers.cachedBeforeReset)
		if (matches.isEmpty() && changed.contains("writers")) {
			matches.add(classifyWriterAction(prev, curr, changed, stepIndex));
		}

		if (matches.size() != 1) {
			throw new UnmappedTraceActionException("Step " + stepIndex
					+ " in tia_runtime trace could not be mapped uniquely (matches="
					+ matches.size() + ", changed=" + changed + ")");
		}
		return matches.get(0);
	}

	private static RuntimeAction classifyWriterAction(final ItfState prev,
			final ItfState curr, final Set<String> changed,
			final int stepIndex) {
		final Map<ItfValue, ItfValue> prevWriters = prev.value("writers")
				.asMap();
		final Map<ItfValue, ItfValue> currWriters = curr.value("writers")
				.asMap();
		if (!prevWriters.keySet().equals(currWriters.keySet())) {
			throw new UnmappedTraceActionException("Step " + stepIndex
					+ " changed writer key set from " + prevWriters.keySet()
					+ " to " + currWriters.keySet());
		}

		final List<Integer> changedWriterIds = new ArrayList<>();
		for (final Map.Entry<ItfValue, ItfValue> entry : currWriters
				.entrySet()) {
			final ItfValue prevW = prevWriters.get(entry.getKey());
			if (!Objects.equals(prevW, entry.getValue())) {
				changedWriterIds.add(Integer.valueOf(entry.getKey().asInt()));
			}
		}
		if (changedWriterIds.size() != 1) {
			throw new UnmappedTraceActionException(
					"Step " + stepIndex + " modified " + changedWriterIds.size()
							+ " writers simultaneously: " + changedWriterIds);
		}
		final int w = changedWriterIds.get(0).intValue();
		final ItfValue.RecordVal pw = prevWriters.get(ItfValue.of(w))
				.asRecord();
		final ItfValue.RecordVal cw = currWriters.get(ItfValue.of(w))
				.asRecord();
		final String prevPhase = variantTag(pw.field("phase"),
				"prev.writer.phase");
		final String currPhase = variantTag(cw.field("phase"),
				"curr.writer.phase");
		validateWriterPhase(prevPhase, stepIndex);
		validateWriterPhase(currPhase, stepIndex);

		if ("WIdle".equals(prevPhase) && "WWaitingLookup".equals(currPhase)) {
			requireChangedSubset(changed, Set.of("writers"), stepIndex,
					"writerRequestLookup");
			return new WriterRequestLookup(w,
					cw.field("pendingLookupClass").asInt());
		}
		if ("WWaitingLookup".equals(prevPhase) && "WActive".equals(currPhase)) {
			requireChangedSubset(changed,
					Set.of("writers", "loadedClasses", "collector", "resetter",
							"seenLookupDuringDelivery"),
					stepIndex, "writerCompleteLookup");
			return new WriterCompleteLookup(w,
					pw.field("pendingLookupClass").asInt());
		}
		if ("WActive".equals(prevPhase) && "WIdle".equals(currPhase)) {
			requireChangedSubset(changed, Set.of("writers"), stepIndex,
					"writerExitFrame");
			return new WriterExitFrame(w);
		}

		final Set<Integer> addedCached = setDifference(
				decodeIntSet(cw.field("cachedClasses")),
				decodeIntSet(pw.field("cachedClasses")));
		if (!addedCached.isEmpty()) {
			requireChangedSubset(changed,
					Set.of("writers", "collector", "resetter"), stepIndex,
					"writerEnterLoadedClass");
			return new WriterEnterLoadedClass(w,
					singleElement(addedCached, "entered class").intValue());
		}

		final Set<ModelProbeHit> prevBuf = decodeProbeHitSet(
				pw.field("writeBuffer"));
		final Set<ModelProbeHit> currBuf = decodeProbeHitSet(
				cw.field("writeBuffer"));
		final Set<ModelProbeHit> buffered = setDifference(currBuf, prevBuf);
		if (!buffered.isEmpty()) {
			requireChangedSubset(changed,
					Set.of("writers", "executedInInterval",
							"justCompletedQuiescentReset", "collector",
							"resetter", "seenCachedWriteAcrossReset"),
					stepIndex, "writerBufferProbeWrite");
			return new WriterBufferProbeWrite(w,
					singleElement(buffered, "buffered probe hit"));
		}

		final Set<ModelProbeHit> flushed = setDifference(prevBuf, currBuf);
		if (!flushed.isEmpty()) {
			requireChangedSubset(changed,
					Set.of("writers", "liveProbes",
							"justCompletedQuiescentReset", "collector",
							"resetter", "seenRacingFlushDuringCollect"),
					stepIndex, "writerFlushProbeWrite");
			return new WriterFlushProbeWrite(w,
					singleElement(flushed, "flushed probe hit"));
		}

		throw new UnmappedTraceActionException(
				"Step " + stepIndex + ": unmapped writer transition for writer "
						+ w + " (" + prevPhase + " -> " + currPhase
						+ ", changed=" + changed + ")");
	}

	private static void validateWriterPhase(final String phase,
			final int stepIndex) {
		switch (phase) {
		case "WIdle", "WWaitingLookup", "WActive" -> {
		}
		default -> throw new UnmappedTraceActionException(
				"Unmapped WriterPhase '" + phase + "' at step " + stepIndex);
		}
	}

	private static void validateCollectorPhase(final String phase,
			final int stepIndex) {
		switch (phase) {
		case "CIdle", "CWaitingStore", "CScanning", "CClearing" -> {
		}
		default -> throw new UnmappedTraceActionException(
				"Unmapped CollectorPhase '" + phase + "' at step " + stepIndex);
		}
	}

	private static void validateResetterPhase(final String phase,
			final int stepIndex) {
		switch (phase) {
		case "RIdle", "RWaitingStore", "RResetting" -> {
		}
		default -> throw new UnmappedTraceActionException(
				"Unmapped ResetterPhase '" + phase + "' at step " + stepIndex);
		}
	}

	private static void validateConsumerPhase(final String phase,
			final int stepIndex) {
		switch (phase) {
		case "ConsIdle", "ConsBusy", "ConsWaitingStore" -> {
		}
		default -> throw new UnmappedTraceActionException(
				"Unmapped ConsumerPhase '" + phase + "' at step " + stepIndex);
		}
	}

	// =========================================================================
	// Strict Action Classification: tia_runtime_dirty_init
	// =========================================================================

	private sealed interface DirtyInitAction {
		String describe();
	}

	private record WriterAccessArray(int cls) implements DirtyInitAction {
		@Override
		public String describe() {
			return "writerAccessArray(" + cls + ")";
		}
	}

	private record DirtyInitBufferWrite(
			ModelProbeHit hit) implements DirtyInitAction {
		@Override
		public String describe() {
			return "writerBufferProbeWrite(" + hit.cls() + "," + hit.probe()
					+ ")";
		}
	}

	private record DirtyInitFlushWrite(
			ModelProbeHit hit) implements DirtyInitAction {
		@Override
		public String describe() {
			return "writerFlushProbeWrite(" + hit.cls() + "," + hit.probe()
					+ ")";
		}
	}

	private record DirtyInitExitFrame() implements DirtyInitAction {
		@Override
		public String describe() {
			return "writerExitFrame";
		}
	}

	private record CollectDirtyAndReset(
			long snapId) implements DirtyInitAction {
		@Override
		public String describe() {
			return "collectDirtyAndReset(" + snapId + ")";
		}
	}

	private static DirtyInitAction classifyDirtyInitAction(final ItfState prev,
			final ItfState curr, final int stepIndex) {
		final Set<String> changed = changedVariables(prev, curr);
		if (changed.isEmpty()) {
			throw new UnmappedTraceActionException("Step " + stepIndex
					+ " in tia_runtime_dirty_init trace has no state change");
		}
		final String prevPhase = variantTag(prev.value("writerPhase"),
				"prev.writerPhase");
		final String currPhase = variantTag(curr.value("writerPhase"),
				"curr.writerPhase");
		validateDirtyInitPhase(prevPhase, stepIndex);
		validateDirtyInitPhase(currPhase, stepIndex);

		if (curr.value("nextSnapshotId")
				.asLong() == prev.value("nextSnapshotId").asLong() + 1) {
			requireChangedSubset(changed,
					Set.of("liveProbes", "dirtyClasses", "cachedBeforeReset",
							"nextSnapshotId", "snapshots", "cleanInterval",
							"executedInInterval",
							"justCompletedQuiescentReset"),
					stepIndex, "collectDirtyAndReset");
			return new CollectDirtyAndReset(
					prev.value("nextSnapshotId").asLong());
		}
		if ("WIdle".equals(prevPhase) && "WActive".equals(currPhase)) {
			requireChangedSubset(changed,
					Set.of("loadedClasses", "dirtyClasses", "writerPhase",
							"cachedClasses", "cachedBeforeReset"),
					stepIndex, "writerAccessArray");
			final Set<Integer> cached = decodeIntSet(
					curr.value("cachedClasses"));
			return new WriterAccessArray(
					singleElement(cached, "accessed class").intValue());
		}
		if ("WActive".equals(prevPhase) && "WIdle".equals(currPhase)) {
			requireChangedSubset(changed,
					Set.of("writerPhase", "cachedClasses", "cachedBeforeReset"),
					stepIndex, "writerExitFrame");
			return new DirtyInitExitFrame();
		}

		final Set<ModelProbeHit> prevBuf = decodeProbeHitSet(
				prev.value("writeBuffer"));
		final Set<ModelProbeHit> currBuf = decodeProbeHitSet(
				curr.value("writeBuffer"));
		final Set<ModelProbeHit> added = setDifference(currBuf, prevBuf);
		if (!added.isEmpty()) {
			requireChangedSubset(changed,
					Set.of("writeBuffer", "executedInInterval",
							"justCompletedQuiescentReset"),
					stepIndex, "writerBufferProbeWrite");
			return new DirtyInitBufferWrite(
					singleElement(added, "buffered hit"));
		}
		final Set<ModelProbeHit> flushed = setDifference(prevBuf, currBuf);
		if (!flushed.isEmpty()) {
			requireChangedSubset(changed,
					Set.of("writeBuffer", "liveProbes",
							"justCompletedQuiescentReset"),
					stepIndex, "writerFlushProbeWrite");
			return new DirtyInitFlushWrite(
					singleElement(flushed, "flushed hit"));
		}

		throw new UnmappedTraceActionException("Step " + stepIndex
				+ " in tia_runtime_dirty_init trace could not be mapped (changed="
				+ changed + ")");
	}

	private static void validateDirtyInitPhase(final String phase,
			final int stepIndex) {
		switch (phase) {
		case "WIdle", "WActive" -> {
		}
		default -> throw new UnmappedTraceActionException(
				"Unmapped dirty_init WriterPhase '" + phase + "' at step "
						+ stepIndex);
		}
	}

}
