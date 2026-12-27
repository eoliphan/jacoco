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
 * Java consumer comparing compile-time inlined constants (selector
 * responsibility) against non-inlined runtime constants (runtime observable).
 */
public final class JavaConstantConsumer {

	private JavaConstantConsumer() {
	}

	public static String applyInlinedTax(final int amount) {
		final int tax = amount * JavaInlinedConstants.INLINED_TAX_RATE / 100;
		return JavaInlinedConstants.INLINED_LABEL + ":" + (amount + tax);
	}

	public static int applyRuntimeFactor(final int amount) {
		return amount * JavaRuntimeConstants.RUNTIME_FACTOR;
	}

}
