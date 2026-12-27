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
 * Worker executed on a background thread after its initiating test has already
 * finished, exercising late/spillover unresolved attribution.
 */
public final class JavaLateSpilloverWorker {

	private JavaLateSpilloverWorker() {
	}

	public static int executeLateTask(final int input) {
		final int doubled = input * 2;
		return doubled + 9;
	}

}
