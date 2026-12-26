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
package org.jacoco.core.data;

import java.util.Arrays;

/**
 * Java 21 vectorized probe array scanner using {@link Arrays#mismatch}.
 */
final class ProbeScannerJava21 extends ProbeScanner {

	private static final int VECTOR_THRESHOLD = 16;

	private static final boolean[] ZEROS = new boolean[4096];

	@Override
	boolean hasHits(final boolean[] probes) {
		final int len = probes.length;
		if (len < VECTOR_THRESHOLD) {
			return hasHitsLoop(probes);
		}
		if (len <= ZEROS.length) {
			return Arrays.mismatch(probes, 0, len, ZEROS, 0, len) >= 0;
		}
		int offset = 0;
		while (offset < len) {
			final int chunk = Math.min(len - offset, ZEROS.length);
			if (Arrays.mismatch(probes, offset, offset + chunk, ZEROS, 0,
					chunk) >= 0) {
				return true;
			}
			offset += chunk;
		}
		return false;
	}

}
