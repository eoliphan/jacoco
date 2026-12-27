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
package org.jacoco.tia.attribution;

import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.jacoco.agent.rt.TiaEvidenceCompleteness;

/**
 * Independent expected-dependency specification for a single test invocation in
 * the standalone attribution corpus.
 *
 * @param invocationId
 *            expected test invocation identifier
 * @param language
 *            fixture source language
 * @param category
 *            fixture category
 * @param expectedRuntimeDependencies
 *            independently declared runtime dependencies expected in reconciled
 *            TIA evidence
 * @param selectorResponsibilities
 *            dependencies that runtime evidence cannot observe and that must be
 *            reported as selector responsibilities rather than attribution
 *            passes
 * @param forbiddenDirectClasses
 *            unrelated VM class names that must not appear in direct
 *            attribution for this invocation
 * @param expectedCompleteness
 *            expected reconciled completeness for this invocation
 */
public record ExpectedInvocationSpec(String invocationId,
		FixtureLanguage language, FixtureCategory category,
		List<ExpectedDependency> expectedRuntimeDependencies,
		List<SelectorResponsibility> selectorResponsibilities,
		Set<String> forbiddenDirectClasses,
		TiaEvidenceCompleteness expectedCompleteness) {

	public ExpectedInvocationSpec {
		Objects.requireNonNull(invocationId, "invocationId must not be null");
		if (invocationId.isBlank()) {
			throw new IllegalArgumentException(
					"invocationId must not be blank");
		}
		Objects.requireNonNull(language, "language must not be null");
		Objects.requireNonNull(category, "category must not be null");
		Objects.requireNonNull(expectedRuntimeDependencies,
				"expectedRuntimeDependencies must not be null");
		Objects.requireNonNull(selectorResponsibilities,
				"selectorResponsibilities must not be null");
		Objects.requireNonNull(forbiddenDirectClasses,
				"forbiddenDirectClasses must not be null");
		Objects.requireNonNull(expectedCompleteness,
				"expectedCompleteness must not be null");
		expectedRuntimeDependencies = List.copyOf(expectedRuntimeDependencies);
		selectorResponsibilities = List.copyOf(selectorResponsibilities);
		forbiddenDirectClasses = Set.copyOf(forbiddenDirectClasses);
	}

}
