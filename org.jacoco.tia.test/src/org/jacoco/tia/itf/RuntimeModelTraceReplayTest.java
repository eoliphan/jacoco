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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Conformance replay tests executing exported Quint/Apalache ITF traces from
 * the collection ({@code #25}) and attribution ({@code #26}) runtime models
 * through the TIA SPI ({@code ITiaAgent} / {@code RuntimeData}) and harness
 * reconciliation ({@code TiaEvidenceCollector} / {@code EvidenceReconciler})
 * (#43, parent #9).
 *
 * <p>
 * Per-context isolation traces ({@code isolation_*.itf.json}, belonging to
 * {@code #12}) are explicitly out of scope and excluded.
 * </p>
 */
class RuntimeModelTraceReplayTest {

	private static final Set<String> COLLECTION_TRACES = Set.of(
			"nominal_quiescent_collect.itf.json",
			"cached_frame_across_reset.itf.json",
			"racing_write_unknown.itf.json",
			"delivery_known_loss_incomplete.itf.json",
			"delivery_uncertain_unknown.itf.json");

	private static final Set<String> ATTRIBUTION_TRACES = Set.of(
			"attribution_sequential_isolation.itf.json",
			"attribution_retry_union.itf.json",
			"attribution_shared_setup.itf.json",
			"attribution_concurrent_unresolved.itf.json",
			"attribution_pooled_worker_late_write.itf.json",
			"attribution_buffered_write_during_other.itf.json",
			"attribution_delayed_after_last_invocation.itf.json",
			"attribution_whole_run_fallback.itf.json",
			"attribution_missing_jvm_incomplete.itf.json",
			"attribution_missing_jvm_unknown.itf.json");

	private static final Set<String> REJECTED_DIRTY_INIT_TRACES = Set.of(
			"rejected_dirty_init_counterexample.itf.json",
			"rejected_dirty_init_active_frame.itf.json");

	private static final Set<String> REJECTED_ITL_POOLED_TRACES = Set.of(
			"rejected_itl_pooled_counterexample.itf.json",
			"rejected_itl_pooled_reuse.itf.json");

	// =========================================================================
	// 1. Scope inventory: all #25/#26 traces covered, #12 isolation excluded
	// =========================================================================

	@Test
	void covers_every_non_isolation_runtime_trace_and_excludes_isolation_traces()
			throws IOException {
		final Path tracesDir = resolveTracesDir();
		final Set<String> discoveredInScope = new LinkedHashSet<>();
		final Set<String> discoveredIsolation = new LinkedHashSet<>();
		try (Stream<Path> paths = Files.list(tracesDir)) {
			paths.map(p -> p.getFileName().toString())
					.filter(name -> name.endsWith(".itf.json")).sorted()
					.forEach(name -> {
						if (name.startsWith("isolation_")) {
							discoveredIsolation.add(name);
						} else {
							discoveredInScope.add(name);
						}
					});
		}

		final Set<String> covered = new LinkedHashSet<>();
		covered.addAll(COLLECTION_TRACES);
		covered.addAll(ATTRIBUTION_TRACES);
		covered.addAll(REJECTED_DIRTY_INIT_TRACES);
		covered.addAll(REJECTED_ITL_POOLED_TRACES);

		assertEquals(19, covered.size());
		assertEquals(covered, discoveredInScope,
				"Every non-isolation ITF trace in specs/traces must be covered");
		assertFalse(discoveredIsolation.isEmpty(),
				"Expected out-of-scope #12 isolation traces to remain excluded");
		for (final String iso : discoveredIsolation) {
			assertFalse(covered.contains(iso),
					"Out-of-scope isolation trace must not be replayed: "
							+ iso);
		}
	}

	// =========================================================================
	// 2. Collection model (#25) traces through TIA SPI
	// =========================================================================

	@ParameterizedTest
	@ValueSource(strings = { "nominal_quiescent_collect.itf.json",
			"cached_frame_across_reset.itf.json",
			"racing_write_unknown.itf.json",
			"delivery_known_loss_incomplete.itf.json",
			"delivery_uncertain_unknown.itf.json" })
	void replays_collection_model_trace_through_tia_spi(final String fileName)
			throws IOException {
		final ItfTrace trace = loadTrace(fileName);
		final List<String> actions = CollectionTraceReplayer
				.replayRuntimeTrace(trace);
		assertEquals(trace.size() - 1, actions.size(),
				"Every state transition must map to an executed action in "
						+ fileName);
	}

	@Test
	void replays_session_update_lock_free_entry_callback_lookup_and_standalone_reset()
			throws IOException {
		// Build a valid tia_runtime trace exercising setSessionId,
		// writerEnterLoadedClass, consumerRequestLookup/CompleteLookup, and
		// standalone reset() during snapshot delivery.
		final ItfTrace base = loadTrace("nominal_quiescent_collect.itf.json");
		final ItfState s0 = base.state(0);

		final ItfState s1 = withVar(s0, 1, "sessionId", ItfValue.of(2));
		final ItfState s2 = withWriter(s1, 2, 1, "WWaitingLookup", 1, Set.of(),
				Set.of());
		final ItfState s3 = withVars(s2, 3,
				Map.of("loadedClasses", ItfValue.setOf(ItfValue.of(1)),
						"writers",
						putWriter(s2, 1, "WActive", 0, Set.of(1), Set.of())));
		final ItfValue hit11 = hit(1, 1);
		final ItfState s4 = withVars(s3, 4, Map.of("executedInInterval",
				ItfValue.setOf(hit11), "writers",
				putWriter(s3, 1, "WActive", 0, Set.of(1), Set.of(hit11))));
		final ItfState s5 = withVars(s4, 5,
				Map.of("liveProbes", ItfValue.setOf(hit11), "writers",
						putWriter(s4, 1, "WActive", 0, Set.of(1), Set.of())));
		final ItfState s6 = withWriter(s5, 6, 1, "WIdle", 0, Set.of(),
				Set.of());
		// Collect snapshot 1 with sessionId=2
		final ItfState s7 = withVar(s6, 7, "collector",
				collectorRecord(s6, "CWaitingStore", false, false, 0));
		final ItfState s8 = withVars(s7, 8,
				Map.of("collector",
						collectorRecord(s7, "CScanning", true, true, 0),
						"storeLockHolder",
						variant("SomeHolder", unitVariant("CollectorActor"))));
		final ItfState s9 = withVar(s8, 9, "collector",
				collectorRecord(s8, "CClearing", true, true, 1));
		final ItfState s10 = withVars(s9, 10,
				Map.of("collector",
						collectorRecord(s9, "CScanning", true, true, 0),
						"liveProbes", ItfValue.setOf()));
		final ItfValue snap1 = runtimeSnap(1, 2, Set.of(hit11), true);
		final ItfState s11 = withVars(s10, 11,
				Map.of("collector",
						collectorRecord(s10, "CIdle", false, false, 0),
						"storeLockHolder", unitVariant("NoHolder"),
						"nextSnapshotId", ItfValue.of(2), "pendingSnapshots",
						ItfValue.setOf(snap1), "createdIds",
						ItfValue.setOf(ItfValue.of(1)), "immutableSnapshotHits",
						ItfValue.mapOf(
								Map.of(ItfValue.of(1), ItfValue.setOf(hit11))),
						"executedInInterval", ItfValue.setOf(),
						"justCompletedQuiescentReset", ItfValue.of(true)));
		// Start delivery; while delivering, consumer triggers lookup for class
		// 2, writer 2 enters already-loaded class 1 lock-free, writes, and a
		// standalone reset() clears liveProbes without altering snapshot 1.
		final ItfState s12 = withVars(s11, 12,
				Map.of("consumer", consumerRecord("ConsBusy", snap1, 0),
						"consumerLockHolder",
						variant("SomeHolder", unitVariant("ConsumerActor"))));
		final ItfState s13 = withVar(s12, 13, "consumer",
				consumerRecord("ConsWaitingStore", snap1, 2));
		final ItfState s14 = withVars(s13, 14,
				Map.of("consumer", consumerRecord("ConsBusy", snap1, 0),
						"loadedClasses",
						ItfValue.setOf(ItfValue.of(1), ItfValue.of(2)),
						"seenLookupDuringDelivery", ItfValue.of(true)));
		final ItfState s15 = withWriter(s14, 15, 2, "WActive", 0, Set.of(1),
				Set.of());
		final ItfValue hit12 = hit(1, 2);
		final ItfState s16 = withVars(s15, 16, Map.of("executedInInterval",
				ItfValue.setOf(hit12), "justCompletedQuiescentReset",
				ItfValue.of(false), "writers",
				putWriter(s15, 2, "WActive", 0, Set.of(1), Set.of(hit12))));
		final ItfState s17 = withVars(s16, 17,
				Map.of("liveProbes", ItfValue.setOf(hit12), "writers",
						putWriter(s16, 2, "WActive", 0, Set.of(1), Set.of())));
		final ItfState s18 = withWriter(s17, 18, 2, "WIdle", 0, Set.of(),
				Set.of());
		final ItfState s19 = withVar(s18, 19, "resetter",
				resetterRecord("RWaitingStore", false));
		final ItfState s20 = withVars(s19, 20,
				Map.of("resetter", resetterRecord("RResetting", true),
						"storeLockHolder",
						variant("SomeHolder", unitVariant("ResetterActor"))));
		final ItfState s21 = withVars(s20, 21,
				Map.of("resetter", resetterRecord("RIdle", false),
						"storeLockHolder", unitVariant("NoHolder"),
						"liveProbes", ItfValue.setOf(), "executedInInterval",
						ItfValue.setOf(), "justCompletedQuiescentReset",
						ItfValue.of(true), "seenResetDuringDelivery",
						ItfValue.of(true)));
		final ItfState s22 = withVars(s21, 22, Map.of("consumer",
				consumerRecord("ConsIdle", runtimeSnap(0, 0, Set.of(), false),
						0),
				"consumerLockHolder", unitVariant("NoHolder"),
				"pendingSnapshots", ItfValue.setOf(), "resolvedIds",
				ItfValue.setOf(ItfValue.of(1)), "lastDelivery", deliveryRecord(
						1, 2, Set.of(hit11), "Complete", "DeliveredOk", true)));

		final ItfTrace custom = new ItfTrace(base.vars(),
				List.of(s0, s1, s2, s3, s4, s5, s6, s7, s8, s9, s10, s11, s12,
						s13, s14, s15, s16, s17, s18, s19, s20, s21, s22),
				OptionalInt.empty());
		final List<String> actions = CollectionTraceReplayer
				.replayRuntimeTrace(custom);
		assertTrue(actions.contains("setSessionId(2)"));
		assertTrue(actions.contains("consumerCompleteLookup(2)"));
		assertTrue(actions.contains("writerEnterLoadedClass(2,1)"));
		assertTrue(actions.contains("resetClearAndReleaseLock"));
	}

	// =========================================================================
	// 3. Attribution model (#26) traces through TIA SPI & EvidenceReconciler
	// =========================================================================

	@ParameterizedTest
	@ValueSource(strings = { "attribution_sequential_isolation.itf.json",
			"attribution_retry_union.itf.json",
			"attribution_shared_setup.itf.json",
			"attribution_concurrent_unresolved.itf.json",
			"attribution_pooled_worker_late_write.itf.json",
			"attribution_buffered_write_during_other.itf.json",
			"attribution_delayed_after_last_invocation.itf.json",
			"attribution_whole_run_fallback.itf.json",
			"attribution_missing_jvm_incomplete.itf.json",
			"attribution_missing_jvm_unknown.itf.json" })
	void replays_attribution_model_trace_through_spi_and_reconciler(
			final String fileName) throws IOException {
		final ItfTrace trace = loadTrace(fileName);
		final List<String> actions = AttributionTraceReplayer
				.replayAttributionTrace(trace);
		assertEquals(trace.size() - 1, actions.size(),
				"Every state transition must map to an executed action in "
						+ fileName);
	}

	@Test
	void replays_attribution_delivery_failures_and_unknown_scope_missing_jvm()
			throws IOException {
		// Derive a valid attribution trace from
		// attribution_missing_jvm_incomplete.itf.json that exercises
		// deliverSnapshotFailKnownLoss, deliverSnapshotFailUncertain, and
		// jvmNeverReports(..., scopeKnown=false) widening to ScopeRun.
		final ItfTrace base = loadTrace(
				"attribution_missing_jvm_incomplete.itf.json");
		// States 0..3: inv-1 starts, hits probe 1, collects pending snapshot 1.
		final ItfState s0 = base.state(0);
		final ItfState s1 = base.state(1);
		final ItfState s2 = base.state(2);
		final ItfState s3 = base.state(3);

		// State 4: deliverSnapshotFailKnownLoss(1) -> Incomplete for
		// ScopeInvocation(1).
		final ItfValue ev1 = attributionEvidence(1, 1, 11, Set.of(1),
				variant("DirectAttribution", ItfValue.of(1)),
				variant("ScopeInvocation", ItfValue.of(1)), "FailedKnownLoss",
				"Incomplete", true);
		final ItfValue gap1 = gapRecord(
				variant("ScopeInvocation", ItfValue.of(1)), "Incomplete");
		final ItfState s4 = withVars(s3, 4,
				Map.of("pendingSnapshots", ItfValue.setOf(),
						"resolvedSnapshotIds", ItfValue.setOf(ItfValue.of(1)),
						"evidenceLog", ItfValue.setOf(ev1), "completenessGaps",
						ItfValue.setOf(gap1), "attemptRecords",
						putAttempt(s3, 11, 1, 1, "AttemptPassed", Set.of(),
								true, "Incomplete"),
						"seenDeliveryKnownLoss", ItfValue.of(true)));

		// States 5..7: inv-2 starts, hits probe 2, collects pending snapshot 2.
		final ItfState s5 = withVars(s4, 5,
				Map.of("attemptRecords",
						putAttempt(s4, 21, 2, 1, "AttemptRunning", Set.of(),
								false, "Unknown"),
						"jvms", copyJvmFrom(s4, base.state(5), 1)));
		final ItfState s6 = withVars(s5, 6, Map.of("jvms",
				copyJvmFrom(s5, base.state(6), 1), "liveTrueOrigins",
				base.state(6).value("liveTrueOrigins"), "executedByInvocation",
				base.state(6).value("executedByInvocation")));
		final ItfState s7 = withVars(s6, 7, Map.of("attemptRecords",
				putAttempt(s6, 21, 2, 1, "AttemptPassed", Set.of(), false,
						"Unknown"),
				"jvms", copyJvmFrom(s6, base.state(7), 1), "liveTrueOrigins",
				base.state(7).value("liveTrueOrigins"), "nextSnapshotId",
				ItfValue.of(3), "pendingSnapshots",
				base.state(7).value("pendingSnapshots"), "createdSnapshotIds",
				ItfValue.setOf(ItfValue.of(1), ItfValue.of(2))));

		// State 8: deliverSnapshotFailUncertain(2) -> Unknown for
		// ScopeInvocation(2).
		final ItfValue ev2 = attributionEvidence(2, 1, 21, Set.of(2),
				variant("DirectAttribution", ItfValue.of(2)),
				variant("ScopeInvocation", ItfValue.of(2)), "FailedUncertain",
				"Unknown", true);
		final ItfValue gap2 = gapRecord(
				variant("ScopeInvocation", ItfValue.of(2)), "Unknown");
		final ItfState s8 = withVars(s7, 8, Map.of("pendingSnapshots",
				ItfValue.setOf(), "resolvedSnapshotIds",
				ItfValue.setOf(ItfValue.of(1), ItfValue.of(2)), "evidenceLog",
				ItfValue.setOf(ev1, ev2), "completenessGaps",
				ItfValue.setOf(gap1, gap2), "attemptRecords",
				putAttempt(s7, 21, 2, 1, "AttemptPassed", Set.of(), true,
						"Unknown"),
				"seenDeliveryUncertain", ItfValue.of(true)));

		// State 9: jvmExitClean(1)
		final ItfState s9 = withVar(s8, 9, "jvms",
				copyJvmFrom(s8, base.state(9), 1));

		// State 10: jvmNeverReports(2, knownCrash=true, scopeKnown=false) ->
		// ScopeRun Incomplete
		final ItfValue.RecordVal jvm2Crashed = base.state(10).value("jvms")
				.asMap().get(ItfValue.of(2)).asRecord();
		final Map<String, ItfValue> jvm2Fields = new LinkedHashMap<>(
				jvm2Crashed.fields());
		jvm2Fields.put("missingScopeKnown", ItfValue.of(false));
		final Map<ItfValue, ItfValue> jvms10 = new LinkedHashMap<>(
				s9.value("jvms").asMap());
		jvms10.put(ItfValue.of(2), new ItfValue.RecordVal(jvm2Fields));
		final ItfValue gapRun = gapRecord(unitVariant("ScopeRun"),
				"Incomplete");
		final ItfState s10 = withVars(s9, 10,
				Map.of("jvms", ItfValue.mapOf(jvms10), "completenessGaps",
						ItfValue.setOf(gap1, gap2, gapRun),
						"seenMissingJvmKnownCrash", ItfValue.of(true),
						"seenWholeRunFallback", ItfValue.of(true)));

		// State 11: reconcileRun -> all 3 invocations Incomplete
		final ItfState s11 = withVars(s10, 11, Map.of("reconciled",
				ItfValue.of(true), "reconciledCompleteness",
				ItfValue.mapOf(Map.of(ItfValue.of(1), unitVariant("Incomplete"),
						ItfValue.of(2), unitVariant("Incomplete"),
						ItfValue.of(3), unitVariant("Incomplete")))));

		final ItfTrace custom = new ItfTrace(base.vars(),
				List.of(s0, s1, s2, s3, s4, s5, s6, s7, s8, s9, s10, s11),
				OptionalInt.empty());
		final List<String> actions = AttributionTraceReplayer
				.replayAttributionTrace(custom);
		assertTrue(actions.contains("deliverSnapshot(1,FAIL_KNOWN_LOSS)"));
		assertTrue(actions.contains("deliverSnapshot(2,FAIL_UNCERTAIN)"));
		assertTrue(actions.contains(
				"jvmNeverReports(2,knownCrash=true,scopeKnown=false)"));
		assertTrue(actions.contains("reconcileRun"));
	}

	// =========================================================================
	// 4. Rejected-design counterexamples: Java does NOT reproduce violations
	// =========================================================================

	@ParameterizedTest
	@ValueSource(strings = { "rejected_dirty_init_counterexample.itf.json",
			"rejected_dirty_init_active_frame.itf.json" })
	void implementation_does_not_reproduce_rejected_dirty_init_violation(
			final String fileName) throws IOException {
		final ItfTrace trace = loadTrace(fileName);
		final List<String> actions = CollectionTraceReplayer
				.replayRejectedDirtyInitTrace(trace);
		assertEquals(trace.size() - 1, actions.size());
	}

	@ParameterizedTest
	@ValueSource(strings = { "rejected_itl_pooled_counterexample.itf.json",
			"rejected_itl_pooled_reuse.itf.json" })
	void implementation_does_not_reproduce_rejected_itl_pooled_violation(
			final String fileName) throws IOException {
		final ItfTrace trace = loadTrace(fileName);
		final List<String> actions = AttributionTraceReplayer
				.replayRejectedItlPooledTrace(trace);
		assertEquals(trace.size() - 1, actions.size());
	}

	// =========================================================================
	// 5. Deliberately mutated expected states MUST cause replay failure
	// =========================================================================

	@Test
	void fails_when_collection_trace_expected_hits_are_deliberately_changed()
			throws IOException {
		final ItfTrace trace = loadTrace("nominal_quiescent_collect.itf.json");
		final int lastIdx = trace.size() - 1;
		final ItfState last = trace.state(lastIdx);
		final ItfValue.RecordVal origDelivery = last.value("lastDelivery")
				.asRecord();
		final Map<String, ItfValue> mutatedDelivery = new LinkedHashMap<>(
				origDelivery.fields());
		// Deliberately change expected hits from {(1,1)} to {(1,2)}.
		mutatedDelivery.put("hits", ItfValue.setOf(hit(1, 2)));

		final ItfTrace mutated = replaceState(trace, lastIdx,
				withVar(last, lastIdx, "lastDelivery",
						new ItfValue.RecordVal(mutatedDelivery)));
		assertThrows(AssertionError.class,
				() -> CollectionTraceReplayer.replayRuntimeTrace(mutated));
	}

	@Test
	void fails_when_collection_trace_expected_completeness_is_deliberately_changed()
			throws IOException {
		final ItfTrace trace = loadTrace(
				"delivery_known_loss_incomplete.itf.json");
		final int lastIdx = trace.size() - 1;
		final ItfState last = trace.state(lastIdx);
		final ItfValue.RecordVal origDelivery = last.value("lastDelivery")
				.asRecord();
		final Map<String, ItfValue> mutatedDelivery = new LinkedHashMap<>(
				origDelivery.fields());
		// Deliberately change expected completeness from Incomplete to
		// Complete.
		mutatedDelivery.put("completeness", unitVariant("Complete"));

		final ItfTrace mutated = replaceState(trace, lastIdx,
				withVar(last, lastIdx, "lastDelivery",
						new ItfValue.RecordVal(mutatedDelivery)));
		assertThrows(AssertionError.class,
				() -> CollectionTraceReplayer.replayRuntimeTrace(mutated));
	}

	@Test
	void fails_when_attribution_trace_expected_hits_are_deliberately_changed()
			throws IOException {
		final ItfTrace trace = loadTrace("attribution_retry_union.itf.json");
		final int lastIdx = trace.size() - 1;
		final ItfState last = trace.state(lastIdx);
		// Deliberately drop probe 2 from Attempt 2's expected directHits.
		final ItfState mutatedLast = withVar(last, lastIdx, "attemptRecords",
				putAttempt(last, 12, 1, 2, "AttemptPassed", Set.of(), true,
						"Complete"));

		final ItfTrace mutated = replaceState(trace, lastIdx, mutatedLast);
		assertThrows(AssertionError.class,
				() -> AttributionTraceReplayer.replayAttributionTrace(mutated));
	}

	@Test
	void fails_when_attribution_trace_expected_attribution_is_deliberately_changed()
			throws IOException {
		final ItfTrace trace = loadTrace("attribution_shared_setup.itf.json");
		final int step3 = 3;
		final ItfState s3 = trace.state(step3);
		// Deliberately change SharedAttribution(1) in evidenceLog to
		// UnresolvedAttribution(ScopeContainer(1)) while keeping the pending
		// snapshot shared.
		final ItfValue wrongEv = attributionEvidence(1, 1, 0, Set.of(3),
				variant("UnresolvedAttribution",
						variant("ScopeContainer", ItfValue.of(1))),
				variant("ScopeContainer", ItfValue.of(1)), "DeliveredOk",
				"Complete", true);
		final ItfTrace mutated = replaceState(trace, step3,
				withVar(s3, step3, "evidenceLog", ItfValue.setOf(wrongEv)));
		assertThrows(AssertionError.class,
				() -> AttributionTraceReplayer.replayAttributionTrace(mutated));
	}

	@Test
	void fails_when_attribution_trace_expected_scope_is_deliberately_changed()
			throws IOException {
		final ItfTrace trace = loadTrace(
				"attribution_delayed_after_last_invocation.itf.json");
		final int lastIdx = trace.size() - 1;
		final ItfState last = trace.state(lastIdx);
		// Deliberately widen expected scope in evidenceLog from ScopeJvm(1) to
		// ScopeRun while the pending snapshot was captured at ScopeJvm(1).
		final Set<ItfValue> mutatedLog = new LinkedHashSet<>();
		for (final ItfValue elem : last.value("evidenceLog").asSet()) {
			final ItfValue.RecordVal rec = elem.asRecord();
			if (rec.field("id").asInt() == 3) {
				final Map<String, ItfValue> fields = new LinkedHashMap<>(
						rec.fields());
				fields.put("attribution", variant("UnresolvedAttribution",
						unitVariant("ScopeRun")));
				fields.put("affectedScope", unitVariant("ScopeRun"));
				mutatedLog.add(new ItfValue.RecordVal(fields));
			} else {
				mutatedLog.add(elem);
			}
		}
		final ItfTrace mutated = replaceState(trace, lastIdx, withVar(last,
				lastIdx, "evidenceLog", ItfValue.setOf(mutatedLog)));
		assertThrows(AssertionError.class,
				() -> AttributionTraceReplayer.replayAttributionTrace(mutated));
	}

	@Test
	void fails_when_attribution_trace_expected_reconciled_completeness_is_deliberately_changed()
			throws IOException {
		final ItfTrace trace = loadTrace(
				"attribution_missing_jvm_incomplete.itf.json");
		final int lastIdx = trace.size() - 1;
		final ItfState last = trace.state(lastIdx);
		// Deliberately claim missing JVM 2's invocation 3 is Complete instead
		// of Incomplete.
		final ItfState mutatedLast = withVar(last, lastIdx,
				"reconciledCompleteness",
				ItfValue.mapOf(Map.of(ItfValue.of(1), unitVariant("Complete"),
						ItfValue.of(2), unitVariant("Complete"), ItfValue.of(3),
						unitVariant("Complete"))));

		final ItfTrace mutated = replaceState(trace, lastIdx, mutatedLast);
		assertThrows(AssertionError.class,
				() -> AttributionTraceReplayer.replayAttributionTrace(mutated));
	}

	// =========================================================================
	// 6. Unmapped trace actions and unknown tags MUST fail explicitly
	// =========================================================================

	@Test
	void fails_explicitly_on_unmapped_collection_trace_actions_and_tags()
			throws IOException {
		final ItfTrace base = loadTrace("nominal_quiescent_collect.itf.json");

		// 6a. Unmapped state transition (liveProbes mutates without writer
		// flush)
		final ItfTrace phantomHit = new ItfTrace(base.vars(),
				List.of(base.state(0),
						withVar(base.state(0), 1, "liveProbes",
								ItfValue.setOf(hit(1, 1)))),
				OptionalInt.empty());
		final UnmappedTraceActionException ex1 = assertThrows(
				UnmappedTraceActionException.class,
				() -> CollectionTraceReplayer.replayRuntimeTrace(phantomHit));
		assertTrue(ex1.getMessage().contains("Step 1"));

		// 6b. Stuttering no-op transition
		final ItfTrace stutter = new ItfTrace(base.vars(),
				List.of(base.state(0), new ItfState(1, base.state(0).values())),
				OptionalInt.empty());
		assertThrows(UnmappedTraceActionException.class,
				() -> CollectionTraceReplayer.replayRuntimeTrace(stutter));

		// 6c. Unknown CollectorPhase variant tag
		final ItfTrace unknownPhase = new ItfTrace(base.vars(),
				List.of(base.state(0),
						withVar(base.state(0), 1, "collector",
								collectorRecord(base.state(0), "CFuturePhase",
										false, false, 0))),
				OptionalInt.empty());
		final UnmappedTraceActionException ex3 = assertThrows(
				UnmappedTraceActionException.class,
				() -> CollectionTraceReplayer.replayRuntimeTrace(unknownPhase));
		assertTrue(ex3.getMessage().contains("CFuturePhase"));

		// 6d. Unknown DeliveryOutcome variant tag
		final int lastIdx = base.size() - 1;
		final ItfValue.RecordVal origDel = base.state(lastIdx)
				.value("lastDelivery").asRecord();
		final Map<String, ItfValue> badDel = new LinkedHashMap<>(
				origDel.fields());
		badDel.put("outcome", unitVariant("TeleportedOutcome"));
		final ItfTrace unknownOutcome = replaceState(base, lastIdx,
				withVar(base.state(lastIdx), lastIdx, "lastDelivery",
						new ItfValue.RecordVal(badDel)));
		final UnmappedTraceActionException ex4 = assertThrows(
				UnmappedTraceActionException.class,
				() -> CollectionTraceReplayer
						.replayRuntimeTrace(unknownOutcome));
		assertTrue(ex4.getMessage().contains("TeleportedOutcome"));

		// 6e. Wrong schema (e.g. passing an attribution trace to collection
		// replayer)
		final ItfTrace wrongSchema = loadTrace(
				"attribution_retry_union.itf.json");
		assertThrows(UnmappedTraceActionException.class,
				() -> CollectionTraceReplayer.replayRuntimeTrace(wrongSchema));
	}

	@Test
	void fails_explicitly_on_unmapped_attribution_trace_actions_and_tags()
			throws IOException {
		final ItfTrace base = loadTrace("attribution_retry_union.itf.json");

		// 6a. Unmapped transition (reconciledCompleteness changes while
		// reconciled stays false)
		final ItfTrace unmapped = new ItfTrace(base.vars(),
				List.of(base.state(0),
						withVar(base.state(0), 1, "reconciledCompleteness",
								ItfValue.mapOf(Map.of(ItfValue.of(1),
										unitVariant("Complete"), ItfValue.of(2),
										unitVariant("Unknown"), ItfValue.of(3),
										unitVariant("Unknown"))))),
				OptionalInt.empty());
		final UnmappedTraceActionException ex1 = assertThrows(
				UnmappedTraceActionException.class,
				() -> AttributionTraceReplayer
						.replayAttributionTrace(unmapped));
		assertTrue(ex1.getMessage().contains("Step 1"));

		// 6b. Unknown JvmLifecycle variant tag
		final Map<ItfValue, ItfValue> badJvms = new LinkedHashMap<>(
				base.state(0).value("jvms").asMap());
		final Map<String, ItfValue> badJvm1 = new LinkedHashMap<>(
				badJvms.get(ItfValue.of(1)).asRecord().fields());
		badJvm1.put("lifecycle", unitVariant("JvmTeleported"));
		badJvms.put(ItfValue.of(1), new ItfValue.RecordVal(badJvm1));
		final ItfTrace unknownLife = new ItfTrace(
				base.vars(), List
						.of(base.state(0),
								withVar(base.state(0), 1, "jvms",
										ItfValue.mapOf(badJvms))),
				OptionalInt.empty());
		final UnmappedTraceActionException ex2 = assertThrows(
				UnmappedTraceActionException.class,
				() -> AttributionTraceReplayer
						.replayAttributionTrace(unknownLife));
		assertTrue(ex2.getMessage().contains("JvmTeleported"));

		// 6c. Unknown Attribution variant tag
		final ItfValue.RecordVal origSnap = base.state(3)
				.value("pendingSnapshots").asSet().iterator().next().asRecord();
		final Map<String, ItfValue> badSnap = new LinkedHashMap<>(
				origSnap.fields());
		badSnap.put("attribution",
				variant("FutureAttribution", ItfValue.of(1)));
		final ItfTrace unknownAttr = replaceState(base, 3,
				withVar(base.state(3), 3, "pendingSnapshots",
						ItfValue.setOf(new ItfValue.RecordVal(badSnap))));
		final UnmappedTraceActionException ex3 = assertThrows(
				UnmappedTraceActionException.class,
				() -> AttributionTraceReplayer
						.replayAttributionTrace(unknownAttr));
		assertTrue(ex3.getMessage().contains("FutureAttribution"));

		// 6d. Unmapped transitions in rejected-design replayers also fail
		// explicitly
		final ItfTrace dirtyBase = loadTrace(
				"rejected_dirty_init_counterexample.itf.json");
		final ItfTrace badDirty = new ItfTrace(dirtyBase.vars(),
				List.of(dirtyBase.state(0),
						withVar(dirtyBase.state(0), 1, "dirtyClasses",
								ItfValue.setOf(ItfValue.of(1)))),
				OptionalInt.empty());
		assertThrows(UnmappedTraceActionException.class,
				() -> CollectionTraceReplayer
						.replayRejectedDirtyInitTrace(badDirty));

		final ItfTrace itlBase = loadTrace(
				"rejected_itl_pooled_counterexample.itf.json");
		final ItfTrace badItl = new ItfTrace(itlBase.vars(),
				List.of(itlBase.state(0), withVar(itlBase.state(0), 1,
						"workerCreated", ItfValue.of(true))),
				OptionalInt.empty());
		assertThrows(UnmappedTraceActionException.class,
				() -> AttributionTraceReplayer
						.replayRejectedItlPooledTrace(badItl));
	}

	// =========================================================================
	// Helpers
	// =========================================================================

	private static Path resolveTracesDir() {
		final Path direct = Path.of("specs/traces");
		if (Files.isDirectory(direct)) {
			return direct;
		}
		final Path parent = Path.of("../specs/traces");
		assertTrue(Files.isDirectory(parent),
				"Expected specs/traces directory at " + parent);
		return parent;
	}

	private static ItfTrace loadTrace(final String fileName)
			throws IOException {
		return ItfTraceLoader.load(resolveTracesDir().resolve(fileName));
	}

	private static ItfTrace replaceState(final ItfTrace trace, final int index,
			final ItfState replacement) {
		final List<ItfState> updated = new ArrayList<>(trace.states());
		updated.set(index, replacement);
		return new ItfTrace(trace.vars(), updated, trace.loopIndex());
	}

	private static ItfState withVar(final ItfState base, final int index,
			final String key, final ItfValue value) {
		return withVars(base, index, Map.of(key, value));
	}

	private static ItfState withVars(final ItfState base, final int index,
			final Map<String, ItfValue> updates) {
		final Map<String, ItfValue> copy = new LinkedHashMap<>(base.values());
		copy.putAll(updates);
		return new ItfState(index, copy);
	}

	private static ItfValue unitVariant(final String tag) {
		return ItfValue.recordOf(
				Map.of("tag", ItfValue.of(tag), "value", ItfValue.tupleOf()));
	}

	private static ItfValue variant(final String tag, final ItfValue payload) {
		return ItfValue
				.recordOf(Map.of("tag", ItfValue.of(tag), "value", payload));
	}

	private static ItfValue hit(final int cls, final int probe) {
		return ItfValue.recordOf(
				Map.of("cls", ItfValue.of(cls), "probe", ItfValue.of(probe)));
	}

	private static ItfValue putWriter(final ItfState base, final int writerId,
			final String phase, final int pendingCls,
			final Set<Integer> cachedClasses, final Set<ItfValue> writeBuffer) {
		final Map<ItfValue, ItfValue> writers = new LinkedHashMap<>(
				base.value("writers").asMap());
		final Set<ItfValue> cachedSet = new LinkedHashSet<>();
		for (final Integer c : cachedClasses) {
			cachedSet.add(ItfValue.of(c.intValue()));
		}
		writers.put(ItfValue.of(writerId),
				ItfValue.recordOf(Map.of("phase", unitVariant(phase),
						"pendingLookupClass", ItfValue.of(pendingCls),
						"cachedClasses", ItfValue.setOf(cachedSet),
						"cachedBeforeReset", ItfValue.setOf(), "writeBuffer",
						ItfValue.setOf(writeBuffer))));
		return ItfValue.mapOf(writers);
	}

	private static ItfState withWriter(final ItfState base, final int index,
			final int writerId, final String phase, final int pendingCls,
			final Set<Integer> cachedClasses, final Set<ItfValue> writeBuffer) {
		return withVar(base, index, "writers", putWriter(base, writerId, phase,
				pendingCls, cachedClasses, writeBuffer));
	}

	private static ItfValue collectorRecord(final ItfState base,
			final String phase, final boolean wasQuiescent,
			final boolean fromCleanInterval, final int clearingClass) {
		final Map<String, ItfValue> fields = new LinkedHashMap<>(
				base.value("collector").asRecord().fields());
		fields.put("phase", unitVariant(phase));
		fields.put("wasQuiescent", ItfValue.of(wasQuiescent));
		fields.put("fromCleanInterval", ItfValue.of(fromCleanInterval));
		fields.put("clearingClass", ItfValue.of(clearingClass));
		return new ItfValue.RecordVal(fields);
	}

	private static ItfValue resetterRecord(final String phase,
			final boolean wasQuiescent) {
		return ItfValue.recordOf(Map.of("phase", unitVariant(phase),
				"wasQuiescent", ItfValue.of(wasQuiescent)));
	}

	private static ItfValue consumerRecord(final String phase,
			final ItfValue activeSnap, final int lookupClass) {
		return ItfValue
				.recordOf(Map.of("phase", unitVariant(phase), "activeSnap",
						activeSnap, "lookupClass", ItfValue.of(lookupClass)));
	}

	private static ItfValue runtimeSnap(final int id, final int sessionId,
			final Set<ItfValue> hits, final boolean wasQuiescent) {
		return ItfValue.recordOf(Map.of("id", ItfValue.of(id), "sessionId",
				ItfValue.of(sessionId), "hits", ItfValue.setOf(hits),
				"wasQuiescent", ItfValue.of(wasQuiescent), "losslessOk",
				ItfValue.of(true)));
	}

	private static ItfValue deliveryRecord(final int id, final int sessionId,
			final Set<ItfValue> hits, final String completeness,
			final String outcome, final boolean wasQuiescent) {
		return ItfValue.recordOf(Map.of("id", ItfValue.of(id), "sessionId",
				ItfValue.of(sessionId), "hits", ItfValue.setOf(hits),
				"completeness", unitVariant(completeness), "outcome",
				unitVariant(outcome), "wasQuiescent",
				ItfValue.of(wasQuiescent)));
	}

	private static ItfValue attributionEvidence(final int id, final int jvm,
			final int attemptKeyOpt, final Set<Integer> hits,
			final ItfValue attribution, final ItfValue affectedScope,
			final String outcome, final String completeness,
			final boolean wasQuiescent) {
		final Set<ItfValue> hitSet = new LinkedHashSet<>();
		for (final Integer p : hits) {
			hitSet.add(ItfValue.of(p.intValue()));
		}
		return ItfValue.recordOf(Map.of("id", ItfValue.of(id), "jvm",
				ItfValue.of(jvm), "attemptKeyOpt", ItfValue.of(attemptKeyOpt),
				"hits", ItfValue.setOf(hitSet), "attribution", attribution,
				"affectedScope", affectedScope, "outcome", unitVariant(outcome),
				"completeness", unitVariant(completeness), "wasQuiescent",
				ItfValue.of(wasQuiescent)));
	}

	private static ItfValue gapRecord(final ItfValue scope,
			final String completeness) {
		return ItfValue.recordOf(Map.of("scope", scope, "completeness",
				unitVariant(completeness)));
	}

	private static ItfValue putAttempt(final ItfState base, final int key,
			final int inv, final int att, final String outcome,
			final Set<Integer> directHits, final boolean reported,
			final String completeness) {
		final Map<ItfValue, ItfValue> map = new LinkedHashMap<>(
				base.value("attemptRecords").asMap());
		final Set<ItfValue> hitSet = new LinkedHashSet<>();
		for (final Integer p : directHits) {
			hitSet.add(ItfValue.of(p.intValue()));
		}
		map.put(ItfValue.of(key),
				ItfValue.recordOf(Map.of("inv", ItfValue.of(inv), "att",
						ItfValue.of(att), "outcome", unitVariant(outcome),
						"directHits", ItfValue.setOf(hitSet), "reported",
						ItfValue.of(reported), "completeness",
						unitVariant(completeness))));
		return ItfValue.mapOf(map);
	}

	private static ItfValue copyJvmFrom(final ItfState targetBase,
			final ItfState source, final int jvm) {
		final Map<ItfValue, ItfValue> map = new LinkedHashMap<>(
				targetBase.value("jvms").asMap());
		map.put(ItfValue.of(jvm),
				source.value("jvms").asMap().get(ItfValue.of(jvm)));
		return ItfValue.mapOf(map);
	}

}
