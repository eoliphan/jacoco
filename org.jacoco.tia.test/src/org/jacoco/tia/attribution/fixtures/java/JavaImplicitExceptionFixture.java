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
 * Java fixture throwing implicit JVM exceptions before any standard probe
 * executes, exercising method-entry probes under {@code entryprobes=true}
 * ({@code SELECTIVE}).
 */
public final class JavaImplicitExceptionFixture {

	private JavaImplicitExceptionFixture() {
	}

	public static int dereferenceNull(final String input) {
		return input.length();
	}

	public static int divideByZero(final int a, final int b) {
		return a / b;
	}

}
