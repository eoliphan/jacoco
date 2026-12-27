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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassHits;
import org.jacoco.agent.rt.TiaClassLayoutProvenance;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaCollectionStatus;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEntryProbePolicy;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.agent.rt.TiaEvidenceSnapshot;
import org.jacoco.agent.rt.TiaUncertaintyScope;
import org.jacoco.core.JaCoCo;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.ClassProbesAdapter;
import org.jacoco.core.internal.flow.ClassProbesVisitor;
import org.jacoco.core.internal.flow.MethodProbesVisitor;
import org.jacoco.core.internal.instr.InstrSupport;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Unit and integration tests for {@link EvidenceReconciler}, reconciliation
 * domain types, and {@link TiaEvidenceCollector} shared/spillover collection
 * helpers (#42, ADR-0006, ADR-0007, ADR-0008, ADR-0009, ADR-0011, ADR-0013).
 */
class EvidenceReconcilerTest {

	private static final String RUN_ID = "run-42";

	private static final ClassIdentity CLASS_A = new ClassIdentity(0x101L,
			"com/example/ServiceA");

	private static final ClassIdentity CLASS_B = new ClassIdentity(0x202L,
			"com/example/ServiceB");

	private static final MethodId METHOD_1 = new MethodId("stepOne", "()V");

	private static final MethodId METHOD_2 = new MethodId("stepTwo", "()V");

	private static final MethodId METHOD_3 = new MethodId("lateWork", "()V");

	private static final MethodId METHOD_SETUP = new MethodId("initFixture",
			"()V");

	// =========================================================================
	// 1. Sequential isolation & zero-hit completeness
	// =========================================================================

	@Test
	void sequentialIsolationPreservesDirectEvidenceWithoutCrossTestContamination() {
		final EvidenceReconciler reconciler = new EvidenceReconciler(RUN_ID);
		assertEquals(RUN_ID, reconciler.getTestRunId());
		assertSame(reconciler, reconciler.expectAll(List.of(
				new ExpectedExecution("inv-1", "testOne", "c-1", "jvm-1"),
				new ExpectedExecution("inv-2", "testTwo", "c-1", "jvm-1"),
				new ExpectedExecution("inv-3", "testThree", "c-2", "jvm-2"))));

		assertSame(reconciler,
				reconciler.recordAttempts(List.of(
						cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
								TestAttemptOutcome.SUCCESSFUL,
								classEvidence(CLASS_A, METHOD_1, 10)),
						cleanAttempt("inv-2", "inv-2#1", 1, "jvm-1",
								TestAttemptOutcome.SUCCESSFUL,
								classEvidence(CLASS_A, METHOD_2, 20)),
						cleanAttempt("inv-3", "inv-3#1", 1, "jvm-2",
								TestAttemptOutcome.SUCCESSFUL,
								classEvidence(CLASS_B, METHOD_3, 30)))));
		reconciler.recordJvmReport(JvmReport.exitedClean("jvm-1"));
		reconciler.recordJvmReport(JvmReport.exitedClean("jvm-2"));

		final ReconciledRunEvidence result = reconciler.reconcile();
		assertEquals(RUN_ID, result.testRunId());
		assertTrue(result.isComplete());
		assertFalse(result.hasUncertainEvidence());
		assertNull(result.runUncertaintyScope());
		assertTrue(result.completenessGaps().isEmpty());
		assertTrue(result.sharedEvidence().isEmpty());
		assertTrue(result.unresolvedEvidence().isEmpty());
		assertTrue(result.unexpectedAttempts().isEmpty());
		assertEquals(3, result
				.invocationsWithCompleteness(TiaEvidenceCompleteness.COMPLETE)
				.size());

		final ReconciledInvocationEvidence inv1 = result.invocation("inv-1")
				.orElseThrow();
		final ReconciledInvocationEvidence inv2 = result.invocation("inv-2")
				.orElseThrow();
		final ReconciledInvocationEvidence inv3 = result.invocation("inv-3")
				.orElseThrow();

		assertEquals("inv-1", inv1.invocationId());
		assertTrue(inv1.isComplete());
		assertTrue(inv1.hasReportedAttempts());
		assertTrue(inv1.hasHits());
		assertFalse(inv1.hasSharedEvidence());
		assertFalse(inv1.hasUnresolvedEvidence());
		assertNull(inv1.completenessScope());
		assertNull(inv1.uncertaintyScope());
		assertEquals(Set.of(METHOD_1),
				inv1.directHitMethods(CLASS_A.className()));
		assertEquals(Set.of(METHOD_1),
				inv1.effectiveHitMethods(CLASS_A.className()));
		assertEquals(Set.of(Integer.valueOf(10)),
				inv1.effectiveHitLines(CLASS_A.className()));
		assertEquals(Set.of(METHOD_1),
				inv1.effectiveEnteredMethods(CLASS_A.className()));
		assertTrue(inv1.sharedHitMethods(CLASS_A.className()).isEmpty());
		assertTrue(inv1.unresolvedHitMethods(CLASS_A.className()).isEmpty());
		assertTrue(inv1.toInvocationEvidence().isPresent());
		assertEquals("testOne",
				inv1.toInvocationEvidence().orElseThrow().displayName());

		assertEquals(Set.of(METHOD_2),
				inv2.effectiveHitMethods(CLASS_A.className()));
		assertEquals(Set.of(METHOD_3),
				inv3.effectiveHitMethods(CLASS_B.className()));
		assertTrue(inv3.effectiveHitMethods(CLASS_A.className()).isEmpty());

		// Repeated reconcile() is idempotent.
		assertEquals(result, reconciler.reconcile());
	}

	@Test
	void zeroHitCompleteExecutionRemainsDistinctFromUnreportedExecution() {
		final EvidenceReconciler reconciler = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-zero", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-missing", "c-1", "jvm-1"))
				.recordAttempt(cleanAttempt("inv-zero", "inv-zero#1", 1,
						"jvm-1", TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordJvmReport(JvmReport.exitedClean("jvm-1"));

		final ReconciledRunEvidence result = reconciler.reconcile();
		assertFalse(result.isComplete());
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, result.runCompleteness());
		assertEquals(ScopeTarget.invocation("inv-missing"),
				result.runUncertaintyScope());

		final ReconciledInvocationEvidence zero = result.invocation("inv-zero")
				.orElseThrow();
		assertTrue(zero.isComplete());
		assertTrue(zero.hasReportedAttempts());
		assertFalse(zero.hasHits());
		assertNull(zero.completenessScope());
		assertNull(zero.uncertaintyScope());

		final ReconciledInvocationEvidence missing = result
				.invocation("inv-missing").orElseThrow();
		assertFalse(missing.isComplete());
		assertFalse(missing.hasReportedAttempts());
		assertFalse(missing.hasHits());
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, missing.completeness());
		assertEquals(ScopeTarget.invocation("inv-missing"),
				missing.completenessScope());
		assertEquals(ScopeTarget.invocation("inv-missing"),
				missing.uncertaintyScope());
		assertTrue(missing.toInvocationEvidence().isEmpty());
		assertEquals(1, missing.completenessGaps().size());
		assertEquals(CompletenessGapReason.UNREPORTED_EXECUTION,
				missing.completenessGaps().get(0).reason());
	}

	// =========================================================================
	// 2. Retries: preserve attempt detail and invocation unions (ADR-0007)
	// =========================================================================

	@Test
	void retriesPreserveIndividualAttemptDetailAndInvocationUnionInOrder() {
		final AttemptEvidence attempt2 = cleanAttempt("inv-1", "inv-1#2", 2,
				"jvm-1", TestAttemptOutcome.SUCCESSFUL,
				classEvidence(CLASS_A, METHOD_2, 22));
		final AttemptEvidence attempt1 = cleanAttempt("inv-1", "inv-1#1", 1,
				"jvm-1", TestAttemptOutcome.FAILED,
				classEvidence(CLASS_A, METHOD_1, 11));

		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "flakyTest", "c-1",
						"jvm-1"))
				// Record out of order to verify sorting by attemptNumber.
				.recordAttempt(attempt2).recordAttempt(attempt1)
				.recordJvmReport(JvmReport.exitedClean("jvm-1")).reconcile();

		assertTrue(result.isComplete());
		final ReconciledInvocationEvidence inv = result.invocation("inv-1")
				.orElseThrow();
		assertEquals(2, inv.attempts().size());
		assertEquals(1, inv.attempts().get(0).attemptNumber());
		assertEquals(TestAttemptOutcome.FAILED,
				inv.attempts().get(0).testOutcome());
		assertEquals(Set.of(METHOD_1),
				inv.attempts().get(0).hitMethods(CLASS_A.className()));
		assertEquals(2, inv.attempts().get(1).attemptNumber());
		assertEquals(TestAttemptOutcome.SUCCESSFUL,
				inv.attempts().get(1).testOutcome());
		assertEquals(Set.of(METHOD_2),
				inv.attempts().get(1).hitMethods(CLASS_A.className()));

		assertEquals(Set.of(METHOD_1, METHOD_2),
				inv.directHitMethods(CLASS_A.className()));
		assertEquals(Set.of(METHOD_1, METHOD_2),
				inv.effectiveHitMethods(CLASS_A.className()));
		assertEquals(Set.of(Integer.valueOf(11), Integer.valueOf(22)),
				inv.effectiveHitLines(CLASS_A.className()));

		final InvocationEvidence unionView = inv.toInvocationEvidence()
				.orElseThrow();
		assertEquals(2, unionView.attempts().size());
		assertEquals(Set.of(METHOD_1, METHOD_2),
				unionView.hitMethods(CLASS_A.className()));
	}

	// =========================================================================
	// 3. Missing JVMs: known crash, uncertain, silent, and unknown scope
	// =========================================================================

	@Test
	void missingJvmKnownCrashScopesIncompleteNarrowlyToCrashedJvm() {
		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_1, 10)))
				.recordAttempt(cleanAttempt("inv-2", "inv-2#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_2, 20)))
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.knownCrash("jvm-2", "SIGKILL 137"))
				.reconcile();

		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				result.runCompleteness());
		assertEquals(ScopeTarget.jvm("jvm-2"), result.runUncertaintyScope());
		assertTrue(result.invocation("inv-1").orElseThrow().isComplete());
		assertTrue(result.invocation("inv-2").orElseThrow().isComplete());

		final ReconciledInvocationEvidence inv3 = result.invocation("inv-3")
				.orElseThrow();
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE, inv3.completeness());
		assertEquals(ScopeTarget.jvm("jvm-2"), inv3.completenessScope());
		assertEquals(ScopeTarget.jvm("jvm-2"), inv3.uncertaintyScope());
		assertEquals(1, inv3.completenessGaps().size());
		assertEquals(CompletenessGapReason.MISSING_JVM_KNOWN_CRASH,
				inv3.completenessGaps().get(0).reason());
		assertEquals("SIGKILL 137", inv3.completenessGaps().get(0).detail());
	}

	@Test
	void missingJvmUncertainScopesUnknownNarrowlyToMissingJvm() {
		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_1, 10)))
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.missingUncertain("jvm-2", ""))
				.reconcile();

		assertEquals(TiaEvidenceCompleteness.UNKNOWN, result.runCompleteness());
		assertEquals(ScopeTarget.jvm("jvm-2"), result.runUncertaintyScope());
		assertTrue(result.invocation("inv-1").orElseThrow().isComplete());

		final ReconciledInvocationEvidence inv3 = result.invocation("inv-3")
				.orElseThrow();
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, inv3.completeness());
		assertEquals(ScopeTarget.jvm("jvm-2"), inv3.completenessScope());
		assertEquals(CompletenessGapReason.MISSING_JVM_UNCERTAIN,
				inv3.completenessGaps().get(0).reason());
		assertFalse(inv3.completenessGaps().get(0).detail().isEmpty());
	}

	@Test
	void silentJvmThatNeverReportsIsDetectedAutomaticallyAsUnknownForThatJvm() {
		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_1, 10)))
				.recordJvmReport(JvmReport.exitedClean("jvm-1")).reconcile();

		assertEquals(TiaEvidenceCompleteness.UNKNOWN, result.runCompleteness());
		assertEquals(ScopeTarget.jvm("jvm-2"), result.runUncertaintyScope());
		assertTrue(result.invocation("inv-1").orElseThrow().isComplete());

		final ReconciledInvocationEvidence inv3 = result.invocation("inv-3")
				.orElseThrow();
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, inv3.completeness());
		assertEquals(ScopeTarget.jvm("jvm-2"), inv3.completenessScope());
		assertEquals(2, result.jvmReports().size());
		assertEquals(JvmLifecycleStatus.MISSING_UNCERTAIN,
				result.jvmReports().get(1).status());
		assertEquals("jvm-2", result.jvmReports().get(1).jvmId());
	}

	@Test
	void missingJvmWithUnknownScopeWidensToWholeTestRun() {
		final ReconciledRunEvidence knownCrashRun = new EvidenceReconciler(
				RUN_ID).expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_1, 10)))
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.knownCrashUnknownScope(null, ""))
				.reconcile();

		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				knownCrashRun.runCompleteness());
		assertEquals(ScopeTarget.testRun(),
				knownCrashRun.runUncertaintyScope());
		assertEquals("JVM crashed without completing reports",
				knownCrashRun.completenessGaps().get(0).detail());
		for (final ReconciledInvocationEvidence inv : knownCrashRun
				.invocations().values()) {
			assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
					inv.completeness());
			assertEquals(ScopeTarget.testRun(), inv.completenessScope());
		}

		final ReconciledRunEvidence uncertainRun = new EvidenceReconciler(
				RUN_ID).expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_1, 10)))
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.missingUncertainUnknownScope("jvm-2",
						"lost worker"))
				.reconcile();

		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				uncertainRun.runCompleteness());
		assertEquals(ScopeTarget.testRun(), uncertainRun.runUncertaintyScope());
		assertEquals(2, uncertainRun
				.invocationsWithCompleteness(TiaEvidenceCompleteness.UNKNOWN)
				.size());
	}

	@Test
	void missingJvmWidensToTestRunWhenExpectedExecutionHasUnassignedJvm() {
		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-unassigned", "c-2", null))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_1, 10)))
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(
						JvmReport.knownCrash("jvm-2", "crashed worker"))
				.reconcile();

		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				result.runCompleteness());
		assertEquals(ScopeTarget.testRun(), result.runUncertaintyScope());
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				result.invocation("inv-1").orElseThrow().completeness());
		assertEquals(ScopeTarget.testRun(), result.invocation("inv-unassigned")
				.orElseThrow().completenessScope());
	}

	// =========================================================================
	// 4. Shared setup distinct from unresolved origins (ADR-0006)
	// =========================================================================

	@Test
	void containerSharedSetupAppliesToAllContainerInvocationsAndStaysDistinctFromUnresolved() {
		final ScopedEvidence containerSetup = ScopedEvidence.sharedSetup(RUN_ID,
				"setup-c1", "jvm-1", ScopeTarget.container("c-1"),
				classEvidence(CLASS_B, METHOD_SETUP, 5));

		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"))
				.recordScopedEvidence(containerSetup)
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_1, 10)))
				.recordAttempt(cleanAttempt("inv-2", "inv-2#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_2, 20)))
				.recordAttempt(cleanAttempt("inv-3", "inv-3#1", 1, "jvm-2",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_3, 30)))
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.exitedClean("jvm-2")).reconcile();

		assertTrue(result.isComplete());
		assertFalse(result.hasUncertainEvidence());
		assertNull(result.runUncertaintyScope());
		assertEquals(1, result.sharedEvidence().size());
		assertTrue(result.unresolvedEvidence().isEmpty());

		for (final String id : List.of("inv-1", "inv-2")) {
			final ReconciledInvocationEvidence inv = result.invocation(id)
					.orElseThrow();
			assertTrue(inv.isComplete());
			assertTrue(inv.hasSharedEvidence());
			assertFalse(inv.hasUnresolvedEvidence());
			assertNull(inv.uncertaintyScope());
			assertEquals(Set.of(METHOD_SETUP),
					inv.sharedHitMethods(CLASS_B.className()));
			assertEquals(Set.of(METHOD_SETUP),
					inv.effectiveHitMethods(CLASS_B.className()));
			assertTrue(inv.directHitMethods(CLASS_B.className()).isEmpty());
			assertTrue(inv.unresolvedHitMethods(CLASS_B.className()).isEmpty());
		}

		final ReconciledInvocationEvidence inv3 = result.invocation("inv-3")
				.orElseThrow();
		assertFalse(inv3.hasSharedEvidence());
		assertTrue(inv3.sharedHitMethods(CLASS_B.className()).isEmpty());
		assertTrue(inv3.effectiveHitMethods(CLASS_B.className()).isEmpty());
	}

	@Test
	void sharedSetupAtJvmAndTestRunScopesAndFailedContainerSetupScope() {
		final ScopedEvidence jvmShared = ScopedEvidence.sharedSetup(RUN_ID,
				"jvm-init", "jvm-1", ScopeTarget.jvm("jvm-1"),
				classEvidence(CLASS_B, METHOD_SETUP, 7));
		final ScopedEvidence failedContainerSetup = new ScopedEvidence(RUN_ID,
				"c1-setup-lost", "jvm-1",
				EvidenceAttribution.sharedContainer("c-1"), false,
				TiaEvidenceCompleteness.INCOMPLETE,
				ScopeTarget.container("c-1"), null,
				classEvidence(CLASS_B, METHOD_3, 9), List.of());

		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-2", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-3", "jvm-2"))
				.recordScopedEvidence(jvmShared)
				.recordScopedEvidence(failedContainerSetup)
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_1, 10)))
				.recordAttempt(cleanAttempt("inv-2", "inv-2#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_2, 20)))
				.recordAttempt(cleanAttempt("inv-3", "inv-3#1", 1, "jvm-2",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_3, 30)))
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.exitedClean("jvm-2")).reconcile();

		// inv-1 gets jvmShared hits AND container-scoped INCOMPLETE gap (not
		// failedContainerSetup's undelivered hits).
		final ReconciledInvocationEvidence inv1 = result.invocation("inv-1")
				.orElseThrow();
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE, inv1.completeness());
		assertEquals(ScopeTarget.container("c-1"), inv1.completenessScope());
		assertEquals(ScopeTarget.container("c-1"), inv1.uncertaintyScope());
		assertEquals(Set.of(METHOD_SETUP),
				inv1.sharedHitMethods(CLASS_B.className()));
		assertEquals(CompletenessGapReason.DELIVERY_KNOWN_LOSS,
				inv1.completenessGaps().get(0).reason());

		// inv-2 on jvm-1 (c-2) gets jvmShared hits and remains COMPLETE!
		final ReconciledInvocationEvidence inv2 = result.invocation("inv-2")
				.orElseThrow();
		assertTrue(inv2.isComplete());
		assertEquals(Set.of(METHOD_SETUP),
				inv2.sharedHitMethods(CLASS_B.className()));

		// inv-3 on jvm-2 gets neither shared setup nor gap.
		final ReconciledInvocationEvidence inv3 = result.invocation("inv-3")
				.orElseThrow();
		assertTrue(inv3.isComplete());
		assertFalse(inv3.hasSharedEvidence());
	}

	// =========================================================================
	// 5. Late work during another test & after the last test (ADR-0006/0011)
	// =========================================================================

	@Test
	void pooledWorkerWriteDuringAnotherTestAttributesUnresolvedToEveryPlausibleOrigin() {
		final AttemptEvidence inv1Attempt = cleanAttempt("inv-1", "inv-1#1", 1,
				"jvm-1", TestAttemptOutcome.SUCCESSFUL,
				classEvidence(CLASS_A, METHOD_1, 10));
		// Quiescent reset at end of inv-2, but pooled worker wrote METHOD_3
		// during inv-2.
		final Map<ClassIdentity, ClassEvidence> inv2Hits = mergeMaps(
				classEvidence(CLASS_A, METHOD_2, 20),
				classEvidence(CLASS_B, METHOD_3, 30));
		final AttemptEvidence inv2Attempt = cleanAttempt("inv-2", "inv-2#1", 1,
				"jvm-1", TestAttemptOutcome.SUCCESSFUL, inv2Hits);
		final AttemptEvidence inv3Attempt = cleanAttempt("inv-3", "inv-3#1", 1,
				"jvm-2", TestAttemptOutcome.SUCCESSFUL,
				classEvidence(CLASS_A, METHOD_1, 10));

		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"))
				.recordAttempt(inv1Attempt)
				.recordAttempt(inv2Attempt,
						EvidenceAttribution
								.unresolved(ScopeTarget.jvm("jvm-1")))
				.recordAttempt(inv3Attempt)
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.exitedClean("jvm-2")).reconcile();

		// Completeness is COMPLETE (no hits lost), while attribution is
		// UNRESOLVED scoped narrowly to jvm-1.
		assertTrue(result.isComplete());
		assertTrue(result.hasUncertainEvidence());
		assertEquals(ScopeTarget.jvm("jvm-1"), result.runUncertaintyScope());

		final ReconciledInvocationEvidence inv1 = result.invocation("inv-1")
				.orElseThrow();
		final ReconciledInvocationEvidence inv2 = result.invocation("inv-2")
				.orElseThrow();
		final ReconciledInvocationEvidence inv3 = result.invocation("inv-3")
				.orElseThrow();

		assertEquals(Set.of(METHOD_1),
				inv1.directHitMethods(CLASS_A.className()));
		assertEquals(Set.of(METHOD_2),
				inv1.unresolvedHitMethods(CLASS_A.className()));
		assertEquals(Set.of(METHOD_3),
				inv1.unresolvedHitMethods(CLASS_B.className()));
		assertEquals(Set.of(METHOD_1, METHOD_2),
				inv1.effectiveHitMethods(CLASS_A.className()));
		assertEquals(Set.of(METHOD_3),
				inv1.effectiveHitMethods(CLASS_B.className()));
		assertNull(inv1.completenessScope());
		assertEquals(ScopeTarget.jvm("jvm-1"), inv1.uncertaintyScope());

		// Attempt detail on inv-2 is preserved, while direct hits stay empty.
		assertEquals(1, inv2.attempts().size());
		assertTrue(inv2.directHitMethods(CLASS_A.className()).isEmpty());
		assertEquals(Set.of(METHOD_2),
				inv2.unresolvedHitMethods(CLASS_A.className()));
		assertEquals(Set.of(METHOD_3),
				inv2.unresolvedHitMethods(CLASS_B.className()));
		assertEquals(ScopeTarget.jvm("jvm-1"), inv2.uncertaintyScope());

		// inv-3 on jvm-2 is unaffected.
		assertFalse(inv3.hasUnresolvedEvidence());
		assertNull(inv3.uncertaintyScope());
	}

	@Test
	void bufferedWriteFlushingInUncleanIntervalPromotesToUnresolvedAcrossJvm() {
		// inv-1 ends non-quiescently with invocation scope (buffered write
		// still in flight).
		final AttemptEvidence inv1Attempt = attemptWithOutcome("inv-1",
				"inv-1#1", 1, "jvm-1", TestAttemptOutcome.SUCCESSFUL,
				TiaCollectionStatus.COMPLETE, TiaDeliveryOutcome.DELIVERED,
				TiaEvidenceCompleteness.UNKNOWN, TiaUncertaintyScope.INVOCATION,
				false, true, classEvidence(CLASS_A, METHOD_1, 10), List.of());

		// inv-2 runs in unclean interval; buffered write METHOD_3 flushes
		// during inv-2.
		final AttemptEvidence inv2Attempt = attemptWithOutcome("inv-2",
				"inv-2#1", 1, "jvm-1", TestAttemptOutcome.SUCCESSFUL,
				TiaCollectionStatus.COMPLETE_UNCLEAN_INTERVAL,
				TiaDeliveryOutcome.DELIVERED, TiaEvidenceCompleteness.UNKNOWN,
				TiaUncertaintyScope.JVM, true, false,
				mergeMaps(classEvidence(CLASS_A, METHOD_2, 20),
						classEvidence(CLASS_B, METHOD_3, 30)),
				List.of());

		final AttemptEvidence inv3Attempt = cleanAttempt("inv-3", "inv-3#1", 1,
				"jvm-2", TestAttemptOutcome.SUCCESSFUL,
				classEvidence(CLASS_A, METHOD_1, 10));

		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"))
				// Even if caller passes DIRECT for inv-2, unclean interval
				// promotes it conservatively to UNRESOLVED.
				.recordAttempt(inv1Attempt)
				.recordAttempt(inv2Attempt, EvidenceAttribution.direct("inv-2"))
				.recordAttempt(inv3Attempt)
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.exitedClean("jvm-2")).reconcile();

		assertEquals(TiaEvidenceCompleteness.UNKNOWN, result.runCompleteness());
		assertEquals(ScopeTarget.jvm("jvm-1"), result.runUncertaintyScope());

		final ReconciledInvocationEvidence inv1 = result.invocation("inv-1")
				.orElseThrow();
		final ReconciledInvocationEvidence inv2 = result.invocation("inv-2")
				.orElseThrow();
		final ReconciledInvocationEvidence inv3 = result.invocation("inv-3")
				.orElseThrow();

		assertEquals(Set.of(METHOD_1),
				inv1.directHitMethods(CLASS_A.className()));
		assertEquals(Set.of(METHOD_3),
				inv1.unresolvedHitMethods(CLASS_B.className()));
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, inv1.completeness());
		assertEquals(ScopeTarget.jvm("jvm-1"), inv1.completenessScope());

		assertTrue(inv2.directHitMethods(CLASS_A.className()).isEmpty());
		assertEquals(Set.of(METHOD_2),
				inv2.unresolvedHitMethods(CLASS_A.className()));
		assertEquals(Set.of(METHOD_3),
				inv2.unresolvedHitMethods(CLASS_B.className()));
		assertEquals(ScopeTarget.jvm("jvm-1"), inv2.completenessScope());

		assertTrue(inv3.isComplete());
		assertNull(inv3.uncertaintyScope());
	}

	@Test
	void lateWorkAfterLastTestScopedToJvmAndWidensToTestRunWhenUnjustified() {
		final ScopedEvidence jvmSpillover = ScopedEvidence.unresolvedSpillover(
				RUN_ID, "post-run-jvm1", "jvm-1", ScopeTarget.jvm("jvm-1"),
				classEvidence(CLASS_B, METHOD_3, 30));

		final ReconciledRunEvidence jvmBounded = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_1, 10)))
				.recordAttempt(cleanAttempt("inv-2", "inv-2#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_2, 20)))
				.recordAttempt(cleanAttempt("inv-3", "inv-3#1", 1, "jvm-2",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordScopedEvidence(jvmSpillover)
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.exitedClean("jvm-2")).reconcile();

		assertEquals(ScopeTarget.jvm("jvm-1"),
				jvmBounded.runUncertaintyScope());
		assertEquals(Set.of(METHOD_3), jvmBounded.invocation("inv-1")
				.orElseThrow().unresolvedHitMethods(CLASS_B.className()));
		assertEquals(Set.of(METHOD_3), jvmBounded.invocation("inv-2")
				.orElseThrow().unresolvedHitMethods(CLASS_B.className()));
		assertTrue(jvmBounded.invocation("inv-3").orElseThrow()
				.unresolvedHitMethods(CLASS_B.className()).isEmpty());

		// Unknown JVM provenance widens automatically to TEST_RUN!
		final ScopedEvidence unknownJvmSpillover = ScopedEvidence
				.unresolvedSpillover(RUN_ID, "post-run-unknown", null,
						ScopeTarget.jvm("jvm-unknown"),
						classEvidence(CLASS_B, METHOD_3, 30));

		final ReconciledRunEvidence runWide = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordAttempt(cleanAttempt("inv-2", "inv-2#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordAttempt(cleanAttempt("inv-3", "inv-3#1", 1, "jvm-2",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordScopedEvidence(unknownJvmSpillover)
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.exitedClean("jvm-2")).reconcile();

		assertEquals(ScopeTarget.testRun(), runWide.runUncertaintyScope());
		for (final ReconciledInvocationEvidence inv : runWide.invocations()
				.values()) {
			assertEquals(Set.of(METHOD_3),
					inv.unresolvedHitMethods(CLASS_B.className()));
			assertEquals(ScopeTarget.testRun(), inv.uncertaintyScope());
		}
	}

	// =========================================================================
	// 6. Delivery failures, unresolved classes, container scope, unexpected
	// =========================================================================

	@Test
	void deliveryFailuresAndUnresolvedClassesReportNarrowestJustifiedScopes() {
		final AttemptEvidence knownLossAttempt = attemptWithOutcome("inv-1",
				"inv-1#1", 1, "jvm-1", TestAttemptOutcome.SUCCESSFUL,
				TiaCollectionStatus.COMPLETE,
				TiaDeliveryOutcome.FAILED_KNOWN_LOSS,
				TiaEvidenceCompleteness.INCOMPLETE,
				TiaUncertaintyScope.INVOCATION, true, true,
				classEvidence(CLASS_A, METHOD_1, 10), List.of());

		final AttemptEvidence uncertainDeliveryAttempt = attemptWithOutcome(
				"inv-2", "inv-2#1", 1, "jvm-1", TestAttemptOutcome.SUCCESSFUL,
				TiaCollectionStatus.COMPLETE,
				TiaDeliveryOutcome.FAILED_UNCERTAIN,
				TiaEvidenceCompleteness.UNKNOWN, TiaUncertaintyScope.INVOCATION,
				true, true, classEvidence(CLASS_A, METHOD_2, 20), List.of());

		final UnresolvedClassEvidence unmapped = new UnresolvedClassEvidence(
				0x999L, "com/example/Missing",
				UnavailableReason.INVALID_CLASS_BYTES, "bytes missing", null);
		final AttemptEvidence unmappedClassAttempt = attemptWithOutcome("inv-3",
				"inv-3#1", 1, "jvm-2", TestAttemptOutcome.SUCCESSFUL,
				TiaCollectionStatus.COMPLETE, TiaDeliveryOutcome.DELIVERED,
				TiaEvidenceCompleteness.INCOMPLETE,
				TiaUncertaintyScope.INVOCATION, true, true,
				classEvidence(CLASS_A, METHOD_3, 30), List.of(unmapped));

		final AttemptEvidence collectionFailedAttempt = attemptWithOutcome(
				"inv-4", "inv-4#1", 1, "jvm-2", TestAttemptOutcome.SUCCESSFUL,
				TiaCollectionStatus.FAILED, TiaDeliveryOutcome.NOT_ATTEMPTED,
				TiaEvidenceCompleteness.UNKNOWN, TiaUncertaintyScope.INVOCATION,
				true, true, Map.of(), List.of());

		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-2"))
				.expect(new ExpectedExecution("inv-4", "c-2", "jvm-2"))
				.recordAttempt(knownLossAttempt)
				.recordAttempt(uncertainDeliveryAttempt)
				.recordAttempt(unmappedClassAttempt)
				.recordAttempt(collectionFailedAttempt)
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.exitedClean("jvm-2")).reconcile();

		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				result.runCompleteness());
		// Multiple distinct invocations failed -> runUncertaintyScope widens to
		// TEST_RUN.
		assertEquals(ScopeTarget.testRun(), result.runUncertaintyScope());

		final ReconciledInvocationEvidence inv1 = result.invocation("inv-1")
				.orElseThrow();
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE, inv1.completeness());
		assertEquals(ScopeTarget.invocation("inv-1"), inv1.completenessScope());
		assertTrue(inv1.directClassEvidence().isEmpty());
		assertEquals(1, inv1.attempts().size());
		assertEquals(CompletenessGapReason.DELIVERY_KNOWN_LOSS,
				inv1.completenessGaps().get(0).reason());

		final ReconciledInvocationEvidence inv2 = result.invocation("inv-2")
				.orElseThrow();
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, inv2.completeness());
		assertEquals(ScopeTarget.invocation("inv-2"), inv2.completenessScope());
		assertTrue(inv2.directClassEvidence().isEmpty());
		assertEquals(CompletenessGapReason.DELIVERY_UNCERTAIN,
				inv2.completenessGaps().get(0).reason());

		final ReconciledInvocationEvidence inv3 = result.invocation("inv-3")
				.orElseThrow();
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE, inv3.completeness());
		assertEquals(ScopeTarget.invocation("inv-3"), inv3.completenessScope());
		// Delivered resolved hits are kept alongside the unmapped class gap!
		assertEquals(Set.of(METHOD_3),
				inv3.directHitMethods(CLASS_A.className()));
		assertEquals(1, inv3.unresolvedClasses().size());
		assertTrue(inv3.hasHits());
		assertEquals(CompletenessGapReason.UNRESOLVED_CLASS_EVIDENCE,
				inv3.completenessGaps().get(0).reason());

		final ReconciledInvocationEvidence inv4 = result.invocation("inv-4")
				.orElseThrow();
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, inv4.completeness());
		assertEquals(ScopeTarget.invocation("inv-4"), inv4.completenessScope());
		assertEquals(CompletenessGapReason.COLLECTION_FAILURE,
				inv4.completenessGaps().get(0).reason());
	}

	@Test
	void containerScopedAttemptUncertaintyAndNonIsolatedUnresolvedClassWidenProperly() {
		final UnresolvedClassEvidence unmapped = new UnresolvedClassEvidence(
				0x777L, "com/example/Unmapped",
				UnavailableReason.MISSING_LAYOUT_FINGERPRINT, "no fp", null);
		final AttemptEvidence containerUncertain = attemptWithOutcome("inv-1",
				"inv-1#1", 1, "jvm-1", TestAttemptOutcome.SUCCESSFUL,
				TiaCollectionStatus.COMPLETE, TiaDeliveryOutcome.DELIVERED,
				TiaEvidenceCompleteness.INCOMPLETE,
				TiaUncertaintyScope.CONTAINER, true, true,
				classEvidence(CLASS_A, METHOD_1, 10), List.of(unmapped));

		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-2", "jvm-1"))
				.recordAttempt(containerUncertain)
				.recordAttempt(cleanAttempt("inv-2", "inv-2#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_2, 20)))
				.recordAttempt(cleanAttempt("inv-3", "inv-3#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_3, 30)))
				.recordJvmReport(JvmReport.exitedClean("jvm-1")).reconcile();

		assertEquals(ScopeTarget.container("c-1"),
				result.runUncertaintyScope());
		final ReconciledInvocationEvidence inv1 = result.invocation("inv-1")
				.orElseThrow();
		final ReconciledInvocationEvidence inv2 = result.invocation("inv-2")
				.orElseThrow();
		final ReconciledInvocationEvidence inv3 = result.invocation("inv-3")
				.orElseThrow();

		// Both inv-1 and inv-2 in c-1 receive the unresolved hit and unmapped
		// class gap scoped narrowly to CONTAINER("c-1").
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE, inv1.completeness());
		assertEquals(ScopeTarget.container("c-1"), inv1.completenessScope());
		assertEquals(1, inv1.unresolvedClasses().size());

		assertEquals(TiaEvidenceCompleteness.INCOMPLETE, inv2.completeness());
		assertEquals(ScopeTarget.container("c-1"), inv2.completenessScope());
		assertEquals(Set.of(METHOD_1),
				inv2.unresolvedHitMethods(CLASS_A.className()));
		assertEquals(1, inv2.unresolvedClasses().size());

		// inv-3 in c-2 on the same JVM remains clean and COMPLETE!
		assertTrue(inv3.isComplete());
		assertNull(inv3.uncertaintyScope());
	}

	@Test
	void infersJvmIdFromAttemptMetadataAndPreservesUnexpectedAttempts() {
		final AttemptEvidence unexpected = cleanAttempt("extra-inv",
				"extra-inv#1", 1, "jvm-1", TestAttemptOutcome.SUCCESSFUL,
				classEvidence(CLASS_B, METHOD_3, 30));

		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", null))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_1, 10)))
				.recordAttempt(unexpected)
				.recordScopedEvidence(ScopedEvidence.sharedSetup(RUN_ID,
						"jvm-setup", "jvm-1", ScopeTarget.jvm("jvm-1"),
						classEvidence(CLASS_B, METHOD_SETUP, 5)))
				.recordJvmReport(JvmReport.exitedClean("jvm-1")).reconcile();

		assertTrue(result.isComplete());
		assertEquals(1, result.unexpectedAttempts().size());
		assertEquals("extra-inv",
				result.unexpectedAttempts().get(0).invocationId());
		// inv-1 inferred jvm-1 from its attempt metadata, so JVM shared setup
		// matched!
		assertEquals(Set.of(METHOD_SETUP), result.invocation("inv-1")
				.orElseThrow().sharedHitMethods(CLASS_B.className()));
	}

	@Test
	void mismatchedExplicitAttributionAndUnknownContainerScopeWidenConservatively() {
		// Explicit UNRESOLVED targeting a container that does NOT cover inv-1
		// widens to JVM("jvm-1").
		final AttemptEvidence attempt = cleanAttempt("inv-1", "inv-1#1", 1,
				"jvm-1", TestAttemptOutcome.SUCCESSFUL,
				classEvidence(CLASS_A, METHOD_1, 10));
		final ScopedEvidence unknownContainerSpillover = ScopedEvidence
				.unresolvedSpillover(RUN_ID, "spill-unknown-c", "jvm-1",
						ScopeTarget.container("c-nonexistent"),
						classEvidence(CLASS_B, METHOD_3, 30));
		final ScopedEvidence unknownContainerNoJvm = ScopedEvidence
				.unresolvedSpillover(RUN_ID, "spill-unknown-c-nojvm", null,
						ScopeTarget.container("c-nonexistent"),
						classEvidence(CLASS_B, METHOD_2, 20));
		final ScopedEvidence unknownInvSpillover = ScopedEvidence
				.unresolvedSpillover(RUN_ID, "spill-unknown-inv", "jvm-1",
						ScopeTarget.invocation("inv-nonexistent"),
						classEvidence(CLASS_A, METHOD_2, 21));

		final ReconciledRunEvidence result1 = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-2", "jvm-1"))
				.expect(new ExpectedExecution("inv-3", "c-3", "jvm-2"))
				.recordAttempt(attempt,
						EvidenceAttribution
								.unresolved(ScopeTarget.container("c-2")))
				.recordAttempt(cleanAttempt("inv-2", "inv-2#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordAttempt(cleanAttempt("inv-3", "inv-3#1", 1, "jvm-2",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordScopedEvidence(unknownContainerSpillover)
				.recordScopedEvidence(unknownInvSpillover)
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.exitedClean("jvm-2")).reconcile();

		assertEquals(ScopeTarget.jvm("jvm-1"), result1.runUncertaintyScope());
		assertEquals(Set.of(METHOD_1, METHOD_2), result1.invocation("inv-1")
				.orElseThrow().unresolvedHitMethods(CLASS_A.className()));
		assertEquals(Set.of(METHOD_3), result1.invocation("inv-2").orElseThrow()
				.unresolvedHitMethods(CLASS_B.className()));
		assertTrue(result1.invocation("inv-3").orElseThrow()
				.unresolvedEvidence().isEmpty());

		final ReconciledRunEvidence result2 = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordScopedEvidence(unknownContainerNoJvm)
				.recordJvmReport(JvmReport.exitedClean("jvm-1")).reconcile();

		assertEquals(ScopeTarget.testRun(), result2.runUncertaintyScope());
	}

	@Test
	void scopedEvidenceWithNonQuiescentAndUnresolvedClassesEmitsExpectedGaps() {
		final UnresolvedClassEvidence unmapped = new UnresolvedClassEvidence(
				0x555L, "com/example/Bad",
				UnavailableReason.PROBE_COUNT_MISMATCH, "mismatch", null);
		final TiaCollectionOutcome uncleanOutcome = syntheticOutcome("jvm-1",
				TiaCollectionStatus.COMPLETE_UNCLEAN_INTERVAL,
				TiaDeliveryOutcome.DELIVERED, TiaEvidenceCompleteness.UNKNOWN,
				TiaUncertaintyScope.JVM, false, false, 1);

		final ScopedEvidence nonQuiescentSpillover = new ScopedEvidence(RUN_ID,
				"spill-nq", "jvm-1",
				EvidenceAttribution.unresolved(ScopeTarget.jvm("jvm-1")), true,
				TiaEvidenceCompleteness.INCOMPLETE, ScopeTarget.jvm("jvm-1"),
				uncleanOutcome, classEvidence(CLASS_B, METHOD_3, 30),
				List.of(unmapped));

		final ScopedEvidence failedCollectShared = new ScopedEvidence(RUN_ID,
				"shared-fail", "jvm-2",
				EvidenceAttribution.sharedContainer("c-2"), false,
				TiaEvidenceCompleteness.UNKNOWN, ScopeTarget.container("c-2"),
				syntheticOutcome("jvm-2", TiaCollectionStatus.FAILED,
						TiaDeliveryOutcome.NOT_ATTEMPTED,
						TiaEvidenceCompleteness.UNKNOWN,
						TiaUncertaintyScope.CONTAINER, true, true, 0),
				Map.of(), List.of());

		final ScopedEvidence uncertainDeliverySpillover = new ScopedEvidence(
				RUN_ID, "spill-uncertain-deliv", "jvm-2",
				EvidenceAttribution.unresolved(ScopeTarget.jvm("jvm-2")), false,
				TiaEvidenceCompleteness.UNKNOWN, ScopeTarget.jvm("jvm-2"), null,
				Map.of(), List.of());

		final ScopedEvidence unknownWithoutOutcome = new ScopedEvidence(RUN_ID,
				"shared-unknown-no-outcome", "jvm-2",
				EvidenceAttribution.sharedContainer("c-unknown"), true,
				TiaEvidenceCompleteness.UNKNOWN,
				ScopeTarget.container("c-unknown"), null, Map.of(), List.of());

		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-2", "jvm-2"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordAttempt(cleanAttempt("inv-2", "inv-2#1", 1, "jvm-2",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordScopedEvidence(nonQuiescentSpillover)
				.recordScopedEvidence(failedCollectShared)
				.recordScopedEvidence(uncertainDeliverySpillover)
				.recordScopedEvidence(unknownWithoutOutcome)
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.exitedClean("jvm-2")).reconcile();

		final ReconciledInvocationEvidence inv1 = result.invocation("inv-1")
				.orElseThrow();
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE, inv1.completeness());
		assertEquals(Set.of(METHOD_3),
				inv1.unresolvedHitMethods(CLASS_B.className()));
		assertEquals(2, inv1.completenessGaps().size());

		final ReconciledInvocationEvidence inv2 = result.invocation("inv-2")
				.orElseThrow();
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, inv2.completeness());
		assertEquals(ScopeTarget.jvm("jvm-2"), inv2.completenessScope());
		assertEquals(3, inv2.completenessGaps().size());
	}

	// =========================================================================
	// 7. TiaEvidenceCollector shared-setup & spillover integration
	// =========================================================================

	@Test
	void collectorCollectsSharedSetupAndSpilloverAndReconcilesEndToEnd()
			throws Exception {
		final String className = "com/example/ReconcileFixture";
		final byte[] classBytes = generateTwoMethodClass(className);
		final long classId = CRC64.classId(classBytes);
		final int probeCount = countProbes(classBytes);
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final TiaClassLayoutProvenance provenance = TiaClassLayoutProvenance.of(
				TiaEntryProbePolicy.NONE, probeCount, fp.version(), fp.value());

		final boolean[] setupProbes = new boolean[probeCount];
		setupProbes[0] = true; // constructor/first method
		final boolean[] lateProbes = new boolean[probeCount];
		lateProbes[probeCount - 1] = true; // last method

		final StubAgent agent = new StubAgent("jvm-1");
		final ProbeMappingCache cache = new ProbeMappingCache();
		final TiaEvidenceCollector collector = new TiaEvidenceCollector(cache,
				name -> className.equals(name) ? classBytes : null,
				FilterPolicy.TIA_SAFE, name -> !name.endsWith("Ignored"));
		assertSame(cache, collector.cache());

		// 1. Collect container shared setup cleanly
		agent.nextHits = List.of(
				new TiaClassHits(classId, className, setupProbes, provenance));
		final ScopedEvidence shared = collector.collectSharedEvidence(agent,
				RUN_ID, "setup-c1", ScopeTarget.container("c-1"), true);
		assertTrue(shared.isShared());
		assertFalse(shared.isUnresolved());
		assertTrue(shared.isComplete());
		assertTrue(shared.delivered());
		assertTrue(shared.hasHits());
		assertEquals("jvm-1", shared.jvmId());
		assertNull(shared.affectedScope());

		// 2. Collect post-run spillover non-quiescently -> widens affected
		// scope to JVM
		agent.nextHits = List.of(
				new TiaClassHits(classId, className, lateProbes, provenance));
		agent.nextQuiescent = false;
		final ScopedEvidence spillover = collector.collectSpilloverEvidence(
				agent, RUN_ID, "post-run-1", ScopeTarget.container("c-1"),
				false);
		assertTrue(spillover.isUnresolved());
		assertFalse(spillover.isComplete());
		assertTrue(spillover.delivered());
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, spillover.completeness());
		assertEquals(ScopeTarget.jvm("jvm-1"), spillover.affectedScope());

		// 3. Collect shared setup with missing class bytes -> INCOMPLETE at
		// CONTAINER scope
		agent.nextQuiescent = true;
		agent.nextHits = List.of(new TiaClassHits(0x42L,
				"com/example/MissingClass", new boolean[] { true },
				TiaClassLayoutProvenance.of(TiaEntryProbePolicy.NONE, 1,
						fp.version(), fp.value())));
		final ScopedEvidence missingBytesShared = collector
				.collectSharedEvidence(agent, RUN_ID, "setup-c2",
						ScopeTarget.container("c-2"), true);
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				missingBytesShared.completeness());
		assertEquals(ScopeTarget.container("c-2"),
				missingBytesShared.affectedScope());
		assertEquals(1, missingBytesShared.unresolvedClasses().size());

		// 4. Collect spillover when JVM ID is blank -> widens to TEST_RUN
		final StubAgent blankJvmAgent = new StubAgent(" ");
		blankJvmAgent.nextQuiescent = false;
		blankJvmAgent.nextHits = List.of();
		final ScopedEvidence blankJvmSpillover = collector
				.collectSpilloverEvidence(blankJvmAgent, RUN_ID, "post-run-2",
						ScopeTarget.container("c-1"), false);
		assertNull(blankJvmSpillover.jvmId());
		assertEquals(ScopeTarget.testRun(), blankJvmSpillover.affectedScope());

		// 5. Reconcile collected evidence end-to-end
		final ReconciledRunEvidence reconciled = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-1", "jvm-1"))
				.recordScopedEvidence(shared).recordScopedEvidence(spillover)
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordAttempt(cleanAttempt("inv-2", "inv-2#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordJvmReport(JvmReport.exitedClean("jvm-1")).reconcile();

		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				reconciled.runCompleteness());
		assertEquals(ScopeTarget.jvm("jvm-1"),
				reconciled.runUncertaintyScope());
		assertFalse(reconciled.invocation("inv-1").orElseThrow()
				.sharedHitMethods(className).isEmpty());
		assertFalse(reconciled.invocation("inv-2").orElseThrow()
				.unresolvedHitMethods(className).isEmpty());
	}

	// =========================================================================
	// 8. Validation & defensive copy contracts (kills boundary/guard mutants)
	// =========================================================================

	@Test
	void validatesScopeTargetAndWidestRules() {
		assertThrows(NullPointerException.class,
				() -> new ScopeTarget(null, "x"));
		assertThrows(IllegalArgumentException.class,
				() -> new ScopeTarget(TiaUncertaintyScope.TEST_RUN, "x"));
		assertThrows(NullPointerException.class,
				() -> new ScopeTarget(TiaUncertaintyScope.JVM, null));
		assertThrows(IllegalArgumentException.class,
				() -> new ScopeTarget(TiaUncertaintyScope.CONTAINER, "  "));

		final ScopeTarget inv1 = ScopeTarget.invocation("inv-1");
		final ScopeTarget inv2 = ScopeTarget.invocation("inv-2");
		final ScopeTarget c1 = ScopeTarget.container("c-1");
		final ScopeTarget j1 = ScopeTarget.jvm("jvm-1");
		final ScopeTarget run = ScopeTarget.testRun();

		assertNull(ScopeTarget.widest(null, null));
		assertEquals(inv1, ScopeTarget.widest(null, inv1));
		assertEquals(inv1, ScopeTarget.widest(inv1, null));
		assertEquals(inv1, ScopeTarget.widest(inv1, inv1));
		assertEquals(c1, ScopeTarget.widest(inv1, c1));
		assertEquals(c1, ScopeTarget.widest(c1, inv1));
		assertEquals(j1, ScopeTarget.widest(c1, j1));
		assertEquals(run, ScopeTarget.widest(j1, run));
		assertEquals(run, ScopeTarget.widest(inv1, inv2));

		final ExpectedExecution exp = new ExpectedExecution("inv-1", "c-1",
				"jvm-1");
		assertTrue(inv1.covers(exp));
		assertFalse(inv2.covers(exp));
		assertTrue(c1.covers(exp));
		assertTrue(j1.covers(exp));
		assertTrue(run.covers(exp));
	}

	@Test
	void validatesEvidenceAttributionExpectedExecutionJvmReportAndGap() {
		assertThrows(NullPointerException.class,
				() -> new EvidenceAttribution(null, ScopeTarget.testRun()));
		assertThrows(NullPointerException.class,
				() -> new EvidenceAttribution(AttributionKind.UNRESOLVED,
						null));
		assertThrows(IllegalArgumentException.class,
				() -> new EvidenceAttribution(AttributionKind.DIRECT,
						ScopeTarget.jvm("jvm-1")));
		assertThrows(IllegalArgumentException.class,
				() -> new EvidenceAttribution(AttributionKind.SHARED,
						ScopeTarget.invocation("inv-1")));

		final EvidenceAttribution direct = EvidenceAttribution.direct("inv-1");
		final EvidenceAttribution sharedJvm = EvidenceAttribution
				.sharedJvm("jvm-1");
		final EvidenceAttribution sharedRun = EvidenceAttribution
				.sharedTestRun();
		assertTrue(direct.isDirect());
		assertFalse(direct.isShared());
		assertFalse(direct.isUnresolved());
		assertTrue(sharedJvm.isShared());
		assertTrue(sharedRun.isShared());
		final ExpectedExecution exp1 = new ExpectedExecution("inv-1", "c-1",
				"jvm-1");
		final ExpectedExecution exp2 = new ExpectedExecution("inv-2", "c-2",
				"jvm-2");
		assertTrue(sharedRun.appliesTo(exp1));
		assertTrue(sharedJvm.appliesTo(exp1));
		assertFalse(sharedJvm.appliesTo(exp2));
		assertFalse(direct.appliesTo(exp2));

		assertThrows(NullPointerException.class,
				() -> new ExpectedExecution(null, "d", "c", "j"));
		assertThrows(IllegalArgumentException.class,
				() -> new ExpectedExecution(" ", "d", "c", "j"));
		assertThrows(NullPointerException.class,
				() -> new ExpectedExecution("i", null, "c", "j"));
		assertThrows(IllegalArgumentException.class,
				() -> new ExpectedExecution("i", "d", " ", "j"));
		assertThrows(IllegalArgumentException.class,
				() -> new ExpectedExecution("i", "d", "c", " "));

		assertThrows(NullPointerException.class,
				() -> new JvmReport("j", null, null, ""));
		assertThrows(NullPointerException.class, () -> new JvmReport("j",
				JvmLifecycleStatus.EXITED_CLEAN, null, null));
		assertThrows(IllegalArgumentException.class, () -> new JvmReport(" ",
				JvmLifecycleStatus.EXITED_CLEAN, null, ""));
		assertThrows(NullPointerException.class, () -> new JvmReport(null,
				JvmLifecycleStatus.EXITED_CLEAN, null, ""));
		assertThrows(IllegalArgumentException.class, () -> new JvmReport("j",
				JvmLifecycleStatus.EXITED_CLEAN, ScopeTarget.jvm("j"), ""));
		assertThrows(NullPointerException.class, () -> new JvmReport("j",
				JvmLifecycleStatus.MISSING_KNOWN_CRASH, null, "boom"));
		assertThrows(IllegalArgumentException.class,
				() -> new JvmReport("j", JvmLifecycleStatus.MISSING_KNOWN_CRASH,
						ScopeTarget.container("c-1"), "boom"));
		assertThrows(IllegalArgumentException.class,
				() -> new JvmReport("j-1",
						JvmLifecycleStatus.MISSING_KNOWN_CRASH,
						ScopeTarget.jvm("j-2"), "boom"));
		assertThrows(IllegalArgumentException.class,
				() -> new JvmReport(null,
						JvmLifecycleStatus.MISSING_KNOWN_CRASH,
						ScopeTarget.jvm("j-2"), "boom"));

		assertThrows(IllegalArgumentException.class,
				() -> new CompletenessGap(ScopeTarget.testRun(),
						TiaEvidenceCompleteness.COMPLETE,
						CompletenessGapReason.UNREPORTED_EXECUTION, "bad"));
	}

	@Test
	void validatesScopedEvidenceReconciledRecordsAndReconcilerGuards() {
		final EvidenceAttribution shared = EvidenceAttribution
				.sharedContainer("c-1");
		assertThrows(IllegalArgumentException.class,
				() -> new ScopedEvidence(" ", "obs", "j", shared, true,
						TiaEvidenceCompleteness.COMPLETE, null, null, Map.of(),
						List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new ScopedEvidence(RUN_ID, " ", "j", shared, true,
						TiaEvidenceCompleteness.COMPLETE, null, null, Map.of(),
						List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new ScopedEvidence(RUN_ID, "obs", " ", shared, true,
						TiaEvidenceCompleteness.COMPLETE, null, null, Map.of(),
						List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new ScopedEvidence(RUN_ID, "obs", "j",
						EvidenceAttribution.direct("inv-1"), true,
						TiaEvidenceCompleteness.COMPLETE, null, null, Map.of(),
						List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new ScopedEvidence(RUN_ID, "obs", "j", shared, false,
						TiaEvidenceCompleteness.COMPLETE, null, null, Map.of(),
						List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new ScopedEvidence(RUN_ID, "obs", "j", shared, true,
						TiaEvidenceCompleteness.UNKNOWN, null, null, Map.of(),
						List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new ScopedEvidence(RUN_ID, "obs", "j", shared, true,
						TiaEvidenceCompleteness.COMPLETE,
						ScopeTarget.container("c-1"), null, Map.of(),
						List.of()));
		final UnresolvedClassEvidence unmapped = new UnresolvedClassEvidence(1L,
				"A", UnavailableReason.INVALID_CLASS_BYTES, "d", null);
		assertThrows(IllegalArgumentException.class,
				() -> new ScopedEvidence(RUN_ID, "obs", "j", shared, true,
						TiaEvidenceCompleteness.COMPLETE, null, null, Map.of(),
						List.of(unmapped)));

		final ScopedEvidence emptyScoped = ScopedEvidence.sharedSetup(RUN_ID,
				"obs-empty", "j", ScopeTarget.container("c-1"), Map.of());
		assertFalse(emptyScoped.hasHits());
		assertSame(emptyScoped,
				emptyScoped.withScopes(emptyScoped.attribution(), null));

		final ScopedEvidence unmappedScoped = new ScopedEvidence(RUN_ID,
				"obs-unmapped", "j", shared, true,
				TiaEvidenceCompleteness.INCOMPLETE,
				ScopeTarget.container("c-1"), null, Map.of(),
				List.of(unmapped));
		assertTrue(unmappedScoped.hasHits());

		final ExpectedExecution exp = new ExpectedExecution("inv-1", "c-1",
				"jvm-1");
		assertThrows(IllegalArgumentException.class,
				() -> new ReconciledInvocationEvidence(RUN_ID, exp, List.of(),
						Map.of(), Map.of(), Map.of(), Map.of(), List.of(),
						List.of(), List.of(), TiaEvidenceCompleteness.COMPLETE,
						ScopeTarget.invocation("inv-1"), null, List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new ReconciledInvocationEvidence(RUN_ID, exp, List.of(),
						Map.of(), Map.of(), Map.of(), Map.of(), List.of(),
						List.of(), List.of(), TiaEvidenceCompleteness.UNKNOWN,
						null, ScopeTarget.invocation("inv-1"), List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new ReconciledInvocationEvidence(RUN_ID, exp, List.of(),
						Map.of(), Map.of(), Map.of(), Map.of(), List.of(),
						List.of(), List.of(), TiaEvidenceCompleteness.COMPLETE,
						null, ScopeTarget.invocation("inv-1"), List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new ReconciledInvocationEvidence(RUN_ID, exp, List.of(),
						Map.of(), Map.of(), Map.of(), Map.of(), List.of(),
						List.of(), List.of(), TiaEvidenceCompleteness.UNKNOWN,
						ScopeTarget.invocation("inv-1"), null, List.of()));

		assertThrows(IllegalArgumentException.class,
				() -> new ReconciledRunEvidence(RUN_ID, Map.of(), List.of(),
						List.of(), List.of(), List.of(), List.of(),
						TiaEvidenceCompleteness.COMPLETE,
						ScopeTarget.testRun()));
		assertThrows(IllegalArgumentException.class,
				() -> new ReconciledRunEvidence(RUN_ID, Map.of(), List.of(),
						List.of(), List.of(), List.of(), List.of(),
						TiaEvidenceCompleteness.UNKNOWN, null));

		// Reconciler validation guards
		assertThrows(IllegalArgumentException.class,
				() -> new EvidenceReconciler(" "));
		final EvidenceReconciler reconciler = new EvidenceReconciler(RUN_ID);
		reconciler.expect(exp);
		assertThrows(IllegalArgumentException.class,
				() -> reconciler.expect(exp));

		final AttemptEvidence wrongRun = new AttemptEvidence("other-run",
				"inv-1", "a1", 1, TestAttemptOutcome.SUCCESSFUL,
				TiaEvidenceCompleteness.COMPLETE, null,
				syntheticOutcome("jvm-1", TiaCollectionStatus.COMPLETE,
						TiaDeliveryOutcome.DELIVERED,
						TiaEvidenceCompleteness.COMPLETE, null, true, true, 0),
				Map.of(), List.of());
		assertThrows(IllegalArgumentException.class,
				() -> reconciler.recordAttempt(wrongRun));

		final AttemptEvidence valid = cleanAttempt("inv-1", "a1", 1, "jvm-1",
				TestAttemptOutcome.SUCCESSFUL, Map.of());
		assertThrows(IllegalArgumentException.class,
				() -> reconciler.recordAttempt(valid, shared));
		assertThrows(IllegalArgumentException.class, () -> reconciler
				.recordAttempt(valid, EvidenceAttribution.direct("inv-2")));
		reconciler.recordAttempt(valid);
		assertThrows(IllegalArgumentException.class,
				() -> reconciler.recordAttempt(valid));

		assertThrows(IllegalArgumentException.class,
				() -> reconciler.recordScopedEvidence(
						ScopedEvidence.sharedSetup("other-run", "obs", "j",
								ScopeTarget.container("c-1"), Map.of())));

		reconciler.recordJvmReport(JvmReport.exitedClean("jvm-1"));
		assertThrows(IllegalArgumentException.class, () -> reconciler
				.recordJvmReport(JvmReport.knownCrash("jvm-1", "duplicate")));
	}

	@Test
	void defensiveCopiesPreventExternalMutationOfMapsAndLists() {
		final Map<ClassIdentity, ClassEvidence> mutableEvidence = new HashMap<>(
				classEvidence(CLASS_A, METHOD_1, 10));
		final List<UnresolvedClassEvidence> mutableUnresolved = new ArrayList<>();
		final ScopedEvidence scoped = new ScopedEvidence(RUN_ID, "obs", "jvm-1",
				EvidenceAttribution.sharedContainer("c-1"), true,
				TiaEvidenceCompleteness.COMPLETE, null, null, mutableEvidence,
				mutableUnresolved);
		mutableEvidence.clear();
		assertEquals(1, scoped.classEvidence().size());
		assertThrows(UnsupportedOperationException.class,
				() -> scoped.classEvidence().clear());
		assertThrows(UnsupportedOperationException.class,
				() -> scoped.unresolvedClasses().clear());

		final ReconciledRunEvidence result = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						classEvidence(CLASS_A, METHOD_1, 10)))
				.recordScopedEvidence(scoped)
				.recordJvmReport(JvmReport.exitedClean("jvm-1")).reconcile();
		assertThrows(UnsupportedOperationException.class,
				() -> result.invocations().clear());
		assertEquals(Optional.empty(), result.invocation("nonexistent"));
	}

	@Test
	void coversEdgeCasesForJvmInferenceUnexpectedGapsAndScopedCompleteness() {
		// 1. Conflicting JVM IDs across attempts and blank JVM ID metadata
		// leave effective JVM unassigned (widens JVM-scoped shared/unresolved
		// gaps to TEST_RUN).
		final AttemptEvidence conflict1 = cleanAttempt("inv-conflict",
				"inv-conflict#1", 1, "jvm-1", TestAttemptOutcome.FAILED,
				classEvidence(CLASS_A, METHOD_1, 10));
		final AttemptEvidence conflict2 = cleanAttempt("inv-conflict",
				"inv-conflict#2", 2, "jvm-2", TestAttemptOutcome.SUCCESSFUL,
				classEvidence(CLASS_A, METHOD_2, 20));
		final AttemptEvidence blankJvmAttempt = cleanAttempt("inv-blank",
				"inv-blank#1", 1, " ", TestAttemptOutcome.SUCCESSFUL,
				classEvidence(CLASS_A, METHOD_1, 10));
		final ScopedEvidence sharedJvmFailed = new ScopedEvidence(RUN_ID,
				"shared-jvm-fail", "jvm-1",
				EvidenceAttribution.sharedJvm("jvm-1"), false,
				TiaEvidenceCompleteness.UNKNOWN, ScopeTarget.jvm("jvm-1"),
				syntheticOutcome("jvm-1", TiaCollectionStatus.COMPLETE,
						TiaDeliveryOutcome.FAILED_KNOWN_LOSS,
						TiaEvidenceCompleteness.UNKNOWN,
						TiaUncertaintyScope.JVM, true, true, 0),
				Map.of(), List.of());
		final ScopedEvidence sharedUnknownContainerNoJvm = new ScopedEvidence(
				RUN_ID, "shared-unknown-nojvm", null,
				EvidenceAttribution.sharedContainer("c-missing"), true,
				TiaEvidenceCompleteness.UNKNOWN,
				ScopeTarget.container("c-missing"), null, Map.of(), List.of());

		final ReconciledRunEvidence conflictRun = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-conflict", "c-1", null))
				.expect(new ExpectedExecution("inv-blank", null, null))
				.recordAttempt(conflict1).recordAttempt(conflict2)
				.recordAttempt(blankJvmAttempt,
						EvidenceAttribution
								.unresolved(ScopeTarget.container("c-1")))
				.recordScopedEvidence(sharedJvmFailed)
				.recordScopedEvidence(sharedUnknownContainerNoJvm).reconcile();

		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				conflictRun.runCompleteness());
		assertEquals(ScopeTarget.testRun(), conflictRun.runUncertaintyScope());
		assertEquals(ScopeTarget.testRun(), conflictRun
				.invocation("inv-conflict").orElseThrow().completenessScope());
		assertEquals(ScopeTarget.testRun(), conflictRun.invocation("inv-blank")
				.orElseThrow().uncertaintyScope());
		// sharedJvmFailed had FAILED_KNOWN_LOSS on outcome -> INCOMPLETE gap
		assertTrue(conflictRun.completenessGaps().stream().anyMatch(g -> g
				.reason() == CompletenessGapReason.DELIVERY_KNOWN_LOSS
				&& g.completeness() == TiaEvidenceCompleteness.INCOMPLETE));

		// 2. Unexpected attempt with unresolved class and non-isolated
		// contamination still propagates to expected invocations.
		final UnresolvedClassEvidence unmapped = new UnresolvedClassEvidence(
				0x888L, "com/example/Extra",
				UnavailableReason.INVALID_CLASS_BYTES, "missing", null);
		final AttemptEvidence unexpectedUnmappedNoJvm = attemptWithOutcome(
				"extra-1", "extra-1#1", 1, " ", TestAttemptOutcome.SUCCESSFUL,
				TiaCollectionStatus.COMPLETE, TiaDeliveryOutcome.DELIVERED,
				TiaEvidenceCompleteness.INCOMPLETE,
				TiaUncertaintyScope.INVOCATION, true, true, Map.of(),
				List.of(unmapped));
		final ReconciledRunEvidence unexpectedRun = new EvidenceReconciler(
				RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordAttempt(unexpectedUnmappedNoJvm)
				.recordJvmReport(JvmReport.exitedClean("jvm-1")).reconcile();

		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				unexpectedRun.runCompleteness());
		assertEquals(ScopeTarget.testRun(),
				unexpectedRun.runUncertaintyScope());
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				unexpectedRun.invocation("inv-1").orElseThrow().completeness());

		// 3. ScopedEvidence with null jvmId extracts JVM provenance from
		// collectionOutcome (preventing false silent-JVM detection), plus
		// non-quiescent / unclean outcome checks and synthetic non-complete
		// attempt without unresolved classes.
		final ScopedEvidence outcomeJvmShared = new ScopedEvidence(RUN_ID,
				"shared-from-outcome", null,
				EvidenceAttribution.sharedJvm("jvm-2"), true,
				TiaEvidenceCompleteness.UNKNOWN, ScopeTarget.jvm("jvm-2"),
				syntheticOutcome("jvm-2", TiaCollectionStatus.COMPLETE,
						TiaDeliveryOutcome.DELIVERED,
						TiaEvidenceCompleteness.UNKNOWN,
						TiaUncertaintyScope.JVM, true, false, 0),
				Map.of(), List.of());
		final ScopedEvidence outcomeBlankJvmShared = new ScopedEvidence(RUN_ID,
				"shared-blank-outcome", null,
				EvidenceAttribution.sharedTestRun(), true,
				TiaEvidenceCompleteness.UNKNOWN, ScopeTarget.testRun(),
				syntheticOutcome(" ", TiaCollectionStatus.COMPLETE,
						TiaDeliveryOutcome.DELIVERED,
						TiaEvidenceCompleteness.UNKNOWN,
						TiaUncertaintyScope.TEST_RUN, false, true, 0),
				Map.of(), List.of());
		final AttemptEvidence syntheticUnknownAttempt = attemptWithOutcome(
				"inv-1", "inv-1#1", 1, "jvm-1", TestAttemptOutcome.SUCCESSFUL,
				TiaCollectionStatus.COMPLETE, TiaDeliveryOutcome.DELIVERED,
				TiaEvidenceCompleteness.UNKNOWN, TiaUncertaintyScope.CONTAINER,
				true, true, Map.of(), List.of());
		final AttemptEvidence syntheticNullScopeNonQuiescent = new AttemptEvidence(
				RUN_ID, "inv-2", "inv-2#1", 1, TestAttemptOutcome.SUCCESSFUL,
				TiaEvidenceCompleteness.COMPLETE, null,
				syntheticOutcome("jvm-2", TiaCollectionStatus.COMPLETE,
						TiaDeliveryOutcome.DELIVERED,
						TiaEvidenceCompleteness.COMPLETE, null, false, true, 0),
				Map.of(), List.of());

		final ReconciledRunEvidence mixedRun = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", null, "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-2", "jvm-2"))
				.recordAttempt(syntheticUnknownAttempt)
				.recordAttempt(syntheticNullScopeNonQuiescent)
				.recordScopedEvidence(outcomeJvmShared)
				.recordScopedEvidence(outcomeBlankJvmShared)
				.recordJvmReport(JvmReport.exitedClean("jvm-1")).reconcile();

		// jvm-2 was observed via outcomeJvmShared and attempt, so no synthetic
		// MISSING_UNCERTAIN JvmReport is added.
		assertEquals(1, mixedRun.jvmReports().size());
		// inv-1 has null containerId, so CONTAINER scope falls back to
		// JVM("jvm-1") (then widened by outcomeBlankJvmShared to TEST_RUN).
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				mixedRun.invocation("inv-1").orElseThrow().completeness());
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				mixedRun.invocation("inv-2").orElseThrow().completeness());
		assertTrue(mixedRun.completenessGaps().stream()
				.anyMatch(g -> g.scope().equals(ScopeTarget.jvm("jvm-1"))));
		assertTrue(mixedRun.completenessGaps().stream().anyMatch(
				g -> g.scope().equals(ScopeTarget.invocation("inv-2"))));
	}

	@Test
	void collectorHandlesAttemptAndScopedEdgeOutcomesAndFilters()
			throws Exception {
		final String className = "com/example/CollectorTarget";
		final byte[] classBytes = generateTwoMethodClass(className);
		final long classId = CRC64.classId(classBytes);
		final int probeCount = countProbes(classBytes);
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final TiaClassLayoutProvenance provenance = TiaClassLayoutProvenance.of(
				TiaEntryProbePolicy.NONE, probeCount, fp.version(), fp.value());

		final StubAgent agent = new StubAgent("jvm-1");
		final TiaEvidenceCollector collector = new TiaEvidenceCollector(
				new ProbeMappingCache(),
				name -> className.equals(name) ? classBytes : null,
				FilterPolicy.TIA_SAFE, name -> !name.endsWith("FilteredOut"));

		// 1. Class filter ignores matching classes and collectAttempt sets
		// non-quiescent scope to JVM.
		final boolean[] hits = new boolean[probeCount];
		hits[0] = true;
		agent.nextHits = List.of(
				new TiaClassHits(classId, className, hits, provenance),
				new TiaClassHits(0x99L, "com/example/FilteredOut",
						new boolean[] { true }, provenance));
		final AttemptEvidence nonQuiescentAttempt = collector.collectAttempt(
				agent, RUN_ID, "inv-1", "inv-1#1", 1,
				TestAttemptOutcome.SUCCESSFUL, false);
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				nonQuiescentAttempt.completeness());
		assertEquals(TiaUncertaintyScope.JVM,
				nonQuiescentAttempt.affectedScope());
		assertEquals(1, nonQuiescentAttempt.classEvidence().size());
		assertTrue(nonQuiescentAttempt.unresolvedClasses().isEmpty());

		// 2. COMPLETE_UNCLEAN_INTERVAL with COMPLETE outcome degrades to
		// UNKNOWN at JVM scope.
		agent.nextHits = List.of();
		agent.nextOutcomeOverride = req -> syntheticOutcome("jvm-1",
				TiaCollectionStatus.COMPLETE_UNCLEAN_INTERVAL,
				TiaDeliveryOutcome.DELIVERED, TiaEvidenceCompleteness.COMPLETE,
				null, true, false, 0);
		final ScopedEvidence uncleanShared = collector.collectSharedEvidence(
				agent, RUN_ID, "obs-unclean", ScopeTarget.container("c-1"),
				true);
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				uncleanShared.completeness());
		assertEquals(ScopeTarget.jvm("jvm-1"), uncleanShared.affectedScope());

		// 3. FAILED_KNOWN_LOSS with COMPLETE completeness degrades to
		// INCOMPLETE; FAILED_UNCERTAIN degrades to UNKNOWN.
		agent.nextOutcomeOverride = req -> syntheticOutcome("jvm-1",
				TiaCollectionStatus.COMPLETE,
				TiaDeliveryOutcome.FAILED_KNOWN_LOSS,
				TiaEvidenceCompleteness.COMPLETE, null, true, true, 0);
		final ScopedEvidence knownLoss = collector.collectSpilloverEvidence(
				agent, RUN_ID, "obs-loss", ScopeTarget.jvm("jvm-1"), true);
		assertFalse(knownLoss.delivered());
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				knownLoss.completeness());
		assertEquals(ScopeTarget.jvm("jvm-1"), knownLoss.affectedScope());

		agent.nextOutcomeOverride = req -> syntheticOutcome("jvm-1",
				TiaCollectionStatus.COMPLETE,
				TiaDeliveryOutcome.FAILED_UNCERTAIN,
				TiaEvidenceCompleteness.COMPLETE, null, true, true, 0);
		final ScopedEvidence uncertainLoss = collector.collectSpilloverEvidence(
				agent, RUN_ID, "obs-uncertain", ScopeTarget.jvm("jvm-1"), true);
		assertFalse(uncertainLoss.delivered());
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				uncertainLoss.completeness());
		assertEquals(ScopeTarget.jvm("jvm-1"), uncertainLoss.affectedScope());

		// 4. Narrower outcome scope (INVOCATION) on wider base target (JVM)
		// preserves baseTarget in toScopeTarget.
		agent.nextOutcomeOverride = req -> syntheticOutcome("jvm-1",
				TiaCollectionStatus.COMPLETE, TiaDeliveryOutcome.DELIVERED,
				TiaEvidenceCompleteness.UNKNOWN, TiaUncertaintyScope.INVOCATION,
				false, true, 0);
		final ScopedEvidence preservedBase = collector.collectSpilloverEvidence(
				agent, RUN_ID, "obs-base", ScopeTarget.jvm("jvm-1"), true);
		assertEquals(ScopeTarget.jvm("jvm-1"), preservedBase.affectedScope());

		// 5. Metadata fingerprint version mismatch records unresolved class.
		agent.nextHits = List
				.of(new TiaClassHits(classId, className, hits, provenance));
		agent.nextOutcomeOverride = req -> {
			final TiaEvidenceMetadata meta = new TiaEvidenceMetadata(99L, "s1",
					"jvm-1", RUN_ID, null, null, 1L, 2L, req.getScope(), true,
					true, 1, JaCoCo.VERSION, JaCoCo.COMMITID,
					TiaEntryProbePolicy.NONE,
					ProbeLayoutFingerprint.CURRENT_VERSION + 1);
			return new TiaCollectionOutcome(TiaCollectionStatus.COMPLETE,
					TiaDeliveryOutcome.DELIVERED,
					TiaEvidenceCompleteness.COMPLETE, null,
					new TiaEvidenceSnapshot(meta, agent.nextHits), meta, null);
		};
		final ScopedEvidence versionMismatch = collector.collectSharedEvidence(
				agent, RUN_ID, "obs-ver", ScopeTarget.container("c-1"), true);
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				versionMismatch.completeness());
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				versionMismatch.unresolvedClasses().get(0).reason());

		// 6. Blank testRunId or observationId fails fast before touching the
		// agent (never clears live probes on invalid input).
		final boolean[] agentCalled = new boolean[] { false };
		agent.nextOutcomeOverride = req -> {
			agentCalled[0] = true;
			return syntheticOutcome("jvm-1", TiaCollectionStatus.COMPLETE,
					TiaDeliveryOutcome.DELIVERED,
					TiaEvidenceCompleteness.COMPLETE, null, true, true, 0);
		};
		assertThrows(IllegalArgumentException.class,
				() -> collector.collectSharedEvidence(agent, "  ", "obs-1",
						ScopeTarget.container("c-1"), true));
		assertThrows(IllegalArgumentException.class,
				() -> collector.collectSpilloverEvidence(agent, RUN_ID, "  ",
						ScopeTarget.jvm("jvm-1"), true));
		assertFalse(agentCalled[0]);
		agent.nextOutcomeOverride = null;

		// 7. Cross-JVM mismatched explicit unresolved scope widens to TEST_RUN,
		// and synthetic COMPLETE attempt from unclean interval promotes as
		// UNKNOWN (never COMPLETE).
		final AttemptEvidence syntheticUncleanComplete = new AttemptEvidence(
				RUN_ID, "inv-1", "inv-1#1", 1, TestAttemptOutcome.SUCCESSFUL,
				TiaEvidenceCompleteness.COMPLETE, null,
				syntheticOutcome("jvm-1",
						TiaCollectionStatus.COMPLETE_UNCLEAN_INTERVAL,
						TiaDeliveryOutcome.DELIVERED,
						TiaEvidenceCompleteness.COMPLETE, null, true, false, 1),
				classEvidence(CLASS_A, METHOD_1, 10), List.of());
		final ReconciledRunEvidence crossJvmRun = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.expect(new ExpectedExecution("inv-2", "c-2", "jvm-2"))
				.recordAttempt(syntheticUncleanComplete,
						EvidenceAttribution
								.unresolved(ScopeTarget.container("c-2")))
				.recordAttempt(cleanAttempt("inv-2", "inv-2#1", 1, "jvm-2",
						TestAttemptOutcome.SUCCESSFUL, Map.of()))
				.recordJvmReport(JvmReport.exitedClean("jvm-1"))
				.recordJvmReport(JvmReport.exitedClean("jvm-2")).reconcile();
		assertEquals(ScopeTarget.testRun(), crossJvmRun.runUncertaintyScope());
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				crossJvmRun.unresolvedEvidence().get(0).completeness());
		assertEquals(Set.of(METHOD_1), crossJvmRun.invocation("inv-2")
				.orElseThrow().unresolvedHitMethods(CLASS_A.className()));
	}

	@Test
	void reconciled_invocation_propagates_and_unions_kotlin_hit_fragments() {
		final ClassEvidence directFrag = new ClassEvidence(CLASS_A,
				Set.of(METHOD_1), Set.of(10),
				Map.of("com/example/CalleeKt", Set.of(100, 101)),
				Set.of(METHOD_1), true);
		final ClassEvidence sharedFrag = new ClassEvidence(CLASS_B,
				Set.of(METHOD_2), Set.of(20),
				Map.of("com/example/CalleeKt", Set.of(102),
						"com/example/SharedCalleeKt", Set.of(50)),
				Set.of(METHOD_2), true);
		final ReconciledRunEvidence run = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", "c-1", "jvm-1"))
				.recordAttempt(cleanAttempt("inv-1", "inv-1#1", 1, "jvm-1",
						TestAttemptOutcome.SUCCESSFUL,
						Map.of(CLASS_A, directFrag)))
				.recordScopedEvidence(ScopedEvidence.sharedSetup(RUN_ID,
						"shared-1", "jvm-1", ScopeTarget.container("c-1"),
						Map.of(CLASS_B, sharedFrag)))
				.recordJvmReport(JvmReport.exitedClean("jvm-1")).reconcile();

		final ReconciledInvocationEvidence inv = run.invocation("inv-1")
				.orElseThrow();
		assertEquals(Map.of("com/example/CalleeKt", Set.of(100, 101)),
				inv.directHitFragments());
		assertEquals(
				Map.of("com/example/CalleeKt", Set.of(100, 101, 102),
						"com/example/SharedCalleeKt", Set.of(50)),
				inv.effectiveHitFragments());
		assertEquals(Set.of(100, 101, 102),
				inv.effectiveHitFragments("com/example/CalleeKt"));
		assertEquals(Set.of(50),
				inv.effectiveHitFragments("com/example/SharedCalleeKt"));
		assertEquals(Set.of(),
				inv.effectiveHitFragments("com/example/AbsentKt"));
		assertThrows(NullPointerException.class,
				() -> inv.effectiveHitFragments(null));
	}

	// =========================================================================
	// Helpers
	// =========================================================================

	private static Map<ClassIdentity, ClassEvidence> classEvidence(
			final ClassIdentity id, final MethodId method, final int line) {
		return Map.of(id, new ClassEvidence(id, Set.of(method),
				Set.of(Integer.valueOf(line)), Set.of(method), true));
	}

	private static Map<ClassIdentity, ClassEvidence> mergeMaps(
			final Map<ClassIdentity, ClassEvidence> a,
			final Map<ClassIdentity, ClassEvidence> b) {
		final Map<ClassIdentity, ClassEvidence> merged = new HashMap<>(a);
		for (final Map.Entry<ClassIdentity, ClassEvidence> e : b.entrySet()) {
			merged.merge(e.getKey(), e.getValue(), ClassEvidence::merge);
		}
		return merged;
	}

	private static AttemptEvidence cleanAttempt(final String invocationId,
			final String attemptId, final int attemptNumber, final String jvmId,
			final TestAttemptOutcome outcome,
			final Map<ClassIdentity, ClassEvidence> evidence) {
		return attemptWithOutcome(invocationId, attemptId, attemptNumber, jvmId,
				outcome, TiaCollectionStatus.COMPLETE,
				TiaDeliveryOutcome.DELIVERED, TiaEvidenceCompleteness.COMPLETE,
				null, true, true, evidence, List.of());
	}

	private static AttemptEvidence attemptWithOutcome(final String invocationId,
			final String attemptId, final int attemptNumber, final String jvmId,
			final TestAttemptOutcome testOutcome,
			final TiaCollectionStatus collectionStatus,
			final TiaDeliveryOutcome deliveryOutcome,
			final TiaEvidenceCompleteness completeness,
			final TiaUncertaintyScope affectedScope, final boolean quiescent,
			final boolean fromCleanInterval,
			final Map<ClassIdentity, ClassEvidence> evidence,
			final List<UnresolvedClassEvidence> unresolved) {
		final TiaCollectionOutcome collectionOutcome = syntheticOutcome(jvmId,
				collectionStatus, deliveryOutcome, completeness, affectedScope,
				quiescent, fromCleanInterval, evidence.size());
		return new AttemptEvidence(RUN_ID, invocationId, attemptId,
				attemptNumber, testOutcome, completeness, affectedScope,
				collectionOutcome, evidence, unresolved);
	}

	private static TiaCollectionOutcome syntheticOutcome(final String jvmId,
			final TiaCollectionStatus collectionStatus,
			final TiaDeliveryOutcome deliveryOutcome,
			final TiaEvidenceCompleteness completeness,
			final TiaUncertaintyScope affectedScope, final boolean quiescent,
			final boolean fromCleanInterval, final int hitCount) {
		final TiaEvidenceMetadata metadata = new TiaEvidenceMetadata(1L,
				"session-1", jvmId, RUN_ID, null, null, 100L, 200L,
				affectedScope == null ? TiaUncertaintyScope.INVOCATION
						: affectedScope,
				quiescent, fromCleanInterval, hitCount, JaCoCo.VERSION,
				JaCoCo.COMMITID, TiaEntryProbePolicy.NONE,
				ProbeLayoutFingerprint.CURRENT_VERSION);
		final TiaEvidenceSnapshot snapshot = collectionStatus == TiaCollectionStatus.FAILED
				? null
				: new TiaEvidenceSnapshot(metadata, List.of());
		return new TiaCollectionOutcome(collectionStatus, deliveryOutcome,
				completeness, affectedScope, snapshot, metadata, null);
	}

	private static byte[] generateTwoMethodClass(final String internalName) {
		final ClassWriter cw = new ClassWriter(
				ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, internalName, null,
				"java/lang/Object", null);
		cw.visitSource("ReconcileFixture.java", null);

		final MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
				"()V", null, null);
		init.visitCode();
		final Label l0 = new Label();
		init.visitLabel(l0);
		init.visitLineNumber(10, l0);
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object",
				"<init>", "()V", false);
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(0, 0);
		init.visitEnd();

		final MethodVisitor work = cw.visitMethod(Opcodes.ACC_PUBLIC, "work",
				"()I", null, null);
		work.visitCode();
		final Label l1 = new Label();
		work.visitLabel(l1);
		work.visitLineNumber(20, l1);
		work.visitInsn(Opcodes.ICONST_1);
		work.visitInsn(Opcodes.IRETURN);
		work.visitMaxs(0, 0);
		work.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static int countProbes(final byte[] classBytes) {
		final int[] count = new int[1];
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		reader.accept(new ClassProbesAdapter(new ClassProbesVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(final int access,
					final String name, final String desc,
					final String signature, final String[] exceptions) {
				return new MethodProbesVisitor() {
				};
			}

			@Override
			public void visitTotalProbeCount(final int total) {
				count[0] = total;
			}
		}, false), 0);
		return count[0];
	}

	private static final class StubAgent implements ITiaAgent {

		private final String jvmId;
		List<TiaClassHits> nextHits = List.of();
		boolean nextQuiescent = true;
		java.util.function.Function<TiaCollectionRequest, TiaCollectionOutcome> nextOutcomeOverride;
		private long seq = 1L;

		StubAgent(final String jvmId) {
			this.jvmId = jvmId;
		}

		@Override
		public String getVersion() {
			return JaCoCo.VERSION;
		}

		@Override
		public String getCommitId() {
			return JaCoCo.COMMITID;
		}

		@Override
		public String getSessionId() {
			return "stub-session";
		}

		@Override
		public void setSessionId(final String id) {
		}

		@Override
		public String getJvmId() {
			return jvmId;
		}

		@Override
		public TiaEntryProbePolicy getEntryProbePolicy() {
			return TiaEntryProbePolicy.NONE;
		}

		@Override
		public TiaCollectionOutcome collectHitsAndReset(
				final TiaCollectionRequest request,
				final ITiaEvidenceListener listener) {
			if (nextOutcomeOverride != null) {
				final var override = nextOutcomeOverride;
				nextOutcomeOverride = null;
				final TiaCollectionOutcome outcome = override.apply(request);
				listener.onCollectionStart(outcome.getMetadata());
				for (final TiaClassHits hit : nextHits) {
					listener.onClassHits(hit.getClassId(), hit.getClassName(),
							hit.getProbes(), hit.getLayoutProvenance());
				}
				listener.onCollectionEnd(outcome.getMetadata());
				return outcome;
			}
			final boolean q = request.isQuiescent() && nextQuiescent;
			final TiaEvidenceCompleteness comp = q
					? TiaEvidenceCompleteness.COMPLETE
					: TiaEvidenceCompleteness.UNKNOWN;
			final TiaUncertaintyScope scope = q ? null : request.getScope();
			final TiaEvidenceMetadata meta = new TiaEvidenceMetadata(seq++,
					"stub-session", jvmId, request.getTestRunId(),
					request.getInvocationId(), request.getAttemptId(), 1L, 2L,
					request.getScope(), q, true, nextHits.size(),
					JaCoCo.VERSION, JaCoCo.COMMITID, TiaEntryProbePolicy.NONE,
					ProbeLayoutFingerprint.CURRENT_VERSION);
			listener.onCollectionStart(meta);
			for (final TiaClassHits hit : nextHits) {
				listener.onClassHits(hit.getClassId(), hit.getClassName(),
						hit.getProbes(), hit.getLayoutProvenance());
			}
			listener.onCollectionEnd(meta);
			final TiaEvidenceSnapshot snap = new TiaEvidenceSnapshot(meta,
					nextHits);
			return new TiaCollectionOutcome(TiaCollectionStatus.COMPLETE,
					TiaDeliveryOutcome.DELIVERED, comp, scope, snap, meta,
					null);
		}

		@Override
		public TiaEvidenceSnapshot captureHitsAndReset(
				final TiaCollectionRequest request) {
			throw new UnsupportedOperationException();
		}

		@Override
		public List<TiaEvidenceSnapshot> getPendingSnapshots() {
			return List.of();
		}

		@Override
		public TiaEvidenceSnapshot getPendingSnapshot(final long snapshotId) {
			return null;
		}

		@Override
		public TiaCollectionOutcome acknowledgeDelivery(final long snapshotId) {
			throw new UnsupportedOperationException();
		}

		@Override
		public TiaCollectionOutcome recordKnownLoss(final long snapshotId,
				final Throwable cause) {
			throw new UnsupportedOperationException();
		}

		@Override
		public TiaCollectionOutcome recordUncertainDelivery(
				final long snapshotId, final Throwable cause) {
			throw new UnsupportedOperationException();
		}
	}

}
