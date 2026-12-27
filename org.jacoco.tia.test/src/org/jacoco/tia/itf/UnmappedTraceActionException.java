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
package org.jacoco.tia.itf;

/**
 * Thrown when an ITF trace transition, variant tag, or state schema does not
 * map cleanly to any known action of the replayed protocol model.
 */
public final class UnmappedTraceActionException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	/**
	 * Creates an exception describing the unmapped trace step or tag.
	 *
	 * @param message
	 *            detailed diagnostic message
	 */
	public UnmappedTraceActionException(final String message) {
		super(message);
	}

}
