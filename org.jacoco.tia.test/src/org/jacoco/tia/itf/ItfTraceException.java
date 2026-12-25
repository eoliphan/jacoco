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
 * Thrown when an Informal Trace Format (ITF) trace cannot be parsed or decoded
 * because the input is empty, malformed, truncated, structurally invalid, or
 * contains an unsupported ITF value.
 */
public final class ItfTraceException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	/**
	 * Creates an exception with an explicit diagnostic message.
	 *
	 * @param message
	 *            description of the parse or decode failure
	 */
	public ItfTraceException(final String message) {
		super(message);
	}

	/**
	 * Creates an exception with an explicit diagnostic message and cause.
	 *
	 * @param message
	 *            description of the parse or decode failure
	 * @param cause
	 *            underlying cause
	 */
	public ItfTraceException(final String message, final Throwable cause) {
		super(message, cause);
	}

}
