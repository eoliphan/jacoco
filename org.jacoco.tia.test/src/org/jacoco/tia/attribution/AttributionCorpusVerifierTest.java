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
package org.jacoco.tia.attribution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.jacoco.tia.AttemptEvidence;
import org.jacoco.tia.ClassEvidence;
import org.jacoco.tia.ClassIdentity;
import org.jacoco.tia.EvidenceReconciler;
import org.jacoco.tia.ExpectedExecution;
import org.jacoco.tia.JvmReport;
import org.jacoco.tia.MethodId;
import org.jacoco.tia.ProbeLayoutFingerprint;
import org.jacoco.tia.ReconciledRunEvidence;
import org.jacoco.tia.ScopeTarget;
import org.jacoco.tia.ScopedEvidence;
import org.jacoco.tia.TestAttemptOutcome;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link AttributionCorpusVerifier}, proving that deliberately
 * removed dependencies of every kind are reported as misses, that selector
 * responsibilities are recorded separately from attribution passes, and that
 * misclassified selector responsibilities or unexpected leaks fail closed.
 */
class AttributionCorpusVerifierTest {

	private static final String RUN_ID = "verifier-unit-run";
	private static final String JVM_ID = "jvm-1";
	private static final String CONTAINER_ID = "c-1";

	private static final ClassIdentity DIRECT_CLASS = new ClassIdentity(101L,
			"org/example/DirectService");
	private static final ClassIdentity SHARED_CLASS = new ClassIdentity(102L,
			"org/example/SharedInit");
	private static final ClassIdentity LATE_CLASS = new ClassIdentity(103L,
			"org/example/LateWorker");
	private static final ClassIdentity IMPLICIT_CLASS = new ClassIdentity(104L,
			"org/example/ImplicitTarget");
	private static final ClassIdentity UNRELATED_CLASS = new ClassIdentity(105L,
			"org/example/UnrelatedService");
	private static final String INLINE_CALLEE_CLASS = "org/example/InlineCalleeKt";
	private static final String INLINED_CONST_CLASS = "org/example/InlinedConstants";

	private static final MethodId DIRECT_METHOD = new MethodId("compute",
			"(I)I");
	private static final MethodId SHARED_METHOD = new MethodId("<clinit>",
			"()V");
	private static final MethodId LATE_METHOD = new MethodId("runLate", "()V");
	private static final MethodId ENTERED_METHOD = new MethodId("throwNpe",
			"(Ljava/lang/String;)I");

	@Test
	void deliberately_removed_dependency_of_each_kind_is_reported_as_a_miss() {
		final ExpectedDependency depDirect = ExpectedDependency
				.directMethod(DIRECT_CLASS.className(), DIRECT_METHOD);
		final ExpectedDependency depShared = ExpectedDependency
				.sharedMethod(SHARED_CLASS.className(), SHARED_METHOD);
		final ExpectedDependency depUnresolved = ExpectedDependency
				.unresolvedMethod(LATE_CLASS.className(), LATE_METHOD);
		final ExpectedDependency depEntered = ExpectedDependency
				.enteredMethod(IMPLICIT_CLASS.className(), ENTERED_METHOD);
		final ExpectedDependency depFragment = ExpectedDependency
				.kotlinInlineFragment(INLINE_CALLEE_CLASS, Set.of(20, 21));

		final SelectorResponsibility inlinedConst = new SelectorResponsibility(
				INLINED_CONST_CLASS, "TAX_RATE",
				SelectorResponsibility.Reason.COMPILE_TIME_INLINED_CONSTANT,
				"Inlined at compile time; zero runtime probes in declaring class");

		final ExpectedInvocationSpec spec = new ExpectedInvocationSpec("inv-1",
				FixtureLanguage.KOTLIN, FixtureCategory.KOTLIN_INLINE_FRAGMENTS,
				List.of(depDirect, depShared, depUnresolved, depEntered,
						depFragment),
				List.of(inlinedConst), Set.of(UNRELATED_CLASS.className()),
				TiaEvidenceCompleteness.COMPLETE);

		// Baseline with all five runtime dependencies present passes, and
		// selectorResponsibility is counted separately from attributedCount.
		final ReconciledRunEvidence fullRun = buildRun(true, true, true, true,
				Set.of(20, 21), false, false);
		final AttributionCorpusVerifier.VerificationReport fullReport = AttributionCorpusVerifier
				.verify(fullRun, List.of(spec));
		assertTrue(fullReport.passed(), fullReport.formatSummary());
		assertEquals(5, fullReport.attributedCount());
		assertEquals(0, fullReport.missedCount());
		assertEquals(1, fullReport.selectorResponsibilityCount());
		assertEquals(0, fullReport.unexpectedLeakCount());

		// 1. Deliberately remove direct method dependency -> reported as miss
		assertSingleMiss(
				buildRun(false, true, true, true, Set.of(20, 21), false, false),
				spec, depDirect);

		// 2. Deliberately remove shared init dependency -> reported as miss
		assertSingleMiss(
				buildRun(true, false, true, true, Set.of(20, 21), false, false),
				spec, depShared);

		// 3. Deliberately remove unresolved spillover dependency -> reported as
		// miss
		assertSingleMiss(
				buildRun(true, true, false, true, Set.of(20, 21), false, false),
				spec, depUnresolved);

		// 4. Deliberately remove entered method dependency -> reported as miss
		assertSingleMiss(
				buildRun(true, true, true, false, Set.of(20, 21), false, false),
				spec, depEntered);

		// 5. Deliberately remove one Kotlin inline fragment line -> reported as
		// miss
		assertSingleMiss(
				buildRun(true, true, true, true, Set.of(20), false, false),
				spec, depFragment);
	}

