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
package org.jacoco.tia.selector;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Independent full-suite oracle result for a single fixture mutant executed on
 * a declared revision without any influence from test selection.
 *
 * @param mutant
 *            descriptor of the evaluated mutant
 * @param revision
 *            exact revision identifier on which the full fixture suite ran
 * @param classification
 *            classification of the mutant outcome
 * @param executedInvocations
 *            immutable ordered set of full-suite test invocations executed for
 *            this mutant (empty only for {@link MutantClassification#INVALID})
 * @param killingInvocations
 *            immutable ordered set of test invocations that detected (killed)
 *            this mutant (non-empty iff {@link MutantClassification#KILLED})
 * @param diagnostic
 *            diagnostic detail: verification/classload error for
 *            {@link MutantClassification#INVALID}, semantic equivalence proof
 *            for {@link MutantClassification#DEMONSTRATED_EQUIVALENT}, or empty
 *            string otherwise
 */
public record MutantExecutionResult(MutantDescriptor mutant, String revision,
		MutantClassification classification, Set<String> executedInvocations,
		Set<String> killingInvocations, String diagnostic) {

	/**
	 * Enforces classification invariants and copies invocation sets
	 * defensively.
	 */
	public MutantExecutionResult {
		Objects.requireNonNull(mutant, "mutant must not be null");
		Objects.requireNonNull(revision, "revision must not be null");
		Objects.requireNonNull(classification,
				"classification must not be null");
		Objects.requireNonNull(executedInvocations,
				"executedInvocations must not be null");
		Objects.requireNonNull(killingInvocations,
				"killingInvocations must not be null");
		Objects.requireNonNull(diagnostic, "diagnostic must not be null");
		if (revision.isBlank()) {
			throw new IllegalArgumentException("revision must not be blank");
		}
		executedInvocations = copyNonBlankSet(executedInvocations,
				"executedInvocations");
		killingInvocations = copyNonBlankSet(killingInvocations,
				"killingInvocations");
		if (!executedInvocations.containsAll(killingInvocations)) {
			throw new IllegalArgumentException(
					"killingInvocations must be a subset of executedInvocations");
		}
		switch (classification) {
		case KILLED:
			if (killingInvocations.isEmpty()) {
				throw new IllegalArgumentException(
						"KILLED mutant must have at least one killing invocation");
			}
			break;
		case SURVIVED:
			if (executedInvocations.isEmpty()) {
				throw new IllegalArgumentException(
						"SURVIVED mutant must record executed invocations");
			}
			if (!killingInvocations.isEmpty()) {
				throw new IllegalArgumentException(
						"SURVIVED mutant must not have killing invocations");
			}
			break;
		case INVALID:
			if (!killingInvocations.isEmpty()) {
				throw new IllegalArgumentException(
						"INVALID mutant must not have killing invocations");
			}
			if (diagnostic.isBlank()) {
				throw new IllegalArgumentException(
						"INVALID mutant must record a non-blank diagnostic");
			}
			break;
		case DEMONSTRATED_EQUIVALENT:
			if (executedInvocations.isEmpty()) {
				throw new IllegalArgumentException(
						"DEMONSTRATED_EQUIVALENT mutant must record executed invocations");
			}
			if (!killingInvocations.isEmpty()) {
				throw new IllegalArgumentException(
						"DEMONSTRATED_EQUIVALENT mutant cannot have killing invocations");
			}
			if (diagnostic.isBlank()) {
				throw new IllegalArgumentException(
						"DEMONSTRATED_EQUIVALENT mutant must record an equivalence proof");
			}
			break;
		}
	}

	private static Set<String> copyNonBlankSet(final Set<String> input,
			final String fieldName) {
		final Set<String> copy = new LinkedHashSet<>();
		for (final String value : input) {
			Objects.requireNonNull(value, fieldName + " must not contain null");
			if (value.isBlank()) {
				throw new IllegalArgumentException(
						fieldName + " must not contain blank entries");
			}
			copy.add(value);
		}
		return Collections.unmodifiableSet(copy);
	}

	/**
	 * Creates a {@link MutantClassification#KILLED} execution result.
	 *
	 * @param mutant
	 *            mutant descriptor
	 * @param revision
	 *            evaluated revision
	 * @param executedInvocations
	 *            all full-suite invocations executed
	 * @param killingInvocations
	 *            non-empty set of invocations that detected the mutant
	 * @return killed execution result
	 */
	public static MutantExecutionResult killed(final MutantDescriptor mutant,
			final String revision, final Set<String> executedInvocations,
			final Set<String> killingInvocations) {
		return new MutantExecutionResult(mutant, revision,
				MutantClassification.KILLED, executedInvocations,
				killingInvocations, "");
	}

	/**
	 * Creates a {@link MutantClassification#SURVIVED} execution result.
	 *
	 * @param mutant
	 *            mutant descriptor
	 * @param revision
	 *            evaluated revision
	 * @param executedInvocations
	 *            all full-suite invocations executed
	 * @return survived execution result
	 */
	public static MutantExecutionResult survived(final MutantDescriptor mutant,
			final String revision, final Set<String> executedInvocations) {
		return new MutantExecutionResult(mutant, revision,
				MutantClassification.SURVIVED, executedInvocations, Set.of(),
				"");
	}

	/**
	 * Creates an {@link MutantClassification#INVALID} execution result.
	 *
	 * @param mutant
	 *            mutant descriptor
	 * @param revision
	 *            evaluated revision
	 * @param errorDetail
	 *            verification or classloading error detail
	 * @return invalid execution result
	 */
	public static MutantExecutionResult invalid(final MutantDescriptor mutant,
			final String revision, final String errorDetail) {
		return new MutantExecutionResult(mutant, revision,
				MutantClassification.INVALID, Set.of(), Set.of(), errorDetail);
	}

	/**
	 * Creates a {@link MutantClassification#DEMONSTRATED_EQUIVALENT} execution
	 * result.
	 *
	 * @param mutant
	 *            mutant descriptor
	 * @param revision
	 *            evaluated revision
	 * @param executedInvocations
	 *            all full-suite invocations executed
	 * @param equivalenceProof
	 *            explicit explanation and evidence of semantic equivalence
	 * @return demonstrated-equivalent execution result
	 */
	public static MutantExecutionResult demonstratedEquivalent(
			final MutantDescriptor mutant, final String revision,
			final Set<String> executedInvocations,
			final String equivalenceProof) {
		return new MutantExecutionResult(mutant, revision,
				MutantClassification.DEMONSTRATED_EQUIVALENT,
				executedInvocations, Set.of(), equivalenceProof);
	}

}
