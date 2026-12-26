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

import org.jacoco.core.data.ExecutionData;

/**
 * Class-level TIA execution evidence combining recorded probe hits with the
 * instrumentation policy and versioned probe layout fingerprint.
 *
 * @param probeHits
 *            recorded probe hits snapshot for the class
 * @param entryProbePolicy
 *            method-entry probe policy used when recording the hits
 * @param layoutFingerprint
 *            versioned probe layout fingerprint, or {@code null} when layout
 *            provenance is missing
 */
public record ProbeEvidence(ProbeHits probeHits,
		EntryProbePolicy entryProbePolicy,
		ProbeLayoutFingerprint layoutFingerprint) {

	/**
	 * Validates non-null probe hits and entry probe policy.
	 */
	public ProbeEvidence {
		Objects.requireNonNull(probeHits, "probeHits must not be null");
		Objects.requireNonNull(entryProbePolicy,
				"entryProbePolicy must not be null");
	}

	/**
	 * Builds TIA probe evidence from JaCoCo {@link ExecutionData}, the active
	 * entry probe policy and the versioned probe layout fingerprint.
	 *
	 * @param executionData
	 *            execution data for a single class
	 * @param entryProbePolicy
	 *            method-entry probe policy used when recording the hits
	 * @param layoutFingerprint
	 *            versioned probe layout fingerprint, or {@code null} when
	 *            unavailable
	 * @return immutable probe evidence
	 */
	public static ProbeEvidence from(final ExecutionData executionData,
			final EntryProbePolicy entryProbePolicy,
			final ProbeLayoutFingerprint layoutFingerprint) {
		return new ProbeEvidence(ProbeHits.from(executionData),
				entryProbePolicy, layoutFingerprint);
	}

}
