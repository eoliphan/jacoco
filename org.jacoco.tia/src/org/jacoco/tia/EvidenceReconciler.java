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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionStatus;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.agent.rt.TiaUncertaintyScope;

/**
 * Reconciles harness {@link ExpectedExecution} plans against runtime
 * observations ({@link AttemptEvidence}, {@link ScopedEvidence}, and
 * {@link JvmReport}) for a single test run (ADR-0006, ADR-0007, ADR-0008,
 * ADR-0009, ADR-0011, ADR-0013).
 *
 * <p>
 * Reconciliation enforces conservative attribution and explicit completeness:
 * </p>
 * <ul>
 * <li>A JVM that crashes or never reports produces {@code INCOMPLETE} or
 * {@code UNKNOWN} completeness for the narrowest justified scope
 * ({@link TiaUncertaintyScope#JVM} when assignment is known, or
 * {@link TiaUncertaintyScope#TEST_RUN} otherwise), without degrading clean
 * unrelated JVMs.</li>
 * <li>Shared setup ({@link AttributionKind#SHARED}) is attributed to every
 * expected invocation in its shared scope and stays strictly distinct from
 * {@link AttributionKind#UNRESOLVED}.</li>
 * <li>Late work during another test, concurrent overlap, and spillover after
 * the last test are attributed conservatively as
 * {@link AttributionKind#UNRESOLVED} covering every plausible originating
 * invocation, widening to {@link TiaUncertaintyScope#TEST_RUN} when no narrower
 * scope is justified.</li>
 * <li>Individual {@link AttemptEvidence} detail and invocation unions across
 * retries are preserved.</li>
 * </ul>
 */
public final class EvidenceReconciler {

	private final String testRunId;

	private final Map<String, ExpectedExecution> expectedById = new LinkedHashMap<>();

	private final List<RecordedAttempt> recordedAttempts = new ArrayList<>();

	private final Set<String> seenAttemptKeys = new LinkedHashSet<>();

	private final List<ScopedEvidence> recordedScoped = new ArrayList<>();

	private final Map<String, JvmReport> jvmReportsById = new LinkedHashMap<>();

	private final List<JvmReport> anonymousJvmReports = new ArrayList<>();

	/**
	 * Creates a new reconciler for the given test run.
	 *
	 * @param testRunId
	 *            non-blank test run identifier
	 */
	public EvidenceReconciler(final String testRunId) {
		Objects.requireNonNull(testRunId, "testRunId must not be null");
		if (testRunId.isBlank()) {
			throw new IllegalArgumentException("testRunId must not be blank");
		}
		this.testRunId = testRunId;
	}

	/**
	 * Returns the test run identifier enforced by this reconciler.
	 *
	 * @return test run identifier
	 */
	public String getTestRunId() {
		return testRunId;
	}

	/**
	 * Registers an expected test invocation in this run.
	 *
	 * @param expected
	 *            expected execution to register
	 * @return this reconciler
	 * @throws IllegalArgumentException
	 *             if an expected execution with the same invocation identifier
	 *             was already registered
	 */
	public EvidenceReconciler expect(final ExpectedExecution expected) {
		Objects.requireNonNull(expected, "expected must not be null");
		if (expectedById.containsKey(expected.invocationId())) {
			throw new IllegalArgumentException(
					"Duplicate expected execution for invocationId: "
							+ expected.invocationId());
		}
		expectedById.put(expected.invocationId(), expected);
		return this;
	}

	/**
	 * Registers all expected executions in iteration order.
	 *
	 * @param expectedExecutions
	 *            collection of expected executions
	 * @return this reconciler
	 */
	public EvidenceReconciler expectAll(
			final Collection<ExpectedExecution> expectedExecutions) {
		Objects.requireNonNull(expectedExecutions,
				"expectedExecutions must not be null");
		for (final ExpectedExecution expected : expectedExecutions) {
			expect(expected);
		}
		return this;
	}

	/**
	 * Records an {@link AttemptEvidence} observation whose attribution is
	 * inferred conservatively from its collection outcome, metadata, and
	 * affected scope.
	 *
	 * @param attempt
	 *            attempt evidence collected from a test attempt
	 * @return this reconciler
	 */
	public EvidenceReconciler recordAttempt(final AttemptEvidence attempt) {
		return recordAttempt(attempt, null);
	}

