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
 * Java fixture exercising {@code @Generated} filtering under {@code STANDARD}
 * vs retention under {@code TIA_SAFE}, alongside a source-retention annotation
 * whose declaration is invisible at runtime.
 */
public final class JavaAnnotatedFixture {

	private JavaAnnotatedFixture() {
	}

	@JavaGeneratedAnnotation
	public static int generatedCompute(final int value) {
		if (value > 0) {
			return value * 3 + 1;
		}
		return -value;
	}

	@JavaSourceOnlyAnnotation
	public static int sourceAnnotatedCompute(final int value) {
		return value + 42;
	}

}
