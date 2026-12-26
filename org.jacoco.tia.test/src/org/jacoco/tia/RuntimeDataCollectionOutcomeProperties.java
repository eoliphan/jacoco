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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.runtime.CollectionOutcome;
import org.jacoco.core.runtime.DeliveryOutcome;
import org.jacoco.core.runtime.EvidenceCompleteness;
import org.jacoco.core.runtime.ExecutionDataSnapshot;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.UncertaintyScope;
import org.jacoco.tia.itf.ItfState;
import org.jacoco.tia.itf.ItfTrace;
import org.jacoco.tia.itf.ItfTraceLoader;
import org.jacoco.tia.itf.ItfValue;

import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;

/**
 * Property-based checks and Quint runtime model trace comparisons verifying
 * that {@link RuntimeData} collection and delivery outcomes satisfy the
 * invariants in {@code specs/tia_runtime.qnt}.
 */
class RuntimeDataCollectionOutcomeProperties {

	private static final int MODEL_PROBES_PER_CLASS = 2;

	@Property(tries = 200)
	void delivery_completeness_and_snapshot_retention_match_quint_safety_invariants(
			@ForAll final boolean quiescent,
			@ForAll final UncertaintyScope scope, @ForAll final boolean hasHits,
			@ForAll final DeliveryOutcome resolution) {
		final RuntimeData data = new RuntimeData();
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(1L), "com/example/ModelClass", 4)
				.getProbes();
		if (hasHits) {
			probes[1] = true;
		}

		final ExecutionDataSnapshot snapshot = data
				.captureHitsAndReset(quiescent, scope);
		assertEquals(1, data.getPendingSnapshots().size());
		assertNotNull(data.getPendingSnapshot(snapshot.getId()));
		assertEquals(hasHits, snapshot.hasHits());
		assertEquals(quiescent, snapshot.isQuiescent());

		final CollectionOutcome outcome = switch (resolution) {
		case DELIVERED -> data.acknowledgeDelivery(snapshot.getId());
		case FAILED_KNOWN_LOSS ->
			data.recordKnownLoss(snapshot.getId(), new IOException("loss"));
		case FAILED_UNCERTAIN -> data.recordUncertainDelivery(snapshot.getId(),
				new IOException("uncertain"));
		};

		// Snapshot retention invariant: resolved snapshot leaves pending set,
		// and outcome keeps the immutable snapshot unchanged.
		assertTrue(data.getPendingSnapshots().isEmpty());
		assertNull(data.getPendingSnapshot(snapshot.getId()));
		assertEquals(hasHits, outcome.hasHits());
		assertEquals(resolution, outcome.getDeliveryOutcome());

