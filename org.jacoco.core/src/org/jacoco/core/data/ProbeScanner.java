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

/**
 * Scans probe arrays for recorded hits. Uses a Java 21 vectorized scanner when
 * compiled in fork mode, and falls back to a plain loop in upstream mode.
 */
class ProbeScanner {

	static final ProbeScanner INSTANCE = create();

	boolean hasHits(final boolean[] probes) {
		return hasHitsLoop(probes);
	}

	static boolean hasHitsLoop(final boolean[] probes) {
		for (final boolean p : probes) {
			if (p) {
				return true;
			}
		}
		return false;
	}

	private static ProbeScanner create() {
		try {
			return (ProbeScanner) Class
					.forName(ProbeScanner.class.getName() + "Java21")
					.getDeclaredConstructor().newInstance();
		} catch (final Exception e) {
			return new ProbeScanner();
		}
	}

}
