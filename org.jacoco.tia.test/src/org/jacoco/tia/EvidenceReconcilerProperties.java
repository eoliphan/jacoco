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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionStatus;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEntryProbePolicy;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.agent.rt.TiaEvidenceSnapshot;
import org.jacoco.agent.rt.TiaUncertaintyScope;
import org.jacoco.core.JaCoCo;

import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;

/**
 * Property-based tests checking attribution soundness, evidence completeness
 * safety, retry union preservation, and narrowest-scope invariants of
 * {@link EvidenceReconciler} across randomized multi-JVM test runs (mirroring
 * {@code specs/tia_runtime_attribution.qnt}).
 */
class EvidenceReconcilerProperties {

	private static final String RUN_ID = "prop-run";

	private static final ClassIdentity TARGET_CLASS = new ClassIdentity(0x42L,
			"com/example/PropTarget");

	private static final MethodId M_SETUP = new MethodId("setup", "()V");
	private static final MethodId M_INV1_A1 = new MethodId("inv1a1", "()V");
	private static final MethodId M_INV1_A2 = new MethodId("inv1a2", "()V");
	private static final MethodId M_INV2 = new MethodId("inv2", "()V");
	private static final MethodId M_LATE = new MethodId("late", "()V");
	private static final MethodId M_INV3 = new MethodId("inv3", "()V");

