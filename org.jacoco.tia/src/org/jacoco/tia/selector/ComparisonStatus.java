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
 * Outcome status of comparing selected tests against independent full-suite
 * mutant results on the declared fixture corpus.
 */
public enum ComparisonStatus {

	/**
	 * The pinned external selector was available, at least one killed mutant
	 * was evaluated, and every killing test appeared in the selected set.
	 */
	PASSED,

	/**
	 * The pinned external selector was available, and at least one killing test
	 * was missed (or no killed mutants were available to verify selection).
	 */
	FAILED,

	/**
	 * The external selector was unavailable. Full-suite mutant classifications
	 * remain visible, and no passing selection result is given.
	 */
	SKIPPED_SELECTOR_UNAVAILABLE

}
