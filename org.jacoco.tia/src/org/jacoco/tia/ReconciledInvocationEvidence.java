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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.jacoco.agent.rt.TiaEvidenceCompleteness;

/**
 * Immutable reconciled evidence for a single {@link ExpectedExecution},
 * preserving individual {@link AttemptEvidence} detail, invocation unions,
 * strictly separated direct, shared-setup, and unresolved evidence, and the
 * narrowest justified completeness and uncertainty scopes (ADR-0006, ADR-0007,
 * ADR-0008, ADR-0009).
 *
 * @param testRunId
 *            enclosing test run identifier
 * @param expectedExecution
 *            expected test invocation record
 * @param attempts
 *            immutable list of individual attempt evidence records in execution
 *            order (empty if the invocation never reported)
 * @param directClassEvidence
 *            immutable map of unioned direct class evidence from isolated
 *            delivered attempts of this invocation
 * @param sharedClassEvidence
 *            immutable map of unioned shared-setup class evidence applicable to
 *            this invocation, kept distinct from unresolved evidence
 * @param unresolvedClassEvidence
 *            immutable map of unioned unresolved class evidence whose
 *            uncertainty scope includes this invocation
 * @param effectiveClassEvidence
 *            immutable map combining direct, shared, and unresolved class
 *            evidence for this invocation
 * @param sharedEvidence
 *            immutable list of shared-setup observations applicable to this
 *            invocation
 * @param unresolvedEvidence
 *            immutable list of unresolved observations whose uncertainty scope
 *            includes this invocation
 * @param unresolvedClasses
 *            immutable list of unmapped class records across attempts, shared
 *            setup, and unresolved observations covering this invocation
 * @param completeness
 *            reconciled evidence completeness for this invocation
 * @param completenessScope
 *            narrowest justified scope explaining a non-complete
 *            {@code completeness}, or {@code null} when {@code completeness} is
 *            {@link TiaEvidenceCompleteness#COMPLETE}
 * @param uncertaintyScope
 *            narrowest justified scope covering all completeness gaps and
 *            unresolved attribution affecting this invocation, or {@code null}
 *            when both complete and free of unresolved attribution
 * @param completenessGaps
 *            immutable list of completeness gaps covering this invocation
 */