	/**
	 * Records an {@link AttemptEvidence} observation together with an optional
	 * explicit {@link EvidenceAttribution} (for example
	 * {@link AttributionKind#UNRESOLVED} when a background worker wrote during
	 * an otherwise quiescent attempt).
	 *
	 * <p>
	 * Explicit {@link AttributionKind#DIRECT} attribution is still promoted
	 * conservatively to {@link AttributionKind#UNRESOLVED} if the attempt's
	 * runtime outcome indicates an unclean interval or non-invocation affected
	 * scope.
	 * </p>
	 *
	 * @param attempt
	 *            attempt evidence collected from a test attempt
	 * @param explicitAttribution
	 *            optional explicit direct or unresolved attribution, or
	 *            {@code null} to infer automatically
	 * @return this reconciler
	 */
	public EvidenceReconciler recordAttempt(final AttemptEvidence attempt,
			final EvidenceAttribution explicitAttribution) {
		Objects.requireNonNull(attempt, "attempt must not be null");
		validateTestRunId(attempt.testRunId(), "AttemptEvidence");
		if (explicitAttribution != null) {
			if (explicitAttribution.isShared()) {
				throw new IllegalArgumentException(
						"Attempt attribution cannot be SHARED; use recordScopedEvidence for shared setup");
			}
			if (explicitAttribution.isDirect() && !attempt.invocationId()
					.equals(explicitAttribution.scope().targetId())) {
				throw new IllegalArgumentException("Direct attribution target ("
						+ explicitAttribution.scope().targetId()
						+ ") does not match attempt invocationId ("
						+ attempt.invocationId() + ")");
			}
		}
		final String attemptKey = attempt.invocationId() + "\u0000"
				+ attempt.attemptId();
		if (!seenAttemptKeys.add(attemptKey)) {
			throw new IllegalArgumentException(
					"Duplicate attempt recorded for invocationId="
							+ attempt.invocationId() + ", attemptId="
							+ attempt.attemptId());
		}
		recordedAttempts.add(new RecordedAttempt(attempt, explicitAttribution));
		return this;
	}

	/**
	 * Records all {@link AttemptEvidence} observations in iteration order.
	 *
	 * @param attempts
	 *            collection of attempt evidence records
	 * @return this reconciler
	 */
	public EvidenceReconciler recordAttempts(
			final Collection<AttemptEvidence> attempts) {
		Objects.requireNonNull(attempts, "attempts must not be null");
		for (final AttemptEvidence attempt : attempts) {
			recordAttempt(attempt);
		}
		return this;
	}

	/**
	 * Records a non-attempt {@link ScopedEvidence} observation (either
	 * {@link AttributionKind#SHARED} setup or
	 * {@link AttributionKind#UNRESOLVED} spillover / late work).
	 *
	 * @param evidence
	 *            scoped evidence observation
	 * @return this reconciler
	 */
	public EvidenceReconciler recordScopedEvidence(
			final ScopedEvidence evidence) {
		Objects.requireNonNull(evidence, "evidence must not be null");
		validateTestRunId(evidence.testRunId(), "ScopedEvidence");
		recordedScoped.add(evidence);
		return this;
	}

	/**
	 * Records a terminal {@link JvmReport} for a JVM participating in the run.
	 *
	 * @param report
	 *            JVM lifecycle report
	 * @return this reconciler
	 */
	public EvidenceReconciler recordJvmReport(final JvmReport report) {
		Objects.requireNonNull(report, "report must not be null");
		if (report.jvmId() == null) {
			anonymousJvmReports.add(report);
		} else {
			if (jvmReportsById.containsKey(report.jvmId())) {
				throw new IllegalArgumentException(
						"Duplicate JvmReport for jvmId: " + report.jvmId());
			}
			jvmReportsById.put(report.jvmId(), report);
		}
		return this;
	}

