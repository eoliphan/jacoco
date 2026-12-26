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
 * Policy controlling which coverage filters apply when resolving probe hits.
 */
public enum FilterPolicy {

	/**
	 * Matches upstream JaCoCo coverage filter semantics.
	 */
	STANDARD,

	/**
	 * Retains generated-code evidence hidden by standard filters (reserved for
	 * TIA-safe filter support).
	 */
	TIA_SAFE

}
