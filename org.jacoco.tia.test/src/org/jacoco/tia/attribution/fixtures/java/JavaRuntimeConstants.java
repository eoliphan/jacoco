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
package org.jacoco.tia.attribution.fixtures.java;

/**
 * Java fixture declaring a non-inlined runtime constant initialized in
 * {@code <clinit>}, which runtime probes observe on first access.
 */
public final class JavaRuntimeConstants {

	public static final int RUNTIME_FACTOR = computeInitialFactor();

	private JavaRuntimeConstants() {
	}

	private static int computeInitialFactor() {
		final int base = 6;
		return base * 2 + 1;
	}

}
