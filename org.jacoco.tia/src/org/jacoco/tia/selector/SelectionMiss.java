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

import java.util.Objects;

/**
 * Records a single test invocation that detected (killed) a fixture mutant in
 * the full suite run but was omitted from the external selector's selected set.
 *
 * @param mutantId
 *            identifier of the killed mutant
 * @param mutantDescription
 *            human-readable description of the mutant
 * @param invocationId
 *            identifier of the missed killing test invocation
 */
public record SelectionMiss(String mutantId, String mutantDescription,
		String invocationId) {

	/**
	 * Validates all fields are non-blank.
	 */
	public SelectionMiss {
		Objects.requireNonNull(mutantId, "mutantId must not be null");
		Objects.requireNonNull(mutantDescription,
				"mutantDescription must not be null");
		Objects.requireNonNull(invocationId, "invocationId must not be null");
		if (mutantId.isBlank() || mutantDescription.isBlank()
				|| invocationId.isBlank()) {
			throw new IllegalArgumentException(
					"SelectionMiss fields must not be blank");
		}
	}

}