	/**
	 * Reconciles all registered expected executions against all recorded
	 * observations and returns an immutable {@link ReconciledRunEvidence}.
	 *
	 * <p>
	 * Calling this method does not mutate the reconciler, so it may be invoked
	 * repeatedly as additional observations arrive.
	 * </p>
	 *
	 * @return immutable reconciled run evidence
	 */
	public ReconciledRunEvidence reconcile() {
		final Map<String, List<RecordedAttempt>> attemptsByInvocation = new LinkedHashMap<>();
		final List<RecordedAttempt> unexpectedRecorded = new ArrayList<>();
		final Set<String> observedJvmIds = new LinkedHashSet<>();

		for (final RecordedAttempt rec : recordedAttempts) {
			final String metaJvmId = extractJvmId(rec.attempt());
			if (metaJvmId != null) {
				observedJvmIds.add(metaJvmId);
			}
			if (expectedById.containsKey(rec.attempt().invocationId())) {
				attemptsByInvocation
						.computeIfAbsent(rec.attempt().invocationId(),
								k -> new ArrayList<>())
						.add(rec);
			} else {
				unexpectedRecorded.add(rec);
			}
		}

		for (final List<RecordedAttempt> list : attemptsByInvocation.values()) {
			list.sort(Comparator
					.comparingInt(rec -> rec.attempt().attemptNumber()));
		}

		for (final ScopedEvidence scoped : recordedScoped) {
			if (scoped.jvmId() != null) {
				observedJvmIds.add(scoped.jvmId());
			} else if (scoped.collectionOutcome() != null) {
				final String outcomeJvm = normalizeId(
						scoped.collectionOutcome().getMetadata().getJvmId());
				if (outcomeJvm != null) {
					observedJvmIds.add(outcomeJvm);
				}
			}
		}

		// Resolve effective JVM assignments (declared JVM takes precedence;
		// infer from attempt metadata when declared jvmId is null).
		final Map<String, String> effectiveJvmByInvocation = new LinkedHashMap<>();
		final Set<String> knownContainerIds = new LinkedHashSet<>();
		final Set<String> knownJvmIds = new LinkedHashSet<>();
		boolean hasUnassignedJvmExpected = false;

		for (final ExpectedExecution expected : expectedById.values()) {
			if (expected.containerId() != null) {
				knownContainerIds.add(expected.containerId());
			}
			String effectiveJvm = expected.jvmId();
			if (effectiveJvm == null) {
				effectiveJvm = inferJvmIdFromAttempts(
						attemptsByInvocation.get(expected.invocationId()));
			}
			effectiveJvmByInvocation.put(expected.invocationId(), effectiveJvm);
			if (effectiveJvm != null) {
				knownJvmIds.add(effectiveJvm);
			} else {
				hasUnassignedJvmExpected = true;
			}
		}

		final ReconciliationContext ctx = new ReconciliationContext(
				expectedById, effectiveJvmByInvocation, knownContainerIds,
				knownJvmIds, hasUnassignedJvmExpected);

		final Map<String, Map<ClassIdentity, ClassEvidence>> directByInvocation = new LinkedHashMap<>();
		final List<ScopedEvidence> allShared = new ArrayList<>();
		final List<ScopedEvidence> allUnresolved = new ArrayList<>();
		final Map<ScopedEvidence, String> promotedFromInvocation = new IdentityHashMap<>();
		final List<CompletenessGap> allGaps = new ArrayList<>();

		// 1. Process expected attempts
		for (final Map.Entry<String, List<RecordedAttempt>> entry : attemptsByInvocation
				.entrySet()) {
			final ExpectedExecution expected = expectedById.get(entry.getKey());
			final String effectiveJvm = effectiveJvmByInvocation
					.get(entry.getKey());
			final Map<ClassIdentity, ClassEvidence> directMap = directByInvocation
					.computeIfAbsent(entry.getKey(),
							k -> new LinkedHashMap<>());
			for (final RecordedAttempt rec : entry.getValue()) {
				processAttempt(rec, expected, effectiveJvm, ctx, directMap,
						allUnresolved, promotedFromInvocation, allGaps);
			}
		}

		// 2. Process unexpected attempts (preserve hits and any JVM/run gaps)
		final List<AttemptEvidence> unexpectedAttempts = new ArrayList<>(
				unexpectedRecorded.size());
		for (final RecordedAttempt rec : unexpectedRecorded) {
			unexpectedAttempts.add(rec.attempt());
			processAttempt(rec, null, extractJvmId(rec.attempt()), ctx, null,
					allUnresolved, promotedFromInvocation, allGaps);
		}

		// 3. Process shared-setup and unresolved/spillover scoped evidence
		for (final ScopedEvidence scoped : recordedScoped) {
			processScopedEvidence(scoped, ctx, allShared, allUnresolved,
					allGaps);
		}

		// 4. Process explicit JVM reports and detect silent missing JVMs
		final List<JvmReport> finalJvmReports = new ArrayList<>();
		final List<CompletenessGap> missingJvmGaps = new ArrayList<>();
		for (final JvmReport report : jvmReportsById.values()) {
			finalJvmReports.add(report);
			processJvmReport(report, ctx, missingJvmGaps);
		}
		for (final JvmReport report : anonymousJvmReports) {
			finalJvmReports.add(report);
			processJvmReport(report, ctx, missingJvmGaps);
		}
		for (final String knownJvmId : knownJvmIds) {
			if (!jvmReportsById.containsKey(knownJvmId)
					&& !observedJvmIds.contains(knownJvmId)) {
				final JvmReport synthesized = JvmReport
						.missingUncertain(knownJvmId, "JVM " + knownJvmId
								+ " never reported observations or lifecycle status");
				finalJvmReports.add(synthesized);
				processJvmReport(synthesized, ctx, missingJvmGaps);
			}
		}
		allGaps.addAll(missingJvmGaps);

		// 5. Detect expected executions that reported no attempts
		for (final ExpectedExecution expected : expectedById.values()) {
			final List<RecordedAttempt> invAttempts = attemptsByInvocation
					.get(expected.invocationId());
			if (invAttempts == null || invAttempts.isEmpty()) {
				final String effectiveJvm = effectiveJvmByInvocation
						.get(expected.invocationId());
				if (!isCoveredByAny(missingJvmGaps, expected, effectiveJvm)) {
					allGaps.add(new CompletenessGap(
							ScopeTarget.invocation(expected.invocationId()),
							TiaEvidenceCompleteness.UNKNOWN,
							CompletenessGapReason.UNREPORTED_EXECUTION,
							"Expected execution " + expected.invocationId()
									+ " reported no attempt"));
				}
			}
		}

		// 6. Assemble per-invocation reconciled views
		final Map<String, ReconciledInvocationEvidence> reconciledInvocations = new LinkedHashMap<>();
		for (final ExpectedExecution expected : expectedById.values()) {
			final String invId = expected.invocationId();
			final String effectiveJvm = effectiveJvmByInvocation.get(invId);
			final List<RecordedAttempt> recAttempts = attemptsByInvocation
					.getOrDefault(invId, List.of());
			final List<AttemptEvidence> attempts = new ArrayList<>(
					recAttempts.size());
			final List<UnresolvedClassEvidence> invUnresolvedClasses = new ArrayList<>();
			for (final RecordedAttempt rec : recAttempts) {
				attempts.add(rec.attempt());
				invUnresolvedClasses.addAll(rec.attempt().unresolvedClasses());
			}

			final Map<ClassIdentity, ClassEvidence> directMap = directByInvocation
					.getOrDefault(invId, Map.of());

			final List<ScopedEvidence> matchingShared = new ArrayList<>();
			final Map<ClassIdentity, ClassEvidence> sharedMap = new LinkedHashMap<>();
			for (final ScopedEvidence shared : allShared) {
				if (covers(shared.attribution().scope(), expected,
						effectiveJvm)) {
					matchingShared.add(shared);
					invUnresolvedClasses.addAll(shared.unresolvedClasses());
					if (shared.delivered()) {
						mergeClassEvidence(sharedMap, shared.classEvidence());
					}
				}
			}

			final List<ScopedEvidence> matchingUnresolved = new ArrayList<>();
			final Map<ClassIdentity, ClassEvidence> unresolvedMap = new LinkedHashMap<>();
			for (final ScopedEvidence unresolved : allUnresolved) {
				if (covers(unresolved.attribution().scope(), expected,
						effectiveJvm)) {
					matchingUnresolved.add(unresolved);
					if (!invId.equals(promotedFromInvocation.get(unresolved))) {
						invUnresolvedClasses
								.addAll(unresolved.unresolvedClasses());
					}
					if (unresolved.delivered()) {
						mergeClassEvidence(unresolvedMap,
								unresolved.classEvidence());
					}
				}
			}

			final Map<ClassIdentity, ClassEvidence> effectiveMap = new LinkedHashMap<>();
			mergeClassEvidence(effectiveMap, directMap);
			mergeClassEvidence(effectiveMap, sharedMap);
			mergeClassEvidence(effectiveMap, unresolvedMap);

			final List<CompletenessGap> matchingGaps = new ArrayList<>();
			boolean anyIncomplete = false;
			boolean anyUnknown = false;
			ScopeTarget completenessScope = null;
			for (final CompletenessGap gap : allGaps) {
				if (covers(gap.scope(), expected, effectiveJvm)) {
					matchingGaps.add(gap);
					if (gap.completeness() == TiaEvidenceCompleteness.INCOMPLETE) {
						anyIncomplete = true;
					} else {
						anyUnknown = true;
					}
					completenessScope = ScopeTarget.widest(completenessScope,
							gap.scope());
				}
			}

			final TiaEvidenceCompleteness invCompleteness;
			if (anyIncomplete) {
				invCompleteness = TiaEvidenceCompleteness.INCOMPLETE;
			} else if (anyUnknown) {
				invCompleteness = TiaEvidenceCompleteness.UNKNOWN;
			} else {
				invCompleteness = TiaEvidenceCompleteness.COMPLETE;
			}
			final ScopeTarget finalCompletenessScope = invCompleteness == TiaEvidenceCompleteness.COMPLETE
					? null
					: completenessScope;

			ScopeTarget invUncertaintyScope = finalCompletenessScope;
			for (final ScopedEvidence unresolved : matchingUnresolved) {
				invUncertaintyScope = ScopeTarget.widest(invUncertaintyScope,
						unresolved.attribution().scope());
			}

			reconciledInvocations.put(invId, new ReconciledInvocationEvidence(
					testRunId, expected, attempts, directMap, sharedMap,
					unresolvedMap, effectiveMap, matchingShared,
					matchingUnresolved, invUnresolvedClasses, invCompleteness,
					finalCompletenessScope, invUncertaintyScope, matchingGaps));
		}

		// 7. Compute run-level completeness and narrowest justified run scope
		boolean runIncomplete = false;
		boolean runUnknown = false;
		ScopeTarget runUncertaintyScope = null;

		for (final CompletenessGap gap : allGaps) {
			if (gap.completeness() == TiaEvidenceCompleteness.INCOMPLETE) {
				runIncomplete = true;
			} else {
				runUnknown = true;
			}
			runUncertaintyScope = ScopeTarget.widest(runUncertaintyScope,
					gap.scope());
		}
		for (final ScopedEvidence unresolved : allUnresolved) {
			runUncertaintyScope = ScopeTarget.widest(runUncertaintyScope,
					unresolved.attribution().scope());
		}
		for (final ReconciledInvocationEvidence inv : reconciledInvocations
				.values()) {
			if (inv.completeness() == TiaEvidenceCompleteness.INCOMPLETE) {
				runIncomplete = true;
			} else if (inv.completeness() == TiaEvidenceCompleteness.UNKNOWN) {
				runUnknown = true;
			}
			runUncertaintyScope = ScopeTarget.widest(runUncertaintyScope,
					inv.uncertaintyScope());
		}

		final TiaEvidenceCompleteness runCompleteness;
		if (runIncomplete) {
			runCompleteness = TiaEvidenceCompleteness.INCOMPLETE;
		} else if (runUnknown) {
			runCompleteness = TiaEvidenceCompleteness.UNKNOWN;
		} else {
			runCompleteness = TiaEvidenceCompleteness.COMPLETE;
		}

		return new ReconciledRunEvidence(testRunId, reconciledInvocations,
				allShared, allUnresolved, allGaps, finalJvmReports,
				unexpectedAttempts, runCompleteness, runUncertaintyScope);
	}

