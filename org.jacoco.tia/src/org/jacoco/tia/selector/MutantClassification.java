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
package org.jacoco.tia.selector;

/**
 * Classification of a fixture mutant after running the full fixture suite
 * independently of test selection.
 */
public enum MutantClassification {

	/**
	 * Valid mutant detected by at least one test invocation in the full fixture
	 * suite.
	 */
	KILLED,

	/**
	 * Valid, non-equivalent mutant that no test invocation in the full fixture
	 * suite detected.
	 */
	SURVIVED,

	/**
	 * Mutant rejected by bytecode verification, classloading, or harness
	 * validation before or during execution.
	 */
	INVALID,

	/**
	 * Valid mutant with an explicit semantic equivalence proof and zero killing
	 * tests in the full fixture suite.
	 */
	DEMONSTRATED_EQUIVALENT

}
