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
 * Thrown when a generated class fails verification before instrumentation. This
 * distinguishes a class-generator defect from a JaCoCo instrumentation defect.
 */
public final class GeneratedClassVerificationError extends AssertionError {

	private static final long serialVersionUID = 1L;

	public GeneratedClassVerificationError(final String message) {
		super(message);
	}

	public GeneratedClassVerificationError(final String message,
			final Throwable cause) {
		super(message, cause);
	}

}