	private void processAttempt(final RecordedAttempt rec,
			final ExpectedExecution expected, final String effectiveJvmId,
			final ReconciliationContext ctx,
			final Map<ClassIdentity, ClassEvidence> directMap,
			final List<ScopedEvidence> allUnresolved,
			final Map<ScopedEvidence, String> promotedFromInvocation,
			final List<CompletenessGap> allGaps) {
		final AttemptEvidence attempt = rec.attempt();
		final TiaCollectionOutcome outcome = attempt.collectionOutcome();
		final TiaEvidenceMetadata metadata = outcome.getMetadata();
		final boolean delivered = outcome.isCollectionSucceeded()
				&& outcome.isDelivered();
		final boolean uncleanInterval = !metadata.isFromCleanInterval()
				|| outcome
						.getCollectionStatus() == TiaCollectionStatus.COMPLETE_UNCLEAN_INTERVAL;
		final boolean broadAffectedScope = attempt.affectedScope() != null
				&& attempt.affectedScope() != TiaUncertaintyScope.INVOCATION;
		final boolean explicitUnresolved = rec.explicitAttribution() != null
				&& rec.explicitAttribution().isUnresolved();
		final boolean nonIsolated = explicitUnresolved || uncleanInterval
				|| broadAffectedScope;

		final String containerId = expected != null ? expected.containerId()
				: null;
		ScopeTarget justifiedAttrScope = null;

		if (nonIsolated) {
			ScopeTarget unresolvedScope = explicitUnresolved
					? rec.explicitAttribution().scope()
					: resolveScopeForAttempt(
							broadAffectedScope ? attempt.affectedScope()
									: TiaUncertaintyScope.JVM,
							attempt.invocationId(), containerId,
							effectiveJvmId);
			if (broadAffectedScope) {
				final ScopeTarget fromAttempt = resolveScopeForAttempt(
						attempt.affectedScope(), attempt.invocationId(),
						containerId, effectiveJvmId);
				unresolvedScope = ScopeTarget.widest(unresolvedScope,
						fromAttempt);
			}
			if (expected != null
					&& !covers(unresolvedScope, expected, effectiveJvmId)) {
				unresolvedScope = (effectiveJvmId != null
						&& !coversOtherJvm(unresolvedScope, effectiveJvmId,
								ctx)) ? ScopeTarget.jvm(effectiveJvmId)
										: ScopeTarget.testRun();
			}
			justifiedAttrScope = justifyUnresolvedScope(unresolvedScope,
					effectiveJvmId, ctx);

			if (delivered && (attempt.hasHits() || explicitUnresolved)) {
				final TiaEvidenceCompleteness scopedCompleteness = (attempt
						.completeness() == TiaEvidenceCompleteness.COMPLETE
						&& (!metadata.isQuiescent() || uncleanInterval))
								? TiaEvidenceCompleteness.UNKNOWN
								: attempt.completeness();
				final ScopeTarget scopedAffected = scopedCompleteness == TiaEvidenceCompleteness.COMPLETE
						? null
						: ScopeTarget.widest(justifiedAttrScope,
								justifyAttemptGapScope(attempt, containerId,
										effectiveJvmId, ctx));
				final ScopedEvidence promoted = new ScopedEvidence(testRunId,
						attempt.attemptId(), effectiveJvmId,
						EvidenceAttribution.unresolved(justifiedAttrScope),
						true, scopedCompleteness, scopedAffected, outcome,
						attempt.classEvidence(), attempt.unresolvedClasses());
				allUnresolved.add(promoted);
				promotedFromInvocation.put(promoted, attempt.invocationId());
			}
		} else if (delivered && directMap != null) {
			mergeClassEvidence(directMap, attempt.classEvidence());
		}

		// Record explicit completeness gaps whenever the attempt is not
		// complete.
		if (!outcome.isCollectionSucceeded()) {
			final ScopeTarget gapScope = ScopeTarget.widest(justifiedAttrScope,
					justifyAttemptGapScope(attempt, containerId, effectiveJvmId,
							ctx));
			final TiaEvidenceCompleteness gapComp = attempt
					.completeness() == TiaEvidenceCompleteness.INCOMPLETE
							? TiaEvidenceCompleteness.INCOMPLETE
							: TiaEvidenceCompleteness.UNKNOWN;
			allGaps.add(new CompletenessGap(gapScope, gapComp,
					CompletenessGapReason.COLLECTION_FAILURE,
					"Collection failed for attempt " + attempt.attemptId()));
		} else if (!outcome.isDelivered()) {
			final ScopeTarget gapScope = ScopeTarget.widest(justifiedAttrScope,
					justifyAttemptGapScope(attempt, containerId, effectiveJvmId,
							ctx));
			final boolean knownLoss = outcome
					.getDeliveryOutcome() == TiaDeliveryOutcome.FAILED_KNOWN_LOSS
					|| attempt
							.completeness() == TiaEvidenceCompleteness.INCOMPLETE;
			allGaps.add(new CompletenessGap(gapScope,
					knownLoss ? TiaEvidenceCompleteness.INCOMPLETE
							: TiaEvidenceCompleteness.UNKNOWN,
					knownLoss ? CompletenessGapReason.DELIVERY_KNOWN_LOSS
							: CompletenessGapReason.DELIVERY_UNCERTAIN,
					"Delivery failed for attempt " + attempt.attemptId() + " ("
							+ outcome.getDeliveryOutcome() + ")"));
		} else {
			if (!attempt.unresolvedClasses().isEmpty()) {
				final ScopeTarget classGapScope;
				if (justifiedAttrScope != null) {
					classGapScope = justifiedAttrScope;
				} else if (expected != null) {
					classGapScope = ScopeTarget
							.invocation(attempt.invocationId());
				} else {
					classGapScope = justifyUnresolvedScope(
							effectiveJvmId != null
									? ScopeTarget.jvm(effectiveJvmId)
									: ScopeTarget.testRun(),
							effectiveJvmId, ctx);
				}
				allGaps.add(new CompletenessGap(classGapScope,
						TiaEvidenceCompleteness.INCOMPLETE,
						CompletenessGapReason.UNRESOLVED_CLASS_EVIDENCE,
						attempt.unresolvedClasses().size()
								+ " unresolved class(es) in attempt "
								+ attempt.attemptId()));
			}
			if (!metadata.isQuiescent() || uncleanInterval) {
				final ScopeTarget gapScope = ScopeTarget.widest(
						justifiedAttrScope, justifyAttemptGapScope(attempt,
								containerId, effectiveJvmId, ctx));
				allGaps.add(new CompletenessGap(gapScope,
						TiaEvidenceCompleteness.UNKNOWN,
						CompletenessGapReason.NON_QUIESCENT_COLLECTION,
						"Non-quiescent or unclean collection for attempt "
								+ attempt.attemptId()));
			} else if (attempt
					.completeness() != TiaEvidenceCompleteness.COMPLETE
					&& attempt.unresolvedClasses().isEmpty()) {
				final ScopeTarget gapScope = ScopeTarget.widest(
						justifiedAttrScope, justifyAttemptGapScope(attempt,
								containerId, effectiveJvmId, ctx));
				allGaps.add(new CompletenessGap(gapScope,
						attempt.completeness(),
						CompletenessGapReason.NON_QUIESCENT_COLLECTION,
						"Incomplete or unknown completeness reported for attempt "
								+ attempt.attemptId()));
			}
		}
	}

