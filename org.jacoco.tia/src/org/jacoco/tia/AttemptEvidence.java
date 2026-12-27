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
import java.util.Set;

import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaUncertaintyScope;

/**
 * Immutable resolved execution evidence for a single test attempt, preserved
 * independently of whether the attempt succeeded or failed (ADR-0007,
 * ADR-0008).
 *
 * @param testRunId
 *            identifier of the enclosing test run
 * @param invocationId
 *            identifier of the test invocation shared across retries
 * @param attemptId
 *            unique identifier of this test attempt
 * @param attemptNumber
 *            one-based attempt sequence number within the invocation
 * @param testOutcome
 *            execution outcome of this test attempt
 * @param completeness
 *            evidence completeness classification across collection, delivery,
 *            and probe-mapping resolution
 * @param affectedScope
 *            narrowest justified scope affected by an evidence gap or
 *            uncertainty, or {@code null} when completeness is
 *            {@link TiaEvidenceCompleteness#COMPLETE}
 * @param collectionOutcome
 *            underlying runtime collection and delivery outcome from the agent
 *            SPI
 * @param classEvidence
 *            immutable map of resolved per-class method and line evidence keyed
 *            by {@link ClassIdentity}
 * @param unresolvedClasses
 *            immutable list of hit-bearing classes that could not be safely
 *            mapped to methods and lines
 */
