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
 *            number of verified full-layout cache reuses
 * @param misses
 *            number of lookups that did not find a matching cached mapping
 * @param builds
 *            number of layout mappings constructed for distinct cache keys
 * @param stockFallbacks
 *            number of lookups resolved via stock JaCoCo analysis instead of
 *            the static probe mapping
 * @param standardPrefixReuses
 *            number of layout builds that verified and reused a compatible
 *            standard probe prefix mapping instead of re-running control-flow
 *            and filter analysis
 */
public record CacheStats(long hits, long misses, long builds,
		long stockFallbacks, long standardPrefixReuses) {

	/**
	 * Creates a statistics snapshot with zero standard-prefix reuses.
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
		this(hits, misses, builds, stockFallbacks, 0L);
	}

}
