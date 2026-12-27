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

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

import org.jacoco.core.analysis.ISourceNode;

/**
 * Immutable resolved method and source-line evidence for a single class version
 * within a test attempt or invocation union.
 *
 * @param classIdentity
 *            pre-instrumentation class identifier and VM name
 * @param hitMethods
 *            immutable set of methods with at least one standard coverage hit
 * @param hitLines
 *            immutable set of source line numbers with at least one standard
 *            coverage hit after filtering
 * @param enteredMethods
 *            immutable set of methods whose method-entry probe recorded a hit
 * @param entryEvidenceAvailable
 *            {@code true} when every contributing observation carried a
 *            method-entry probe tail; {@code false} when at least one
 *            observation had no entry tail
 */
public record ClassEvidence(ClassIdentity classIdentity,
		Set<MethodId> hitMethods, Set<Integer> hitLines,
		Set<MethodId> enteredMethods, boolean entryEvidenceAvailable) {

	/**
	 * Validates fields and copies method and line sets defensively.
	 */
	public ClassEvidence {
		Objects.requireNonNull(classIdentity, "classIdentity must not be null");
		Objects.requireNonNull(hitMethods, "hitMethods must not be null");
		Objects.requireNonNull(hitLines, "hitLines must not be null");
		Objects.requireNonNull(enteredMethods,
				"enteredMethods must not be null");
		hitMethods = Set.copyOf(hitMethods);
		hitLines = Set.copyOf(hitLines);
		enteredMethods = Set.copyOf(enteredMethods);
		if (hitLines.contains(Integer.valueOf(ISourceNode.UNKNOWN_LINE))) {
			throw new IllegalArgumentException(
					"hitLines must not contain UNKNOWN_LINE (-1)");
		}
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
				resolved.enteredMethods(), resolved.entryEvidenceAvailable());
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
	 * Returns whether any method, line, or entry hit was recorded for this
	 * class.
	 *
	 * @return {@code true} if at least one hit is present
	 */
	public boolean hasHits() {
		return !hitMethods.isEmpty() || !hitLines.isEmpty()
				|| !enteredMethods.isEmpty();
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
		final Set<MethodId> mergedEntered = new LinkedHashSet<>(
				this.enteredMethods);
		mergedEntered.addAll(other.enteredMethods);
		return new ClassEvidence(this.classIdentity, mergedMethods, mergedLines,
				mergedEntered,
				this.entryEvidenceAvailable && other.entryEvidenceAvailable);
	}

}