	@Property(tries = 200)
	void attributionSoundnessAndCompletenessSafetyHoldAcrossRandomizedRuns(
			@ForAll final boolean includeContainerSetup,
			@ForAll final boolean retryInv1,
			@ForAll final boolean lateWorkDuringInv2,
			@ForAll final boolean lateWorkAfterLastTest,
			@ForAll final boolean widenLateWorkToRun,
			@ForAll @IntRange(min = 0, max = 3) final int jvm2Mode,
			@ForAll @IntRange(min = 0, max = 2) final int inv1DeliveryMode) {

		final EvidenceReconciler reconciler = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"));

		if (includeContainerSetup) {
			reconciler.recordScopedEvidence(ScopedEvidence.sharedSetup(RUN_ID,
					"setup-c1", "jvm-1", ScopeTarget.container("c-1"),
					singleMethodEvidence(M_SETUP, 1)));
		}

		// inv-1 Attempt 1 (possibly failing delivery)
		final TiaDeliveryOutcome inv1Delivery = switch (inv1DeliveryMode) {
		case 1 -> TiaDeliveryOutcome.FAILED_KNOWN_LOSS;
		case 2 -> TiaDeliveryOutcome.FAILED_UNCERTAIN;
		default -> TiaDeliveryOutcome.DELIVERED;
		};
		final TiaEvidenceCompleteness inv1Comp = switch (inv1DeliveryMode) {
		case 1 -> TiaEvidenceCompleteness.INCOMPLETE;
		case 2 -> TiaEvidenceCompleteness.UNKNOWN;
		default -> TiaEvidenceCompleteness.COMPLETE;
		};
		final TiaUncertaintyScope inv1Scope = inv1Comp == TiaEvidenceCompleteness.COMPLETE
				? null
				: TiaUncertaintyScope.INVOCATION;

		reconciler.recordAttempt(makeAttempt("inv-1", "inv-1#1", 1, "jvm-1",
				retryInv1 ? TestAttemptOutcome.FAILED
						: TestAttemptOutcome.SUCCESSFUL,
				inv1Delivery, inv1Comp, inv1Scope,
				singleMethodEvidence(M_INV1_A1, 10)));

		if (retryInv1) {
			reconciler.recordAttempt(makeAttempt("inv-1", "inv-1#2", 2, "jvm-1",
					TestAttemptOutcome.SUCCESSFUL, TiaDeliveryOutcome.DELIVERED,
					TiaEvidenceCompleteness.COMPLETE, null,
					singleMethodEvidence(M_INV1_A2, 11)));
		}

		// inv-2 (optionally contaminated by late work from inv-1)
		final Map<ClassIdentity, ClassEvidence> inv2Hits = lateWorkDuringInv2
				? merge(singleMethodEvidence(M_INV2, 20),
						singleMethodEvidence(M_LATE, 25))
				: singleMethodEvidence(M_INV2, 20);
		final AttemptEvidence inv2Attempt = makeAttempt("inv-2", "inv-2#1", 1,
				"jvm-1", TestAttemptOutcome.SUCCESSFUL,
				TiaDeliveryOutcome.DELIVERED, TiaEvidenceCompleteness.COMPLETE,
				null, inv2Hits);
		if (lateWorkDuringInv2) {
			final ScopeTarget scope = widenLateWorkToRun ? ScopeTarget.testRun()
					: ScopeTarget.jvm("jvm-1");
			reconciler.recordAttempt(inv2Attempt,
					EvidenceAttribution.unresolved(scope));
		} else {
			reconciler.recordAttempt(inv2Attempt);
		}

		if (lateWorkAfterLastTest) {
			final ScopeTarget scope = widenLateWorkToRun ? ScopeTarget.testRun()
					: ScopeTarget.jvm("jvm-1");
			reconciler.recordScopedEvidence(
					ScopedEvidence.unresolvedSpillover(RUN_ID, "post-run",
							"jvm-1", scope, singleMethodEvidence(M_LATE, 25)));
		}

		reconciler.recordJvmReport(JvmReport.exitedClean("jvm-1"));

		// JVM 2 lifecycle:
		// 0 = clean, 1 = known crash (JVM scope), 2 = uncertain (JVM scope),
		// 3 = silent (no report, no attempts)
		if (jvm2Mode == 0) {
			reconciler.recordAttempt(makeAttempt("inv-3", "inv-3#1", 1, "jvm-2",
					TestAttemptOutcome.SUCCESSFUL, TiaDeliveryOutcome.DELIVERED,
					TiaEvidenceCompleteness.COMPLETE, null,
					singleMethodEvidence(M_INV3, 30)));
			reconciler.recordJvmReport(JvmReport.exitedClean("jvm-2"));
		} else if (jvm2Mode == 1) {
			reconciler
					.recordJvmReport(JvmReport.knownCrash("jvm-2", "crashed"));
		} else if (jvm2Mode == 2) {
			reconciler.recordJvmReport(
					JvmReport.missingUncertain("jvm-2", "lost"));
		}

		final ReconciledRunEvidence run = reconciler.reconcile();

		// Idempotence
		assertEquals(run, reconciler.reconcile());

		final ReconciledInvocationEvidence r1 = run.invocation("inv-1")
				.orElseThrow();
		final ReconciledInvocationEvidence r2 = run.invocation("inv-2")
				.orElseThrow();
		final ReconciledInvocationEvidence r3 = run.invocation("inv-3")
				.orElseThrow();

		// 1. Shared setup attribution stays distinct from UNRESOLVED
		if (includeContainerSetup) {
			assertTrue(r1.sharedHitMethods(TARGET_CLASS.className())
					.contains(M_SETUP));
			assertTrue(r2.sharedHitMethods(TARGET_CLASS.className())
					.contains(M_SETUP));
			assertFalse(r3.sharedHitMethods(TARGET_CLASS.className())
					.contains(M_SETUP));
			assertFalse(r1.unresolvedHitMethods(TARGET_CLASS.className())
					.contains(M_SETUP));
			assertFalse(r2.unresolvedHitMethods(TARGET_CLASS.className())
					.contains(M_SETUP));
		}

		// 2. Attempt detail & retry union preservation
		assertEquals(retryInv1 ? 2 : 1, r1.attempts().size());
		final Set<MethodId> expectedDirect1 = new LinkedHashSet<>();
		if (inv1DeliveryMode == 0) {
			expectedDirect1.add(M_INV1_A1);
		}
		if (retryInv1) {
			expectedDirect1.add(M_INV1_A2);
		}
		assertEquals(expectedDirect1,
				r1.directHitMethods(TARGET_CLASS.className()));

		// 3. Late work soundness (every plausible origin retains M_LATE)
		if (lateWorkDuringInv2 || lateWorkAfterLastTest) {
			assertTrue(r1.effectiveHitMethods(TARGET_CLASS.className())
					.contains(M_LATE));
			assertTrue(r2.effectiveHitMethods(TARGET_CLASS.className())
					.contains(M_LATE));
			assertEquals(widenLateWorkToRun,
					r3.unresolvedHitMethods(TARGET_CLASS.className())
							.contains(M_LATE));
		}

		// 4. Missing JVM & delivery completeness safety
		if (jvm2Mode == 0) {
			assertTrue(r3.isComplete());
			assertNull(r3.completenessScope());
		} else if (jvm2Mode == 1) {
			assertEquals(TiaEvidenceCompleteness.INCOMPLETE, r3.completeness());
			assertEquals(ScopeTarget.jvm("jvm-2"), r3.completenessScope());
		} else {
			assertEquals(TiaEvidenceCompleteness.UNKNOWN, r3.completeness());
			assertEquals(ScopeTarget.jvm("jvm-2"), r3.completenessScope());
		}

		if (inv1DeliveryMode == 1) {
			assertEquals(TiaEvidenceCompleteness.INCOMPLETE, r1.completeness());
			assertEquals(ScopeTarget.invocation("inv-1"),
					r1.completenessScope());
		} else if (inv1DeliveryMode == 2) {
			assertEquals(TiaEvidenceCompleteness.UNKNOWN, r1.completeness());
			assertEquals(ScopeTarget.invocation("inv-1"),
					r1.completenessScope());
		} else {
			assertTrue(r1.isComplete());
		}

		// JVM 2 failure never degrades JVM 1 completeness
		assertTrue(r2.isComplete());

		// 5. Scope invariants on every reconciled invocation
		for (final ReconciledInvocationEvidence inv : run.invocations()
				.values()) {
			if (inv.isComplete()) {
				assertNull(inv.completenessScope());
			} else {
				assertNotNull(inv.completenessScope());
				assertNotEquals(TiaEvidenceCompleteness.COMPLETE,
						inv.completeness());
			}
			if (inv.isComplete() && !inv.hasUnresolvedEvidence()) {
				assertNull(inv.uncertaintyScope());
			} else {
				assertNotNull(inv.uncertaintyScope());
			}
		}
	}

