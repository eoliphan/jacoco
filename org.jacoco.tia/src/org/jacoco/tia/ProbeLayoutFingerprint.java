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

/**
 * Versioned probe layout fingerprint derived from the instrumentation policy
 * and the ordered meaning of each probe ID.
 *
 * @param version
 *            schema version of the fingerprint derivation
 * @param value
 *            lowercase hexadecimal digest of the canonical layout description
 */
public record ProbeLayoutFingerprint(int version, String value) {

	/**
	 * Current fingerprint schema version.
	 */
	public static final int CURRENT_VERSION = 1;

	/**
	 * Validates that the version is positive and the digest value is non-blank.
	 */
	public ProbeLayoutFingerprint {
		if (version <= 0) {
			throw new IllegalArgumentException(
					"version must be positive: " + version);
		}
		Objects.requireNonNull(value, "value must not be null");
		if (value.isBlank()) {
			throw new IllegalArgumentException("value must not be blank");
		}
	}

	/**
	 * Computes the versioned probe layout fingerprint for the given original
	 * class bytes under the supplied entry probe policy.
	 *
	 * @param originalClassBytes
	 *            original uninstrumented class file bytes
	 * @param entryProbePolicy
	 *            policy controlling method-entry probe placement
	 * @return computed versioned probe layout fingerprint
	 * @throws IllegalArgumentException
	 *             if the class bytes cannot be parsed or are already
	 *             instrumented
	 */
	public static ProbeLayoutFingerprint compute(
			final byte[] originalClassBytes,
			final EntryProbePolicy entryProbePolicy) {
		Objects.requireNonNull(originalClassBytes,
				"originalClassBytes must not be null");
		Objects.requireNonNull(entryProbePolicy,
				"entryProbePolicy must not be null");
		return ClassProbeMapBuilder.computeFingerprint(originalClassBytes,
				entryProbePolicy);
	}

	/**
	 * Independently analyzes both original class definitions under their
	 * respective entry probe policies and verifies whether their standard probe
	 * prefixes {@code [0 .. N_std - 1]} have identical class ID, class name,
	 * classfile version, standard probe count and ordered standard probe
	 * meanings (ADR-0010, ADR-0014).
	 *
	 * @param originalClassBytesA
	 *            first original uninstrumented class file bytes
	 * @param entryProbePolicyA
	 *            entry probe policy for the first layout
	 * @param originalClassBytesB
	 *            second original uninstrumented class file bytes
	 * @param entryProbePolicyB
	 *            entry probe policy for the second layout
	 * @return {@code true} if both layouts share a verified identical standard
	 *         probe prefix
	 * @throws IllegalArgumentException
	 *             if either class byte array cannot be parsed or is already
	 *             instrumented
	 */
	public static boolean hasCompatibleStandardPrefix(
			final byte[] originalClassBytesA,
			final EntryProbePolicy entryProbePolicyA,
			final byte[] originalClassBytesB,
			final EntryProbePolicy entryProbePolicyB) {
		Objects.requireNonNull(originalClassBytesA,
				"originalClassBytesA must not be null");
		Objects.requireNonNull(entryProbePolicyA,
				"entryProbePolicyA must not be null");
		Objects.requireNonNull(originalClassBytesB,
				"originalClassBytesB must not be null");
		Objects.requireNonNull(entryProbePolicyB,
				"entryProbePolicyB must not be null");
		return ClassProbeMapBuilder.hasCompatibleStandardPrefix(
				originalClassBytesA, entryProbePolicyA, originalClassBytesB,
				entryProbePolicyB);
	}

}
