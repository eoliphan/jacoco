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

import java.util.List;
import java.util.Objects;

/**
 * Metadata describing a single fixture mutant in the declared corpus.
 *
 * @param mutantId
 *            unique identifier of this mutant within the corpus
 * @param language
 *            fixture language label (for example {@code JAVA} or
 *            {@code KOTLIN})
 * @param category
 *            fixture category label (for example {@code SHARED_INIT} or
 *            {@code IMPLICIT_EXCEPTIONS})
 * @param description
 *            human-readable description of the mutation
 * @param changedTargets
 *            immutable non-empty list of changed targets representing the
 *            mutation
 */
public record MutantDescriptor(String mutantId, String language,
		String category, String description,
		List<ChangedTarget> changedTargets) {

	/**
	 * Validates all fields and copies the changed targets defensively.
	 */
	public MutantDescriptor {
		Objects.requireNonNull(mutantId, "mutantId must not be null");
		Objects.requireNonNull(language, "language must not be null");
		Objects.requireNonNull(category, "category must not be null");
		Objects.requireNonNull(description, "description must not be null");
		Objects.requireNonNull(changedTargets,
				"changedTargets must not be null");
		if (mutantId.isBlank()) {
			throw new IllegalArgumentException("mutantId must not be blank");
		}
		if (language.isBlank()) {
			throw new IllegalArgumentException("language must not be blank");
		}
		if (category.isBlank()) {
			throw new IllegalArgumentException("category must not be blank");
		}
		if (description.isBlank()) {
			throw new IllegalArgumentException("description must not be blank");
		}
		if (changedTargets.isEmpty()) {
			throw new IllegalArgumentException(
					"changedTargets must not be empty");
		}
		changedTargets = List.copyOf(changedTargets);
	}

}
