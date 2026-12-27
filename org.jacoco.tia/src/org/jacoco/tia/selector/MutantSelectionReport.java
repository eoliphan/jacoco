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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Aggregate report comparing a pinned external selector against independent
 * full-suite mutant results on a declared fixture corpus.
 *
 * @param corpusScope
 *            declared corpus, revision, and claim boundary
 * @param status
 *            overall comparison verdict
 * @param selectorProvenance
 *            recorded selector identity, pinned/observed version, and
 *            configuration
 * @param statusDetail
 *            human-readable summary explaining the verdict or skip reason
 * @param entries
 *            immutable ordered list of per-mutant comparison records
 * @param misses
 *            immutable ordered list of missed killing tests across all killed
 *            mutants
 */
public record MutantSelectionReport(CorpusScope corpusScope,
		ComparisonStatus status, SelectorProvenance selectorProvenance,
		String statusDetail, List<MutantComparisonEntry> entries,
		List<SelectionMiss> misses) {

	/**
	 * Validates report invariants and copies collections defensively.
	 */
	public MutantSelectionReport {
		Objects.requireNonNull(corpusScope, "corpusScope must not be null");
		Objects.requireNonNull(status, "status must not be null");
		Objects.requireNonNull(selectorProvenance,
				"selectorProvenance must not be null");
		Objects.requireNonNull(statusDetail, "statusDetail must not be null");
		Objects.requireNonNull(entries, "entries must not be null");
		Objects.requireNonNull(misses, "misses must not be null");
		if (statusDetail.isBlank()) {
			throw new IllegalArgumentException(
					"statusDetail must not be blank");
		}
		entries = List.copyOf(entries);
		misses = List.copyOf(misses);
	}

	/**
	 * Returns whether this report establishes a passing selection result on the
	 * declared corpus. Returns {@code false} for both
	 * {@link ComparisonStatus#FAILED} and
	 * {@link ComparisonStatus#SKIPPED_SELECTOR_UNAVAILABLE}.
	 *
	 * @return {@code true} only when status is {@link ComparisonStatus#PASSED}
	 */
	public boolean isPassingSelectionResult() {
		return status == ComparisonStatus.PASSED;
	}

	/**
	 * Returns whether selection comparison was visibly skipped because the
	 * external selector was unavailable.
	 *
	 * @return {@code true} when status is
	 *         {@link ComparisonStatus#SKIPPED_SELECTOR_UNAVAILABLE}
	 */
	public boolean isSkipped() {
		return status == ComparisonStatus.SKIPPED_SELECTOR_UNAVAILABLE;
	}

	/**
	 * Returns total mutants evaluated in the declared corpus.
	 *
	 * @return total mutant count
	 */
	public int totalMutants() {
		return entries.size();
	}

	/**
	 * Returns all {@link MutantClassification#KILLED} entries.
	 *
	 * @return immutable list of killed mutant entries
	 */
	public List<MutantComparisonEntry> killedMutants() {
		return filterByClassification(MutantClassification.KILLED);
	}

	/**
	 * Returns all {@link MutantClassification#SURVIVED} entries.
	 *
	 * @return immutable list of survivor mutant entries
	 */
	public List<MutantComparisonEntry> survivedMutants() {
		return filterByClassification(MutantClassification.SURVIVED);
	}

	/**
	 * Returns all {@link MutantClassification#INVALID} entries.
	 *
	 * @return immutable list of invalid mutant entries
	 */
	public List<MutantComparisonEntry> invalidMutants() {
		return filterByClassification(MutantClassification.INVALID);
	}

	/**
	 * Returns all {@link MutantClassification#DEMONSTRATED_EQUIVALENT} entries.
	 *
	 * @return immutable list of demonstrated-equivalent mutant entries
	 */
	public List<MutantComparisonEntry> equivalentMutants() {
		return filterByClassification(
				MutantClassification.DEMONSTRATED_EQUIVALENT);
	}

	/**
	 * Returns count of killed mutants.
	 *
	 * @return killed mutant count
	 */
	public int killedCount() {
		return killedMutants().size();
	}

	/**
	 * Returns count of surviving mutants.
	 *
	 * @return survivor mutant count
	 */
	public int survivedCount() {
		return survivedMutants().size();
	}

	/**
	 * Returns count of invalid mutants.
	 *
	 * @return invalid mutant count
	 */
	public int invalidCount() {
		return invalidMutants().size();
	}

	/**
	 * Returns count of demonstrated-equivalent mutants.
	 *
	 * @return equivalent mutant count
	 */
	public int equivalentCount() {
		return equivalentMutants().size();
	}

	/**
	 * Returns total missed killing test occurrences across all killed mutants.
	 *
	 * @return miss count
	 */
	public int missCount() {
		return misses.size();
	}

	private List<MutantComparisonEntry> filterByClassification(
			final MutantClassification classification) {
		final List<MutantComparisonEntry> matched = new ArrayList<>();
		for (final MutantComparisonEntry entry : entries) {
			if (entry.executionResult().classification() == classification) {
				matched.add(entry);
			}
		}
		return List.copyOf(matched);
	}

}