	private static Map<ClassIdentity, ClassEvidence> singleMethodEvidence(
			final MethodId method, final int line) {
		return Map.of(TARGET_CLASS,
				new ClassEvidence(TARGET_CLASS, Set.of(method),
						Set.of(Integer.valueOf(line)), Set.of(method), true));
	}

	private static Map<ClassIdentity, ClassEvidence> merge(
			final Map<ClassIdentity, ClassEvidence> first,
			final Map<ClassIdentity, ClassEvidence> second) {
		final Map<ClassIdentity, ClassEvidence> merged = new LinkedHashMap<>(
				first);
		for (final Map.Entry<ClassIdentity, ClassEvidence> entry : second
				.entrySet()) {
			merged.merge(entry.getKey(), entry.getValue(),
					ClassEvidence::merge);
		}
		return merged;
	}

	private static AttemptEvidence makeAttempt(final String invId,
			final String attemptId, final int attemptNumber, final String jvmId,
			final TestAttemptOutcome testOutcome,
			final TiaDeliveryOutcome deliveryOutcome,
			final TiaEvidenceCompleteness completeness,
			final TiaUncertaintyScope affectedScope,
			final Map<ClassIdentity, ClassEvidence> evidence) {
		final TiaEvidenceMetadata meta = new TiaEvidenceMetadata(1L, "s1",
				jvmId, RUN_ID, invId, attemptId, 10L, 20L,
				affectedScope == null ? TiaUncertaintyScope.INVOCATION
						: affectedScope,
				true, true, evidence.size(), JaCoCo.VERSION, JaCoCo.COMMITID,
				TiaEntryProbePolicy.NONE,
				ProbeLayoutFingerprint.CURRENT_VERSION);
		final TiaEvidenceSnapshot snap = new TiaEvidenceSnapshot(meta,
				List.of());
		final TiaCollectionOutcome outcome = new TiaCollectionOutcome(
				TiaCollectionStatus.COMPLETE, deliveryOutcome, completeness,
				affectedScope, snap, meta, null);
		return new AttemptEvidence(RUN_ID, invId, attemptId, attemptNumber,
				testOutcome, completeness, affectedScope, outcome, evidence,
				List.of());
	}

}