public record ReconciledInvocationEvidence(String testRunId,
		ExpectedExecution expectedExecution, List<AttemptEvidence> attempts,
		Map<ClassIdentity, ClassEvidence> directClassEvidence,
		Map<ClassIdentity, ClassEvidence> sharedClassEvidence,
		Map<ClassIdentity, ClassEvidence> unresolvedClassEvidence,
		Map<ClassIdentity, ClassEvidence> effectiveClassEvidence,
		List<ScopedEvidence> sharedEvidence,
		List<ScopedEvidence> unresolvedEvidence,
		List<UnresolvedClassEvidence> unresolvedClasses,
		TiaEvidenceCompleteness completeness, ScopeTarget completenessScope,
		ScopeTarget uncertaintyScope, List<CompletenessGap> completenessGaps) {

	/**
	 * Validates fields, scope invariants, and copies collections defensively.
	 */
	public ReconciledInvocationEvidence {
		Objects.requireNonNull(testRunId, "testRunId must not be null");
		Objects.requireNonNull(expectedExecution,
				"expectedExecution must not be null");
		Objects.requireNonNull(attempts, "attempts must not be null");
		Objects.requireNonNull(directClassEvidence,
				"directClassEvidence must not be null");
		Objects.requireNonNull(sharedClassEvidence,
				"sharedClassEvidence must not be null");
		Objects.requireNonNull(unresolvedClassEvidence,
				"unresolvedClassEvidence must not be null");
		Objects.requireNonNull(effectiveClassEvidence,
				"effectiveClassEvidence must not be null");
		Objects.requireNonNull(sharedEvidence,
				"sharedEvidence must not be null");
		Objects.requireNonNull(unresolvedEvidence,
				"unresolvedEvidence must not be null");
		Objects.requireNonNull(unresolvedClasses,
				"unresolvedClasses must not be null");
		Objects.requireNonNull(completeness, "completeness must not be null");
		Objects.requireNonNull(completenessGaps,
				"completenessGaps must not be null");
		if (completeness == TiaEvidenceCompleteness.COMPLETE
				&& completenessScope != null) {
			throw new IllegalArgumentException(
					"completenessScope must be null when completeness is COMPLETE: "
							+ completenessScope);
		}
		if (completeness != TiaEvidenceCompleteness.COMPLETE
				&& completenessScope == null) {
			throw new IllegalArgumentException(
					"completenessScope must not be null when completeness is "
							+ completeness);
		}
		final boolean fullyCertain = completeness == TiaEvidenceCompleteness.COMPLETE
				&& unresolvedEvidence.isEmpty();
		if (fullyCertain && uncertaintyScope != null) {
			throw new IllegalArgumentException(
					"uncertaintyScope must be null when complete with no unresolved evidence: "
							+ uncertaintyScope);
		}
		if (!fullyCertain && uncertaintyScope == null) {
			throw new IllegalArgumentException(
					"uncertaintyScope must not be null when incomplete, unknown, or unresolved");
		}
		attempts = List.copyOf(attempts);
		directClassEvidence = copyClassEvidenceMap(directClassEvidence,
				"directClassEvidence");
		sharedClassEvidence = copyClassEvidenceMap(sharedClassEvidence,
				"sharedClassEvidence");
		unresolvedClassEvidence = copyClassEvidenceMap(unresolvedClassEvidence,
				"unresolvedClassEvidence");
		effectiveClassEvidence = copyClassEvidenceMap(effectiveClassEvidence,
				"effectiveClassEvidence");
		sharedEvidence = List.copyOf(sharedEvidence);
		unresolvedEvidence = List.copyOf(unresolvedEvidence);
		unresolvedClasses = List.copyOf(unresolvedClasses);
		completenessGaps = List.copyOf(completenessGaps);
	}

	private static Map<ClassIdentity, ClassEvidence> copyClassEvidenceMap(
			final Map<ClassIdentity, ClassEvidence> source, final String name) {
		final Map<ClassIdentity, ClassEvidence> copy = new LinkedHashMap<>();
		for (final Map.Entry<ClassIdentity, ClassEvidence> entry : source
				.entrySet()) {
			Objects.requireNonNull(entry.getKey(),
					name + " key must not be null");
			Objects.requireNonNull(entry.getValue(),
					name + " value must not be null");
			copy.put(entry.getKey(), entry.getValue());
		}
		return Collections.unmodifiableMap(copy);
	}

	/**
	 * Returns the invocation identifier of the expected execution.
	 *
	 * @return invocation identifier
	 */
	public String invocationId() {
		return expectedExecution.invocationId();
	}

	/**
	 * Returns whether reconciled completeness is
	 * {@link TiaEvidenceCompleteness#COMPLETE}.
	 *
	 * @return {@code true} when complete
	 */
	public boolean isComplete() {
		return completeness == TiaEvidenceCompleteness.COMPLETE;
	}

	/**
	 * Returns whether at least one attempt reported for this expected
	 * execution.
	 *
	 * @return {@code true} if any attempt was recorded
	 */
	public boolean hasReportedAttempts() {
		return !attempts.isEmpty();
	}

	/**
	 * Returns whether any shared-setup evidence applies to this invocation.
	 *
	 * @return {@code true} if shared evidence is present
	 */
	public boolean hasSharedEvidence() {
		return !sharedEvidence.isEmpty();
	}

	/**
	 * Returns whether any unresolved attribution applies to this invocation.
	 *
	 * @return {@code true} if unresolved evidence is present
	 */
	public boolean hasUnresolvedEvidence() {
		return !unresolvedEvidence.isEmpty();
	}

	/**
	 * Returns whether any resolved or unresolved class hits apply to this
	 * invocation across direct, shared, and unresolved evidence.
	 *
	 * @return {@code true} if any hits are present
	 */
	public boolean hasHits() {
		if (!unresolvedClasses.isEmpty()) {
			return true;
		}
		for (final ClassEvidence ce : effectiveClassEvidence.values()) {
			if (ce.hasHits()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Builds an {@link InvocationEvidence} from the recorded attempts of this
	 * invocation, if at least one attempt was reported.
	 *
	 * @return optional invocation evidence preserving per-attempt detail and
	 *         attempt union
	 */
	public Optional<InvocationEvidence> toInvocationEvidence() {
		if (attempts.isEmpty()) {
			return Optional.empty();
		}
		return Optional.of(InvocationEvidence.fromAttempts(testRunId,
				expectedExecution.invocationId(),
				expectedExecution.displayName(), attempts));
	}

	/**
	 * Returns the union of direct hit methods for all observed versions of the
	 * given VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of directly attributed hit methods
	 */
	public Set<MethodId> directHitMethods(final String vmClassName) {
		return hitMethods(directClassEvidence, vmClassName);
	}

	/**
	 * Returns the union of shared-setup hit methods for all observed versions
	 * of the given VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of shared hit methods
	 */
	public Set<MethodId> sharedHitMethods(final String vmClassName) {
		return hitMethods(sharedClassEvidence, vmClassName);
	}

	/**
	 * Returns the union of unresolved hit methods for all observed versions of
	 * the given VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of unresolved hit methods
	 */
	public Set<MethodId> unresolvedHitMethods(final String vmClassName) {
		return hitMethods(unresolvedClassEvidence, vmClassName);
	}

	/**
	 * Returns the union of effective hit methods (direct, shared, and
	 * unresolved) for all observed versions of the given VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of effective hit methods
	 */
	public Set<MethodId> effectiveHitMethods(final String vmClassName) {
		return hitMethods(effectiveClassEvidence, vmClassName);
	}

	/**
	 * Returns the union of effective hit source lines (direct, shared, and
	 * unresolved) for all observed versions of the given VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of effective hit source line numbers
	 */
	public Set<Integer> effectiveHitLines(final String vmClassName) {
		Objects.requireNonNull(vmClassName, "vmClassName must not be null");
		final Set<Integer> lines = new LinkedHashSet<>();
		for (final ClassEvidence ce : effectiveClassEvidence.values()) {
			if (vmClassName.equals(ce.className())) {
				lines.addAll(ce.hitLines());
			}
		}
		return Set.copyOf(lines);
	}

	/**
	 * Returns the union of effective entered methods (direct, shared, and
	 * unresolved) for all observed versions of the given VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of effective entered methods
	 */
	public Set<MethodId> effectiveEnteredMethods(final String vmClassName) {
		Objects.requireNonNull(vmClassName, "vmClassName must not be null");
		final Set<MethodId> methods = new LinkedHashSet<>();
		for (final ClassEvidence ce : effectiveClassEvidence.values()) {
			if (vmClassName.equals(ce.className())) {
				methods.addAll(ce.enteredMethods());
			}
		}
		return Set.copyOf(methods);
	}

	/**
	 * Returns the union of direct Kotlin inline fragment lines keyed by
	 * declaring VM class name.
	 *
	 * @return immutable map of declaring VM class names to hit original source
	 *         lines
	 */
	public Map<String, Set<Integer>> directHitFragments() {
		return hitFragments(directClassEvidence);
	}

	/**
	 * Returns the union of effective Kotlin inline fragment lines (direct,
	 * shared, and unresolved) keyed by declaring VM class name.
	 *
	 * @return immutable map of declaring VM class names to hit original source
	 *         lines
	 */
	public Map<String, Set<Integer>> effectiveHitFragments() {
		return hitFragments(effectiveClassEvidence);
	}

	/**
	 * Returns the union of effective Kotlin inline fragment original source
	 * lines attributed to the given declaring VM class name.
	 *
	 * @param declaringVmClassName
	 *            declaring VM internal class name from SMAP fragments
	 * @return immutable set of hit original source line numbers
	 */
	public Set<Integer> effectiveHitFragments(
			final String declaringVmClassName) {
		Objects.requireNonNull(declaringVmClassName,
				"declaringVmClassName must not be null");
		final Set<Integer> lines = new LinkedHashSet<>();
		for (final ClassEvidence ce : effectiveClassEvidence.values()) {
			final Set<Integer> classLines = ce.hitFragments()
					.get(declaringVmClassName);
			if (classLines != null) {
				lines.addAll(classLines);
			}
		}
		return Set.copyOf(lines);
	}

	private static Map<String, Set<Integer>> hitFragments(
			final Map<ClassIdentity, ClassEvidence> evidence) {
		final Map<String, Set<Integer>> grouped = new LinkedHashMap<>();
		for (final ClassEvidence ce : evidence.values()) {
			for (final Map.Entry<String, Set<Integer>> entry : ce.hitFragments()
					.entrySet()) {
				grouped.computeIfAbsent(entry.getKey(),
						k -> new LinkedHashSet<>()).addAll(entry.getValue());
			}
		}
		final Map<String, Set<Integer>> result = new LinkedHashMap<>();
		for (final Map.Entry<String, Set<Integer>> entry : grouped.entrySet()) {
			result.put(entry.getKey(), Set.copyOf(entry.getValue()));
		}
		return Collections.unmodifiableMap(result);
	}

	private static Set<MethodId> hitMethods(
			final Map<ClassIdentity, ClassEvidence> evidence,
			final String vmClassName) {
		Objects.requireNonNull(vmClassName, "vmClassName must not be null");
		final Set<MethodId> methods = new LinkedHashSet<>();
		for (final ClassEvidence ce : evidence.values()) {
			if (vmClassName.equals(ce.className())) {
				methods.addAll(ce.hitMethods());
			}
		}
		return Set.copyOf(methods);
	}

}
