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
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.jacoco.tia.ReconciledRunEvidence;

/**
 * Compares tests selected by an {@link ExternalSelectorAdapter} against
 * independent full-suite mutant results executed on the same revision of a
 * declared fixture corpus (ADR-0005, issue #53).
 *
 * <p>
 * Every test that kills a mutant must appear in the selected set; misses are
 * reported by mutant and test. Survivors, invalid mutants, and demonstrated
 * equivalents are reported separately. An unavailable selector produces a
 * visible {@link ComparisonStatus#SKIPPED_SELECTOR_UNAVAILABLE} report with no
 * passing selection result.
 * </p>
 */
public final class MutantSelectionComparator {

	private MutantSelectionComparator() {
	}

	/**
	 * Compares full-suite mutant execution results against selections from the
	 * given external selector adapter on the declared corpus revision.
	 *
	 * @param corpusScope
	 *            declared fixture corpus, revision, and claim boundary
	 * @param baselineEvidence
	 *            reconciled baseline TIA evidence collected on the unmutated
	 *            revision
	 * @param mutantResults
	 *            non-empty list of independent full-suite mutant results on the
	 *            same revision
	 * @param selector
	 *            external selector adapter
	 * @return aggregate comparison report
	 */
	public static MutantSelectionReport compare(final CorpusScope corpusScope,
			final ReconciledRunEvidence baselineEvidence,
			final List<MutantExecutionResult> mutantResults,
			final ExternalSelectorAdapter selector) {
		Objects.requireNonNull(corpusScope, "corpusScope must not be null");
		Objects.requireNonNull(baselineEvidence,
				"baselineEvidence must not be null");
		Objects.requireNonNull(mutantResults, "mutantResults must not be null");
		Objects.requireNonNull(selector, "selector must not be null");
		if (mutantResults.isEmpty()) {
			throw new IllegalArgumentException(
					"mutantResults must not be empty");
		}

		final Set<String> seenIds = new HashSet<>();
		for (final MutantExecutionResult result : mutantResults) {
			Objects.requireNonNull(result,
					"mutantResults must not contain null");
			final String mutantId = result.mutant().mutantId();
			if (!seenIds.add(mutantId)) {
				throw new IllegalArgumentException(
						"Duplicate mutantId in mutantResults: " + mutantId);
			}
			if (!corpusScope.revision().equals(result.revision())) {
				throw new IllegalArgumentException(
						"Mutant " + mutantId + " ran on revision '"
								+ result.revision() + "' but corpus scope is '"
								+ corpusScope.revision() + "'");
			}
		}

		final SelectorAvailability availability = Objects.requireNonNull(
				selector.checkAvailability(),
				"selector.checkAvailability() must not return null");
		if (!availability.available()) {
			return buildSkippedReport(corpusScope, availability.provenance(),
					availability.unavailabilityReason(), mutantResults);
		}

		final List<MutantComparisonEntry> entries = new ArrayList<>(
				mutantResults.size());
		final List<SelectionMiss> misses = new ArrayList<>();
		int killedCount = 0;
		SelectorProvenance provenance = availability.provenance();

		for (final MutantExecutionResult result : mutantResults) {
			if (result.classification() != MutantClassification.KILLED) {
				entries.add(new MutantComparisonEntry(result, false, Set.of(),
						Set.of()));
				continue;
			}
			killedCount++;
			final SelectionRequest request = new SelectionRequest(corpusScope,
					baselineEvidence, result.mutant());
			final SelectionResult selection = Objects.requireNonNull(
					selector.selectTests(request),
					"selector.selectTests() must not return null");
			if (!selection.available()) {
				return buildSkippedReport(corpusScope, selection.provenance(),
						"Selector became unavailable during mutant "
								+ result.mutant().mutantId() + ": "
								+ selection.unavailabilityReason(),
						mutantResults);
			}
			provenance = selection.provenance();
			final Set<String> missed = new LinkedHashSet<>();
			for (final String killingId : result.killingInvocations()) {
				if (!selection.selectedInvocations().contains(killingId)) {
					missed.add(killingId);
					misses.add(new SelectionMiss(result.mutant().mutantId(),
							result.mutant().description(), killingId));
				}
			}
			entries.add(new MutantComparisonEntry(result, true,
					selection.selectedInvocations(), missed));
		}

		if (!misses.isEmpty()) {
			return new MutantSelectionReport(corpusScope,
					ComparisonStatus.FAILED, provenance,
					"Selection missed " + misses.size()
							+ " killing test(s) across " + killedCount
							+ " killed mutant(s) in declared corpus "
							+ corpusScope.corpusId(),
					entries, misses);
		}
		if (killedCount == 0) {
			return new MutantSelectionReport(corpusScope,
					ComparisonStatus.FAILED, provenance,
					"No killed mutants in declared corpus "
							+ corpusScope.corpusId() + " to verify selection",
					entries, List.of());
		}
		return new MutantSelectionReport(corpusScope, ComparisonStatus.PASSED,
				provenance,
				"Selected set covered every killing test across " + killedCount
						+ " killed mutant(s) in declared corpus "
						+ corpusScope.corpusId(),
				entries, List.of());
	}

	private static MutantSelectionReport buildSkippedReport(
			final CorpusScope corpusScope, final SelectorProvenance provenance,
			final String reason,
			final List<MutantExecutionResult> mutantResults) {
		final List<MutantComparisonEntry> skippedEntries = new ArrayList<>(
				mutantResults.size());
		for (final MutantExecutionResult result : mutantResults) {
			skippedEntries.add(new MutantComparisonEntry(result, false,
					Set.of(), Set.of()));
		}
		return new MutantSelectionReport(corpusScope,
				ComparisonStatus.SKIPPED_SELECTOR_UNAVAILABLE, provenance,
				reason, skippedEntries, List.of());
	}

}