	private void processScopedEvidence(final ScopedEvidence scoped,
			final ReconciliationContext ctx,
			final List<ScopedEvidence> allShared,
			final List<ScopedEvidence> allUnresolved,
			final List<CompletenessGap> allGaps) {
		final String jvmId = scoped.jvmId() != null ? scoped.jvmId()
				: (scoped.collectionOutcome() != null
						? normalizeId(scoped.collectionOutcome().getMetadata()
								.getJvmId())
						: null);

		if (scoped.isShared()) {
			final ScopeTarget justifiedAffected = scoped.isComplete() ? null
					: justifySharedGapScope(scoped.affectedScope(), jvmId, ctx);
			final ScopedEvidence adjusted = scoped
					.withScopes(scoped.attribution(), justifiedAffected);
			allShared.add(adjusted);
			if (!adjusted.isComplete()) {
				emitScopedCompletenessGap(adjusted, justifiedAffected, allGaps);
			}
		} else {
			final ScopeTarget justifiedAttrScope = justifyUnresolvedScope(
					scoped.attribution().scope(), jvmId, ctx);
			final ScopeTarget justifiedAffected = scoped.isComplete() ? null
					: ScopeTarget.widest(justifiedAttrScope,
							justifyUnresolvedScope(scoped.affectedScope(),
									jvmId, ctx));
			final ScopedEvidence adjusted = scoped.withScopes(
					EvidenceAttribution.unresolved(justifiedAttrScope),
					justifiedAffected);
			allUnresolved.add(adjusted);
			if (!adjusted.isComplete()) {
				emitScopedCompletenessGap(adjusted, justifiedAffected, allGaps);
			}
		}
	}

