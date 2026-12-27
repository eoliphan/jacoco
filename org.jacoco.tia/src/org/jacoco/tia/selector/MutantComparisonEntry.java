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
package org.jacoco.tia.selector;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Per-mutant comparison record pairing the independent full-suite execution
 * result with the external selector output and any missed killing tests.
 *
 * @param executionResult
 *            independent full-suite mutant execution result
 * @param selectionAttempted
 *            {@code true} when selection ran for this mutant
 * @param selectedInvocations
 *            immutable ordered set of invocations chosen by the selector (empty
 *            when selection did not run)
 * @param missedInvocations
 *            immutable ordered set of killing invocations absent from
 *            {@code selectedInvocations}
 */
public record MutantComparisonEntry(MutantExecutionResult executionResult,
		boolean selectionAttempted, Set<String> selectedInvocations,
		Set<String> missedInvocations) {

	/**
	 * Validates fields and copies invocation sets defensively.
	 */
	public MutantComparisonEntry {
		Objects.requireNonNull(executionResult,
				"executionResult must not be null");
		Objects.requireNonNull(selectedInvocations,
				"selectedInvocations must not be null");
		Objects.requireNonNull(missedInvocations,
				"missedInvocations must not be null");
		selectedInvocations = Collections
				.unmodifiableSet(new LinkedHashSet<>(selectedInvocations));
		missedInvocations = Collections
				.unmodifiableSet(new LinkedHashSet<>(missedInvocations));
	}

	/**
	 * Returns whether any killing test was missed for this mutant.
	 *
	 * @return {@code true} if {@code missedInvocations} is non-empty
	 */
	public boolean hasMisses() {
		return !missedInvocations.isEmpty();
	}

}
