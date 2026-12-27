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
 * Machine-readable cause of an evidence completeness gap recorded during
 * reconciliation (ADR-0008, ADR-0009, ADR-0011, ADR-0013).
 */
public enum CompletenessGapReason {

	/**
	 * A JVM crashed or failed abnormally with known loss.
	 */
	MISSING_JVM_KNOWN_CRASH,

	/**
	 * A JVM never reported or disappeared with uncertain status.
	 */
	MISSING_JVM_UNCERTAIN,

	/**
	 * An expected execution reported no test attempt.
	 */
	UNREPORTED_EXECUTION,

	/**
	 * Runtime snapshot collection failed before capture.
	 */
	COLLECTION_FAILURE,

	/**
	 * Snapshot delivery failed with known evidence loss.
	 */
	DELIVERY_KNOWN_LOSS,

	/**
	 * Snapshot delivery failed with an uncertain delivery outcome.
	 */
	DELIVERY_UNCERTAIN,

	/**
	 * Collection occurred at a non-quiescent boundary or across an unclean
	 * recording interval.
	 */
	NON_QUIESCENT_COLLECTION,

	/**
	 * One or more hit-bearing classes could not be safely mapped to methods and
	 * source lines.
	 */
	UNRESOLVED_CLASS_EVIDENCE

}
