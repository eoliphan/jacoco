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
 * Immutable snapshot of {@link ProbeMappingCache} lookup statistics.
 *
 * @param hits
 *            number of verified full-layout cache reuses (in-memory and disk)
 * @param misses
 *            number of lookups that did not find a valid cached mapping
 * @param builds
 *            number of layout mappings constructed for distinct cache keys
 * @param stockFallbacks
 *            number of lookups resolved via stock JaCoCo analysis instead of
 *            the static probe mapping
 * @param standardPrefixReuses
 *            number of layout builds that verified and reused a compatible
 *            standard probe prefix mapping instead of re-running control-flow
 *            and filter analysis
 * @param diskHits
 *            number of verified full-layout mappings loaded from the disk cache
 * @param diskWrites
 *            number of verified full-layout mappings persisted to the disk
 *            cache
 * @param diskInvalidations
 *            number of stale, truncated, corrupt, checksum-mismatched or
 *            wrong-version disk cache entries detected and invalidated
 */
public record CacheStats(long hits, long misses, long builds,
		long stockFallbacks, long standardPrefixReuses, long diskHits,
		long diskWrites, long diskInvalidations) {

	/**
	 * Creates a statistics snapshot with zero standard-prefix reuses and zero
	 * disk cache counters.
	 *
	 * @param hits
	 *            number of verified full-layout cache reuses
	 * @param misses
	 *            number of lookups that did not find a matching cached mapping
	 * @param builds
	 *            number of layout mappings constructed for distinct cache keys
	 * @param stockFallbacks
	 *            number of lookups resolved via stock JaCoCo analysis
	 */
	public CacheStats(final long hits, final long misses, final long builds,
			final long stockFallbacks) {
		this(hits, misses, builds, stockFallbacks, 0L, 0L, 0L, 0L);
	}

	/**
	 * Creates a statistics snapshot with zero disk cache counters.
	 *
	 * @param hits
	 *            number of verified full-layout cache reuses
	 * @param misses
	 *            number of lookups that did not find a matching cached mapping
	 * @param builds
	 *            number of layout mappings constructed for distinct cache keys
	 * @param stockFallbacks
	 *            number of lookups resolved via stock JaCoCo analysis
	 * @param standardPrefixReuses
	 *            number of verified standard probe prefix reuses
	 */
	public CacheStats(final long hits, final long misses, final long builds,
			final long stockFallbacks, final long standardPrefixReuses) {
		this(hits, misses, builds, stockFallbacks, standardPrefixReuses, 0L, 0L,
				0L);
	}

}
