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

/**
 * Terminal lifecycle state reported for a JVM participating in a test run
 * (ADR-0008, ADR-0009).
 */
public enum JvmLifecycleStatus {

	/**
	 * The JVM finished its assigned work and exited cleanly.
	 */
	EXITED_CLEAN,

	/**
	 * The JVM crashed or exited abnormally with known evidence loss, causing
	 * {@code INCOMPLETE} evidence for its affected scope.
	 */
	MISSING_KNOWN_CRASH,

	/**
	 * The JVM never reported or disappeared with an uncertain outcome, causing
	 * {@code UNKNOWN} completeness for its affected scope.
	 */
	MISSING_UNCERTAIN

}
