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

import java.util.Objects;

/**
 * Immutable identity of a specific version of a JVM class combining its
 * pre-instrumentation CRC64 class identifier and VM class name (ADR-0002).
 *
 * @param classId
 *            pre-instrumentation CRC64 class identifier
 * @param className
 *            VM internal class name
 */
public record ClassIdentity(long classId, String className) {

	/**
	 * Validates that the VM class name is non-null and non-blank.
	 */
	public ClassIdentity {
		Objects.requireNonNull(className, "className must not be null");
		if (className.isBlank()) {
			throw new IllegalArgumentException("className must not be blank");
		}
	}

}
