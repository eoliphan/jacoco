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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaUncertaintyScope;

/**
 * Immutable per-test execution evidence for a single test invocation, retaining
 * every individual {@link AttemptEvidence} in execution order alongside the
 * union of all attempts (ADR-0007).
 *
 * @param testRunId
 *            identifier of the enclosing test run
 * @param invocationId
 *            identifier of this test invocation within the run
 * @param displayName
 *            human-readable display name for this test invocation
 * @param attempts
 *            immutable list of individual attempt evidence records in execution
 *            order
 * @param unionClassEvidence
 *            immutable map of unioned per-class method and line evidence across
 *            all attempts, keyed by {@link ClassIdentity}
 * @param unresolvedClasses
 *            immutable list of unresolved class records across all attempts
 * @param completeness
 *            combined completeness classification across all attempts
 * @param affectedScope
 *            widest justified affected scope across non-complete attempts, or
 *            {@code null} when completeness is
 *            {@link TiaEvidenceCompleteness#COMPLETE}
 */
public record InvocationEvidence(String testRunId, String invocationId,
		String displayName, List<AttemptEvidence> attempts,
		Map<ClassIdentity, ClassEvidence> unionClassEvidence,
		List<UnresolvedClassEvidence> unresolvedClasses,
		TiaEvidenceCompleteness completeness,
		TiaUncertaintyScope affectedScope) {

	/**
	 * Validates fields and copies collections defensively.
	 */
	public InvocationEvidence {
		Objects.requireNonNull(testRunId, "testRunId must not be null");
		Objects.requireNonNull(invocationId, "invocationId must not be null");
		Objects.requireNonNull(displayName, "displayName must not be null");
		Objects.requireNonNull(attempts, "attempts must not be null");
		if (attempts.isEmpty()) {
			throw new IllegalArgumentException("attempts must not be empty");
		}
		Objects.requireNonNull(unionClassEvidence,
				"unionClassEvidence must not be null");
		Objects.requireNonNull(unresolvedClasses,
				"unresolvedClasses must not be null");
		Objects.requireNonNull(completeness, "completeness must not be null");
		if (completeness != TiaEvidenceCompleteness.COMPLETE
				&& affectedScope == null) {
			throw new IllegalArgumentException(
					"affectedScope must not be null when completeness is "
							+ completeness);
		}
		if (completeness == TiaEvidenceCompleteness.COMPLETE
				&& affectedScope != null) {
			throw new IllegalArgumentException(
					"affectedScope must be null when completeness is COMPLETE: "
							+ affectedScope);
		}
		attempts = List.copyOf(attempts);
		final Map<ClassIdentity, ClassEvidence> mapCopy = new LinkedHashMap<>();
		for (final Map.Entry<ClassIdentity, ClassEvidence> entry : unionClassEvidence
				.entrySet()) {
			Objects.requireNonNull(entry.getKey(),
					"unionClassEvidence key must not be null");
			Objects.requireNonNull(entry.getValue(),
					"unionClassEvidence value must not be null");
			mapCopy.put(entry.getKey(), entry.getValue());
		}
		unionClassEvidence = Collections.unmodifiableMap(mapCopy);
		unresolvedClasses = List.copyOf(unresolvedClasses);
	}

	/**
	 * Builds an {@link InvocationEvidence} by retaining all individual attempts
	 * and computing their unioned class evidence, unresolved class list,
	 * completeness, and affected uncertainty scope.
	 *
	 * @param testRunId
	 *            identifier of the enclosing test run
	 * @param invocationId
	 *            identifier of the test invocation
	 * @param displayName
	 *            display name for the invocation
	 * @param attempts
	 *            non-empty list of attempts for this invocation in execution
	 *            order
	 * @return immutable invocation evidence combining all attempts
	 */
	public static InvocationEvidence fromAttempts(final String testRunId,
			final String invocationId, final String displayName,
			final List<AttemptEvidence> attempts) {
		Objects.requireNonNull(testRunId, "testRunId must not be null");
		Objects.requireNonNull(invocationId, "invocationId must not be null");
		Objects.requireNonNull(displayName, "displayName must not be null");
		Objects.requireNonNull(attempts, "attempts must not be null");
		if (attempts.isEmpty()) {
			throw new IllegalArgumentException("attempts must not be empty");
		}
		final Map<ClassIdentity, ClassEvidence> unionMap = new LinkedHashMap<>();
		final List<UnresolvedClassEvidence> allUnresolved = new ArrayList<>();
		boolean anyIncomplete = false;
		boolean anyUnknown = false;
		TiaUncertaintyScope widestScope = null;

		for (final AttemptEvidence attempt : attempts) {
			Objects.requireNonNull(attempt, "attempt must not be null");
			if (!testRunId.equals(attempt.testRunId())
					|| !invocationId.equals(attempt.invocationId())) {
				throw new IllegalArgumentException(
						"Attempt does not match invocation identity: expected ("
								+ testRunId + ", " + invocationId + ") got ("
								+ attempt.testRunId() + ", "
								+ attempt.invocationId() + ")");
			}
			for (final Map.Entry<ClassIdentity, ClassEvidence> entry : attempt
					.classEvidence().entrySet()) {
				unionMap.merge(entry.getKey(), entry.getValue(),
						ClassEvidence::merge);
			}
			allUnresolved.addAll(attempt.unresolvedClasses());
			if (attempt.completeness() == TiaEvidenceCompleteness.INCOMPLETE) {
				anyIncomplete = true;
			} else if (attempt
					.completeness() == TiaEvidenceCompleteness.UNKNOWN) {
				anyUnknown = true;
			}
			if (attempt.affectedScope() != null) {
				widestScope = widestScope == null ? attempt.affectedScope()
						: widestScope.widenToAtLeast(attempt.affectedScope());
			}
		}

		final TiaEvidenceCompleteness combinedCompleteness;
		if (anyIncomplete) {
			combinedCompleteness = TiaEvidenceCompleteness.INCOMPLETE;
		} else if (anyUnknown) {
			combinedCompleteness = TiaEvidenceCompleteness.UNKNOWN;
		} else {
			combinedCompleteness = TiaEvidenceCompleteness.COMPLETE;
		}
		final TiaUncertaintyScope finalScope = combinedCompleteness == TiaEvidenceCompleteness.COMPLETE
				? null
				: (widestScope == null ? TiaUncertaintyScope.INVOCATION
						: widestScope);

		return new InvocationEvidence(testRunId, invocationId, displayName,
				attempts, unionMap, allUnresolved, combinedCompleteness,
				finalScope);
	}

	/**
	 * Returns whether the combined invocation evidence is complete.
	 *
	 * @return {@code true} when completeness is
	 *         {@link TiaEvidenceCompleteness#COMPLETE}
	 */
	public boolean isComplete() {
		return completeness == TiaEvidenceCompleteness.COMPLETE;
	}

	/**
	 * Returns whether any resolved or unresolved class hits were recorded in
	 * any attempt of this invocation.
	 *
	 * @return {@code true} if any class hits were recorded
	 */
	public boolean hasHits() {
		if (!unresolvedClasses.isEmpty()) {
			return true;
		}
		for (final ClassEvidence ce : unionClassEvidence.values()) {
			if (ce.hasHits()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Returns the union of hit methods across all attempts for all observed
	 * versions of the given VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of hit methods
	 */
	public Set<MethodId> hitMethods(final String vmClassName) {
		Objects.requireNonNull(vmClassName, "vmClassName must not be null");
		final Set<MethodId> methods = new LinkedHashSet<>();
		for (final ClassEvidence ce : unionClassEvidence.values()) {
			if (vmClassName.equals(ce.className())) {
				methods.addAll(ce.hitMethods());
			}
		}
		return Set.copyOf(methods);
	}

	/**
	 * Returns the union of hit source lines across all attempts for all
	 * observed versions of the given VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of hit source line numbers
	 */
	public Set<Integer> hitLines(final String vmClassName) {
		Objects.requireNonNull(vmClassName, "vmClassName must not be null");
		final Set<Integer> lines = new LinkedHashSet<>();
		for (final ClassEvidence ce : unionClassEvidence.values()) {
			if (vmClassName.equals(ce.className())) {
				lines.addAll(ce.hitLines());
			}
		}
		return Set.copyOf(lines);
	}

	/**
	 * Returns the union of entered methods across all attempts for all observed
	 * versions of the given VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of entered methods
	 */
	public Set<MethodId> enteredMethods(final String vmClassName) {
		Objects.requireNonNull(vmClassName, "vmClassName must not be null");
		final Set<MethodId> methods = new LinkedHashSet<>();
		for (final ClassEvidence ce : unionClassEvidence.values()) {
			if (vmClassName.equals(ce.className())) {
				methods.addAll(ce.enteredMethods());
			}
		}
		return Set.copyOf(methods);
	}

	/**
	 * Returns an immutable map of VM class names to their unioned hit methods
	 * across all attempts.
	 *
	 * @return map of VM class names to hit methods
	 */
	public Map<String, Set<MethodId>> hitMethodsByClass() {
		final Map<String, Set<MethodId>> grouped = new LinkedHashMap<>();
		for (final ClassEvidence ce : unionClassEvidence.values()) {
			grouped.computeIfAbsent(ce.className(), k -> new LinkedHashSet<>())
					.addAll(ce.hitMethods());
		}
		final Map<String, Set<MethodId>> result = new LinkedHashMap<>();
		for (final Map.Entry<String, Set<MethodId>> entry : grouped
				.entrySet()) {
			result.put(entry.getKey(), Set.copyOf(entry.getValue()));
		}
		return Collections.unmodifiableMap(result);
	}

	/**
	 * Returns an immutable map of VM class names to their unioned hit source
	 * lines across all attempts.
	 *
	 * @return map of VM class names to hit source lines
	 */
	public Map<String, Set<Integer>> hitLinesByClass() {
		final Map<String, Set<Integer>> grouped = new LinkedHashMap<>();
		for (final ClassEvidence ce : unionClassEvidence.values()) {
			grouped.computeIfAbsent(ce.className(), k -> new LinkedHashSet<>())
					.addAll(ce.hitLines());
		}
		final Map<String, Set<Integer>> result = new LinkedHashMap<>();
		for (final Map.Entry<String, Set<Integer>> entry : grouped.entrySet()) {
			result.put(entry.getKey(), Set.copyOf(entry.getValue()));
		}
		return Collections.unmodifiableMap(result);
	}

	/**
	 * Returns an immutable map of VM class names to their unioned entered
	 * methods across all attempts.
	 *
	 * @return map of VM class names to entered methods
	 */
	public Map<String, Set<MethodId>> enteredMethodsByClass() {
		final Map<String, Set<MethodId>> grouped = new LinkedHashMap<>();
		for (final ClassEvidence ce : unionClassEvidence.values()) {
			grouped.computeIfAbsent(ce.className(), k -> new LinkedHashSet<>())
					.addAll(ce.enteredMethods());
		}
		final Map<String, Set<MethodId>> result = new LinkedHashMap<>();
		for (final Map.Entry<String, Set<MethodId>> entry : grouped
				.entrySet()) {
			result.put(entry.getKey(), Set.copyOf(entry.getValue()));
		}
		return Collections.unmodifiableMap(result);
	}

	/**
	 * Returns the union of Kotlin inline fragment original source lines
	 * attributed to the given declaring VM class name across all attempts of
	 * this invocation.
	 *
	 * @param declaringVmClassName
	 *            declaring VM internal class name from SMAP fragments
	 * @return immutable set of hit original source line numbers
	 */
	public Set<Integer> hitFragments(final String declaringVmClassName) {
		Objects.requireNonNull(declaringVmClassName,
				"declaringVmClassName must not be null");
		final Set<Integer> lines = new LinkedHashSet<>();
		for (final ClassEvidence ce : unionClassEvidence.values()) {
			final Set<Integer> classLines = ce.hitFragments()
					.get(declaringVmClassName);
			if (classLines != null) {
				lines.addAll(classLines);
			}
		}
		return Set.copyOf(lines);
	}

	/**
	 * Returns an immutable map from declaring VM class name to unioned original
	 * source lines across all Kotlin inline fragments in this invocation.
	 *
	 * @return map of declaring VM class names to original source lines
	 */
	public Map<String, Set<Integer>> hitFragmentsByClass() {
		final Map<String, Set<Integer>> grouped = new LinkedHashMap<>();
		for (final ClassEvidence ce : unionClassEvidence.values()) {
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

}
