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

import static org.jacoco.tia.itf.RuntimeReplaySupport.attemptId;
import static org.jacoco.tia.itf.RuntimeReplaySupport.changedVariables;
import static org.jacoco.tia.itf.RuntimeReplaySupport.containerId;
import static org.jacoco.tia.itf.RuntimeReplaySupport.createProbeFixture;
import static org.jacoco.tia.itf.RuntimeReplaySupport.createTiaAgent;
import static org.jacoco.tia.itf.RuntimeReplaySupport.decodeAttemptOutcome;
import static org.jacoco.tia.itf.RuntimeReplaySupport.decodeAttribution;
import static org.jacoco.tia.itf.RuntimeReplaySupport.decodeCompleteness;
import static org.jacoco.tia.itf.RuntimeReplaySupport.decodeDeliveryOutcome;
import static org.jacoco.tia.itf.RuntimeReplaySupport.decodeIntSet;
import static org.jacoco.tia.itf.RuntimeReplaySupport.decodeUncertaintyScope;
import static org.jacoco.tia.itf.RuntimeReplaySupport.invocationId;
import static org.jacoco.tia.itf.RuntimeReplaySupport.jvmId;
import static org.jacoco.tia.itf.RuntimeReplaySupport.requireChangedSubset;
import static org.jacoco.tia.itf.RuntimeReplaySupport.requireSchemaVars;
import static org.jacoco.tia.itf.RuntimeReplaySupport.setDifference;
import static org.jacoco.tia.itf.RuntimeReplaySupport.singleElement;
import static org.jacoco.tia.itf.RuntimeReplaySupport.variantTag;
import static org.jacoco.tia.itf.RuntimeReplaySupport.variantValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceSnapshot;
import org.jacoco.agent.rt.TiaUncertaintyScope;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.tia.AttemptEvidence;
import org.jacoco.tia.AttributionKind;
import org.jacoco.tia.EvidenceAttribution;
import org.jacoco.tia.EvidenceReconciler;
import org.jacoco.tia.ExpectedExecution;
import org.jacoco.tia.FilterPolicy;
import org.jacoco.tia.InvocationEvidence;
import org.jacoco.tia.JvmReport;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.ReconciledInvocationEvidence;
import org.jacoco.tia.ReconciledRunEvidence;
import org.jacoco.tia.ScopeTarget;
import org.jacoco.tia.ScopedEvidence;
import org.jacoco.tia.TestAttemptOutcome;
import org.jacoco.tia.TiaEvidenceCollector;
import org.jacoco.tia.itf.RuntimeReplaySupport.PendingSnapshotDeliveryAgent;
import org.jacoco.tia.itf.RuntimeReplaySupport.ProbeFixture;

/**
 * Replays Quint/Apalache ITF traces from
 * {@code specs/tia_runtime_attribution.qnt} (#26) and the rejected-design
 * counterexample model {@code specs/tia_runtime_itl_pooled.qnt} through real
 * {@link RuntimeData}, {@link ITiaAgent}, {@link ProbeMappingCache},
 * {@link TiaEvidenceCollector}, and {@link EvidenceReconciler}.
 */
final class AttributionTraceReplayer {

	private static final String RUN_ID = "attribution-trace-replay";

