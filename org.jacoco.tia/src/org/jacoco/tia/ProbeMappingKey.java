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
 * Full identity key for a cached probe mapping entry.
 *
 * @param formatVersion
 *            cache format version
 * @param jacocoVersion
 *            JaCoCo version string
 * @param jacocoCommit
 *            JaCoCo commit identifier
 * @param asmVersion
 *            ASM version string
 * @param filterPolicy
 *            coverage filter policy
 * @param entryProbePolicy
 *            method-entry probe policy
 * @param classId
 *            JaCoCo class identifier derived from original class bytes
 * @param className
 *            VM class name
 * @param probeCount
 *            total number of probes in the layout
 * @param layoutFingerprint
 *            versioned probe layout fingerprint
 */
public record ProbeMappingKey(int formatVersion, String jacocoVersion,
		String jacocoCommit, String asmVersion, FilterPolicy filterPolicy,
		EntryProbePolicy entryProbePolicy, long classId, String className,
		int probeCount, ProbeLayoutFingerprint layoutFingerprint) {

	/**
	 * Validates all identity key fields.
	 */
	public ProbeMappingKey {
		if (formatVersion <= 0) {
			throw new IllegalArgumentException(
					"formatVersion must be positive: " + formatVersion);
		}
		Objects.requireNonNull(jacocoVersion, "jacocoVersion must not be null");
		Objects.requireNonNull(jacocoCommit, "jacocoCommit must not be null");
		Objects.requireNonNull(asmVersion, "asmVersion must not be null");
		Objects.requireNonNull(filterPolicy, "filterPolicy must not be null");
		Objects.requireNonNull(entryProbePolicy,
				"entryProbePolicy must not be null");
		Objects.requireNonNull(className, "className must not be null");
		if (probeCount < 0) {
			throw new IllegalArgumentException(
					"probeCount must not be negative: " + probeCount);
		}
		Objects.requireNonNull(layoutFingerprint,
				"layoutFingerprint must not be null");
	}

	static ProbeMappingKey of(final CacheRuntimeInfo runtimeInfo,
			final FilterPolicy filterPolicy,
			final EntryProbePolicy entryProbePolicy, final long classId,
			final String className, final int probeCount,
			final ProbeLayoutFingerprint layoutFingerprint) {
		return new ProbeMappingKey(runtimeInfo.formatVersion(),
				runtimeInfo.jacocoVersion(), runtimeInfo.jacocoCommit(),
				runtimeInfo.asmVersion(), filterPolicy, entryProbePolicy,
				classId, className, probeCount, layoutFingerprint);
	}

}