	@Test
	void unexpected_direct_leak_and_misclassified_selector_responsibility_fail_closed() {
		final ExpectedDependency depDirect = ExpectedDependency
				.directMethod(DIRECT_CLASS.className(), DIRECT_METHOD);
		final SelectorResponsibility inlinedConst = new SelectorResponsibility(
				INLINED_CONST_CLASS, "TAX_RATE",
				SelectorResponsibility.Reason.COMPILE_TIME_INLINED_CONSTANT,
				"Compile-time inlined constant");
		final ExpectedInvocationSpec spec = new ExpectedInvocationSpec("inv-1",
				FixtureLanguage.JAVA, FixtureCategory.CONSTANTS,
				List.of(depDirect), List.of(inlinedConst),
				Set.of(UNRELATED_CLASS.className()),
				TiaEvidenceCompleteness.COMPLETE);

		// Unexpected direct leak of unrelated class fails verification
		final ReconciledRunEvidence leakedRun = buildRun(true, false, false,
				false, Set.of(), true, false);
		final AttributionCorpusVerifier.VerificationReport leakReport = AttributionCorpusVerifier
				.verify(leakedRun, List.of(spec));
		assertFalse(leakReport.passed());
		assertEquals(1, leakReport.unexpectedLeakCount());
		assertEquals(List.of(UNRELATED_CLASS.className()), leakReport
				.resultFor("inv-1").orElseThrow().unexpectedDirectLeaks());

		// If a supposed selector-only dependency unexpectedly appears at
		// runtime, verification fails closed rather than misreporting it
		final ReconciledRunEvidence misclassifiedRun = buildRun(true, false,
				false, false, Set.of(), false, true);
		final AttributionCorpusVerifier.VerificationReport misReport = AttributionCorpusVerifier
				.verify(misclassifiedRun, List.of(spec));
		assertFalse(misReport.passed());
		assertEquals(0, misReport.selectorResponsibilityCount());
		assertEquals(List.of(inlinedConst), misReport.resultFor("inv-1")
				.orElseThrow().misclassifiedSelectorResponsibilities());
	}

	@Test
	void missing_invocation_reports_all_expected_dependencies_as_misses() {
		final ExpectedDependency depDirect = ExpectedDependency
				.directMethod(DIRECT_CLASS.className(), DIRECT_METHOD);
		final ExpectedInvocationSpec missingSpec = new ExpectedInvocationSpec(
				"inv-missing", FixtureLanguage.JAVA, FixtureCategory.RECORDS,
				List.of(depDirect), List.of(), Set.of(),
				TiaEvidenceCompleteness.COMPLETE);
		final ReconciledRunEvidence run = buildRun(true, false, false, false,
				Set.of(), false, false);
		final AttributionCorpusVerifier.VerificationReport report = AttributionCorpusVerifier
				.verify(run, List.of(missingSpec));
		assertFalse(report.passed());
		assertEquals(1, report.missedCount());
		final AttributionCorpusVerifier.InvocationResult res = report
				.resultFor("inv-missing").orElseThrow();
		assertFalse(res.invocationPresent());
		assertEquals(List.of(depDirect), res.missedDependencies());
	}

