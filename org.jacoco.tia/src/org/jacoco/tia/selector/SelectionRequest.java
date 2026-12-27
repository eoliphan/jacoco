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

import org.jacoco.tia.ReconciledRunEvidence;

/**
 * Input supplied to an {@link ExternalSelectorAdapter} when requesting selected
 * tests for a changed fixture mutant on the declared corpus revision.
 *
 * @param corpusScope
 *            declared corpus and revision scope
 * @param baselineEvidence
 *            reconciled baseline TIA evidence collected on the unmutated
 *            revision
 * @param mutant
 *            descriptor of the changed fixture mutant
 */
public record SelectionRequest(CorpusScope corpusScope,
		ReconciledRunEvidence baselineEvidence, MutantDescriptor mutant) {

	/**
	 * Validates non-null request fields.
	 */
	public SelectionRequest {
		Objects.requireNonNull(corpusScope, "corpusScope must not be null");
		Objects.requireNonNull(baselineEvidence,
				"baselineEvidence must not be null");
		Objects.requireNonNull(mutant, "mutant must not be null");
	}

}
