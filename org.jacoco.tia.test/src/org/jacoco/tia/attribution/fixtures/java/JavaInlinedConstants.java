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
 * Java fixture declaring compile-time constant expressions (JLS §15.28) that
 * {@code javac} inlines directly into callers, leaving zero runtime probes in
 * this class.
 */
public final class JavaInlinedConstants {

	public static final int INLINED_TAX_RATE = 17;

	public static final String INLINED_LABEL = "JAVA_INLINED_V1";

	private JavaInlinedConstants() {
	}

}
