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

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jacoco.core.analysis.ISourceNode;

/**
 * Immutable resolved method, source-line, Kotlin inline fragment, and
 * method-entry evidence for a single class version within a test attempt or
 * invocation union.
 *
 * @param classIdentity
 *            pre-instrumentation class identifier and VM name
 * @param hitMethods
 *            immutable set of methods with at least one standard coverage hit
 * @param hitLines
 *            immutable set of source line numbers with at least one standard
 *            coverage hit after filtering
 * @param hitFragments
 *            immutable map from declaring VM class name to immutable non-empty
 *            set of original source line numbers with at least one pre-filter
 *            Kotlin inline fragment hit, kept separate from filtered
 *            {@code hitLines}
 * @param enteredMethods
 *            immutable set of methods whose method-entry probe recorded a hit
 * @param entryEvidenceAvailable
 *            {@code true} when every contributing observation carried a
 *            method-entry probe tail; {@code false} when at least one
 *            observation had no entry tail
 */
public record ClassEvidence(ClassIdentity classIdentity,
		Set<MethodId> hitMethods, Set<Integer> hitLines,
		Map<String, Set<Integer>> hitFragments, Set<MethodId> enteredMethods,
		boolean entryEvidenceAvailable) {

	/**
	 * Validates fields and copies method, line, and fragment collections
	 * defensively.
	 */
	public ClassEvidence {
		Objects.requireNonNull(classIdentity, "classIdentity must not be null");
		Objects.requireNonNull(hitMethods, "hitMethods must not be null");
		Objects.requireNonNull(hitLines, "hitLines must not be null");
		Objects.requireNonNull(hitFragments, "hitFragments must not be null");
		Objects.requireNonNull(enteredMethods,
				"enteredMethods must not be null");
		hitMethods = Set.copyOf(hitMethods);
		hitLines = Set.copyOf(hitLines);
		hitFragments = copyFragments(hitFragments);
		enteredMethods = Set.copyOf(enteredMethods);
		if (hitLines.contains(Integer.valueOf(ISourceNode.UNKNOWN_LINE))) {
			throw new IllegalArgumentException(
					"hitLines must not contain UNKNOWN_LINE (-1)");
		}
	}

	/**
	 * Creates class evidence with no Kotlin inline fragments.
	 *
	 * @param classIdentity
	 *            pre-instrumentation class identifier and VM name
	 * @param hitMethods
	 *            methods with at least one standard coverage hit
	 * @param hitLines
	 *            source lines with at least one standard coverage hit
	 * @param enteredMethods
	 *            methods whose method-entry probe recorded a hit
	 * @param entryEvidenceAvailable
	 *            whether method-entry probe tail evidence was present
	 */
	public ClassEvidence(final ClassIdentity classIdentity,
			final Set<MethodId> hitMethods, final Set<Integer> hitLines,
			final Set<MethodId> enteredMethods,
			final boolean entryEvidenceAvailable) {
		this(classIdentity, hitMethods, hitLines, Map.of(), enteredMethods,
				entryEvidenceAvailable);
	}

	private static Map<String, Set<Integer>> copyFragments(
			final Map<String, Set<Integer>> fragments) {
		if (fragments.isEmpty()) {
			return Map.of();
		}
		final Map<String, Set<Integer>> copy = new HashMap<>(fragments.size());
		for (final Map.Entry<String, Set<Integer>> entry : fragments
				.entrySet()) {
			final String declaringClass = Objects.requireNonNull(entry.getKey(),
					"hitFragments class name must not be null");
			if (declaringClass.isEmpty()) {
				throw new IllegalArgumentException(
						"hitFragments class name must not be empty");
			}
			final Set<Integer> lines = Objects.requireNonNull(entry.getValue(),
					"hitFragments lines must not be null");
			final Set<Integer> copiedLines = Set.copyOf(lines);
			if (copiedLines.isEmpty()) {
				throw new IllegalArgumentException(
						"hitFragments lines must not be empty for "
								+ declaringClass);
			}
			for (final Integer line : copiedLines) {
				if (line.intValue() < 0) {
					throw new IllegalArgumentException(
							"hitFragments must not contain negative line "
									+ line + " for " + declaringClass);
				}
			}
			copy.put(declaringClass, copiedLines);
		}
		return Map.copyOf(copy);
	}

	/**
	 * Converts a {@link ProbeMappingResult.Resolved} into {@link ClassEvidence}
	 * using its accessor methods.
	 *
	 * @param resolved
	 *            resolved probe mapping result
	 * @return immutable class evidence
	 */
	public static ClassEvidence fromResolved(
			final ProbeMappingResult.Resolved resolved) {
		Objects.requireNonNull(resolved, "resolved must not be null");
		final ProbeMappingKey identity = resolved.identity();
		return new ClassEvidence(
				new ClassIdentity(identity.classId(), identity.className()),
				resolved.hitMethods(), resolved.hitLines(),
				resolved.hitFragments(), resolved.enteredMethods(),
				resolved.entryEvidenceAvailable());
	}

	/**
	 * Returns the pre-instrumentation CRC64 class identifier.
	 *
	 * @return CRC64 class identifier
	 */
	public long classId() {
		return classIdentity.classId();
	}

	/**
	 * Returns the VM class name.
	 *
	 * @return VM class name
	 */
	public String className() {
		return classIdentity.className();
	}

	/**
	 * Returns whether any method, line, fragment, or entry hit was recorded for
	 * this class.
	 *
	 * @return {@code true} if at least one hit is present
	 */
	public boolean hasHits() {
		return !hitMethods.isEmpty() || !hitLines.isEmpty()
				|| !hitFragments.isEmpty() || !enteredMethods.isEmpty();
	}

	/**
	 * Returns the union of this class evidence and another observation for the
	 * same {@link ClassIdentity}. Observed hits from either side are always
	 * retained; {@code entryEvidenceAvailable} remains {@code true} only when
	 * both observations carried a method-entry tail.
	 *
	 * @param other
	 *            another observation for the same class identity
	 * @return merged immutable class evidence
	 * @throws IllegalArgumentException
	 *             if {@code other} has a different {@link ClassIdentity}
	 */
	public ClassEvidence merge(final ClassEvidence other) {
		Objects.requireNonNull(other, "other must not be null");
		if (!this.classIdentity.equals(other.classIdentity)) {
			throw new IllegalArgumentException(
					"Cannot merge different class identities: "
							+ this.classIdentity + " vs "
							+ other.classIdentity);
		}
		final Set<MethodId> mergedMethods = new LinkedHashSet<>(
				this.hitMethods);
		mergedMethods.addAll(other.hitMethods);
		final Set<Integer> mergedLines = new LinkedHashSet<>(this.hitLines);
		mergedLines.addAll(other.hitLines);
		final Map<String, Set<Integer>> mergedFragments = mergeFragments(
				this.hitFragments, other.hitFragments);
		final Set<MethodId> mergedEntered = new LinkedHashSet<>(
				this.enteredMethods);
		mergedEntered.addAll(other.enteredMethods);
		return new ClassEvidence(this.classIdentity, mergedMethods, mergedLines,
				mergedFragments, mergedEntered,
				this.entryEvidenceAvailable && other.entryEvidenceAvailable);
	}

	private static Map<String, Set<Integer>> mergeFragments(
			final Map<String, Set<Integer>> first,
			final Map<String, Set<Integer>> second) {
		if (first.isEmpty()) {
			return second;
		}
		if (second.isEmpty()) {
			return first;
		}
		final Map<String, Set<Integer>> merged = new LinkedHashMap<>();
		for (final Map.Entry<String, Set<Integer>> entry : first.entrySet()) {
			merged.put(entry.getKey(), new LinkedHashSet<>(entry.getValue()));
		}
		for (final Map.Entry<String, Set<Integer>> entry : second.entrySet()) {
			merged.computeIfAbsent(entry.getKey(), k -> new LinkedHashSet<>())
					.addAll(entry.getValue());
		}
		return merged;
	}

}
