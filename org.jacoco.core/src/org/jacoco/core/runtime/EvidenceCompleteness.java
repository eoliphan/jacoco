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
package org.jacoco.core.runtime;

/**
 * Classification of whether execution data collection and delivery succeeded
 * throughout the declared collection scope.
 */
public enum EvidenceCompleteness {

	/**
	 * Collection and delivery succeeded across a caller-established quiescent
	 * boundary for the declared scope. Zero hits means no probes were hit
	 * within that scope.
	 */
	COMPLETE,

	/**
	 * A known evidence gap occurred within the collection scope, such as a
	 * delivery failure with known loss after live probe arrays were cleared.
	 */
	INCOMPLETE,

	/**
	 * Available information establishes neither complete collection nor a
	 * specific known loss, such as a non-quiescent collection where probe
	 * writers may have raced or a delivery failure with an uncertain outcome.
	 */
	UNKNOWN

}
