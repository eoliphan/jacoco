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

import org.jacoco.agent.rt.TiaUncertaintyScope;

/**
 * Concrete scope binding a {@link TiaUncertaintyScope} level to its target
 * identifier (invocation, container, or JVM), or representing the whole test
 * run when {@code scope} is {@link TiaUncertaintyScope#TEST_RUN} (ADR-0008).
 *
 * @param scope
 *            scope granularity level
 * @param targetId
 *            identifier of the invocation, container, or JVM when {@code scope}
 *            is narrower than {@link TiaUncertaintyScope#TEST_RUN}, or
 *            {@code null} for {@link TiaUncertaintyScope#TEST_RUN}
 */
public record ScopeTarget(TiaUncertaintyScope scope, String targetId) {

	private static final ScopeTarget TEST_RUN_INSTANCE = new ScopeTarget(
			TiaUncertaintyScope.TEST_RUN, null);

	/**
	 * Validates scope and target identifier consistency.
	 */
	public ScopeTarget {
		Objects.requireNonNull(scope, "scope must not be null");
		if (scope == TiaUncertaintyScope.TEST_RUN) {
			if (targetId != null) {
				throw new IllegalArgumentException(
						"targetId must be null for TEST_RUN scope: "
								+ targetId);
			}
		} else {
			Objects.requireNonNull(targetId,
					"targetId must not be null for " + scope + " scope");
			if (targetId.isBlank()) {
				throw new IllegalArgumentException(
						"targetId must not be blank for " + scope + " scope");
			}
		}
	}

	/**
	 * Creates a scope target bound to a single test invocation.
	 *
	 * @param invocationId
	 *            non-blank invocation identifier
	 * @return invocation-scoped target
	 */
	public static ScopeTarget invocation(final String invocationId) {
		return new ScopeTarget(TiaUncertaintyScope.INVOCATION, invocationId);
	}

	/**
	 * Creates a scope target bound to a test container.
	 *
	 * @param containerId
	 *            non-blank container identifier
	 * @return container-scoped target
	 */
	public static ScopeTarget container(final String containerId) {
		return new ScopeTarget(TiaUncertaintyScope.CONTAINER, containerId);
	}

	/**
	 * Creates a scope target bound to a single JVM instance.
	 *
	 * @param jvmId
	 *            non-blank JVM identifier
	 * @return JVM-scoped target
	 */
	public static ScopeTarget jvm(final String jvmId) {
		return new ScopeTarget(TiaUncertaintyScope.JVM, jvmId);
	}

	/**
	 * Returns the scope target covering the entire test run.
	 *
	 * @return test-run-scoped target
	 */
	public static ScopeTarget testRun() {
		return TEST_RUN_INSTANCE;
	}

	/**
	 * Returns whether this scope covers the given expected execution.
	 *
	 * @param expected
	 *            expected execution to test
	 * @return {@code true} if {@code expected} falls within this scope
	 */
	public boolean covers(final ExpectedExecution expected) {
		Objects.requireNonNull(expected, "expected must not be null");
		return covers(expected.invocationId(), expected.containerId(),
				expected.jvmId());
	}

	/**
	 * Returns whether this scope covers an execution with the given invocation,
	 * container, and effective JVM identifiers.
	 *
	 * @param invocationId
	 *            invocation identifier
	 * @param containerId
	 *            container identifier, or {@code null}
	 * @param jvmId
	 *            effective JVM identifier, or {@code null}
	 * @return {@code true} if covered by this scope
	 */
	boolean covers(final String invocationId, final String containerId,
			final String jvmId) {
		return switch (scope) {
		case INVOCATION -> targetId.equals(invocationId);
		case CONTAINER -> targetId.equals(containerId);
		case JVM -> targetId.equals(jvmId);
		case TEST_RUN -> true;
		};
	}

	/**
	 * Returns the narrowest scope target that covers both {@code first} and
	 * {@code second}. Two distinct targets at the same granularity level widen
	 * to {@link #testRun()}.
	 *
	 * @param first
	 *            first scope target, or {@code null}
	 * @param second
	 *            second scope target, or {@code null}
	 * @return combined scope target, or {@code null} when both arguments are
	 *         {@code null}
	 */
	public static ScopeTarget widest(final ScopeTarget first,
			final ScopeTarget second) {
		if (first == null) {
			return second;
		}
		if (second == null || first.equals(second)) {
			return first;
		}
		final int cmp = Integer.compare(first.scope.ordinal(),
				second.scope.ordinal());
		if (cmp > 0) {
			return first;
		}
		if (cmp < 0) {
			return second;
		}
		return TEST_RUN_INSTANCE;
	}

}
