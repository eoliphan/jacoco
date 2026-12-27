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

/**
 * Expected test invocation tracked by the test harness for reconciliation
 * against reported runtime observations (ADR-0009).
 *
 * @param invocationId
 *            unique invocation identifier within the test run
 * @param displayName
 *            human-readable display name for this invocation
 * @param containerId
 *            optional enclosing test container identifier, or {@code null} if
 *            none or unknown
 * @param jvmId
 *            optional assigned JVM identifier, or {@code null} if JVM
 *            assignment is unknown
 */
public record ExpectedExecution(String invocationId, String displayName,
		String containerId, String jvmId) {

	/**
	 * Validates non-null, non-blank identifiers.
	 */
	public ExpectedExecution {
		Objects.requireNonNull(invocationId, "invocationId must not be null");
		if (invocationId.isBlank()) {
			throw new IllegalArgumentException(
					"invocationId must not be blank");
		}
		Objects.requireNonNull(displayName, "displayName must not be null");
		if (containerId != null && containerId.isBlank()) {
			throw new IllegalArgumentException(
					"containerId must not be blank when present");
		}
		if (jvmId != null && jvmId.isBlank()) {
			throw new IllegalArgumentException(
					"jvmId must not be blank when present");
		}
	}

	/**
	 * Creates an expected execution using {@code invocationId} as its display
	 * name.
	 *
	 * @param invocationId
	 *            unique invocation identifier within the test run
	 * @param containerId
	 *            optional container identifier, or {@code null}
	 * @param jvmId
	 *            optional JVM identifier, or {@code null}
	 */
	public ExpectedExecution(final String invocationId,
			final String containerId, final String jvmId) {
		this(invocationId, invocationId, containerId, jvmId);
	}

}