		// deliveryCompletenessSafety invariant from specs/tia_runtime.qnt:
		final UncertaintyScope expectedNonQuiescentScope = scope
				.ordinal() < UncertaintyScope.JVM.ordinal()
						? UncertaintyScope.JVM
						: scope;
		if (resolution == DeliveryOutcome.FAILED_KNOWN_LOSS) {
			assertEquals(EvidenceCompleteness.INCOMPLETE,
					outcome.getCompleteness());
			assertFalse(outcome.isDelivered());
			assertEquals(quiescent ? scope : expectedNonQuiescentScope,
					outcome.getAffectedScope());
		}
		if (resolution == DeliveryOutcome.FAILED_UNCERTAIN) {
			assertEquals(EvidenceCompleteness.UNKNOWN,
					outcome.getCompleteness());
			assertFalse(outcome.isDelivered());
			assertEquals(quiescent ? scope : expectedNonQuiescentScope,
					outcome.getAffectedScope());
		}
		if (!quiescent && resolution == DeliveryOutcome.DELIVERED) {
			assertEquals(EvidenceCompleteness.UNKNOWN,
					outcome.getCompleteness());
			assertEquals(expectedNonQuiescentScope, outcome.getAffectedScope());
		}
		if (!quiescent) {
			assertFalse(outcome.isComplete());
		}
		if (outcome.isComplete()) {
			assertEquals(DeliveryOutcome.DELIVERED,
					outcome.getDeliveryOutcome());
			assertTrue(outcome.isQuiescent());
			assertNull(outcome.getAffectedScope());
		}
	}

	@Example
	void runtime_outcomes_agree_with_exported_tia_runtime_itf_traces()
			throws IOException {
		verifyAgainstTrace("nominal_quiescent_collect.itf.json", true,
				DeliveryOutcome.DELIVERED);
		verifyAgainstTrace("racing_write_unknown.itf.json", false,
				DeliveryOutcome.DELIVERED);
		verifyAgainstTrace("delivery_known_loss_incomplete.itf.json", true,
				DeliveryOutcome.FAILED_KNOWN_LOSS);
		verifyAgainstTrace("delivery_uncertain_unknown.itf.json", true,
				DeliveryOutcome.FAILED_UNCERTAIN);
	}

	@Example
	void cached_frame_across_reset_trace_agrees_with_two_cycle_runtime_collection()
			throws IOException {
		final ItfTrace trace = loadTrace("cached_frame_across_reset.itf.json");
		final ItfState finalState = trace.state(trace.size() - 1);

		final RuntimeData data = new RuntimeData();
		data.setSessionId("1");
		final boolean[] cachedProbes = data.getExecutionData(Long.valueOf(1L),
				"Class1", MODEL_PROBES_PER_CLASS).getProbes();
		// Probe 1 in 1-indexed Quint model maps to index 0.
		cachedProbes[0] = true;

		// Cycle 1: non-quiescent collection while active frame still holds
		// cachedProbes.
		final CollectionOutcome first = data.collectHitsAndReset(
				new ExecutionDataStore(), new SessionInfoStore(), false);
		assertEquals(DeliveryOutcome.DELIVERED, first.getDeliveryOutcome());
		assertEquals(EvidenceCompleteness.UNKNOWN, first.getCompleteness());
		assertEquals(Set.of("1:1"), extractModelHits(first.getSnapshot()));

		// Active frame writes probe 2 (index 1) across Reset using cached
		// reference, then stops.
		cachedProbes[1] = true;

		// Cycle 2: quiescent collection captures probe 2 losslessly and leaves
		// live probes empty.
		final CollectionOutcome second = data.collectHitsAndReset(
				new ExecutionDataStore(), new SessionInfoStore(), true);
		assertMatchesFinalDelivery(finalState, second);
		assertFalse(data.getExecutionData(Long.valueOf(1L), "Class1",
				MODEL_PROBES_PER_CLASS).hasHits());
		assertTrue(data.getPendingSnapshots().isEmpty());
	}

	private static void verifyAgainstTrace(final String traceName,
			final boolean quiescent, final DeliveryOutcome deliveryMode)
			throws IOException {
		final ItfTrace trace = loadTrace(traceName);
		final ItfState finalState = trace.state(trace.size() - 1);

		final RuntimeData data = new RuntimeData();
		data.setSessionId("1");
		final boolean[] probes1 = data.getExecutionData(Long.valueOf(1L),
				"Class1", MODEL_PROBES_PER_CLASS).getProbes();
		probes1[0] = true;
		if ("nominal_quiescent_collect.itf.json".equals(traceName)) {
			// Load unhit class 2 matching nominalQuiescentCollectionTest.
			data.getExecutionData(Long.valueOf(2L), "Class2",
					MODEL_PROBES_PER_CLASS);
		}

		final ExecutionDataSnapshot snap = data.captureHitsAndReset(quiescent);
		final CollectionOutcome outcome = switch (deliveryMode) {
		case DELIVERED -> {
			snap.accept(new ExecutionDataStore(), new SessionInfoStore());
			yield data.acknowledgeDelivery(snap.getId());
		}
		case FAILED_KNOWN_LOSS ->
			data.recordKnownLoss(snap.getId(), new IOException("known loss"));
		case FAILED_UNCERTAIN -> data.recordUncertainDelivery(snap.getId(),
				new IOException("uncertain"));
		};

		assertMatchesFinalDelivery(finalState, outcome);
		assertTrue(data.getPendingSnapshots().isEmpty());
	}

	private static void assertMatchesFinalDelivery(final ItfState finalState,
			final CollectionOutcome actual) {
		final ItfValue.RecordVal lastDelivery = finalState.value("lastDelivery")
				.asRecord();
		final long expectedId = lastDelivery.field("id").asLong();
		final long expectedSessionId = lastDelivery.field("sessionId").asLong();
		final String expectedOutcomeTag = lastDelivery.field("outcome")
				.asRecord().field("tag").asString();
		final String expectedCompletenessTag = lastDelivery
				.field("completeness").asRecord().field("tag").asString();
		final boolean expectedQuiescent = lastDelivery.field("wasQuiescent")
				.asBoolean();
		final Set<String> expectedHits = extractItfHits(
				lastDelivery.field("hits").asSet());

		assertEquals(expectedId, actual.getSnapshot().getId());
		assertEquals(Long.toString(expectedSessionId),
				actual.getSnapshot().getSessionInfo().getId());
		assertEquals(mapQuintOutcome(expectedOutcomeTag),
				actual.getDeliveryOutcome());
		assertEquals(mapQuintCompleteness(expectedCompletenessTag),
				actual.getCompleteness());
		assertEquals(expectedQuiescent, actual.isQuiescent());
		assertEquals(expectedHits, extractModelHits(actual.getSnapshot()));
		assertTrue(finalState.value("pendingSnapshots").asSet().isEmpty());
	}

	private static DeliveryOutcome mapQuintOutcome(final String tag) {
		return switch (tag) {
		case "DeliveredOk" -> DeliveryOutcome.DELIVERED;
		case "FailedKnownLoss" -> DeliveryOutcome.FAILED_KNOWN_LOSS;
		case "FailedUncertain" -> DeliveryOutcome.FAILED_UNCERTAIN;
		default -> throw new IllegalArgumentException(
				"Unexpected Quint DeliveryOutcome tag: " + tag);
		};
	}

	private static EvidenceCompleteness mapQuintCompleteness(final String tag) {
		return switch (tag) {
		case "Complete" -> EvidenceCompleteness.COMPLETE;
		case "Incomplete" -> EvidenceCompleteness.INCOMPLETE;
		case "Unknown" -> EvidenceCompleteness.UNKNOWN;
		default -> throw new IllegalArgumentException(
				"Unexpected Quint Completeness tag: " + tag);
		};
	}

	private static Set<String> extractItfHits(final Set<ItfValue> hitSet) {
		final Set<String> hits = new HashSet<>();
		for (final ItfValue val : hitSet) {
			final ItfValue.RecordVal rec = val.asRecord();
			final long cls = rec.field("cls").asLong();
			final int probe = rec.field("probe").asInt();
			hits.add(cls + ":" + probe);
		}
		return hits;
	}

	private static Set<String> extractModelHits(
			final ExecutionDataSnapshot snapshot) {
		final Set<String> hits = new HashSet<>();
		for (final ExecutionData ed : snapshot.getExecutionData()) {
			final boolean[] probes = ed.getProbes();
			for (int i = 0; i < probes.length; i++) {
				if (probes[i]) {
					hits.add(ed.getId() + ":" + (i + 1));
				}
			}
		}
		return hits;
	}

	private static ItfTrace loadTrace(final String fileName)
			throws IOException {
		final Path fromModule = Path.of("..", "specs", "traces", fileName);
		if (Files.isRegularFile(fromModule)) {
			return ItfTraceLoader.load(fromModule);
		}
		return ItfTraceLoader.load(Path.of("specs", "traces", fileName));
	}

}