public record AttemptEvidence(String testRunId, String invocationId,
		String attemptId, int attemptNumber, TestAttemptOutcome testOutcome,
		TiaEvidenceCompleteness completeness, TiaUncertaintyScope affectedScope,
		TiaCollectionOutcome collectionOutcome,
		Map<ClassIdentity, ClassEvidence> classEvidence,
		List<UnresolvedClassEvidence> unresolvedClasses) {

	/**
	 * Validates fields and copies collections defensively.
	 */
	public AttemptEvidence {
		Objects.requireNonNull(testRunId, "testRunId must not be null");
		Objects.requireNonNull(invocationId, "invocationId must not be null");
		Objects.requireNonNull(attemptId, "attemptId must not be null");
		if (attemptNumber <= 0) {
			throw new IllegalArgumentException(
					"attemptNumber must be positive: " + attemptNumber);
		}
		Objects.requireNonNull(testOutcome, "testOutcome must not be null");
		Objects.requireNonNull(completeness, "completeness must not be null");
		Objects.requireNonNull(collectionOutcome,
				"collectionOutcome must not be null");
		Objects.requireNonNull(classEvidence, "classEvidence must not be null");
		Objects.requireNonNull(unresolvedClasses,
				"unresolvedClasses must not be null");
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
		final Map<ClassIdentity, ClassEvidence> mapCopy = new LinkedHashMap<>();
		for (final Map.Entry<ClassIdentity, ClassEvidence> entry : classEvidence
				.entrySet()) {
			Objects.requireNonNull(entry.getKey(),
					"classEvidence key must not be null");
			Objects.requireNonNull(entry.getValue(),
					"classEvidence value must not be null");
			mapCopy.put(entry.getKey(), entry.getValue());
		}
		classEvidence = Collections.unmodifiableMap(mapCopy);
		unresolvedClasses = List.copyOf(unresolvedClasses);
	}

	/**
	 * Returns whether this attempt's evidence is complete.
	 *
	 * @return {@code true} when completeness is
	 *         {@link TiaEvidenceCompleteness#COMPLETE}
	 */
	public boolean isComplete() {
		return completeness == TiaEvidenceCompleteness.COMPLETE;
	}

	/**
	 * Returns whether any resolved or unresolved class hits were recorded in
	 * this attempt.
	 *
	 * @return {@code true} if any class hits were recorded
	 */
	public boolean hasHits() {
		if (!unresolvedClasses.isEmpty()) {
			return true;
		}
		for (final ClassEvidence ce : classEvidence.values()) {
			if (ce.hasHits()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Returns the union of hit methods for all observed versions of the given
	 * VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of hit methods
	 */
	public Set<MethodId> hitMethods(final String vmClassName) {
		Objects.requireNonNull(vmClassName, "vmClassName must not be null");
		final Set<MethodId> methods = new LinkedHashSet<>();
		for (final ClassEvidence ce : classEvidence.values()) {
			if (vmClassName.equals(ce.className())) {
				methods.addAll(ce.hitMethods());
			}
		}
		return Set.copyOf(methods);
	}

	/**
	 * Returns the union of hit source lines for all observed versions of the
	 * given VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of hit source line numbers
	 */
	public Set<Integer> hitLines(final String vmClassName) {
		Objects.requireNonNull(vmClassName, "vmClassName must not be null");
		final Set<Integer> lines = new LinkedHashSet<>();
		for (final ClassEvidence ce : classEvidence.values()) {
			if (vmClassName.equals(ce.className())) {
				lines.addAll(ce.hitLines());
			}
		}
		return Set.copyOf(lines);
	}

	/**
	 * Returns the union of method-entry probe hits for all observed versions of
	 * the given VM class name.
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return immutable set of entered methods
	 */
	public Set<MethodId> enteredMethods(final String vmClassName) {
		Objects.requireNonNull(vmClassName, "vmClassName must not be null");
		final Set<MethodId> methods = new LinkedHashSet<>();
		for (final ClassEvidence ce : classEvidence.values()) {
			if (vmClassName.equals(ce.className())) {
				methods.addAll(ce.enteredMethods());
			}
		}
		return Set.copyOf(methods);
	}

	/**
	 * Returns an immutable map of VM class names to their resolved hit methods.
	 *
	 * @return map of VM class names to hit methods
	 */
	public Map<String, Set<MethodId>> hitMethodsByClass() {
		final Map<String, Set<MethodId>> grouped = new LinkedHashMap<>();
		for (final ClassEvidence ce : classEvidence.values()) {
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
	 * Returns an immutable map of VM class names to their resolved hit source
	 * lines.
	 *
	 * @return map of VM class names to hit source lines
	 */
	public Map<String, Set<Integer>> hitLinesByClass() {
		final Map<String, Set<Integer>> grouped = new LinkedHashMap<>();
		for (final ClassEvidence ce : classEvidence.values()) {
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
	 * Returns an immutable map of VM class names to their resolved entered
	 * methods.
	 *
	 * @return map of VM class names to entered methods
	 */
	public Map<String, Set<MethodId>> enteredMethodsByClass() {
		final Map<String, Set<MethodId>> grouped = new LinkedHashMap<>();
		for (final ClassEvidence ce : classEvidence.values()) {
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
	 * attributed to the given declaring VM class name across all hit classes in
	 * this attempt.
	 *
	 * @param declaringVmClassName
	 *            declaring VM internal class name from SMAP fragments
	 * @return immutable set of hit original source line numbers
	 */
	public Set<Integer> hitFragments(final String declaringVmClassName) {
		Objects.requireNonNull(declaringVmClassName,
				"declaringVmClassName must not be null");
		final Set<Integer> lines = new LinkedHashSet<>();
		for (final ClassEvidence ce : classEvidence.values()) {
			final Set<Integer> classLines = ce.hitFragments()
					.get(declaringVmClassName);
			if (classLines != null) {
				lines.addAll(classLines);
			}
		}
		return Set.copyOf(lines);
	}

	/**
	 * Returns an immutable map from declaring VM class name to hit original
	 * source lines across all Kotlin inline fragments in this attempt.
	 *
	 * @return map of declaring VM class names to original source lines
	 */
	public Map<String, Set<Integer>> hitFragmentsByClass() {
		final Map<String, Set<Integer>> grouped = new LinkedHashMap<>();
		for (final ClassEvidence ce : classEvidence.values()) {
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