	private static void emitScopedCompletenessGap(final ScopedEvidence scoped,
			final ScopeTarget gapScope, final List<CompletenessGap> allGaps) {
		final TiaCollectionOutcome outcome = scoped.collectionOutcome();
		if (outcome != null && !outcome.isCollectionSucceeded()) {
			allGaps.add(new CompletenessGap(gapScope, scoped.completeness(),
					CompletenessGapReason.COLLECTION_FAILURE,
					"Collection failed for observation "
							+ scoped.observationId()));
			return;
		}
		if (!scoped.delivered()) {
			final boolean knownLoss = scoped
					.completeness() == TiaEvidenceCompleteness.INCOMPLETE
					|| (outcome != null && outcome
							.getDeliveryOutcome() == TiaDeliveryOutcome.FAILED_KNOWN_LOSS);
			allGaps.add(new CompletenessGap(gapScope,
					knownLoss ? TiaEvidenceCompleteness.INCOMPLETE
							: TiaEvidenceCompleteness.UNKNOWN,
					knownLoss ? CompletenessGapReason.DELIVERY_KNOWN_LOSS
							: CompletenessGapReason.DELIVERY_UNCERTAIN,
					"Delivery failed for observation "
							+ scoped.observationId()));
			return;
		}
		if (!scoped.unresolvedClasses().isEmpty()) {
			allGaps.add(new CompletenessGap(gapScope,
					TiaEvidenceCompleteness.INCOMPLETE,
					CompletenessGapReason.UNRESOLVED_CLASS_EVIDENCE,
					scoped.unresolvedClasses().size()
							+ " unresolved class(es) in observation "
							+ scoped.observationId()));
		}
		if (outcome != null && (!outcome.isQuiescent()
				|| !outcome.getMetadata().isFromCleanInterval() || outcome
						.getCollectionStatus() == TiaCollectionStatus.COMPLETE_UNCLEAN_INTERVAL)) {
			allGaps.add(new CompletenessGap(gapScope,
					TiaEvidenceCompleteness.UNKNOWN,
					CompletenessGapReason.NON_QUIESCENT_COLLECTION,
					"Non-quiescent or unclean collection for observation "
							+ scoped.observationId()));
		} else if (scoped.unresolvedClasses().isEmpty()) {
			allGaps.add(new CompletenessGap(gapScope, scoped.completeness(),
					CompletenessGapReason.NON_QUIESCENT_COLLECTION,
					"Incomplete or unknown completeness for observation "
							+ scoped.observationId()));
		}
	}

