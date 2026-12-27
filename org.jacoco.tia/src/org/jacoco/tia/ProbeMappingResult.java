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
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jacoco.core.analysis.ISourceNode;

/**
 * Result of resolving TIA execution evidence through {@link ProbeMappingCache}.
 * Distinguishes valid zero-hit evidence ({@link Resolved}) from reconstruction
 * failure ({@link Unavailable}).
 */
public sealed interface ProbeMappingResult
		permits ProbeMappingResult.Resolved, ProbeMappingResult.Unavailable {

	/**
	 * Returns whether TIA evidence was reconstructed safely.
	 *
	 * @return {@code true} for {@link Resolved}, {@code false} for
	 *         {@link Unavailable}
	 */
	boolean isAvailable();

	/**
	 * Valid resolved TIA evidence for a class.
	 *
	 * @param identity
	 *            full cache identity under which the mapping was resolved
	 * @param hitMethods
	 *            immutable set of methods with at least one standard coverage
	 *            hit
	 * @param hitLines
	 *            immutable set of source line numbers with at least one
	 *            standard coverage hit after filtering
	 * @param hitFragments
	 *            immutable map from declaring VM class name to immutable
	 *            non-empty set of original source line numbers with at least
	 *            one pre-filter Kotlin inline fragment hit, kept separate from
	 *            filtered {@code hitLines}
	 * @param enteredMethods
	 *            immutable set of methods whose tail method-entry probe was
	 *            hit; always empty when {@code entryEvidenceAvailable} is
	 *            {@code false}
	 * @param entryEvidenceAvailable
	 *            {@code true} if the probe layout carries a method-entry tail;
	 *            {@code false} when no tail is present so missing tail probes
	 *            never imply that methods were not entered
	 */
	record Resolved(ProbeMappingKey identity, Set<MethodId> hitMethods,
			Set<Integer> hitLines, Map<String, Set<Integer>> hitFragments,
			Set<MethodId> enteredMethods,
			boolean entryEvidenceAvailable) implements ProbeMappingResult {

		/**
		 * Validates fields and copies method, line and fragment collections
		 * defensively.
		 */
		public Resolved {
			Objects.requireNonNull(identity, "identity must not be null");
			Objects.requireNonNull(hitMethods, "hitMethods must not be null");
			Objects.requireNonNull(hitLines, "hitLines must not be null");
			Objects.requireNonNull(hitFragments,
					"hitFragments must not be null");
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
			if (!entryEvidenceAvailable && !enteredMethods.isEmpty()) {
				throw new IllegalArgumentException(
						"enteredMethods must be empty when entryEvidenceAvailable is false");
			}
		}

		private static Map<String, Set<Integer>> copyFragments(
				final Map<String, Set<Integer>> fragments) {
			if (fragments.isEmpty()) {
				return Map.of();
			}
			final Map<String, Set<Integer>> copy = new HashMap<>(
					fragments.size());
			for (final Map.Entry<String, Set<Integer>> entry : fragments
					.entrySet()) {
				final String declaringClass = Objects.requireNonNull(
						entry.getKey(),
						"hitFragments class name must not be null");
				if (declaringClass.isEmpty()) {
					throw new IllegalArgumentException(
							"hitFragments class name must not be empty");
				}
				final Set<Integer> lines = Objects.requireNonNull(
						entry.getValue(),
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

		@Override
		public boolean isAvailable() {
			return true;
		}
	}

	/**
	 * Explicit unavailable result indicating that TIA evidence could not be
	 * reconstructed safely.
	 *
	 * @param reason
	 *            machine-readable failure classification
	 * @param detail
	 *            diagnostic detail describing why reconstruction failed
	 */
	record Unavailable(UnavailableReason reason,
			String detail) implements ProbeMappingResult {

		/**
		 * Validates non-null reason and detail.
		 */
		public Unavailable {
			Objects.requireNonNull(reason, "reason must not be null");
			Objects.requireNonNull(detail, "detail must not be null");
		}

		@Override
		public boolean isAvailable() {
			return false;
		}
	}

}
