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
 * Framework-independent execution outcome of a single test attempt.
 */
public enum TestAttemptOutcome {

	/**
	 * The test attempt completed without failure or abortion.
	 */
	SUCCESSFUL,

	/**
	 * The test attempt failed with an assertion failure or exception.
	 */
	FAILED,

	/**
	 * The test attempt was aborted (for example via a failed assumption).
	 */
	ABORTED

}