	private static void assertSingleMiss(final ReconciledRunEvidence run,
			final ExpectedInvocationSpec spec,
			final ExpectedDependency expectedMiss) {
		final AttributionCorpusVerifier.VerificationReport report = AttributionCorpusVerifier
				.verify(run, List.of(spec));
		assertFalse(report.passed(),
				"Expected failure when removing " + expectedMiss.describe());
		assertEquals(1, report.missedCount(), report.formatSummary());
		assertEquals(4, report.attributedCount(), report.formatSummary());
		assertEquals(1, report.selectorResponsibilityCount(),
				report.formatSummary());
		final AttributionCorpusVerifier.InvocationResult res = report
				.resultFor("inv-1").orElseThrow();
		assertEquals(List.of(expectedMiss), res.missedDependencies());
		assertTrue(report.formatSummary()
				.contains("MISS: " + expectedMiss.describe()));
	}

	private static ReconciledRunEvidence buildRun(final boolean includeDirect,
			final boolean includeShared, final boolean includeUnresolved,
			final boolean includeEntered, final Set<Integer> fragmentLines,
			final boolean includeLeak,
			final boolean includeInlinedConstRuntimeHit) {
		final Map<ClassIdentity, ClassEvidence> attemptClasses = new java.util.LinkedHashMap<>();
		if (includeDirect || !fragmentLines.isEmpty()) {
			attemptClasses.put(DIRECT_CLASS, new ClassEvidence(DIRECT_CLASS,
					includeDirect ? Set.of(DIRECT_METHOD) : Set.of(),
					includeDirect ? Set.of(10) : Set.of(),
					fragmentLines.isEmpty() ? Map.of()
							: Map.of(INLINE_CALLEE_CLASS, fragmentLines),
					Set.of(), true));
		}
		if (includeEntered) {
			attemptClasses.put(IMPLICIT_CLASS, new ClassEvidence(IMPLICIT_CLASS,
					Set.of(), Set.of(), Set.of(ENTERED_METHOD), true));
		}
		if (includeLeak) {
			attemptClasses.put(UNRELATED_CLASS,
					new ClassEvidence(UNRELATED_CLASS,
							Set.of(new MethodId("leak", "()V")), Set.of(99),
							Set.of(), true));
		}
		if (includeInlinedConstRuntimeHit) {
			final ClassIdentity constId = new ClassIdentity(999L,
					INLINED_CONST_CLASS);
			attemptClasses.put(constId,
					new ClassEvidence(constId,
							Set.of(new MethodId("<clinit>", "()V")), Set.of(1),
							Set.of(), true));
		}

		final TiaEvidenceMetadata meta = new TiaEvidenceMetadata(1L, "s-1",
				JVM_ID, RUN_ID, "inv-1", "inv-1#1", 10L, 20L,
				TiaUncertaintyScope.INVOCATION, true, true,
				attemptClasses.size(), JaCoCo.VERSION, JaCoCo.COMMITID,
				TiaEntryProbePolicy.SELECTIVE,
				ProbeLayoutFingerprint.CURRENT_VERSION);
		final TiaCollectionOutcome outcome = new TiaCollectionOutcome(
				TiaCollectionStatus.COMPLETE, TiaDeliveryOutcome.DELIVERED,
				TiaEvidenceCompleteness.COMPLETE, null,
				new TiaEvidenceSnapshot(meta, List.of()), meta, null);

		final EvidenceReconciler reconciler = new EvidenceReconciler(RUN_ID)
				.expect(new ExpectedExecution("inv-1", CONTAINER_ID, JVM_ID))
				.recordAttempt(new AttemptEvidence(RUN_ID, "inv-1", "inv-1#1",
						1, TestAttemptOutcome.SUCCESSFUL,
						TiaEvidenceCompleteness.COMPLETE, null, outcome,
						attemptClasses, List.of()))
				.recordJvmReport(JvmReport.exitedClean(JVM_ID));

		if (includeShared) {
			reconciler.recordScopedEvidence(ScopedEvidence.sharedSetup(RUN_ID,
					"shared-1", JVM_ID, ScopeTarget.container(CONTAINER_ID),
					Map.of(SHARED_CLASS,
							new ClassEvidence(SHARED_CLASS,
									Set.of(SHARED_METHOD), Set.of(1), Set.of(),
									true))));
		}
		if (includeUnresolved) {
			reconciler.recordScopedEvidence(ScopedEvidence.unresolvedSpillover(
					RUN_ID, "late-1", JVM_ID, ScopeTarget.jvm(JVM_ID),
					Map.of(LATE_CLASS, new ClassEvidence(LATE_CLASS,
							Set.of(LATE_METHOD), Set.of(1), Set.of(), true))));
		}

		return reconciler.reconcile();
	}

}