	private static void processJvmReport(final JvmReport report,
			final ReconciliationContext ctx,
			final List<CompletenessGap> targetGaps) {
		if (report.status() == JvmLifecycleStatus.EXITED_CLEAN) {
			return;
		}
		ScopeTarget scope = report.affectedScope();
		if (scope.scope() == TiaUncertaintyScope.JVM
				&& ctx.hasUnassignedJvmExpected()) {
			scope = ScopeTarget.testRun();
		}
		final boolean knownCrash = report
				.status() == JvmLifecycleStatus.MISSING_KNOWN_CRASH;
		final String detail = report.detail().isEmpty()
				? (knownCrash ? "JVM crashed without completing reports"
						: "JVM never reported")
				: report.detail();
		targetGaps.add(new CompletenessGap(scope,
				knownCrash ? TiaEvidenceCompleteness.INCOMPLETE
						: TiaEvidenceCompleteness.UNKNOWN,
				knownCrash ? CompletenessGapReason.MISSING_JVM_KNOWN_CRASH
						: CompletenessGapReason.MISSING_JVM_UNCERTAIN,
				detail));
	}

	private static ScopeTarget justifyAttemptGapScope(
			final AttemptEvidence attempt, final String containerId,
			final String effectiveJvmId, final ReconciliationContext ctx) {
		final TiaUncertaintyScope rawScope = attempt.affectedScope() != null
				? attempt.affectedScope()
				: TiaUncertaintyScope.INVOCATION;
		final ScopeTarget resolved = resolveScopeForAttempt(rawScope,
				attempt.invocationId(), containerId, effectiveJvmId);
		return justifyUnresolvedScope(resolved, effectiveJvmId, ctx);
	}

	private static ScopeTarget resolveScopeForAttempt(
			final TiaUncertaintyScope scope, final String invocationId,
			final String containerId, final String effectiveJvmId) {
		return switch (scope) {
		case INVOCATION -> ScopeTarget.invocation(invocationId);
		case CONTAINER ->
			containerId != null ? ScopeTarget.container(containerId)
					: (effectiveJvmId != null ? ScopeTarget.jvm(effectiveJvmId)
							: ScopeTarget.testRun());
		case JVM -> effectiveJvmId != null ? ScopeTarget.jvm(effectiveJvmId)
				: ScopeTarget.testRun();
		case TEST_RUN -> ScopeTarget.testRun();
		};
	}

