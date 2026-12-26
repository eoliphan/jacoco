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
 * Immutable JVM method identifier within a class.
 *
 * @param name
 *            JVM method name (including {@code <init>} and {@code <clinit>})
 * @param descriptor
 *            JVM method descriptor
 */
public record MethodId(String name, String descriptor) {

	/**
	 * Validates that name and descriptor are non-null.
	 */
	public MethodId {
		Objects.requireNonNull(name, "name must not be null");
		Objects.requireNonNull(descriptor, "descriptor must not be null");
	}

}
