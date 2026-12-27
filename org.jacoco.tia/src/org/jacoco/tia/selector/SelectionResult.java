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
 * Result returned by {@link ExternalSelectorAdapter#selectTests} for a single
 * fixture mutant.
 *
 * @param available
 *            {@code true} when the external selector returned a valid selection
 *            matching its pinned version
 * @param provenance
 *            recorded selector identity, version, and configuration
 * @param selectedInvocations
 *            immutable ordered set of invocation identifiers selected by the
 *            external selector (empty when unavailable)
 * @param unavailabilityReason
 *            non-blank reason when unavailable, or {@code null} when available
 */
public record SelectionResult(boolean available, SelectorProvenance provenance,
		Set<String> selectedInvocations, String unavailabilityReason) {

	/**
	 * Enforces availability and pinned-version invariants and copies the
	 * selected invocation set defensively.
	 */
	public SelectionResult {
		Objects.requireNonNull(provenance, "provenance must not be null");
		Objects.requireNonNull(selectedInvocations,
				"selectedInvocations must not be null");
		final Set<String> copy = new LinkedHashSet<>();
		for (final String invocationId : selectedInvocations) {
			Objects.requireNonNull(invocationId,
					"selectedInvocations must not contain null");
			if (invocationId.isBlank()) {
				throw new IllegalArgumentException(
						"selectedInvocations must not contain blank entries");
			}
			copy.add(invocationId);
		}
		selectedInvocations = Collections.unmodifiableSet(copy);
		if (available) {
			if (unavailabilityReason != null) {
				throw new IllegalArgumentException(
						"unavailabilityReason must be null when available");
			}
			if (!provenance.matchesPinnedVersion()) {
				throw new IllegalArgumentException(
						"Selection result must match pinned version: pinned="
								+ provenance.pinnedVersion() + ", observed="
								+ provenance.observedVersion());
			}
		} else {
			if (!selectedInvocations.isEmpty()) {
				throw new IllegalArgumentException(
						"selectedInvocations must be empty when unavailable");
			}
			if (unavailabilityReason == null
					|| unavailabilityReason.isBlank()) {
				throw new IllegalArgumentException(
						"unavailabilityReason must not be blank when unavailable");
			}
		}
	}

	/**
	 * Creates an available selection result.
	 *
	 * @param provenance
	 *            provenance whose observed version matches its pinned version
	 * @param selectedInvocations
	 *            selected invocation identifiers
	 * @return available selection result
	 */
	public static SelectionResult selected(final SelectorProvenance provenance,
			final Set<String> selectedInvocations) {
		return new SelectionResult(true, provenance, selectedInvocations, null);
	}

	/**
	 * Creates an unavailable selection result.
	 *
	 * @param provenance
	 *            recorded provenance for the selector attempt
	 * @param reason
	 *            non-blank reason explaining unavailability
	 * @return unavailable selection result
	 */
	public static SelectionResult unavailable(
			final SelectorProvenance provenance, final String reason) {
		return new SelectionResult(false, provenance, Set.of(), reason);
	}

}
