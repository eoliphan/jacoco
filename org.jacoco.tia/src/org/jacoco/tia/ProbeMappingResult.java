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

import java.util.Objects;
import java.util.Set;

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
			Set<MethodId> enteredMethods,
			boolean entryEvidenceAvailable) implements ProbeMappingResult {

		/**
		 * Validates fields and copies method sets defensively.
		 */
		public Resolved {
			Objects.requireNonNull(identity, "identity must not be null");
			Objects.requireNonNull(hitMethods, "hitMethods must not be null");
			Objects.requireNonNull(enteredMethods,
					"enteredMethods must not be null");
			hitMethods = Set.copyOf(hitMethods);
			enteredMethods = Set.copyOf(enteredMethods);
			if (!entryEvidenceAvailable && !enteredMethods.isEmpty()) {
				throw new IllegalArgumentException(
						"enteredMethods must be empty when entryEvidenceAvailable is false");
			}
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
