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
package org.jacoco.tia.fuzz;

/**
 * Superclass for generated fuzz target classes so generated constructors can
 * execute control flow before calling {@code super(int)}.
 */
public class FuzzSuperBase {

	private final int baseValue;

	protected FuzzSuperBase() {
		this.baseValue = 0;
	}

	protected FuzzSuperBase(final int value) {
		this.baseValue = value;
	}

	public int getBaseValue() {
		return baseValue;
	}

}