	private static ScopeTarget justifyUnresolvedScope(final ScopeTarget scope,
			final String fallbackJvmId, final ReconciliationContext ctx) {
		return switch (scope.scope()) {
		case TEST_RUN -> ScopeTarget.testRun();
		case JVM -> {
			if (ctx.hasUnassignedJvmExpected()
					|| !ctx.knownJvmIds().contains(scope.targetId())) {
				yield ScopeTarget.testRun();
			}
			yield scope;
		}
		case CONTAINER -> {
			if (ctx.knownContainerIds().contains(scope.targetId())) {
				yield scope;
			}
			if (fallbackJvmId != null && !ctx.hasUnassignedJvmExpected()
					&& ctx.knownJvmIds().contains(fallbackJvmId)) {
				yield ScopeTarget.jvm(fallbackJvmId);
			}
			yield ScopeTarget.testRun();
		}
		case INVOCATION -> {
			if (ctx.expectedById().containsKey(scope.targetId())) {
				yield scope;
			}
			if (fallbackJvmId != null && !ctx.hasUnassignedJvmExpected()
					&& ctx.knownJvmIds().contains(fallbackJvmId)) {
				yield ScopeTarget.jvm(fallbackJvmId);
			}
			yield ScopeTarget.testRun();
		}
		};
	}

	private static ScopeTarget justifySharedGapScope(final ScopeTarget scope,
			final String fallbackJvmId, final ReconciliationContext ctx) {
		if (scope.scope() == TiaUncertaintyScope.JVM
				&& ctx.hasUnassignedJvmExpected()) {
			return ScopeTarget.testRun();
		}
		if (scope.scope() == TiaUncertaintyScope.CONTAINER
				&& !ctx.knownContainerIds().contains(scope.targetId())) {
			if (fallbackJvmId != null && !ctx.hasUnassignedJvmExpected()
					&& ctx.knownJvmIds().contains(fallbackJvmId)) {
				return ScopeTarget.jvm(fallbackJvmId);
			}
			return ScopeTarget.testRun();
		}
		return scope;
	}

	private static boolean isCoveredByAny(final List<CompletenessGap> gaps,
			final ExpectedExecution expected, final String effectiveJvm) {
		for (final CompletenessGap gap : gaps) {
			if (covers(gap.scope(), expected, effectiveJvm)) {
				return true;
			}
		}
		return false;
	}

	private static boolean covers(final ScopeTarget scope,
			final ExpectedExecution expected, final String effectiveJvm) {
		return scope.covers(expected.invocationId(), expected.containerId(),
				effectiveJvm);
	}

	private static boolean coversOtherJvm(final ScopeTarget scope,
			final String jvmId, final ReconciliationContext ctx) {
		for (final ExpectedExecution other : ctx.expectedById().values()) {
			final String otherJvm = ctx.effectiveJvmByInvocation()
					.get(other.invocationId());
			if (covers(scope, other, otherJvm) && !jvmId.equals(otherJvm)) {
				return true;
			}
		}
		return false;
	}

	private static void mergeClassEvidence(
			final Map<ClassIdentity, ClassEvidence> target,
			final Map<ClassIdentity, ClassEvidence> source) {
		for (final Map.Entry<ClassIdentity, ClassEvidence> entry : source
				.entrySet()) {
			target.merge(entry.getKey(), entry.getValue(),
					ClassEvidence::merge);
		}
	}

	private static String inferJvmIdFromAttempts(
			final List<RecordedAttempt> attempts) {
		if (attempts == null || attempts.isEmpty()) {
			return null;
		}
		String inferred = null;
		for (final RecordedAttempt rec : attempts) {
			final String jvmId = extractJvmId(rec.attempt());
			if (jvmId == null) {
				return null;
			}
			if (inferred == null) {
				inferred = jvmId;
			} else if (!inferred.equals(jvmId)) {
				return null;
			}
		}
		return inferred;
	}

	private static String extractJvmId(final AttemptEvidence attempt) {
		return normalizeId(
				attempt.collectionOutcome().getMetadata().getJvmId());
	}

	private static String normalizeId(final String id) {
		return (id == null || id.isBlank()) ? null : id;
	}

	private void validateTestRunId(final String observedTestRunId,
			final String sourceName) {
		if (!testRunId.equals(observedTestRunId)) {
			throw new IllegalArgumentException(sourceName
					+ " testRunId does not match reconciler testRunId: expected "
					+ testRunId + ", got " + observedTestRunId);
		}
	}

	private record RecordedAttempt(AttemptEvidence attempt,
			EvidenceAttribution explicitAttribution) {
	}

	private record ReconciliationContext(
			Map<String, ExpectedExecution> expectedById,
			Map<String, String> effectiveJvmByInvocation,
			Set<String> knownContainerIds, Set<String> knownJvmIds,
			boolean hasUnassignedJvmExpected) {
	}

}
