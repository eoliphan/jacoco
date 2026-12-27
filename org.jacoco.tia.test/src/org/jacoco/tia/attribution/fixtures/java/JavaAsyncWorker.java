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
 * Worker invoked on a background thread and joined before the test finishes.
 */
public final class JavaAsyncWorker {

	private JavaAsyncWorker() {
	}

	public static int process(final int input) {
		final int shifted = input + 5;
		return shifted * 2;
	}

}
