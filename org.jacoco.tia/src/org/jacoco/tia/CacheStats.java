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
 *            number of verified cache reuses
 * @param misses
 *            number of lookups that did not find a matching cached mapping
 * @param builds
 *            number of mappings constructed from original class bytes
 * @param stockFallbacks
 *            number of lookups resolved via stock JaCoCo analysis instead of
 *            the static probe mapping
 */
public record CacheStats(long hits, long misses, long builds,
		long stockFallbacks) {

}
