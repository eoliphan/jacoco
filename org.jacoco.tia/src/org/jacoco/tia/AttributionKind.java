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
package org.jacoco.tia;

/**
 * Classification of how execution evidence is associated with test invocations
 * (ADR-0006).
 */
public enum AttributionKind {

	/**
	 * Execution evidence directly associated with the single test invocation
	 * known to have caused it.
	 */
	DIRECT,

	/**
	 * Shared execution evidence (such as container setup or JVM initialization)
	 * associated with a known shared scope, kept distinct from
	 * {@link #UNRESOLVED}.
	 */
	SHARED,

	/**
	 * Execution evidence whose exact originating test invocation cannot be
	 * established reliably (for example concurrent invocations, pooled worker
	 * tasks, or delayed writes), associated with the narrowest justified
	 * uncertainty scope up to the whole test run.
	 */
	UNRESOLVED

}
