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
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Recorded identity, pinned version, observed version, and configuration of an
 * external selector adapter invocation (ADR-0005).
 *
 * @param selectorName
 *            logical name of the external selector
 * @param pinnedVersion
 *            expected pinned version configured for the comparison
 * @param observedVersion
 *            actual version reported by the external selector, or {@code null}
 *            when unavailable
 * @param configuration
 *            immutable sorted map of recorded selector configuration entries
 * @param adapterId
 *            identifier of the adapter bridging JaCoCo TIA to the external
 *            selector
 */
public record SelectorProvenance(String selectorName, String pinnedVersion,
		String observedVersion, Map<String, String> configuration,
		String adapterId) {

	/**
	 * Validates provenance fields and copies configuration deterministically.
	 */
	public SelectorProvenance {
		Objects.requireNonNull(selectorName, "selectorName must not be null");
		Objects.requireNonNull(pinnedVersion, "pinnedVersion must not be null");
		Objects.requireNonNull(configuration, "configuration must not be null");
		Objects.requireNonNull(adapterId, "adapterId must not be null");
		if (selectorName.isBlank()) {
			throw new IllegalArgumentException(
					"selectorName must not be blank");
		}
		if (pinnedVersion.isBlank()) {
			throw new IllegalArgumentException(
					"pinnedVersion must not be blank");
		}
		if (observedVersion != null && observedVersion.isBlank()) {
			throw new IllegalArgumentException(
					"observedVersion must be null or non-blank");
		}
		if (adapterId.isBlank()) {
			throw new IllegalArgumentException("adapterId must not be blank");
		}
		final Map<String, String> sorted = new TreeMap<>();
		for (final Map.Entry<String, String> entry : configuration.entrySet()) {
			Objects.requireNonNull(entry.getKey(),
					"configuration key must not be null");
			Objects.requireNonNull(entry.getValue(),
					"configuration value must not be null");
			if (entry.getKey().isBlank()) {
				throw new IllegalArgumentException(
						"configuration key must not be blank");
			}
			sorted.put(entry.getKey(), entry.getValue());
		}
		configuration = Collections.unmodifiableMap(sorted);
	}

	/**
	 * Returns whether the observed selector version matches the pinned version.
	 *
	 * @return {@code true} when {@code observedVersion} is non-null and equals
	 *         {@code pinnedVersion}
	 */
	public boolean matchesPinnedVersion() {
		return pinnedVersion.equals(observedVersion);
	}

}
