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
package org.jacoco.tia.mutation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.jacoco.tia.ClassBytesProvider;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.ReconciledRunEvidence;
import org.jacoco.tia.selector.CorpusScope;
import org.jacoco.tia.selector.ExternalProcessSelectorAdapter;
import org.jacoco.tia.selector.ExternalSelectorConfig;
import org.jacoco.tia.selector.MutantExecutionResult;
import org.jacoco.tia.selector.MutantSelectionComparator;
import org.jacoco.tia.selector.MutantSelectionReport;
import org.jacoco.tia.selector.MutantSelectionReportFormatter;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Live external selector verification over the declared Java and Kotlin fixture
 * corpus (issue #53).
 *
 * <p>
 * Always executes the independent full-suite mutant oracle on the declared
 * revision, invokes the configured pinned external selector via
 * {@link ExternalProcessSelectorAdapter}, and publishes
 * {@code mutation-selection-report.txt} and
 * {@code mutation-selection-report.json} into {@code tia.mutation.report.dir}.
 * When no external selector is available, the written report records
 * {@code SKIPPED_SELECTOR_UNAVAILABLE} with
 * {@code passingSelectionResult=false} and this test aborts via JUnit
 * {@link Assumptions#abort(String)} so Maven Surefire and CI visibly mark the
 * selection check as skipped rather than passed.
 * </p>
 */
class ExternalSelectorCorpusVerificationTest {

	private static final String DEFAULT_REPORT_DIR = "target/tia-mutation-selection-report";

	@Test
	void compare_pinned_external_selector_against_declared_corpus_mutants()
			throws Exception {
		final ClassBytesProvider classBytes = ClassBytesProvider
				.fromClassLoader(ExternalSelectorCorpusVerificationTest.class
						.getClassLoader());
		final CorpusScope scope = FixtureCorpusMutants
				.buildCorpusScope(classBytes);
		final ReconciledRunEvidence baseline = BaselineEvidenceSubprocess
				.collectBaseline(EntryProbePolicy.SELECTIVE);
		final List<MutantExecutionResult> mutantResults = IsolatedMutantSuiteRunner
				.runAllMutants(scope.revision(), classBytes,
						FixtureCorpusMutants.allMutants());

		final ExternalSelectorConfig config = ExternalSelectorConfig
				.fromProperties(System.getProperties());
		final ExternalProcessSelectorAdapter adapter = new ExternalProcessSelectorAdapter(
				config);
		final MutantSelectionReport report = MutantSelectionComparator
				.compare(scope, baseline, mutantResults, adapter);

		final String reportDirProp = System
				.getProperty("tia.mutation.report.dir", DEFAULT_REPORT_DIR);
		final Path reportDir = Path.of(reportDirProp);
		MutantSelectionReportFormatter.writeReports(report, reportDir);

		// Full-suite independent oracle invariants must hold regardless of
		// selector availability.
		assertEquals(21, report.totalMutants());
		assertEquals(15, report.killedCount());
		assertEquals(2, report.survivedCount());
		assertEquals(2, report.invalidCount());
		assertEquals(2, report.equivalentCount());

		if (report.isSkipped()) {
			Assumptions.abort(
					"External selector unavailable: visible skip with no passing selection result ("
							+ report.statusDetail() + ")");
		}

		assertTrue(report.isPassingSelectionResult(),
				() -> MutantSelectionReportFormatter.formatText(report));
	}

}
