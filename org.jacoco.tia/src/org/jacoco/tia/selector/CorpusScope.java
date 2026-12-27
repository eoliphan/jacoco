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
 * Declares the exact fixture corpus, revision, and claim boundary for a
 * mutant-vs-selection comparison run. Results apply only to this declared
 * corpus and make no claims about other code.
 *
 * @param corpusId
 *            stable identifier of the declared fixture corpus
 * @param revision
 *            exact revision identifier shared by baseline evidence, full-suite
 *            mutant runs, and selector evaluation
 * @param declaredFixtures
 *            immutable ordered list of declared fixture VM class names
 * @param claimBoundary
 *            explicit scope statement limiting claims to the declared corpus
 */
public record CorpusScope(String corpusId, String revision,
		List<String> declaredFixtures, String claimBoundary) {

	/**
	 * Validates all scope fields and copies the declared fixture list
	 * defensively.
	 */
	public CorpusScope {
		Objects.requireNonNull(corpusId, "corpusId must not be null");
		Objects.requireNonNull(revision, "revision must not be null");
		Objects.requireNonNull(declaredFixtures,
				"declaredFixtures must not be null");
		Objects.requireNonNull(claimBoundary, "claimBoundary must not be null");
		if (corpusId.isBlank()) {
			throw new IllegalArgumentException("corpusId must not be blank");
		}
		if (revision.isBlank()) {
			throw new IllegalArgumentException("revision must not be blank");
		}
		if (declaredFixtures.isEmpty()) {
			throw new IllegalArgumentException(
					"declaredFixtures must not be empty");
		}
		if (claimBoundary.isBlank()) {
			throw new IllegalArgumentException(
					"claimBoundary must not be blank");
		}
		declaredFixtures = List.copyOf(declaredFixtures);
		for (final String fixture : declaredFixtures) {
			if (fixture.isBlank()) {
				throw new IllegalArgumentException(
						"declaredFixtures must not contain blank entries");
			}
		}
	}

}
