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

import java.util.Objects;

/**
 * Availability check result for an {@link ExternalSelectorAdapter}.
 *
 * @param available
 *            {@code true} when the external selector is reachable and matches
 *            its pinned version
 * @param provenance
 *            recorded selector identity, version, and configuration
 * @param unavailabilityReason
 *            diagnostic reason when unavailable, or {@code null} when available
 */
public record SelectorAvailability(boolean available,
		SelectorProvenance provenance, String unavailabilityReason) {

	/**
	 * Enforces availability and pinned-version invariants.
	 */
	public SelectorAvailability {
		Objects.requireNonNull(provenance, "provenance must not be null");
		if (available) {
			if (unavailabilityReason != null) {
				throw new IllegalArgumentException(
						"unavailabilityReason must be null when available");
			}
			if (!provenance.matchesPinnedVersion()) {
				throw new IllegalArgumentException(
						"Available selector must match pinned version: pinned="
								+ provenance.pinnedVersion() + ", observed="
								+ provenance.observedVersion());
			}
		} else if (unavailabilityReason == null
				|| unavailabilityReason.isBlank()) {
			throw new IllegalArgumentException(
					"unavailabilityReason must not be blank when unavailable");
		}
	}

	/**
	 * Creates an available result.
	 *
	 * @param provenance
	 *            provenance whose observed version matches its pinned version
	 * @return available result
	 */
	public static SelectorAvailability available(
			final SelectorProvenance provenance) {
		return new SelectorAvailability(true, provenance, null);
	}

	/**
	 * Creates an unavailable result with an explicit diagnostic reason.
	 *
	 * @param provenance
	 *            recorded provenance for the selector attempt
	 * @param reason
	 *            non-blank reason explaining unavailability
	 * @return unavailable result
	 */
	public static SelectorAvailability unavailable(
			final SelectorProvenance provenance, final String reason) {
		return new SelectorAvailability(false, provenance, reason);
	}

}
