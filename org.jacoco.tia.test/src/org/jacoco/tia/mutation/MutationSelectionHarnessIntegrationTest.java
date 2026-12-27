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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

import org.jacoco.tia.ClassBytesProvider;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.ReconciledRunEvidence;
import org.jacoco.tia.selector.ComparisonStatus;
import org.jacoco.tia.selector.CorpusScope;
import org.jacoco.tia.selector.ExternalProcessSelectorAdapter;
import org.jacoco.tia.selector.ExternalSelectorConfig;
import org.jacoco.tia.selector.MutantComparisonEntry;
import org.jacoco.tia.selector.MutantExecutionResult;
import org.jacoco.tia.selector.MutantSelectionComparator;
import org.jacoco.tia.selector.MutantSelectionReport;
import org.jacoco.tia.selector.MutantSelectionReportFormatter;
import org.jacoco.tia.selector.SelectionMiss;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end verification of the mutant-vs-selection comparison harness over
 * the declared Java and Kotlin fixture corpus using real packaged-agent
 * baseline TIA evidence, isolated full-suite mutant execution, and
 * {@link ExternalProcessSelectorAdapter} (issue #53).
 */
class MutationSelectionHarnessIntegrationTest {

	private static CorpusScope corpusScope;
	private static ReconciledRunEvidence selectiveBaseline;
	private static ReconciledRunEvidence noneBaseline;
	private static List<MutantExecutionResult> independentMutantResults;

	@BeforeAll
	static void collectBaselineAndRunIndependentMutants() throws Exception {
		final ClassBytesProvider classBytes = ClassBytesProvider
				.fromClassLoader(MutationSelectionHarnessIntegrationTest.class
						.getClassLoader());
		corpusScope = FixtureCorpusMutants.buildCorpusScope(classBytes);
		selectiveBaseline = BaselineEvidenceSubprocess
				.collectBaseline(EntryProbePolicy.SELECTIVE);
		noneBaseline = BaselineEvidenceSubprocess
				.collectBaseline(EntryProbePolicy.NONE);
		// Full fixture suite runs independently of selection on the exact same
		// revision.
		independentMutantResults = IsolatedMutantSuiteRunner.runAllMutants(
				corpusScope.revision(), classBytes,
				FixtureCorpusMutants.allMutants());
	}

	@Test
	void independent_full_suite_classifies_killed_survivors_invalid_and_equivalents() {
		final MutantSelectionReport skipped = MutantSelectionComparator.compare(
				corpusScope, selectiveBaseline, independentMutantResults,
				new ExternalProcessSelectorAdapter(ExternalSelectorConfig
						.fromProperties(new Properties())));

		assertEquals(21, skipped.totalMutants());
		assertEquals(15, skipped.killedCount());
		assertEquals(2, skipped.survivedCount());
		assertEquals(2, skipped.invalidCount());
		assertEquals(2, skipped.equivalentCount());

		// Shared init mutants must be killed by BOTH consumers A and B.
		final MutantComparisonEntry javaShared = findEntry(skipped,
				"java-shared-init-setup");
		assertEquals(2,
				javaShared.executionResult().killingInvocations().size());
		assertTrue(javaShared.executionResult().killingInvocations().stream()
				.anyMatch(id -> id.contains("javaSharedInitConsumerA")));
		assertTrue(javaShared.executionResult().killingInvocations().stream()
				.anyMatch(id -> id.contains("javaSharedInitConsumerB")));

		final MutantComparisonEntry kotlinShared = findEntry(skipped,
				"kotlin-shared-init-setup");
		assertEquals(2,
				kotlinShared.executionResult().killingInvocations().size());

		// Kotlin inline callee mutant must be killed by
		// kotlinInlineFragmentsTest and NOT kotlinNonInlinedIsolationTest.
		final MutantComparisonEntry ktInline = findEntry(skipped,
				"kotlin-inline-callee-scale");
		assertEquals(1, ktInline.executionResult().killingInvocations().size());
		assertTrue(ktInline.executionResult().killingInvocations().iterator()
				.next().contains("kotlinInlineFragmentsTest"));

		// Survivors, invalid mutants, and demonstrated equivalents carry
		// distinct classifications and diagnostics.
		assertEquals(
				Set.of("java-record-untouched-summary-survivor",
						"kotlin-record-untouched-label-survivor"),
				mutantIds(skipped.survivedMutants()));
		assertEquals(
				Set.of("java-invalid-bytecode-return",
						"kotlin-invalid-bytecode-return"),
				mutantIds(skipped.invalidMutants()));
		for (final MutantComparisonEntry inv : skipped.invalidMutants()) {
			assertFalse(inv.executionResult().diagnostic().isBlank());
		}
		assertEquals(
				Set.of("java-async-equivalent-mul2-to-add",
						"kotlin-noninlined-equivalent-mul2-to-shl1"),
				mutantIds(skipped.equivalentMutants()));
		for (final MutantComparisonEntry eq : skipped.equivalentMutants()) {
			assertTrue(eq.executionResult().diagnostic()
					.contains("two's-complement"));
		}

		// Unavailable selector is a visible skip and never a passing result.
		assertEquals(ComparisonStatus.SKIPPED_SELECTOR_UNAVAILABLE,
				skipped.status());
		assertTrue(skipped.isSkipped());
		assertFalse(skipped.isPassingSelectionResult());
	}

	@Test
	void pinned_harness_double_selects_every_killing_test_with_selective_entry_probes(
			@TempDir final Path reportDir) throws Exception {
		final ExternalProcessSelectorAdapter adapter = harnessDoubleAdapter(
				"harness-stub-1.0.0", "harness-stub-1.0.0", Map.of("mode",
						"complete-harness-double", "entryProbes", "SELECTIVE"),
				List.of());

		final MutantSelectionReport report = MutantSelectionComparator.compare(
				corpusScope, selectiveBaseline, independentMutantResults,
				adapter);

		assertEquals(ComparisonStatus.PASSED, report.status(),
				() -> MutantSelectionReportFormatter.formatText(report));
		assertTrue(report.isPassingSelectionResult());
		assertEquals(15, report.killedCount());
		assertEquals(0, report.missCount());
		assertEquals("harness-stub-1.0.0",
				report.selectorProvenance().pinnedVersion());
		assertEquals("harness-stub-1.0.0",
				report.selectorProvenance().observedVersion());

		MutantSelectionReportFormatter.writeReports(report, reportDir);
		final String text = Files.readString(reportDir
				.resolve(MutantSelectionReportFormatter.TEXT_REPORT_FILE));
		assertTrue(text.contains(
				"Claim Boundary: " + FixtureCorpusMutants.CLAIM_BOUNDARY));
		assertTrue(text.contains("Survived: 2"));
		assertTrue(text.contains("Invalid: 2"));
		assertTrue(text.contains("Demonstrated Equivalent: 2"));
	}

	@Test
	void planted_missed_test_causes_comparison_failure_reported_by_mutant_and_test() {
		final ExternalProcessSelectorAdapter adapter = harnessDoubleAdapter(
				"harness-stub-1.0.0", "harness-stub-1.0.0",
				Map.of("mode", "planted-miss"),
				List.of("--omit-method=javaSharedInitConsumerB",
						"--omit-method=kotlinInlineFragmentsTest"));

		final MutantSelectionReport report = MutantSelectionComparator.compare(
				corpusScope, selectiveBaseline, independentMutantResults,
				adapter);

		assertEquals(ComparisonStatus.FAILED, report.status());
		assertFalse(report.isPassingSelectionResult());
		assertEquals(2, report.missCount());
		assertTrue(hasMiss(report.misses(), "java-shared-init-setup",
				"javaSharedInitConsumerB"));
		assertTrue(hasMiss(report.misses(), "kotlin-inline-callee-scale",
				"kotlinInlineFragmentsTest"));
	}

	@Test
	void runtime_only_selection_misses_compile_time_inlined_constants_per_adr_0005() {
		final ExternalProcessSelectorAdapter runtimeOnly = harnessDoubleAdapter(
				"harness-stub-1.0.0", "harness-stub-1.0.0",
				Map.of("mode", "runtime-only"), List.of("--runtime-only"));

		final MutantSelectionReport report = MutantSelectionComparator.compare(
				corpusScope, selectiveBaseline, independentMutantResults,
				runtimeOnly);

		assertEquals(ComparisonStatus.FAILED, report.status());
		assertEquals(2, report.missCount());
		assertTrue(hasMiss(report.misses(), "java-inlined-constant",
				"javaInlinedConstantTest"));
		assertTrue(hasMiss(report.misses(), "kotlin-inlined-constant",
				"kotlinInlinedConstantTest"));
	}

	@Test
	void disabling_entry_probes_misses_implicit_exception_mutants_while_selective_catches_them() {
		final ExternalProcessSelectorAdapter adapter = harnessDoubleAdapter(
				"harness-stub-1.0.0", "harness-stub-1.0.0", Map.of("mode",
						"complete-harness-double", "entryProbes", "NONE"),
				List.of());

		final MutantSelectionReport reportUnderNone = MutantSelectionComparator
				.compare(corpusScope, noneBaseline, independentMutantResults,
						adapter);

		assertEquals(ComparisonStatus.FAILED, reportUnderNone.status());
		assertEquals(2, reportUnderNone.missCount());
		assertTrue(hasMiss(reportUnderNone.misses(), "java-implicit-npe",
				"javaImplicitNullPointerTest"));
		assertTrue(hasMiss(reportUnderNone.misses(), "kotlin-implicit-div-zero",
				"kotlinImplicitDivideByZeroTest"));
	}

	@Test
	void pinned_version_mismatch_skips_visibly_without_passing_selection_result() {
		final ExternalProcessSelectorAdapter mismatched = harnessDoubleAdapter(
				"harness-stub-1.0.0", "harness-stub-9.9.9",
				Map.of("mode", "version-mismatch"), List.of());

		final MutantSelectionReport report = MutantSelectionComparator.compare(
				corpusScope, selectiveBaseline, independentMutantResults,
				mismatched);

		assertEquals(ComparisonStatus.SKIPPED_SELECTOR_UNAVAILABLE,
				report.status());
		assertTrue(report.isSkipped());
		assertFalse(report.isPassingSelectionResult());
		assertTrue(report.statusDetail().contains("version mismatch"));
		assertEquals("harness-stub-1.0.0",
				report.selectorProvenance().pinnedVersion());
		assertEquals("harness-stub-9.9.9",
				report.selectorProvenance().observedVersion());
	}

	private static ExternalProcessSelectorAdapter harnessDoubleAdapter(
			final String pinnedVersion, final String reportedVersion,
			final Map<String, String> configMap, final List<String> extraArgs) {
		final String javaBin = new File(System.getProperty("java.home"),
				"bin/java").getAbsolutePath();
		final String cp = System.getProperty("java.class.path");
		final List<String> cmd = new ArrayList<>();
		cmd.add(javaBin);
		cmd.add("-cp");
		cmd.add(cp);
		cmd.add(TestHarnessSelectorProcess.class.getName());
		cmd.add("--version=" + reportedVersion);
		cmd.addAll(extraArgs);
		final ExternalSelectorConfig config = new ExternalSelectorConfig(
				"harness-test-double", pinnedVersion, cmd, configMap, 15_000L);
		return new ExternalProcessSelectorAdapter(config);
	}

	private static MutantComparisonEntry findEntry(
			final MutantSelectionReport report, final String mutantId) {
		for (final MutantComparisonEntry entry : report.entries()) {
			if (mutantId.equals(entry.executionResult().mutant().mutantId())) {
				return entry;
			}
		}
		throw new AssertionError("Mutant not found: " + mutantId);
	}

	private static Set<String> mutantIds(
			final List<MutantComparisonEntry> entries) {
		return entries.stream()
				.map(e -> e.executionResult().mutant().mutantId())
				.collect(Collectors.toSet());
	}

	private static boolean hasMiss(final List<SelectionMiss> misses,
			final String mutantId, final String testMethodName) {
		for (final SelectionMiss miss : misses) {
			if (mutantId.equals(miss.mutantId()) && miss.invocationId()
					.contains("method:" + testMethodName + "(")) {
				return true;
			}
		}
		return false;
	}

}
