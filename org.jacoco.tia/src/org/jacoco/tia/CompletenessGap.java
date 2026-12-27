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

import org.jacoco.agent.rt.TiaEvidenceCompleteness;

/**
 * Immutable record of a known evidence gap ({@code INCOMPLETE}) or uncertain
 * completeness ({@code UNKNOWN}) bound to the narrowest justified
 * {@link ScopeTarget} (ADR-0008, ADR-0009).
 *
 * @param scope
 *            narrowest justified scope affected by the gap
 * @param completeness
 *            non-complete classification
 *            ({@link TiaEvidenceCompleteness#INCOMPLETE} or
 *            {@link TiaEvidenceCompleteness#UNKNOWN})
 * @param reason
 *            machine-readable cause of the gap
 * @param detail
 *            diagnostic explanation
 */
public record CompletenessGap(ScopeTarget scope,
		TiaEvidenceCompleteness completeness, CompletenessGapReason reason,
		String detail) {

	/**
	 * Validates fields and forbids {@link TiaEvidenceCompleteness#COMPLETE}.
	 */
	public CompletenessGap {
		Objects.requireNonNull(scope, "scope must not be null");
		Objects.requireNonNull(completeness, "completeness must not be null");
		Objects.requireNonNull(reason, "reason must not be null");
		Objects.requireNonNull(detail, "detail must not be null");
		if (completeness == TiaEvidenceCompleteness.COMPLETE) {
			throw new IllegalArgumentException(
					"CompletenessGap completeness must be INCOMPLETE or UNKNOWN");
		}
	}

}
