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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.jacoco.agent.rt.TiaEvidenceCompleteness;

/**
 * Immutable reconciled evidence for an entire test run, comparing expected
 * executions against reported attempt, shared-setup, unresolved/spillover, and
 * JVM lifecycle observations (ADR-0006, ADR-0007, ADR-0008, ADR-0009).
 *
 * @param testRunId
 *            identifier of the reconciled test run
 * @param invocations
 *            immutable map from invocation identifier to
 *            {@link ReconciledInvocationEvidence}, preserving expected
 *            execution order
 * @param sharedEvidence
 *            immutable list of all shared-setup observations recorded in the
 *            run
 * @param unresolvedEvidence
 *            immutable list of all unresolved observations (including post-run
 *            spillover and non-isolated attempts) recorded in the run
 * @param completenessGaps
 *            immutable list of all completeness gaps identified during
 *            reconciliation
 * @param jvmReports
 *            immutable list of explicit and synthesized JVM lifecycle reports
 * @param unexpectedAttempts
 *            immutable list of reported attempts whose invocation identifier
 *            was not in the expected execution plan
 * @param runCompleteness
 *            overall completeness classification across the test run
 * @param runUncertaintyScope
 *            narrowest justified scope covering all completeness gaps and
 *            unresolved attribution in the run, or {@code null} when the run is
 *            complete and fully attributed
 */
public record ReconciledRunEvidence(String testRunId,
		Map<String, ReconciledInvocationEvidence> invocations,
		List<ScopedEvidence> sharedEvidence,
		List<ScopedEvidence> unresolvedEvidence,
		List<CompletenessGap> completenessGaps, List<JvmReport> jvmReports,
		List<AttemptEvidence> unexpectedAttempts,
		TiaEvidenceCompleteness runCompleteness,
		ScopeTarget runUncertaintyScope) {

	/**
	 * Validates fields, scope invariants, and copies collections defensively.
	 */
	public ReconciledRunEvidence {
		Objects.requireNonNull(testRunId, "testRunId must not be null");
		Objects.requireNonNull(invocations, "invocations must not be null");
		Objects.requireNonNull(sharedEvidence,
				"sharedEvidence must not be null");
		Objects.requireNonNull(unresolvedEvidence,
				"unresolvedEvidence must not be null");
		Objects.requireNonNull(completenessGaps,
				"completenessGaps must not be null");
		Objects.requireNonNull(jvmReports, "jvmReports must not be null");
		Objects.requireNonNull(unexpectedAttempts,
				"unexpectedAttempts must not be null");
		Objects.requireNonNull(runCompleteness,
				"runCompleteness must not be null");
		final boolean fullyCertain = runCompleteness == TiaEvidenceCompleteness.COMPLETE
				&& unresolvedEvidence.isEmpty();
		if (fullyCertain && runUncertaintyScope != null) {
			throw new IllegalArgumentException(
					"runUncertaintyScope must be null when run is complete and resolved: "
							+ runUncertaintyScope);
		}
		if (!fullyCertain && runUncertaintyScope == null) {
			throw new IllegalArgumentException(
					"runUncertaintyScope must not be null when run is incomplete, unknown, or has unresolved evidence");
		}
		final Map<String, ReconciledInvocationEvidence> copy = new LinkedHashMap<>();
		for (final Map.Entry<String, ReconciledInvocationEvidence> entry : invocations
				.entrySet()) {
			Objects.requireNonNull(entry.getKey(),
					"invocations key must not be null");
			Objects.requireNonNull(entry.getValue(),
					"invocations value must not be null");
			copy.put(entry.getKey(), entry.getValue());
		}
		invocations = Collections.unmodifiableMap(copy);
		sharedEvidence = List.copyOf(sharedEvidence);
		unresolvedEvidence = List.copyOf(unresolvedEvidence);
		completenessGaps = List.copyOf(completenessGaps);
		jvmReports = List.copyOf(jvmReports);
		unexpectedAttempts = List.copyOf(unexpectedAttempts);
	}

	/**
	 * Returns the reconciled evidence for the given expected invocation, if
	 * present.
	 *
	 * @param invocationId
	 *            invocation identifier
	 * @return optional reconciled invocation evidence
	 */
	public Optional<ReconciledInvocationEvidence> invocation(
			final String invocationId) {
		Objects.requireNonNull(invocationId, "invocationId must not be null");
		return Optional.ofNullable(invocations.get(invocationId));
	}

	/**
	 * Returns whether the entire test run has
	 * {@link TiaEvidenceCompleteness#COMPLETE} evidence.
	 *
	 * @return {@code true} when complete
	 */
	public boolean isComplete() {
		return runCompleteness == TiaEvidenceCompleteness.COMPLETE;
	}

	/**
	 * Returns whether the run contains any completeness gap or unresolved
	 * attribution.
	 *
	 * @return {@code true} if uncertain evidence is present
	 */
	public boolean hasUncertainEvidence() {
		return runCompleteness != TiaEvidenceCompleteness.COMPLETE
				|| !unresolvedEvidence.isEmpty();
	}

	/**
	 * Returns all expected invocations whose reconciled completeness matches
	 * the given classification, preserving expected order.
	 *
	 * @param completeness
	 *            completeness classification to match
	 * @return immutable list of matching reconciled invocations
	 */
	public List<ReconciledInvocationEvidence> invocationsWithCompleteness(
			final TiaEvidenceCompleteness completeness) {
		Objects.requireNonNull(completeness, "completeness must not be null");
		final List<ReconciledInvocationEvidence> matching = new ArrayList<>();
		for (final ReconciledInvocationEvidence inv : invocations.values()) {
			if (inv.completeness() == completeness) {
				matching.add(inv);
			}
		}
		return List.copyOf(matching);
	}

}
