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
package org.jacoco.agent.rt;

/**
 * Hierarchy of scopes affected by a collection, evidence gap, or uncertain
 * association, ordered from narrowest to broadest.
 */
public enum TiaUncertaintyScope {

	/**
	 * A single test invocation.
	 */
	INVOCATION,

	/**
	 * A test container sharing lifecycle or setup.
	 */
	CONTAINER,

	/**
	 * A single JVM runtime instance.
	 */
	JVM,

	/**
	 * The entire test run, used when no narrower bound is justified.
	 */
	TEST_RUN;

	/**
	 * Returns this scope widened to at least the given minimum scope.
	 *
	 * @param minimum
	 *            minimum required scope
	 * @return the broader of this scope and <code>minimum</code>
	 */
	public TiaUncertaintyScope widenToAtLeast(
			final TiaUncertaintyScope minimum) {
		if (minimum == null) {
			throw new NullPointerException("minimum");
		}
		return ordinal() < minimum.ordinal() ? minimum : this;
	}

}
