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
package org.jacoco.tia.junit5;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Resolves the stable invocation identifier for a JUnit 5 test execution within
 * a test run so that retries share a single invocation identity while keeping
 * distinct test cases separate (ADR-0007).
 */
@FunctionalInterface
public interface InvocationIdentityResolver {

	/**
	 * Resolves the invocation identifier for the given test identifier.
	 *
	 * @param testIdentifier
	 *            JUnit Platform identifier of the executing test
	 * @param testPlan
	 *            active JUnit Platform test plan, or {@code null} if
	 *            unavailable
	 * @return non-null, non-blank invocation identifier
	 */
	String resolveInvocationId(TestIdentifier testIdentifier,
			TestPlan testPlan);

	/**
	 * Returns the default resolver that uses
	 * {@link TestIdentifier#getUniqueId()} as the invocation identifier.
	 *
	 * <p>
	 * Distinct {@code @Test}, {@code @ParameterizedTest}, and dynamic test
	 * cases receive distinct invocation identities, while re-executions of the
	 * same test identifier (such as runner-level retries) share one invocation
	 * identity.
	 * </p>
	 *
	 * @return unique-ID-based resolver
	 */
	static InvocationIdentityResolver byUniqueId() {
		return (testIdentifier, testPlan) -> {
			Objects.requireNonNull(testIdentifier,
					"testIdentifier must not be null");
			return testIdentifier.getUniqueId();
		};
	}

	/**
	 * Returns a resolver that groups child test executions under their parent
	 * container's unique ID whenever the parent matches the given predicate
	 * (for example, a {@code @TestTemplate} retry container whose child
	 * invocations represent attempts of one test invocation).
	 *
	 * @param retryContainerPredicate
	 *            predicate identifying parent containers whose child tests
	 *            represent retry attempts of a single invocation
	 * @return parent-grouping resolver
	 */
	static InvocationIdentityResolver groupingChildrenOf(
			final Predicate<TestIdentifier> retryContainerPredicate) {
		Objects.requireNonNull(retryContainerPredicate,
				"retryContainerPredicate must not be null");
		return (testIdentifier, testPlan) -> {
			Objects.requireNonNull(testIdentifier,
					"testIdentifier must not be null");
			if (testPlan != null) {
				final Optional<TestIdentifier> parent = testPlan
						.getParent(testIdentifier);
				if (parent.isPresent()
						&& retryContainerPredicate.test(parent.get())) {
					return parent.get().getUniqueId();
				}
			}
			return testIdentifier.getUniqueId();
		};
	}

	/**
	 * Returns a resolver that groups child test executions under their parent
	 * container when the parent carries the given JUnit tag name.
	 *
	 * @param tagName
	 *            JUnit tag name marking retry template containers
	 * @return tag-based parent-grouping resolver
	 */
	static InvocationIdentityResolver groupingByParentTag(
			final String tagName) {
		Objects.requireNonNull(tagName, "tagName must not be null");
		if (tagName.isBlank()) {
			throw new IllegalArgumentException("tagName must not be blank");
		}
		return groupingChildrenOf(parent -> parent.getTags().stream()
				.anyMatch(tag -> tagName.equals(tag.getName())));
	}

}