	private static final List<Integer> ALL_INVOCATIONS = List
			.of(Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3));

	private static final List<Integer> ALL_JVMS = List.of(Integer.valueOf(1),
			Integer.valueOf(2));

	private static final Set<String> ATTRIBUTION_REQUIRED_VARS = Set.of("jvms",
			"attemptRecords", "delayedWrites", "pooledQueue", "nextSnapshotId",
			"pendingSnapshots", "createdSnapshotIds", "resolvedSnapshotIds",
			"evidenceLog", "completenessGaps", "reconciled",
			"reconciledCompleteness");

	private static final Set<String> ITL_POOLED_REQUIRED_VARS = Set.of(
			"activeTest", "workerCreated", "workerItl", "taskQueue",
			"directEvidence", "unresolvedEvidence", "observedTruth");

	private AttributionTraceReplayer() {
	}

	/**
	 * Replays a {@code tia_runtime_attribution} ITF trace through two real
	 * per-JVM {@link ITiaAgent} instances, {@link TiaEvidenceCollector},
	 * {@link ProbeMappingCache}, and {@link EvidenceReconciler}, asserting
	 * observed hits, attribution, scope, and completeness after each relevant
	 * step.
	 *
	 * @param trace
	 *            decoded {@code tia_runtime_attribution} ITF trace
	 * @return ordered list of mapped action names executed during replay
	 */
	static List<String> replayAttributionTrace(final ItfTrace trace) {
		Objects.requireNonNull(trace, "trace must not be null");
		requireSchemaVars(trace, ATTRIBUTION_REQUIRED_VARS,
				"tia_runtime_attribution");

		final ProbeMappingCache cache = new ProbeMappingCache();
		final ProbeFixture fixture = createProbeFixture(
				"org/jacoco/tia/itf/AttributionProbeTarget", 3, cache);

		final Map<Integer, JvmHarness> jvms = new LinkedHashMap<>();
		for (final int j : ALL_JVMS) {
			final RuntimeData data = new RuntimeData();
			data.setSessionId("session-jvm-" + j);
			data.recordProbeLayout(fixture.layoutInfo());
			final boolean[] probes = data
					.getExecutionData(Long.valueOf(fixture.classId()),
							fixture.vmClassName(), fixture.totalProbes())
					.getProbes();
			final ITiaAgent agent = createTiaAgent(data, jvmId(j), false);
			jvms.put(Integer.valueOf(j),
					new JvmHarness(j, data, agent, probes));
		}

		final TiaEvidenceCollector collector = new TiaEvidenceCollector(cache,
				fixture.bytesProvider(), FilterPolicy.STANDARD, name -> true);

		final EvidenceReconciler reconciler = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution(invocationId(1), "test1",
						containerId(1), jvmId(1)))
				.expect(new ExpectedExecution(invocationId(2), "test2",
						containerId(1), jvmId(1)))
				.expect(new ExpectedExecution(invocationId(3), "test3",
						containerId(2), jvmId(2)));

		final Map<Long, CapturedSnapshotMeta> pendingByTraceId = new LinkedHashMap<>();
		final Map<Integer, Set<Integer>> promotedNonQuiescentDirectHitsByJvm = new LinkedHashMap<>();
		final Set<Integer> widenedNonQuiescentDirectInvocations = new LinkedHashSet<>();
		final Set<Integer> jvmsWithUncleanIntervalGap = new LinkedHashSet<>();
		final List<String> executedActions = new ArrayList<>();

		for (int i = 1;i<trace.size();i++) {
			final ItfState prev = trace.state(i - 1);
			final ItfState curr = trace.state(i);
			final AttributionAction action = classifyAttributionAction(prev,
					curr, i);
			executedActions.add(action.describe());

			switch (action) {
			case RunContainerSetup(final int container, final int probe) -> {
				final JvmHarness jvm = requireJvm(jvms,
						jvmOfContainer(container, i), i);
				jvm.probes[fixture.indexOf(probe)] = true;
				assertEquals(decodeJvmLiveProbes(curr, jvm.id),
						extractJvmLiveProbes(jvm, fixture),
						"Step " + i + ": live probes after container setup");
			}
			case CollectContainerSetup(final int container, final long traceSnapId) -> {
				final int j = jvmOfContainer(container, i);
				final JvmHarness jvm = requireJvm(jvms, j, i);
				final ItfValue.RecordVal snapRec = findPendingSnapshot(curr,
						traceSnapId, i);
				final boolean quiescent = snapRec.field("wasQuiescent")
						.asBoolean();
				final EvidenceAttribution attr = decodeAttribution(
						snapRec.field("attribution"),
						"step " + i + " pendingSnapshot.attribution");
				final ScopeTarget affectedScope = decodeUncertaintyScope(
						snapRec.field("affectedScope"),
						"step " + i + " pendingSnapshot.affectedScope");
				final Set<Integer> expectedHits = decodeIntSet(
						snapRec.field("hits"));

				final TiaEvidenceSnapshot snap = jvm.agent.captureHitsAndReset(
						TiaCollectionRequest.builder().quiescent(quiescent)
								.scope(affectedScope.scope()).testRunId(RUN_ID)
								.build());
				assertEquals(expectedHits, extractSnapshotProbes(snap, fixture),
						"Step " + i + ": container setup snapshot hits");
				assertEquals(Set.of(), extractJvmLiveProbes(jvm, fixture),
						"Step " + i + ": live probes cleared after setup");
				assertNotNull(
						jvm.agent.getPendingSnapshot(snap.getSnapshotId()),
						"Step " + i + ": setup snapshot must stay pending");

				pendingByTraceId.put(Long.valueOf(traceSnapId),
						new CapturedSnapshotMeta(traceSnapId, j,
								snap.getSnapshotId(), 0, null, attr,
								affectedScope, quiescent, expectedHits, true));
			}
			case StartAttempt ignored -> {
				// Attempt active on JVM; no probe hit yet.
			}
			case TestHitProbe(final int inv, final int att, final int probe) -> {
				final JvmHarness jvm = requireJvm(jvms, jvmOfInvocation(inv, i),
						i);
				jvm.probes[fixture.indexOf(probe)] = true;
				assertEquals(decodeJvmLiveProbes(curr, jvm.id),
						extractJvmLiveProbes(jvm, fixture),
						"Step " + i + ": live probes after testHitProbe");
			}
			case TestBufferDelayedWrite ignored -> {
				// Weak-memory buffered write; not yet visible in live probes.
			}
			case FlushDelayedWrite(final int j, final int probe) -> {
				final JvmHarness jvm = requireJvm(jvms, j, i);
				jvm.probes[fixture.indexOf(probe)] = true;
				assertEquals(decodeJvmLiveProbes(curr, jvm.id),
						extractJvmLiveProbes(jvm, fixture),
						"Step " + i + ": live probes after flushDelayedWrite");
			}
			case SubmitPooledTask ignored -> {
				// Queued for pooled worker; not yet executed.
			}
			case WorkerExecuteTask(final int j, final int originInv, final int probe) -> {
				final JvmHarness jvm = requireJvm(jvms, j, i);
				jvm.probes[fixture.indexOf(probe)] = true;
				assertEquals(decodeJvmLiveProbes(curr, jvm.id),
						extractJvmLiveProbes(jvm, fixture),
						"Step " + i + ": live probes after workerExecuteTask");
			}
			case EndAttemptAndCollect(final int inv, final int att, final TestAttemptOutcome attemptOutcome, final long traceSnapId) -> {
				final int j = jvmOfInvocation(inv, i);
				final JvmHarness jvm = requireJvm(jvms, j, i);
				final ItfValue.RecordVal snapRec = findPendingSnapshot(curr,
						traceSnapId, i);
				final boolean quiescent = snapRec.field("wasQuiescent")
						.asBoolean();
				final EvidenceAttribution attr = decodeAttribution(
						snapRec.field("attribution"),
						"step " + i + " pendingSnapshot.attribution");
				final ScopeTarget affectedScope = decodeUncertaintyScope(
						snapRec.field("affectedScope"),
						"step " + i + " pendingSnapshot.affectedScope");
				final Set<Integer> expectedHits = decodeIntSet(
						snapRec.field("hits"));

				final TiaEvidenceSnapshot snap = jvm.agent.captureHitsAndReset(
						TiaCollectionRequest.builder().quiescent(quiescent)
								.scope(affectedScope.scope()).testRunId(RUN_ID)
								.invocationId(invocationId(inv))
								.attemptId(attemptId(inv, att)).build());
				assertEquals(expectedHits, extractSnapshotProbes(snap, fixture),
						"Step " + i + ": attempt snapshot hits");
				assertEquals(Set.of(), extractJvmLiveProbes(jvm, fixture),
						"Step " + i + ": live probes cleared after attempt");
				assertNotNull(
						jvm.agent.getPendingSnapshot(snap.getSnapshotId()),
						"Step " + i + ": attempt snapshot must stay pending");

				pendingByTraceId.put(Long.valueOf(traceSnapId),
						new CapturedSnapshotMeta(traceSnapId, j,
								snap.getSnapshotId(), inv * 10 + att,
								attemptOutcome, attr, affectedScope, quiescent,
								expectedHits, false));
			}
			case DrainPostRunSpillover(final int j, final long traceSnapId) -> {
				final JvmHarness jvm = requireJvm(jvms, j, i);
				final ItfValue.RecordVal snapRec = findPendingSnapshot(curr,
						traceSnapId, i);
				final boolean quiescent = snapRec.field("wasQuiescent")
						.asBoolean();
				final EvidenceAttribution attr = decodeAttribution(
						snapRec.field("attribution"),
						"step " + i + " pendingSnapshot.attribution");
				final ScopeTarget affectedScope = decodeUncertaintyScope(
						snapRec.field("affectedScope"),
						"step " + i + " pendingSnapshot.affectedScope");
				final Set<Integer> expectedHits = decodeIntSet(
						snapRec.field("hits"));

				final TiaEvidenceSnapshot snap = jvm.agent.captureHitsAndReset(
						TiaCollectionRequest.builder().quiescent(quiescent)
								.scope(affectedScope.scope()).testRunId(RUN_ID)
								.build());
				assertEquals(expectedHits, extractSnapshotProbes(snap, fixture),
						"Step " + i + ": spillover snapshot hits");
				assertEquals(Set.of(), extractJvmLiveProbes(jvm, fixture),
						"Step " + i + ": live probes cleared after spillover");
				assertNotNull(
						jvm.agent.getPendingSnapshot(snap.getSnapshotId()),
						"Step " + i + ": spillover snapshot must stay pending");

				pendingByTraceId.put(Long.valueOf(traceSnapId),
						new CapturedSnapshotMeta(traceSnapId, j,
								snap.getSnapshotId(), 0, null, attr,
								affectedScope, quiescent, expectedHits, false));
			}
			case DeliverSnapshot(final long traceSnapId, final PendingSnapshotDeliveryAgent.Mode mode) -> {
				final CapturedSnapshotMeta meta = pendingByTraceId
						.remove(Long.valueOf(traceSnapId));
				assertNotNull(meta,
						"Step " + i
								+ ": missing pending snapshot metadata for id "
								+ traceSnapId);
				final JvmHarness jvm = jvms.get(Integer.valueOf(meta.jvm()));
				final PendingSnapshotDeliveryAgent deliveryAgent = new PendingSnapshotDeliveryAgent(
						jvm.agent, meta.agentSnapshotId(), mode);

				final ItfValue.RecordVal traceEv = findEvidenceById(curr,
						traceSnapId, i);
				final TiaDeliveryOutcome expectedDelivery = decodeDeliveryOutcome(
						traceEv.field("outcome"),
						"step " + i + " evidenceLog.outcome");
				final TiaEvidenceCompleteness expectedSpiComp = decodeCompleteness(
						traceEv.field("completeness"),
						"step " + i + " evidenceLog.completeness");
				final Set<Integer> expectedEvHits = decodeIntSet(
						traceEv.field("hits"));

				final TiaCollectionOutcome spiOutcome;
				if (meta.isSharedSetup()) {
					final ScopedEvidence shared = collector
							.collectSharedEvidence(deliveryAgent, RUN_ID,
									"shared-" + traceSnapId,
									meta.traceAttribution().scope(),
									meta.wasQuiescent());
					spiOutcome = shared.collectionOutcome();
					assertEquals(AttributionKind.SHARED,
							shared.attribution().kind(), "Step " + i
									+ ": shared setup must retain SHARED attribution");
					assertEquals(meta.traceAttribution().scope(),
							shared.attribution().scope(),
							"Step " + i + ": shared setup scope mismatch");
					reconciler.recordScopedEvidence(shared);
				} else if (meta.attemptKeyOpt() == 0) {
					final ScopedEvidence spillover = collector
							.collectSpilloverEvidence(deliveryAgent, RUN_ID,
									"spillover-" + traceSnapId,
									meta.traceAttribution().scope(),
									meta.wasQuiescent());
					spiOutcome = spillover.collectionOutcome();
					assertEquals(AttributionKind.UNRESOLVED,
							spillover.attribution().kind(), "Step " + i
									+ ": spillover must use UNRESOLVED attribution");
					assertEquals(meta.traceAttribution().scope(),
							spillover.attribution().scope(),
							"Step " + i + ": spillover scope mismatch");
					reconciler.recordScopedEvidence(spillover);
				} else {
					final int inv = meta.attemptKeyOpt() / 10;
					final int att = meta.attemptKeyOpt() % 10;
					final AttemptEvidence attempt = collector.collectAttempt(
							deliveryAgent, RUN_ID, invocationId(inv),
							attemptId(inv, att), att, meta.attemptOutcome(),
							meta.wasQuiescent());
					spiOutcome = attempt.collectionOutcome();
					final EvidenceAttribution explicit = meta.traceAttribution()
							.isUnresolved() ? meta.traceAttribution() : null;
					reconciler.recordAttempt(attempt, explicit);

					// Track Java's deterministic conservative widening when an
					// attempt was non-quiescent yet marked Direct in the model
					// (Java's CollectionOutcome widens !quiescent to JVM).
					if (meta.traceAttribution().isDirect()
							&& !meta.wasQuiescent()
							&& mode == PendingSnapshotDeliveryAgent.Mode.DELIVER_OK) {
						promotedNonQuiescentDirectHitsByJvm
								.computeIfAbsent(Integer.valueOf(meta.jvm()),
										k -> new LinkedHashSet<>())
								.addAll(expectedEvHits);
						widenedNonQuiescentDirectInvocations
								.add(Integer.valueOf(inv));
						jvmsWithUncleanIntervalGap
								.add(Integer.valueOf(meta.jvm()));
					}
					if (!spiOutcome.getMetadata().isFromCleanInterval()) {
						jvmsWithUncleanIntervalGap
								.add(Integer.valueOf(meta.jvm()));
					}
				}

				// Verify SPI outcome agrees with ITF evidence record.
				assertEquals(expectedDelivery, spiOutcome.getDeliveryOutcome(),
						"Step " + i + ": SPI deliveryOutcome mismatch");
				assertEquals(expectedSpiComp, spiOutcome.getCompleteness(),
						"Step " + i + ": SPI completeness mismatch");
				assertEquals(meta.wasQuiescent(), spiOutcome.isQuiescent(),
						"Step " + i + ": SPI quiescence mismatch");
				assertEquals(expectedEvHits,
						extractSnapshotProbes(spiOutcome.getSnapshot(),
								fixture),
						"Step " + i + ": SPI captured hits mismatch");
				assertNull(jvm.agent.getPendingSnapshot(meta.agentSnapshotId()),
						"Step " + i
								+ ": snapshot must be released from pending after resolution");

				assertReconciledMatchesTrace(reconciler.reconcile(), curr,
						fixture, promotedNonQuiescentDirectHitsByJvm,
						widenedNonQuiescentDirectInvocations,
						jvmsWithUncleanIntervalGap, i);
			}
			case JvmExitClean(final int j) -> {
				final JvmHarness jvm = requireJvm(jvms, j, i);
				assertTrue(extractJvmLiveProbes(jvm, fixture).isEmpty(), "Step "
						+ i + ": clean JVM exit requires zero live probes");
				assertTrue(jvm.agent.getPendingSnapshots().isEmpty(), "Step "
						+ i
						+ ": clean JVM exit requires zero pending snapshots");
				reconciler.recordJvmReport(JvmReport.exitedClean(jvmId(j)));
			}
			case JvmNeverReports(final int j, final boolean knownCrash, final boolean scopeKnown) -> {
				final JvmHarness jvm = requireJvm(jvms, j, i);
				// Resolve any pending snapshots belonging to the lost JVM.
				final List<Long> lostTraceIds = new ArrayList<>();
				for (final Map.Entry<Long, CapturedSnapshotMeta> e : pendingByTraceId
						.entrySet()) {
					if (e.getValue().jvm() == j) {
						lostTraceIds.add(e.getKey());
					}
				}
				for (final Long lostId : lostTraceIds) {
					final CapturedSnapshotMeta lost = pendingByTraceId
							.remove(lostId);
					if (knownCrash) {
						jvm.agent.recordKnownLoss(lost.agentSnapshotId(),
								new IllegalStateException("JVM crashed"));
					} else {
						jvm.agent.recordUncertainDelivery(
								lost.agentSnapshotId(),
								new IllegalStateException("JVM disappeared"));
					}
				}
				final JvmReport report;
				if (knownCrash && scopeKnown) {
					report = JvmReport.knownCrash(jvmId(j),
							"JVM " + j + " crashed in trace");
				} else if (!knownCrash && scopeKnown) {
					report = JvmReport.missingUncertain(jvmId(j),
							"JVM " + j + " disappeared in trace");
				} else if (knownCrash) {
					report = JvmReport.knownCrashUnknownScope(jvmId(j),
							"JVM " + j + " crashed with unknown assignment");
				} else {
					report = JvmReport.missingUncertainUnknownScope(jvmId(j),
							"JVM " + j
									+ " disappeared with unknown assignment");
				}
				reconciler.recordJvmReport(report);

				final ReconciledRunEvidence afterMissing = reconciler
						.reconcile();
				assertReconciledMatchesTrace(afterMissing, curr, fixture,
						promotedNonQuiescentDirectHitsByJvm,
						widenedNonQuiescentDirectInvocations,
						jvmsWithUncleanIntervalGap, i);
			}
			case ReconcileRun ignored -> {
				final ReconciledRunEvidence finalRun = reconciler.reconcile();
				assertReconciledMatchesTrace(finalRun, curr, fixture,
						promotedNonQuiescentDirectHitsByJvm,
						widenedNonQuiescentDirectInvocations,
						jvmsWithUncleanIntervalGap, i);
				assertFinalReconciledCompletenessMatches(finalRun, curr, i);
			}
			}
		}

		return List.copyOf(executedActions);
	}

	/**
	 * Replays a rejected-design counterexample trace from
	 * {@code specs/tia_runtime_itl_pooled.qnt} through a real pooled worker
	 * thread, real {@link RuntimeData}, {@link ITiaAgent},
	 * {@link ProbeMappingCache}, {@link TiaEvidenceCollector}, and
	 * {@link EvidenceReconciler}, proving the Java implementation does NOT
	 * reproduce the {@code InheritableThreadLocal} misattribution violation.
	 *
	 * @param trace
	 *            decoded {@code tia_runtime_itl_pooled} ITF trace
	 * @return ordered list of mapped action names executed during replay
	 */
	static List<String> replayRejectedItlPooledTrace(final ItfTrace trace) {
		Objects.requireNonNull(trace, "trace must not be null");
		requireSchemaVars(trace, ITL_POOLED_REQUIRED_VARS,
				"tia_runtime_itl_pooled");

		final ProbeMappingCache cache = new ProbeMappingCache();
		final ProbeFixture fixture = createProbeFixture(
				"org/jacoco/tia/itf/ItlPooledTarget", 2, cache);
		final RuntimeData data = new RuntimeData();
		data.setSessionId("session-itl-pooled");
		data.recordProbeLayout(fixture.layoutInfo());
		final boolean[] liveProbes = data
				.getExecutionData(Long.valueOf(fixture.classId()),
						fixture.vmClassName(), fixture.totalProbes())
				.getProbes();
		final ITiaAgent agent = createTiaAgent(data, jvmId(1), false);
		final TiaEvidenceCollector collector = new TiaEvidenceCollector(cache,
				fixture.bytesProvider(), FilterPolicy.STANDARD, name -> true);
		final EvidenceReconciler reconciler = new EvidenceReconciler(
				"rejected-itl-pooled-replay")
				.expect(new ExpectedExecution(invocationId(1), "test1",
						containerId(1), jvmId(1)))
				.expect(new ExpectedExecution(invocationId(2), "test2",
						containerId(1), jvmId(1)));

		final List<String> executedActions = new ArrayList<>();
		final Map<Integer, Integer> attemptCountByInv = new LinkedHashMap<>();
		Integer activeInv = null;
		boolean workerWroteInInterval = false;

		final ExecutorService pooledWorker = Executors
				.newSingleThreadExecutor();
		try {
			for (int i = 1; i<trace.size();i++) {
				final ItfState prev = trace.state(i - 1);
				final ItfState curr = trace.state(i);
				final ItlAction action = classifyItlAction(prev, curr, i);
				executedActions.add(action.describe());

				switch (action) {
				case ItlStartInvocation(final int inv) -> {
					activeInv = Integer.valueOf(inv);
					workerWroteInInterval = false;
				}
				case ItlEndInvocation ignored -> {
					assertNotNull(activeInv,
							"Step " + i + ": no active invocation to end");
					collectItlAttempt(agent, collector, reconciler,
							activeInv.intValue(), attemptCountByInv,
							workerWroteInInterval);
					activeInv = null;
					workerWroteInInterval = false;
				}
				case ItlSubmitPooledTask ignored -> {
					// Task queued for reused pooled worker.
				}
				case ItlWorkerRunTask(final int originInv, final int probe) -> {
					// Execute the task on the actual reused pooled worker
					// thread (which hits the shared live probe array and flags
					// background-worker execution instead of reading stale
					// InheritableThreadLocal state).
					try {
						pooledWorker.submit(() -> {
							liveProbes[fixture.indexOf(probe)] = true;
						}).get();
					} catch (final InterruptedException e) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException(
								"Interrupted executing pooled worker task", e);
					} catch (final ExecutionException e) {
						throw new IllegalStateException(
								"Pooled worker task failed", e.getCause());
					}
					workerWroteInInterval = true;
				}
				}
			}

			// Finalize any invocation still active at the counterexample state.
			if (activeInv != null) {
				collectItlAttempt(agent, collector, reconciler,
						activeInv.intValue(), attemptCountByInv,
						workerWroteInInterval);
			}
		} finally {
			pooledWorker.shutdownNow();
		}

		reconciler.recordJvmReport(JvmReport.exitedClean(jvmId(1)));
		final ReconciledRunEvidence reconciled = reconciler.reconcile();

		// Confirm the counterexample trace itself violated
		// attributionSoundness.
		final ItfState last = trace.state(trace.size() - 1);
		final Set<ItfValue> observedTruth = last.value("observedTruth").asSet();
		final Map<ItfValue, ItfValue> traceDirect = last.value("directEvidence")
				.asMap();
		final Set<Integer> traceUnresolved = decodeIntSet(
				last.value("unresolvedEvidence"));
		boolean traceViolatedSoundness = false;
		for (final ItfValue elem : observedTruth) {
			final ItfValue.RecordVal rec = elem.asRecord();
			final int originInv = rec.field("originInv").asInt();
			final int probe = rec.field("probe").asInt();
			final Set<Integer> rejectedDirect = decodeIntSet(
					traceDirect.get(ItfValue.of(originInv)));
			if (!rejectedDirect.contains(Integer.valueOf(probe))
					&& !traceUnresolved.contains(Integer.valueOf(probe))) {
				traceViolatedSoundness = true;
			}

			// Our Java implementation MUST satisfy attributionSoundness: every
			// observed hit remains attributed to its true origin (via direct or
			// conservative unresolved scope).
			final ReconciledInvocationEvidence invEvidence = reconciled
					.invocation(invocationId(originInv)).orElseThrow();
			final Set<Integer> actualEffective = fixture.toProbeNumbers(
					invEvidence.effectiveHitMethods(fixture.vmClassName()));
			assertTrue(actualEffective.contains(Integer.valueOf(probe)),
					"Java implementation must attribute probe " + probe
							+ " to originating invocation " + originInv
							+ " (effective=" + actualEffective + ")");
		}
		assertTrue(traceViolatedSoundness,
				"Rejected ITL trace did not violate attributionSoundness");

		// Invocation 1 must NOT be falsely contaminated with probe 2 as Direct
		// evidence (the exact ITL bug).
		final Set<Integer> inv1Direct = fixture
				.toProbeNumbers(reconciled.invocation(invocationId(1))
						.orElseThrow().directHitMethods(fixture.vmClassName()));
		assertFalse(inv1Direct.contains(Integer.valueOf(2)),
				"Java implementation must not misattribute probe 2 as Direct evidence of invocation 1");

		return List.copyOf(executedActions);
	}

	private static void collectItlAttempt(final ITiaAgent agent,
			final TiaEvidenceCollector collector,
			final EvidenceReconciler reconciler, final int inv,
			final Map<Integer, Integer> attemptCountByInv,
			final boolean workerWroteInInterval) {
		final int attNum = attemptCountByInv
				.merge(Integer.valueOf(inv), Integer.valueOf(1), Integer::sum)
				.intValue();
		final AttemptEvidence attempt = collector.collectAttempt(agent,
				"rejected-itl-pooled-replay", invocationId(inv),
				attemptId(inv, attNum), attNum, TestAttemptOutcome.SUCCESSFUL,
				true);
		final EvidenceAttribution attribution = workerWroteInInterval
				? EvidenceAttribution.unresolved(ScopeTarget.jvm(jvmId(1)))
				: null;
		reconciler.recordAttempt(attempt, attribution);
	}

	// =========================================================================
	// Step-by-Step Reconciliation Assertions
	// =========================================================================

	private static void assertReconciledMatchesTrace(
			final ReconciledRunEvidence reconciled, final ItfState state,
			final ProbeFixture fixture,
			final Map<Integer, Set<Integer>> promotedNonQuiescentDirectHitsByJvm,
			final Set<Integer> widenedNonQuiescentDirectInvocations,
			final Set<Integer> jvmsWithUncleanIntervalGap,
			final int stepIndex) {
		final Map<ItfValue, ItfValue> attemptMap = state.value("attemptRecords")
				.asMap();
		final Set<ItfValue> evidenceLog = state.value("evidenceLog").asSet();
		final Set<ItfValue> traceGaps = state.value("completenessGaps").asSet();

		for (final int inv : ALL_INVOCATIONS) {
			final int jvm = jvmOfInvocation(inv, stepIndex);
			final String invId = invocationId(inv);
			final ReconciledInvocationEvidence actual = reconciled
					.invocation(invId).orElseThrow();

			final Set<Integer> promotedOnJvm = promotedNonQuiescentDirectHitsByJvm
					.getOrDefault(Integer.valueOf(jvm), Set.of());

			// 1. Expected direct hits (adjusted for Java's conservative
			// promotion of non-quiescent direct attempts to JVM unresolved).
			final Set<Integer> expectedDirect = new LinkedHashSet<>();
			final List<ItfValue.RecordVal> reportedTraceAttempts = new ArrayList<>();
			for (int att = 1; att <= 2; att++) {
				final ItfValue.RecordVal rec = attemptMap
						.get(ItfValue.of(inv * 10 + att)).asRecord();
				if (rec.field("reported").asBoolean()) {
					reportedTraceAttempts.add(rec);
					expectedDirect
							.addAll(decodeIntSet(rec.field("directHits")));
				}
			}
			expectedDirect.removeAll(promotedOnJvm);

			// 2. Expected shared and unresolved hits from delivered evidenceLog
			final Set<Integer> expectedShared = new LinkedHashSet<>();
			final Set<Integer> expectedUnresolved = new LinkedHashSet<>(
					promotedOnJvm);
			ScopeTarget expectedUnresolvedScope = promotedOnJvm.isEmpty() ? null
					: ScopeTarget.jvm(jvmId(jvm));
			final ExpectedExecution expectedExec = actual.expectedExecution();

			for (final ItfValue elem : evidenceLog) {
				final ItfValue.RecordVal ev = elem.asRecord();
				final TiaDeliveryOutcome outcome = decodeDeliveryOutcome(
						ev.field("outcome"),
						"step " + stepIndex + " evidenceLog.outcome");
				if (outcome != TiaDeliveryOutcome.DELIVERED) {
					continue;
				}
				final EvidenceAttribution attr = decodeAttribution(
						ev.field("attribution"),
						"step " + stepIndex + " evidenceLog.attribution");
				final Set<Integer> hits = decodeIntSet(ev.field("hits"));
				if (attr.isShared() && attr.appliesTo(expectedExec)) {
					expectedShared.addAll(hits);
				} else if (attr.isUnresolved()
						&& attr.appliesTo(expectedExec)) {
					expectedUnresolved.addAll(hits);
					expectedUnresolvedScope = ScopeTarget
							.widest(expectedUnresolvedScope, attr.scope());
				}
			}

			final Set<Integer> expectedEffective = new LinkedHashSet<>();
			expectedEffective.addAll(expectedDirect);
			expectedEffective.addAll(expectedShared);
			expectedEffective.addAll(expectedUnresolved);

			// Assert observed hits and strict attribution separation (Direct,
			// Shared, Unresolved, Effective).
			final Set<Integer> actualDirect = fixture.toProbeNumbers(
					actual.directHitMethods(fixture.vmClassName()));
			final Set<Integer> actualShared = fixture.toProbeNumbers(
					actual.sharedHitMethods(fixture.vmClassName()));
			final Set<Integer> actualUnresolved = fixture.toProbeNumbers(
					actual.unresolvedHitMethods(fixture.vmClassName()));
			final Set<Integer> actualEffective = fixture.toProbeNumbers(
					actual.effectiveHitMethods(fixture.vmClassName()));

			assertEquals(expectedDirect, actualDirect, "Step " + stepIndex
					+ ": direct hits mismatch for " + invId);
			assertEquals(expectedShared, actualShared, "Step " + stepIndex
					+ ": shared hits mismatch for " + invId);
			assertEquals(expectedUnresolved, actualUnresolved, "Step "
					+ stepIndex + ": unresolved hits mismatch for " + invId);
			assertEquals(expectedEffective, actualEffective, "Step " + stepIndex
					+ ": effective hits mismatch for " + invId);

			// Assert per-attempt retention and invocation union (ADR-0007).
			assertEquals(reportedTraceAttempts.size(), actual.attempts().size(),
					"Step " + stepIndex + ": reported attempt count for "
							+ invId);
			for (int idx = 0; idx < reportedTraceAttempts.size(); idx++) {
				final ItfValue.RecordVal traceAtt = reportedTraceAttempts
						.get(idx);
				final AttemptEvidence actualAtt = actual.attempts().get(idx);
				final int attNum = traceAtt.field("att").asInt();
				assertEquals(attNum, actualAtt.attemptNumber(), "Step "
						+ stepIndex + ": attempt number order for " + invId);
				assertEquals(
						decodeAttemptOutcome(traceAtt.field("outcome"),
								"step " + stepIndex + " attempt.outcome"),
						actualAtt.testOutcome(),
						"Step " + stepIndex + ": attempt outcome for " + invId);
				final Set<Integer> expectedRawAttemptHits = deliveredAttemptHits(
						evidenceLog, inv * 10 + attNum, stepIndex);
				assertEquals(expectedRawAttemptHits,
						fixture.toProbeNumbers(
								actualAtt.hitMethods(fixture.vmClassName())),
						"Step " + stepIndex + ": individual attempt hits for "
								+ invId + " attempt " + attNum);
			}
			if (!reportedTraceAttempts.isEmpty() && promotedOnJvm.isEmpty()) {
				final InvocationEvidence invView = actual.toInvocationEvidence()
						.orElseThrow();
				if (expectedUnresolved.isEmpty()) {
					assertEquals(expectedDirect,
							fixture.toProbeNumbers(
									invView.hitMethods(fixture.vmClassName())),
							"Step " + stepIndex
									+ ": InvocationEvidence attempt union for "
									+ invId);
				}
			}

			// 3. Assert completeness and scope for reported invocations or
			// explicit gaps (or all invocations once reconciled).
			boolean hasIncompleteGap = false;
			boolean hasUnknownGap = false;
			ScopeTarget expectedGapScope = null;
			for (final ItfValue gElem : traceGaps) {
				final ItfValue.RecordVal gRec = gElem.asRecord();
				final ScopeTarget gScope = decodeUncertaintyScope(
						gRec.field("scope"),
						"step " + stepIndex + " completenessGap.scope");
				final TiaEvidenceCompleteness gComp = decodeCompleteness(
						gRec.field("completeness"),
						"step " + stepIndex + " completenessGap.completeness");
				if (gScope.covers(expectedExec)) {
					if (gComp == TiaEvidenceCompleteness.INCOMPLETE) {
						hasIncompleteGap = true;
					} else {
						hasUnknownGap = true;
					}
					expectedGapScope = ScopeTarget.widest(expectedGapScope,
							gScope);
				}
			}
			if (jvmsWithUncleanIntervalGap.contains(Integer.valueOf(jvm))) {
				hasUnknownGap = true;
				expectedGapScope = ScopeTarget.widest(expectedGapScope,
						ScopeTarget.jvm(jvmId(jvm)));
			}

			if (!reportedTraceAttempts.isEmpty() || hasIncompleteGap
					|| hasUnknownGap) {
				final TiaEvidenceCompleteness expectedComp;
				if (hasIncompleteGap) {
					expectedComp = TiaEvidenceCompleteness.INCOMPLETE;
				} else if (hasUnknownGap) {
					expectedComp = TiaEvidenceCompleteness.UNKNOWN;
				} else {
					expectedComp = TiaEvidenceCompleteness.COMPLETE;
				}
				assertEquals(expectedComp, actual.completeness(), "Step "
						+ stepIndex + ": completeness mismatch for " + invId);
				assertEquals(
						expectedComp == TiaEvidenceCompleteness.COMPLETE ? null
								: expectedGapScope,
						actual.completenessScope(), "Step " + stepIndex
								+ ": completenessScope mismatch for " + invId);
				final ScopeTarget expectedUncertainty = ScopeTarget.widest(
						expectedComp == TiaEvidenceCompleteness.COMPLETE ? null
								: expectedGapScope,
						expectedUnresolvedScope);
				assertEquals(expectedUncertainty, actual.uncertaintyScope(),
						"Step " + stepIndex + ": uncertaintyScope mismatch for "
								+ invId);
			}
		}

		// Assert every trace completeness gap is represented at its justified
		// scope (or widened conservatively for non-quiescent direct promotion).
		for (final ItfValue gElem : traceGaps) {
			final ItfValue.RecordVal gRec = gElem.asRecord();
			final ScopeTarget gScope = decodeUncertaintyScope(
					gRec.field("scope"),
					"step " + stepIndex + " completenessGap.scope");
			final TiaEvidenceCompleteness gComp = decodeCompleteness(
					gRec.field("completeness"),
					"step " + stepIndex + " completenessGap.completeness");
			final ScopeTarget expectedActualScope = (gScope
					.scope() == TiaUncertaintyScope.INVOCATION
					&& gComp == TiaEvidenceCompleteness.UNKNOWN
					&& widenedNonQuiescentDirectInvocations.contains(Integer
							.valueOf(parseInvocationNumber(gScope.targetId()))))
									? ScopeTarget.jvm(jvmId(jvmOfInvocation(
											parseInvocationNumber(
													gScope.targetId()),
											stepIndex)))
									: gScope;
			final boolean found = reconciled.completenessGaps().stream()
					.anyMatch(gap -> gap.completeness() == gComp
							&& gap.scope().equals(expectedActualScope));
			assertTrue(found,
					"Step " + stepIndex + ": expected completeness gap ("
							+ expectedActualScope + ", " + gComp + ") in "
							+ reconciled.completenessGaps());
		}
	}

	private static void assertFinalReconciledCompletenessMatches(
			final ReconciledRunEvidence finalRun, final ItfState state,
			final int stepIndex) {
		assertTrue(state.value("reconciled").asBoolean(),
				"Step " + stepIndex + ": expected reconciled=true");
		final Map<ItfValue, ItfValue> traceRecComp = state
				.value("reconciledCompleteness").asMap();

		boolean anyIncomplete = false;
		boolean anyUnknown = false;
		for (final int inv : ALL_INVOCATIONS) {
			final TiaEvidenceCompleteness expected = decodeCompleteness(
					traceRecComp.get(ItfValue.of(inv)), "step " + stepIndex
							+ " reconciledCompleteness[" + inv + "]");
			final ReconciledInvocationEvidence actual = finalRun
					.invocation(invocationId(inv)).orElseThrow();
			assertEquals(expected, actual.completeness(),
					"Step " + stepIndex
							+ ": final reconciled completeness mismatch for "
							+ invocationId(inv));
			if (expected == TiaEvidenceCompleteness.INCOMPLETE) {
				anyIncomplete = true;
			} else if (expected == TiaEvidenceCompleteness.UNKNOWN) {
				anyUnknown = true;
			}
		}

		final TiaEvidenceCompleteness expectedRunComp = anyIncomplete
				? TiaEvidenceCompleteness.INCOMPLETE
				: (anyUnknown ? TiaEvidenceCompleteness.UNKNOWN
						: TiaEvidenceCompleteness.COMPLETE);
		assertEquals(expectedRunComp, finalRun.runCompleteness(),
				"Step " + stepIndex + ": final runCompleteness mismatch");
		if (expectedRunComp == TiaEvidenceCompleteness.COMPLETE
				&& finalRun.unresolvedEvidence().isEmpty()) {
			assertNull(finalRun.runUncertaintyScope(), "Step " + stepIndex
					+ ": clean complete run must have null uncertainty scope");
		}
	}

	// =========================================================================
	// Helpers
	// =========================================================================

	private static int jvmOfInvocation(final int inv, final int stepIndex) {
		return switch (inv) {
		case 1, 2 -> 1;
		case 3 -> 2;
		default -> throw new UnmappedTraceActionException(
				"Unmapped invocation id " + inv + " at step " + stepIndex);
		};
	}

	private static int jvmOfContainer(final int container,
			final int stepIndex) {
		return switch (container) {
		case 1 -> 1;
		case 2 -> 2;
		default -> throw new UnmappedTraceActionException(
				"Unmapped container id " + container + " at step " + stepIndex);
		};
	}

	private static JvmHarness requireJvm(final Map<Integer, JvmHarness> jvms,
			final int jvmId, final int stepIndex) {
		final JvmHarness jvm = jvms.get(Integer.valueOf(jvmId));
		if (jvm == null) {
			throw new UnmappedTraceActionException(
					"Unmapped JVM id " + jvmId + " at step " + stepIndex);
		}
		return jvm;
	}

	private static Set<Integer> deliveredAttemptHits(
			final Set<ItfValue> evidenceLog, final int attemptKey,
			final int stepIndex) {
		final Set<Integer> hits = new LinkedHashSet<>();
		for (final ItfValue elem : evidenceLog) {
			final ItfValue.RecordVal ev = elem.asRecord();
			if (ev.field("attemptKeyOpt").asInt() == attemptKey
					&& decodeDeliveryOutcome(ev.field("outcome"), "step "
							+ stepIndex
							+ " evidenceLog.outcome") == TiaDeliveryOutcome.DELIVERED) {
				hits.addAll(decodeIntSet(ev.field("hits")));
			}
		}
		return Set.copyOf(hits);
	}

	private static int parseInvocationNumber(final String invId) {
		return Integer.parseInt(invId.substring("inv-".length()));
	}

	private static Set<Integer> decodeJvmLiveProbes(final ItfState state,
			final int jvm) {
		return decodeIntSet(state.value("jvms").asMap().get(ItfValue.of(jvm))
				.asRecord().field("liveProbes"));
	}

	private static Set<Integer> extractJvmLiveProbes(final JvmHarness jvm,
			final ProbeFixture fixture) {
		final Set<Integer> hits = new LinkedHashSet<>();
		for (final Map.Entry<Integer, Integer> entry : fixture
				.probeNumberToIndex().entrySet()) {
			if (jvm.probes[entry.getValue().intValue()]) {
				hits.add(entry.getKey());
			}
		}
		return Set.copyOf(hits);
	}

	private static Set<Integer> extractSnapshotProbes(
			final TiaEvidenceSnapshot snapshot, final ProbeFixture fixture) {
		final Set<Integer> hits = new LinkedHashSet<>();
		for (final var classHits : snapshot.getClassHits()) {
			assertEquals(fixture.classId(), classHits.getClassId());
			final boolean[] probes = classHits.getProbes();
			for (final Map.Entry<Integer, Integer> entry : fixture
					.probeNumberToIndex().entrySet()) {
				if (probes[entry.getValue().intValue()]) {
					hits.add(entry.getKey());
				}
			}
		}
		return Set.copyOf(hits);
	}

	private static ItfValue.RecordVal findPendingSnapshot(final ItfState state,
			final long snapId, final int stepIndex) {
		for (final ItfValue elem : state.value("pendingSnapshots").asSet()) {
			final ItfValue.RecordVal rec = elem.asRecord();
			if (rec.field("id").asLong() == snapId) {
				return rec;
			}
		}
		throw new AssertionError("Step " + stepIndex
				+ ": expected pending snapshot " + snapId + " in ITF state");
	}

	private static ItfValue.RecordVal findEvidenceById(final ItfState state,
			final long snapId, final int stepIndex) {
		for (final ItfValue elem : state.value("evidenceLog").asSet()) {
			final ItfValue.RecordVal rec = elem.asRecord();
			if (rec.field("id").asLong() == snapId) {
				return rec;
			}
		}
		throw new AssertionError("Step " + stepIndex
				+ ": expected evidence record " + snapId + " in ITF state");
	}

	private record JvmHarness(int id, RuntimeData data, ITiaAgent agent,
			boolean[] probes) {
	}

	private record CapturedSnapshotMeta(long traceSnapshotId, int jvm,
			long agentSnapshotId, int attemptKeyOpt,
			TestAttemptOutcome attemptOutcome,
			EvidenceAttribution traceAttribution, ScopeTarget traceScope,
			boolean wasQuiescent, Set<Integer> expectedHits,
			boolean isSharedSetup) {
	}

	// =========================================================================
	// Strict Action Classification: tia_runtime_attribution
	// =========================================================================

	private sealed interface AttributionAction {
		String describe();
	}

	private record RunContainerSetup(int container,
			int probe) implements AttributionAction {
		@Override
		public String describe() {
			return "runContainerSetup(" + container + "," + probe + ")";
		}
	}

	private record CollectContainerSetup(int container,
			long snapId) implements AttributionAction {
		@Override
		public String describe() {
			return "collectContainerSetup(" + container + "," + snapId + ")";
		}
	}

	private record StartAttempt(int inv, int att) implements AttributionAction {
		@Override
		public String describe() {
			return "startAttempt(" + inv + "," + att + ")";
		}
	}

	private record TestHitProbe(int inv, int att,
			int probe) implements AttributionAction {
		@Override
		public String describe() {
			return "testHitProbe(" + inv + "," + att + "," + probe + ")";
		}
	}

	private record TestBufferDelayedWrite(int inv, int att,
			int probe) implements AttributionAction {
		@Override
		public String describe() {
			return "testBufferDelayedWrite(" + inv + "," + att + "," + probe
					+ ")";
		}
	}

	private record FlushDelayedWrite(int jvm,
			int probe) implements AttributionAction {
		@Override
		public String describe() {
			return "flushDelayedWrite(" + jvm + "," + probe + ")";
		}
	}

	private record SubmitPooledTask(int inv, int att,
			int probe) implements AttributionAction {
		@Override
		public String describe() {
			return "submitPooledTask(" + inv + "," + att + "," + probe + ")";
		}
	}

	private record WorkerExecuteTask(int jvm, int originInv,
			int probe) implements AttributionAction {
		@Override
		public String describe() {
			return "workerExecuteTask(" + jvm + "," + originInv + "," + probe
					+ ")";
		}
	}

	private record EndAttemptAndCollect(int inv, int att,
			TestAttemptOutcome outcome,
			long snapId) implements AttributionAction {
		@Override
		public String describe() {
			return "endAttemptAndCollect(" + inv + "," + att + "," + outcome
					+ "," + snapId + ")";
		}
	}

	private record DrainPostRunSpillover(int jvm,
			long snapId) implements AttributionAction {
		@Override
		public String describe() {
			return "drainPostRunSpillover(" + jvm + "," + snapId + ")";
		}
	}

	private record DeliverSnapshot(long snapId,
			PendingSnapshotDeliveryAgent.Mode mode)
			implements
				AttributionAction {
		@Override
		public String describe() {
			return "deliverSnapshot(" + snapId + "," + mode + ")";
		}
	}

	private record JvmExitClean(int jvm) implements AttributionAction {
		@Override
		public String describe() {
			return "jvmExitClean(" + jvm + ")";
		}
	}

	private record JvmNeverReports(int jvm, boolean knownCrash,
			boolean scopeKnown) implements AttributionAction {
		@Override
		public String describe() {
			return "jvmNeverReports(" + jvm + ",knownCrash=" + knownCrash
					+ ",scopeKnown=" + scopeKnown + ")";
		}
	}

	private record ReconcileRun() implements AttributionAction {
		@Override
		public String describe() {
			return "reconcileRun";
		}
	}

	private static AttributionAction classifyAttributionAction(
			final ItfState prev, final ItfState curr, final int stepIndex) {
		final Set<String> changed = changedVariables(prev, curr);
		if (changed.isEmpty()) {
			throw new UnmappedTraceActionException("Step " + stepIndex
					+ " in tia_runtime_attribution trace has no state change");
		}

		// 1. reconcileRun
		if (!prev.value("reconciled").asBoolean()
				&& curr.value("reconciled").asBoolean()) {
			requireChangedSubset(changed,
					Set.of("reconciled", "reconciledCompleteness"), stepIndex,
					"reconcileRun");
			return new ReconcileRun();
		}

		// 2. JVM lifecycle transitions (jvmExitClean / jvmNeverReports)
		final Map<ItfValue, ItfValue> prevJvms = prev.value("jvms").asMap();
		final Map<ItfValue, ItfValue> currJvms = curr.value("jvms").asMap();
		for (final int j : ALL_JVMS) {
			final ItfValue.RecordVal pj = prevJvms.get(ItfValue.of(j))
					.asRecord();
			final ItfValue.RecordVal cj = currJvms.get(ItfValue.of(j))
					.asRecord();
			final String prevLife = variantTag(pj.field("lifecycle"),
					"prev.jvm.lifecycle");
			final String currLife = variantTag(cj.field("lifecycle"),
					"curr.jvm.lifecycle");
			validateJvmLifecycle(prevLife, stepIndex);
			validateJvmLifecycle(currLife, stepIndex);
			if (!prevLife.equals(currLife)) {
				if ("JvmRunning".equals(prevLife)
						&& "JvmExitedClean".equals(currLife)) {
					requireChangedSubset(changed, Set.of("jvms"), stepIndex,
							"jvmExitClean");
					return new JvmExitClean(j);
				}
				if ("JvmRunning".equals(prevLife)
						&& ("JvmMissingKnownCrash".equals(currLife)
								|| "JvmMissingUncertain".equals(currLife))) {
					requireChangedSubset(changed, Set.of("jvms",
							"liveTrueOrigins", "delayedWrites", "pooledQueue",
							"pendingSnapshots", "resolvedSnapshotIds",
							"evidenceLog", "completenessGaps",
							"seenMissingJvmKnownCrash",
							"seenMissingJvmUncertain", "seenWholeRunFallback"),
							stepIndex, "jvmNeverReports");
					return new JvmNeverReports(j,
							"JvmMissingKnownCrash".equals(currLife),
							cj.field("missingScopeKnown").asBoolean());
				}
				throw new UnmappedTraceActionException("Step " + stepIndex
						+ ": unmapped JVM lifecycle transition " + prevLife
						+ " -> " + currLife + " on JVM " + j);
			}
		}

		// 3. Snapshot delivery (deliverSnapshotOk / FailKnownLoss /
		// FailUncertain)
		final Set<Integer> resolvedAdded = setDifference(
				decodeIntSet(curr.value("resolvedSnapshotIds")),
				decodeIntSet(prev.value("resolvedSnapshotIds")));
		if (!resolvedAdded.isEmpty()) {
			requireChangedSubset(changed,
					Set.of("pendingSnapshots", "resolvedSnapshotIds",
							"evidenceLog", "completenessGaps", "attemptRecords",
							"deliveredTruth", "seenContainerSharedSetup",
							"seenRetryTwoAttempts", "seenDeliveryKnownLoss",
							"seenDeliveryUncertain"),
					stepIndex, "deliverSnapshot");
			final long snapId = singleElement(resolvedAdded,
					"resolved snapshot id").longValue();
			final ItfValue.RecordVal ev = findEvidenceById(curr, snapId,
					stepIndex);
			final TiaDeliveryOutcome outcome = decodeDeliveryOutcome(
					ev.field("outcome"),
					"step " + stepIndex + " evidenceLog.outcome");
			final PendingSnapshotDeliveryAgent.Mode mode = switch (outcome) {
			case DELIVERED -> PendingSnapshotDeliveryAgent.Mode.DELIVER_OK;
			case FAILED_KNOWN_LOSS ->
				PendingSnapshotDeliveryAgent.Mode.FAIL_KNOWN_LOSS;
			case FAILED_UNCERTAIN ->
				PendingSnapshotDeliveryAgent.Mode.FAIL_UNCERTAIN;
			default -> throw new UnmappedTraceActionException(
					"Unmapped delivery outcome at step " + stepIndex + ": "
							+ outcome);
			};
			return new DeliverSnapshot(snapId, mode);
		}

		// 4. Snapshot creation (collectContainerSetup / endAttemptAndCollect /
		// drainPostRunSpillover)
		final Set<Integer> createdAdded = setDifference(
				decodeIntSet(curr.value("createdSnapshotIds")),
				decodeIntSet(prev.value("createdSnapshotIds")));
		if (!createdAdded.isEmpty()) {
			final long snapId = singleElement(createdAdded,
					"created snapshot id").longValue();
			final ItfValue.RecordVal snapRec = findPendingSnapshot(curr, snapId,
					stepIndex);
			final int attKey = snapRec.field("attemptKeyOpt").asInt();
			final EvidenceAttribution attr = decodeAttribution(
					snapRec.field("attribution"),
					"step " + stepIndex + " pendingSnapshot.attribution");
			if (attKey != 0) {
				if (attr.isShared()) {
					throw new UnmappedTraceActionException("Step " + stepIndex
							+ ": attempt snapshot cannot carry SharedAttribution: "
							+ attr);
				}
				requireChangedSubset(changed,
						Set.of("attemptRecords", "jvms", "liveTrueOrigins",
								"nextSnapshotId", "pendingSnapshots",
								"createdSnapshotIds", "seenWholeRunFallback"),
						stepIndex, "endAttemptAndCollect");
				final ItfValue attVal = curr.value("attemptRecords").asMap()
						.get(ItfValue.of(attKey));
				if (attVal == null) {
					throw new UnmappedTraceActionException("Step " + stepIndex
							+ ": unknown attemptKeyOpt " + attKey);
				}
				final ItfValue.RecordVal attRec = attVal.asRecord();
				final TestAttemptOutcome outcome = decodeAttemptOutcome(
						attRec.field("outcome"),
						"step " + stepIndex + " attempt.outcome");
				return new EndAttemptAndCollect(attKey / 10, attKey % 10,
						outcome, snapId);
			}
			if (attr.isShared()) {
				requireChangedSubset(changed,
						Set.of("jvms", "liveTrueOrigins", "nextSnapshotId",
								"pendingSnapshots", "createdSnapshotIds"),
						stepIndex, "collectContainerSetup");
				final int container = Integer.parseInt(attr.scope().targetId()
						.substring("container-".length()));
				return new CollectContainerSetup(container, snapId);
			}
			if (attr.isUnresolved()) {
				requireChangedSubset(changed,
						Set.of("jvms", "liveTrueOrigins", "nextSnapshotId",
								"pendingSnapshots", "createdSnapshotIds",
								"seenWholeRunFallback"),
						stepIndex, "drainPostRunSpillover");
				return new DrainPostRunSpillover(snapRec.field("jvm").asInt(),
						snapId);
			}
			throw new UnmappedTraceActionException("Step " + stepIndex
					+ ": unmapped snapshot creation attribution " + attr);
		}

		// 5. Delayed writes (testBufferDelayedWrite / flushDelayedWrite)
		final Set<ItfValue> prevDelayed = prev.value("delayedWrites").asSet();
		final Set<ItfValue> currDelayed = curr.value("delayedWrites").asSet();
		final Set<ItfValue> addedDelayed = setDifference(currDelayed,
				prevDelayed);
		if (!addedDelayed.isEmpty()) {
			requireChangedSubset(changed,
					Set.of("delayedWrites", "executedByInvocation"), stepIndex,
					"testBufferDelayedWrite");
			final ItfValue.RecordVal dw = singleElement(addedDelayed,
					"buffered delayed write").asRecord();
			final int probe = dw.field("probe").asInt();
			final int originInv = variantValue(dw.field("origin"),
					"delayedWrite.origin").asInt();
			final int att = findActiveAttemptForInv(prev, originInv, stepIndex);
			return new TestBufferDelayedWrite(originInv, att, probe);
		}
		final Set<ItfValue> flushedDelayed = setDifference(prevDelayed,
				currDelayed);
		if (!flushedDelayed.isEmpty()) {
			requireChangedSubset(changed,
					Set.of("delayedWrites", "jvms", "liveTrueOrigins",
							"seenBufferedFlushDuringOtherInv",
							"seenDelayedWriteAfterLastInv"),
					stepIndex, "flushDelayedWrite");
			final ItfValue.RecordVal dw = singleElement(flushedDelayed,
					"flushed delayed write").asRecord();
			return new FlushDelayedWrite(dw.field("jvm").asInt(),
					dw.field("probe").asInt());
		}

		// 6. Pooled worker queue (submitPooledTask / workerExecuteTask)
		final Set<ItfValue> prevQueue = prev.value("pooledQueue").asSet();
		final Set<ItfValue> currQueue = curr.value("pooledQueue").asSet();
		final Set<ItfValue> addedTasks = setDifference(currQueue, prevQueue);
		if (!addedTasks.isEmpty()) {
			requireChangedSubset(changed, Set.of("pooledQueue", "jvms"),
					stepIndex, "submitPooledTask");
			final ItfValue.RecordVal task = singleElement(addedTasks,
					"submitted pooled task").asRecord();
			final int originInv = task.field("originInv").asInt();
			final int att = findActiveAttemptForInv(prev, originInv, stepIndex);
			return new SubmitPooledTask(originInv, att,
					task.field("probe").asInt());
		}
		final Set<ItfValue> executedTasks = setDifference(prevQueue, currQueue);
		if (!executedTasks.isEmpty()) {
			requireChangedSubset(changed,
					Set.of("pooledQueue", "jvms", "liveTrueOrigins",
							"executedByInvocation",
							"seenPooledTaskOutlivedTest",
							"seenWorkerWriteDuringOtherInv",
							"seenDelayedWriteAfterLastInv"),
					stepIndex, "workerExecuteTask");
			final ItfValue.RecordVal task = singleElement(executedTasks,
					"executed pooled task").asRecord();
			return new WorkerExecuteTask(task.field("jvm").asInt(),
					task.field("originInv").asInt(),
					task.field("probe").asInt());
		}

		// 7. startAttempt
		if (changed.contains("attemptRecords")) {
			requireChangedSubset(changed,
					Set.of("attemptRecords", "jvms",
							"seenConcurrentInvocations"),
					stepIndex, "startAttempt");
			final Map<ItfValue, ItfValue> prevAtts = prev
					.value("attemptRecords").asMap();
			final Map<ItfValue, ItfValue> currAtts = curr
					.value("attemptRecords").asMap();
			final List<Integer> startedKeys = new ArrayList<>();
			for (final Map.Entry<ItfValue, ItfValue> entry : currAtts
					.entrySet()) {
				final String prevOut = variantTag(prevAtts.get(entry.getKey())
						.asRecord().field("outcome"), "prev.attempt.outcome");
				final String currOut = variantTag(
						entry.getValue().asRecord().field("outcome"),
						"curr.attempt.outcome");
				if ("AttemptNotRun".equals(prevOut)
						&& "AttemptRunning".equals(currOut)) {
					startedKeys.add(Integer.valueOf(entry.getKey().asInt()));
				}
			}
			final int k = singleElement(new LinkedHashSet<>(startedKeys),
					"started attempt").intValue();
			return new StartAttempt(k / 10, k % 10);
		}

		// 8. runContainerSetup / testHitProbe (visible hit added to
		// liveTrueOrigins)
		if (changed.contains("liveTrueOrigins")) {
			final Map<ItfValue, ItfValue> prevOrigins = prev
					.value("liveTrueOrigins").asMap();
			final Map<ItfValue, ItfValue> currOrigins = curr
					.value("liveTrueOrigins").asMap();
			final List<ItfValue.RecordVal> addedHits = new ArrayList<>();
			for (final int j : ALL_JVMS) {
				final Set<ItfValue> added = setDifference(
						currOrigins.get(ItfValue.of(j)).asSet(),
						prevOrigins.get(ItfValue.of(j)).asSet());
				for (final ItfValue h : added) {
					addedHits.add(h.asRecord());
				}
			}
			final ItfValue.RecordVal hit = singleElement(
					new LinkedHashSet<>(addedHits), "visible truth hit");
			final int probe = hit.field("probe").asInt();
			final String originTag = variantTag(hit.field("origin"),
					"truthHit.origin");
			if ("OriginSharedSetup".equals(originTag)) {
				requireChangedSubset(changed, Set.of("jvms", "liveTrueOrigins"),
						stepIndex, "runContainerSetup");
				final int container = variantValue(hit.field("origin"),
						"truthHit.origin").asInt();
				return new RunContainerSetup(container, probe);
			}
			if ("OriginInvocation".equals(originTag)) {
				requireChangedSubset(changed,
						Set.of("jvms", "liveTrueOrigins",
								"executedByInvocation"),
						stepIndex, "testHitProbe");
				final int inv = variantValue(hit.field("origin"),
						"truthHit.origin").asInt();
				final int att = findActiveAttemptForInv(prev, inv, stepIndex);
				return new TestHitProbe(inv, att, probe);
			}
			throw new UnmappedTraceActionException("Step " + stepIndex
					+ ": unmapped TrueOrigin tag '" + originTag + "'");
		}

		throw new UnmappedTraceActionException("Step " + stepIndex
				+ " in tia_runtime_attribution trace could not be mapped (changed="
				+ changed + ")");
	}

	private static int findActiveAttemptForInv(final ItfState state,
			final int inv, final int stepIndex) {
		final int j = jvmOfInvocation(inv, stepIndex);
		final ItfValue jvmVal = state.value("jvms").asMap().get(ItfValue.of(j));
		if (jvmVal == null) {
			throw new UnmappedTraceActionException(
					"Step " + stepIndex + ": missing JVM " + j);
		}
		final Set<Integer> active = decodeIntSet(
				jvmVal.asRecord().field("activeAttempts"));
		for (final int key : active) {
			if (key / 10 == inv) {
				return key % 10;
			}
		}
		throw new UnmappedTraceActionException("Step " + stepIndex
				+ ": no active attempt for invocation " + inv);
	}

	private static void validateJvmLifecycle(final String tag,
			final int stepIndex) {
		switch (tag) {
		case "JvmRunning", "JvmExitedClean", "JvmMissingKnownCrash",
				"JvmMissingUncertain" ->
			{
			}
		default -> throw new UnmappedTraceActionException(
				"Unmapped JvmLifecycle '" + tag + "' at step " + stepIndex);
		}
	}

	// =========================================================================
	// Strict Action Classification: tia_runtime_itl_pooled
	// =========================================================================

	private sealed interface ItlAction {
		String describe();
	}

	private record ItlStartInvocation(int inv) implements ItlAction {
		@Override
		public String describe() {
			return "startInvocation(" + inv + ")";
		}
	}

	private record ItlEndInvocation() implements ItlAction {
		@Override
		public String describe() {
			return "endInvocation";
		}
	}

	private record ItlSubmitPooledTask(int originInv,
			int probe) implements ItlAction {
		@Override
		public String describe() {
			return "submitPooledTask(" + originInv + "," + probe + ")";
		}
	}

	private record ItlWorkerRunTask(int originInv,
			int probe) implements ItlAction {
		@Override
		public String describe() {
			return "workerRunTask(" + originInv + "," + probe + ")";
		}
	}

	private static ItlAction classifyItlAction(final ItfState prev,
			final ItfState curr, final int stepIndex) {
		final Set<String> changed = changedVariables(prev, curr);
		if (changed.isEmpty()) {
			throw new UnmappedTraceActionException("Step " + stepIndex
					+ " in tia_runtime_itl_pooled trace has no state change");
		}
		final String prevActive = variantTag(prev.value("activeTest"),
				"prev.activeTest");
		final String currActive = variantTag(curr.value("activeTest"),
				"curr.activeTest");
		validateItlActiveTag(prevActive, stepIndex);
		validateItlActiveTag(currActive, stepIndex);

		if ("NoInv".equals(prevActive) && "SomeInv".equals(currActive)) {
			requireChangedSubset(changed, Set.of("activeTest"), stepIndex,
					"startInvocation");
			return new ItlStartInvocation(
					variantValue(curr.value("activeTest"), "curr.activeTest")
							.asInt());
		}
		if ("SomeInv".equals(prevActive) && "NoInv".equals(currActive)) {
			requireChangedSubset(changed, Set.of("activeTest"), stepIndex,
					"endInvocation");
			return new ItlEndInvocation();
		}

		final Set<ItfValue> prevQ = prev.value("taskQueue").asSet();
		final Set<ItfValue> currQ = curr.value("taskQueue").asSet();
		final Set<ItfValue> submitted = setDifference(currQ, prevQ);
		if (!submitted.isEmpty()) {
			requireChangedSubset(changed,
					Set.of("taskQueue", "workerCreated", "workerItl"),
					stepIndex, "submitPooledTask");
			final ItfValue.RecordVal task = singleElement(submitted,
					"submitted ITL task").asRecord();
			return new ItlSubmitPooledTask(task.field("originInv").asInt(),
					task.field("probe").asInt());
		}
		final Set<ItfValue> ran = setDifference(prevQ, currQ);
		if (!ran.isEmpty()) {
			requireChangedSubset(
					changed, Set.of("taskQueue", "observedTruth",
							"directEvidence", "unresolvedEvidence"),
					stepIndex, "workerRunTask");
			final ItfValue.RecordVal task = singleElement(ran,
					"executed ITL task").asRecord();
			return new ItlWorkerRunTask(task.field("originInv").asInt(),
					task.field("probe").asInt());
		}

		throw new UnmappedTraceActionException("Step " + stepIndex
				+ " in tia_runtime_itl_pooled trace could not be mapped (changed="
				+ changed + ")");
	}

	private static void validateItlActiveTag(final String tag,
			final int stepIndex) {
		switch (tag) {
		case "NoInv", "SomeInv" -> {
		}
		default -> throw new UnmappedTraceActionException(
				"Unmapped OptInv '" + tag + "' at step " + stepIndex);
		}
	}

}
