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
 * Immutable attribution pairing an {@link AttributionKind} with its bound
 * {@link ScopeTarget} (ADR-0006, ADR-0008).
 *
 * @param kind
 *            attribution kind ({@link AttributionKind#DIRECT},
 *            {@link AttributionKind#SHARED}, or
 *            {@link AttributionKind#UNRESOLVED})
 * @param scope
 *            scope target identifying which invocations the evidence applies to
 */
public record EvidenceAttribution(AttributionKind kind, ScopeTarget scope) {

	/**
	 * Validates kind and scope consistency.
	 */
	public EvidenceAttribution {
		Objects.requireNonNull(kind, "kind must not be null");
		Objects.requireNonNull(scope, "scope must not be null");
		if (kind == AttributionKind.DIRECT
				&& scope.scope() != TiaUncertaintyScope.INVOCATION) {
			throw new IllegalArgumentException(
					"DIRECT attribution requires INVOCATION scope: " + scope);
		}
		if (kind == AttributionKind.SHARED
				&& scope.scope() == TiaUncertaintyScope.INVOCATION) {
			throw new IllegalArgumentException(
					"SHARED attribution requires CONTAINER, JVM, or TEST_RUN scope: "
							+ scope);
		}
	}

	/**
	 * Creates direct attribution for a single test invocation.
	 *
	 * @param invocationId
	 *            invocation identifier
	 * @return direct attribution
	 */
	public static EvidenceAttribution direct(final String invocationId) {
		return new EvidenceAttribution(AttributionKind.DIRECT,
				ScopeTarget.invocation(invocationId));
	}

	/**
	 * Creates shared attribution for a test container's shared setup.
	 *
	 * @param containerId
	 *            container identifier
	 * @return shared container attribution
	 */
	public static EvidenceAttribution sharedContainer(
			final String containerId) {
		return new EvidenceAttribution(AttributionKind.SHARED,
				ScopeTarget.container(containerId));
	}

	/**
	 * Creates shared attribution for JVM-wide shared initialization.
	 *
	 * @param jvmId
	 *            JVM identifier
	 * @return shared JVM attribution
	 */
	public static EvidenceAttribution sharedJvm(final String jvmId) {
		return new EvidenceAttribution(AttributionKind.SHARED,
				ScopeTarget.jvm(jvmId));
	}

	/**
	 * Creates shared attribution for test-run-wide shared setup.
	 *
	 * @return shared test-run attribution
	 */
	public static EvidenceAttribution sharedTestRun() {
		return new EvidenceAttribution(AttributionKind.SHARED,
				ScopeTarget.testRun());
	}

	/**
	 * Creates shared attribution for the given shared scope target.
	 *
	 * @param scope
	 *            container, JVM, or test-run scope target
	 * @return shared attribution
	 */
	public static EvidenceAttribution shared(final ScopeTarget scope) {
		return new EvidenceAttribution(AttributionKind.SHARED, scope);
	}

	/**
	 * Creates unresolved attribution covering the given uncertainty scope.
	 *
	 * @param scope
	 *            narrowest justified uncertainty scope target
	 * @return unresolved attribution
	 */
	public static EvidenceAttribution unresolved(final ScopeTarget scope) {
		return new EvidenceAttribution(AttributionKind.UNRESOLVED, scope);
	}

	/**
	 * Returns whether this attribution is {@link AttributionKind#DIRECT}.
	 *
	 * @return {@code true} when direct
	 */
	public boolean isDirect() {
		return kind == AttributionKind.DIRECT;
	}

	/**
	 * Returns whether this attribution is {@link AttributionKind#SHARED}.
	 *
	 * @return {@code true} when shared
	 */
	public boolean isShared() {
		return kind == AttributionKind.SHARED;
	}

	/**
	 * Returns whether this attribution is {@link AttributionKind#UNRESOLVED}.
	 *
	 * @return {@code true} when unresolved
	 */
	public boolean isUnresolved() {
		return kind == AttributionKind.UNRESOLVED;
	}

	/**
	 * Returns whether this attribution applies to the given expected execution.
	 *
	 * @param expected
	 *            expected execution to check
	 * @return {@code true} if covered by this attribution's scope
	 */
	public boolean appliesTo(final ExpectedExecution expected) {
		return scope.covers(expected);
	}

}
