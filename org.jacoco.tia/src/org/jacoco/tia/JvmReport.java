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
 * Terminal lifecycle report for a JVM participating in a test run (ADR-0008,
 * ADR-0009).
 *
 * @param jvmId
 *            JVM identifier, or {@code null} only when reporting an
 *            unidentified missing JVM whose affected scope is
 *            {@link TiaUncertaintyScope#TEST_RUN}
 * @param status
 *            terminal lifecycle status of the JVM
 * @param affectedScope
 *            affected scope when the JVM is missing
 *            ({@link TiaUncertaintyScope#JVM} when JVM assignment is known, or
 *            {@link TiaUncertaintyScope#TEST_RUN} otherwise), or {@code null}
 *            when {@code status} is {@link JvmLifecycleStatus#EXITED_CLEAN}
 * @param detail
 *            diagnostic explanation of the lifecycle outcome
 */
public record JvmReport(String jvmId, JvmLifecycleStatus status,
		ScopeTarget affectedScope, String detail) {

	/**
	 * Validates consistency between JVM identifier, status, and affected scope.
	 */
	public JvmReport {
		Objects.requireNonNull(status, "status must not be null");
		Objects.requireNonNull(detail, "detail must not be null");
		if (jvmId != null && jvmId.isBlank()) {
			throw new IllegalArgumentException(
					"jvmId must not be blank when present");
		}
		if (status == JvmLifecycleStatus.EXITED_CLEAN) {
			Objects.requireNonNull(jvmId,
					"jvmId must not be null for EXITED_CLEAN");
			if (affectedScope != null) {
				throw new IllegalArgumentException(
						"affectedScope must be null for EXITED_CLEAN: "
								+ affectedScope);
			}
		} else {
			Objects.requireNonNull(affectedScope,
					"affectedScope must not be null for " + status);
			if (affectedScope.scope() != TiaUncertaintyScope.JVM
					&& affectedScope.scope() != TiaUncertaintyScope.TEST_RUN) {
				throw new IllegalArgumentException(
						"Missing JVM affectedScope must be JVM or TEST_RUN: "
								+ affectedScope);
			}
			if (affectedScope.scope() == TiaUncertaintyScope.JVM) {
				if (jvmId == null || !jvmId.equals(affectedScope.targetId())) {
					throw new IllegalArgumentException(
							"JVM-scoped JvmReport jvmId (" + jvmId
									+ ") must match affectedScope targetId ("
									+ affectedScope.targetId() + ")");
				}
			}
		}
	}

	/**
	 * Creates a clean-exit report for a JVM.
	 *
	 * @param jvmId
	 *            non-blank JVM identifier
	 * @return clean exit report
	 */
	public static JvmReport exitedClean(final String jvmId) {
		return new JvmReport(jvmId, JvmLifecycleStatus.EXITED_CLEAN, null, "");
	}

	/**
	 * Creates a known-crash report scoped narrowly to the given JVM.
	 *
	 * @param jvmId
	 *            non-blank JVM identifier
	 * @param detail
	 *            diagnostic crash detail
	 * @return known-crash JVM report
	 */
	public static JvmReport knownCrash(final String jvmId,
			final String detail) {
		return new JvmReport(jvmId, JvmLifecycleStatus.MISSING_KNOWN_CRASH,
				ScopeTarget.jvm(jvmId), detail);
	}

	/**
	 * Creates a known-crash report whose affected scope widens to the entire
	 * test run because JVM test assignment is unknown.
	 *
	 * @param jvmId
	 *            optional JVM identifier, or {@code null}
	 * @param detail
	 *            diagnostic crash detail
	 * @return run-scoped known-crash report
	 */
	public static JvmReport knownCrashUnknownScope(final String jvmId,
			final String detail) {
		return new JvmReport(jvmId, JvmLifecycleStatus.MISSING_KNOWN_CRASH,
				ScopeTarget.testRun(), detail);
	}

	/**
	 * Creates an uncertain missing-JVM report scoped narrowly to the given JVM.
	 *
	 * @param jvmId
	 *            non-blank JVM identifier
	 * @param detail
	 *            diagnostic detail
	 * @return uncertain missing-JVM report
	 */
	public static JvmReport missingUncertain(final String jvmId,
			final String detail) {
		return new JvmReport(jvmId, JvmLifecycleStatus.MISSING_UNCERTAIN,
				ScopeTarget.jvm(jvmId), detail);
	}

	/**
	 * Creates an uncertain missing-JVM report whose affected scope widens to
	 * the entire test run because JVM test assignment is unknown.
	 *
	 * @param jvmId
	 *            optional JVM identifier, or {@code null}
	 * @param detail
	 *            diagnostic detail
	 * @return run-scoped uncertain missing-JVM report
	 */
	public static JvmReport missingUncertainUnknownScope(final String jvmId,
			final String detail) {
		return new JvmReport(jvmId, JvmLifecycleStatus.MISSING_UNCERTAIN,
				ScopeTarget.testRun(), detail);
	}

}
