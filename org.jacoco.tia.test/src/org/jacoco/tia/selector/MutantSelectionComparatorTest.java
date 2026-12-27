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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.tia.ReconciledRunEvidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link MutantSelectionComparator}, selector comparison domain
 * types, and {@link MutantSelectionReportFormatter}.
 */
class MutantSelectionComparatorTest {

	private static final String REVISION = "rev-abc123";

	private static final CorpusScope CORPUS = new CorpusScope(
			"tia-fixture-corpus-v1", REVISION,
			List.of("org/jacoco/tia/attribution/fixtures/java/JavaOrderRecord",
					"org/jacoco/tia/attribution/fixtures/kotlin/KotlinMetricRecord"),
			"Result applies only to the declared Java and Kotlin fixture corpus.");

	private static final ReconciledRunEvidence EMPTY_BASELINE = new ReconciledRunEvidence(
			"baseline-run", Map.of(), List.of(), List.of(), List.of(),
			List.of(), List.of(), TiaEvidenceCompleteness.COMPLETE, null);

	private static final SelectorProvenance PINNED_PROVENANCE = new SelectorProvenance(
			"stub-selector", "1.2.3", "1.2.3",
			Map.of("mode", "strict", "cache", "enabled"), "test-adapter");

	@Test
	void passes_when_every_killing_test_appears_in_selected_set() {
		final MutantDescriptor mutant = new MutantDescriptor("m-record-1",
				"JAVA", "RECORDS", "Mutate totalCents multiplication",
				List.of(ChangedTarget.ofMethod(
						"org/jacoco/tia/attribution/fixtures/java/JavaOrderRecord",
						"totalCents", "(I)I")));
		final MutantExecutionResult execution = MutantExecutionResult.killed(
				mutant, REVISION, Set.of("testA", "testB", "testC"),
				Set.of("testA", "testB"));

		final ExternalSelectorAdapter selector = fixedSelector(
				PINNED_PROVENANCE,
				Map.of("m-record-1", Set.of("testA", "testB", "testC")));

		final MutantSelectionReport report = MutantSelectionComparator
				.compare(CORPUS, EMPTY_BASELINE, List.of(execution), selector);

		assertEquals(ComparisonStatus.PASSED, report.status());
		assertTrue(report.isPassingSelectionResult());
		assertFalse(report.isSkipped());
		assertEquals(1, report.totalMutants());
		assertEquals(1, report.killedCount());
		assertEquals(0, report.survivedCount());
		assertEquals(0, report.invalidCount());
		assertEquals(0, report.equivalentCount());
		assertEquals(0, report.missCount());
		assertFalse(report.killedMutants().get(0).hasMisses());
		assertTrue(report.killedMutants().get(0).selectionAttempted());
		assertEquals(Set.of("testA", "testB", "testC"),
				report.killedMutants().get(0).selectedInvocations());
		assertEquals(CORPUS, report.corpusScope());
		assertEquals(PINNED_PROVENANCE, report.selectorProvenance());
		assertTrue(report.statusDetail().contains("across 1 killed mutant"));
	}

	@Test
	void fails_and_reports_exact_mutant_and_test_when_killing_test_is_missed() {
		final MutantDescriptor mutant = new MutantDescriptor("m-shared-1",
				"JAVA", "SHARED_INIT", "Mutate prepareContainerSetup",
				List.of(ChangedTarget.ofMethod(
						"org/jacoco/tia/attribution/fixtures/java/JavaSharedInitFixture",
						"prepareContainerSetup", "(I)V")));
		final MutantExecutionResult execution = MutantExecutionResult.killed(
				mutant, REVISION, Set.of("consumerA", "consumerB", "unrelated"),
				Set.of("consumerA", "consumerB"));

		final ExternalSelectorAdapter selector = fixedSelector(
				PINNED_PROVENANCE, Map.of("m-shared-1", Set.of("consumerA")));

		final MutantSelectionReport report = MutantSelectionComparator
				.compare(CORPUS, EMPTY_BASELINE, List.of(execution), selector);

		assertEquals(ComparisonStatus.FAILED, report.status());
		assertFalse(report.isPassingSelectionResult());
		assertFalse(report.isSkipped());
		assertEquals(1, report.missCount());
		assertEquals(
				List.of(new SelectionMiss("m-shared-1",
						"Mutate prepareContainerSetup", "consumerB")),
				report.misses());
		assertEquals(Set.of("consumerB"),
				report.killedMutants().get(0).missedInvocations());
		assertTrue(report.killedMutants().get(0).hasMisses());
		assertTrue(report.statusDetail().contains("missed 1"));
	}

	@Test
	void separates_survivors_invalid_mutants_and_demonstrated_equivalents() {
		final MutantDescriptor killed = new MutantDescriptor("m-killed", "JAVA",
				"RECORDS", "Mutate totalCents",
				List.of(ChangedTarget.ofMethod(
						"org/jacoco/tia/attribution/fixtures/java/JavaOrderRecord",
						"totalCents", "(I)I")));
		final MutantDescriptor survived = new MutantDescriptor("m-survived",
				"JAVA", "RECORDS", "Mutate untouchedSummary",
				List.of(ChangedTarget.ofMethod(
						"org/jacoco/tia/attribution/fixtures/java/JavaOrderRecord",
						"untouchedSummary", "()Ljava/lang/String;")));
		final MutantDescriptor invalid = new MutantDescriptor("m-invalid",
				"JAVA", "RECORDS", "Emit illegal ARETURN in int method",
				List.of(ChangedTarget.ofMethod(
						"org/jacoco/tia/attribution/fixtures/java/JavaOrderRecord",
						"totalCents", "(I)I")));
		final MutantDescriptor equivalent = new MutantDescriptor("m-equiv",
				"JAVA", "ASYNC_WORK",
				"Rewrite shifted * 2 to shifted + shifted",
				List.of(ChangedTarget.ofMethod(
						"org/jacoco/tia/attribution/fixtures/java/JavaAsyncWorker",
						"process", "(I)I")));

		final List<MutantExecutionResult> executions = List.of(
				MutantExecutionResult.killed(killed, REVISION,
						Set.of("testRecord", "testAsync"),
						Set.of("testRecord")),
				MutantExecutionResult.survived(survived, REVISION,
						Set.of("testRecord", "testAsync")),
				MutantExecutionResult.invalid(invalid, REVISION,
						"VerifyError: Bad return type"),
				MutantExecutionResult.demonstratedEquivalent(equivalent,
						REVISION, Set.of("testRecord", "testAsync"),
						"x * 2 == x + x for all 32-bit signed integers"));

		final ExternalSelectorAdapter selector = fixedSelector(
				PINNED_PROVENANCE, Map.of("m-killed", Set.of("testRecord")));

		final MutantSelectionReport report = MutantSelectionComparator
				.compare(CORPUS, EMPTY_BASELINE, executions, selector);

		assertEquals(ComparisonStatus.PASSED, report.status());
		assertEquals(4, report.totalMutants());
		assertEquals(1, report.killedCount());
		assertEquals(1, report.survivedCount());
		assertEquals(1, report.invalidCount());
		assertEquals(1, report.equivalentCount());
		assertEquals(0, report.missCount());
		assertEquals("m-killed", report.killedMutants().get(0).executionResult()
				.mutant().mutantId());
		assertEquals("m-survived", report.survivedMutants().get(0)
				.executionResult().mutant().mutantId());
		assertEquals("m-invalid", report.invalidMutants().get(0)
				.executionResult().mutant().mutantId());
		assertEquals("m-equiv", report.equivalentMutants().get(0)
				.executionResult().mutant().mutantId());
		assertFalse(report.survivedMutants().get(0).selectionAttempted());
		assertFalse(report.invalidMutants().get(0).selectionAttempted());
		assertFalse(report.equivalentMutants().get(0).selectionAttempted());
	}

	@Test
	void unavailable_selector_is_visible_skip_and_never_passing_result() {
		final MutantDescriptor killed = new MutantDescriptor("m-killed", "JAVA",
				"RECORDS", "Mutate totalCents",
				List.of(ChangedTarget.ofMethod(
						"org/jacoco/tia/attribution/fixtures/java/JavaOrderRecord",
						"totalCents", "(I)I")));
		final MutantExecutionResult execution = MutantExecutionResult.killed(
				killed, REVISION, Set.of("testRecord"), Set.of("testRecord"));
		final SelectorProvenance unavailableProvenance = new SelectorProvenance(
				"prethink-cli", "2.0.0", null, Map.of("profile", "ci"),
				"process-adapter");
		final ExternalSelectorAdapter unavailable = new ExternalSelectorAdapter() {
			@Override
			public SelectorAvailability checkAvailability() {
				return SelectorAvailability.unavailable(unavailableProvenance,
						"External selector binary not installed");
			}

			@Override
			public SelectionResult selectTests(final SelectionRequest request) {
				throw new AssertionError(
						"selectTests must not be called when unavailable");
			}
		};

		final MutantSelectionReport report = MutantSelectionComparator.compare(
				CORPUS, EMPTY_BASELINE, List.of(execution), unavailable);

		assertEquals(ComparisonStatus.SKIPPED_SELECTOR_UNAVAILABLE,
				report.status());
		assertTrue(report.isSkipped());
		assertFalse(report.isPassingSelectionResult());
		assertEquals(1, report.killedCount());
		assertFalse(report.killedMutants().get(0).selectionAttempted());
		assertTrue(report.statusDetail().contains("not installed"));
		assertEquals(unavailableProvenance, report.selectorProvenance());
	}

	@Test
	void mid_run_selector_unavailability_skips_entire_report_without_pass() {
		final MutantDescriptor m1 = new MutantDescriptor("m-1", "JAVA",
				"RECORDS", "First mutant",
				List.of(ChangedTarget.ofSymbol("a/B", "C")));
		final MutantDescriptor m2 = new MutantDescriptor("m-2", "JAVA",
				"RECORDS", "Second mutant",
				List.of(ChangedTarget.ofLines("a/B", Set.of(10, 12))));
		final List<MutantExecutionResult> executions = List.of(
				MutantExecutionResult.killed(m1, REVISION, Set.of("t1"),
						Set.of("t1")),
				MutantExecutionResult.killed(m2, REVISION, Set.of("t2"),
						Set.of("t2")));
		final SelectorProvenance downProv = new SelectorProvenance(
				"stub-selector", "1.2.3", null, Map.of(), "test-adapter");

		final ExternalSelectorAdapter flaky = new ExternalSelectorAdapter() {
			@Override
			public SelectorAvailability checkAvailability() {
				return SelectorAvailability.available(PINNED_PROVENANCE);
			}

			@Override
			public SelectionResult selectTests(final SelectionRequest request) {
				if ("m-1".equals(request.mutant().mutantId())) {
					return SelectionResult.selected(PINNED_PROVENANCE,
							Set.of("t1"));
				}
				return SelectionResult.unavailable(downProv,
						"daemon exited unexpectedly");
			}
		};

		final MutantSelectionReport report = MutantSelectionComparator
				.compare(CORPUS, EMPTY_BASELINE, executions, flaky);

		assertEquals(ComparisonStatus.SKIPPED_SELECTOR_UNAVAILABLE,
				report.status());
		assertTrue(report.isSkipped());
		assertFalse(report.isPassingSelectionResult());
		assertTrue(report.statusDetail().contains("m-2"));
		assertTrue(
				report.statusDetail().contains("daemon exited unexpectedly"));
		assertEquals(2, report.killedCount());
		assertFalse(report.killedMutants().get(0).selectionAttempted());
	}

	@Test
	void fails_non_vacuously_when_no_killed_mutants_exist() {
		final MutantDescriptor survived = new MutantDescriptor("m-only-surv",
				"JAVA", "RECORDS", "Uncovered branch",
				List.of(ChangedTarget.ofSymbol("a/B", "S")));
		final MutantExecutionResult execution = MutantExecutionResult
				.survived(survived, REVISION, Set.of("t1"));
		final ExternalSelectorAdapter selector = fixedSelector(
				PINNED_PROVENANCE, Map.of());

		final MutantSelectionReport report = MutantSelectionComparator
				.compare(CORPUS, EMPTY_BASELINE, List.of(execution), selector);

		assertEquals(ComparisonStatus.FAILED, report.status());
		assertFalse(report.isPassingSelectionResult());
		assertTrue(report.statusDetail().contains("No killed mutants"));
	}

	@Test
	void validates_comparator_and_domain_invariants() {
		final MutantDescriptor m1 = new MutantDescriptor("m-1", "JAVA",
				"RECORDS", "Mutate totalCents",
				List.of(ChangedTarget.ofMethod("a/B", "m", "()V")));
		final MutantExecutionResult e1 = MutantExecutionResult.killed(m1,
				REVISION, Set.of("t1"), Set.of("t1"));
		final ExternalSelectorAdapter selector = fixedSelector(
				PINNED_PROVENANCE, Map.of("m-1", Set.of("t1")));

		// Empty mutantResults
		assertThrows(IllegalArgumentException.class,
				() -> MutantSelectionComparator.compare(CORPUS, EMPTY_BASELINE,
						List.of(), selector));
		// Duplicate mutantId
		assertThrows(IllegalArgumentException.class,
				() -> MutantSelectionComparator.compare(CORPUS, EMPTY_BASELINE,
						List.of(e1, e1), selector));
		// Revision mismatch
		final MutantExecutionResult wrongRev = MutantExecutionResult.killed(m1,
				"other-revision", Set.of("t1"), Set.of("t1"));
		assertThrows(IllegalArgumentException.class,
				() -> MutantSelectionComparator.compare(CORPUS, EMPTY_BASELINE,
						List.of(wrongRev), selector));

		// CorpusScope invariants
		assertThrows(IllegalArgumentException.class,
				() -> new CorpusScope(" ", REVISION, List.of("a/B"), "claim"));
		assertThrows(IllegalArgumentException.class,
				() -> new CorpusScope("c", " ", List.of("a/B"), "claim"));
		assertThrows(IllegalArgumentException.class,
				() -> new CorpusScope("c", REVISION, List.of(), "claim"));
		assertThrows(IllegalArgumentException.class,
				() -> new CorpusScope("c", REVISION, List.of(" "), "claim"));
		assertThrows(IllegalArgumentException.class,
				() -> new CorpusScope("c", REVISION, List.of("a/B"), " "));

		// ChangedTarget invariants
		assertThrows(IllegalArgumentException.class,
				() -> new ChangedTarget(" ", "m", "()V", Set.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new ChangedTarget("a/B", "", "", Set.of(0)));
		assertThrows(IllegalArgumentException.class,
				() -> ChangedTarget.ofMethod("a/B", " ", "()V"));
		assertThrows(IllegalArgumentException.class,
				() -> ChangedTarget.ofMethod("a/B", "m", " "));
		assertThrows(IllegalArgumentException.class,
				() -> ChangedTarget.ofSymbol("a/B", " "));
		assertThrows(IllegalArgumentException.class,
				() -> ChangedTarget.ofLines("a/B", Set.of()));
		assertEquals(Set.of(12, 15),
				ChangedTarget.ofLines("a/B", Set.of(12, 15)).changedLines());

		// MutantDescriptor invariants
		assertThrows(IllegalArgumentException.class,
				() -> new MutantDescriptor(" ", "JAVA", "CAT", "desc",
						List.of(ChangedTarget.ofSymbol("a/B", "X"))));
		assertThrows(IllegalArgumentException.class,
				() -> new MutantDescriptor("id", " ", "CAT", "desc",
						List.of(ChangedTarget.ofSymbol("a/B", "X"))));
		assertThrows(IllegalArgumentException.class,
				() -> new MutantDescriptor("id", "JAVA", " ", "desc",
						List.of(ChangedTarget.ofSymbol("a/B", "X"))));
		assertThrows(IllegalArgumentException.class,
				() -> new MutantDescriptor("id", "JAVA", "CAT", " ",
						List.of(ChangedTarget.ofSymbol("a/B", "X"))));
		assertThrows(IllegalArgumentException.class,
				() -> new MutantDescriptor("id", "JAVA", "CAT", "desc",
						List.of()));

		// MutantExecutionResult invariants
		assertThrows(IllegalArgumentException.class, () -> MutantExecutionResult
				.killed(m1, " ", Set.of("t1"), Set.of("t1")));
		assertThrows(IllegalArgumentException.class, () -> MutantExecutionResult
				.killed(m1, REVISION, Set.of("t1"), Set.of()));
		assertThrows(IllegalArgumentException.class, () -> MutantExecutionResult
				.killed(m1, REVISION, Set.of("t1"), Set.of("t2")));
		assertThrows(IllegalArgumentException.class, () -> MutantExecutionResult
				.killed(m1, REVISION, Set.of(" "), Set.of(" ")));
		assertThrows(IllegalArgumentException.class,
				() -> MutantExecutionResult.survived(m1, REVISION, Set.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new MutantExecutionResult(m1, REVISION,
						MutantClassification.SURVIVED, Set.of("t1"),
						Set.of("t1"), ""));
		assertThrows(IllegalArgumentException.class,
				() -> MutantExecutionResult.invalid(m1, REVISION, " "));
		assertThrows(IllegalArgumentException.class,
				() -> new MutantExecutionResult(m1, REVISION,
						MutantClassification.INVALID, Set.of("t1"),
						Set.of("t1"), "bad bytecode"));
		assertThrows(IllegalArgumentException.class, () -> MutantExecutionResult
				.demonstratedEquivalent(m1, REVISION, Set.of(), "proof"));
		assertThrows(IllegalArgumentException.class, () -> MutantExecutionResult
				.demonstratedEquivalent(m1, REVISION, Set.of("t1"), " "));
		assertThrows(IllegalArgumentException.class,
				() -> new MutantExecutionResult(m1, REVISION,
						MutantClassification.DEMONSTRATED_EQUIVALENT,
						Set.of("t1"), Set.of("t1"), "disproved proof"));

		// SelectorProvenance / Availability / SelectionResult / Miss / Report
		assertThrows(IllegalArgumentException.class,
				() -> new SelectorProvenance(" ", "1.0", "1.0", Map.of(), "a"));
		assertThrows(IllegalArgumentException.class,
				() -> new SelectorProvenance("s", " ", "1.0", Map.of(), "a"));
		assertThrows(IllegalArgumentException.class,
				() -> new SelectorProvenance("s", "1.0", " ", Map.of(), "a"));
		assertThrows(IllegalArgumentException.class,
				() -> new SelectorProvenance("s", "1.0", "1.0", Map.of(), " "));
		assertThrows(IllegalArgumentException.class,
				() -> new SelectorProvenance("s", "1.0", "1.0",
						Map.of(" ", "v"), "a"));
		final SelectorProvenance mismatched = new SelectorProvenance("s", "1.0",
				"2.0", Map.of(), "a");
		assertFalse(mismatched.matchesPinnedVersion());
		assertThrows(IllegalArgumentException.class,
				() -> SelectorAvailability.available(mismatched));
		assertThrows(IllegalArgumentException.class,
				() -> new SelectorAvailability(true, PINNED_PROVENANCE,
						"unexpected"));
		assertThrows(IllegalArgumentException.class,
				() -> SelectorAvailability.unavailable(mismatched, " "));
		assertThrows(IllegalArgumentException.class,
				() -> SelectorAvailability.unavailable(mismatched, null));
		assertThrows(IllegalArgumentException.class,
				() -> SelectionResult.selected(mismatched, Set.of("t1")));
		assertThrows(IllegalArgumentException.class,
				() -> SelectionResult.selected(PINNED_PROVENANCE, Set.of(" ")));
		assertThrows(IllegalArgumentException.class,
				() -> new SelectionResult(true, PINNED_PROVENANCE, Set.of("t1"),
						"err"));
		assertThrows(IllegalArgumentException.class,
				() -> new SelectionResult(false, mismatched, Set.of("t1"),
						"down"));
		assertThrows(IllegalArgumentException.class,
				() -> SelectionResult.unavailable(mismatched, " "));
		assertThrows(IllegalArgumentException.class,
				() -> SelectionResult.unavailable(mismatched, null));
		assertNull(SelectorAvailability.available(PINNED_PROVENANCE)
				.unavailabilityReason());
		assertThrows(IllegalArgumentException.class,
				() -> new SelectionMiss(" ", "desc", "t1"));
		assertThrows(IllegalArgumentException.class,
				() -> new SelectionMiss("m", " ", "t1"));
		assertThrows(IllegalArgumentException.class,
				() -> new SelectionMiss("m", "desc", " "));
		assertThrows(IllegalArgumentException.class,
				() -> new MutantSelectionReport(CORPUS, ComparisonStatus.PASSED,
						PINNED_PROVENANCE, " ", List.of(), List.of()));
	}

	@Test
	void formats_text_and_json_reports_and_writes_files(@TempDir final Path dir)
			throws Exception {
		final MutantDescriptor killed = new MutantDescriptor("m-killed", "JAVA",
				"SHARED_INIT", "Mutate \"seed\"\nline",
				List.of(ChangedTarget.ofMethod("a/B", "setup", "(I)V")));
		final MutantDescriptor survived = new MutantDescriptor("m-surv",
				"KOTLIN", "RECORDS", "Mutate untouchedLabel",
				List.of(ChangedTarget.ofSymbol("a/K", "untouchedLabel")));
		final MutantDescriptor invalid = new MutantDescriptor("m-inv", "JAVA",
				"RECORDS", "Corrupt stack",
				List.of(ChangedTarget.ofSymbol("a/R", "totalCents")));
		final MutantDescriptor equiv = new MutantDescriptor("m-eq", "JAVA",
				"ASYNC_WORK", "x * 2 -> x + x",
				List.of(ChangedTarget.ofLines("a/W", Set.of(22))));

		final Set<String> orderedTests = new LinkedHashSet<>(
				List.of("testA", "testB"));
		final List<MutantExecutionResult> executions = List.of(
				MutantExecutionResult.killed(killed, REVISION, orderedTests,
						orderedTests),
				MutantExecutionResult.survived(survived, REVISION,
						orderedTests),
				MutantExecutionResult.invalid(invalid, REVISION,
						"VerifyError\\bad\u001f"),
				MutantExecutionResult.demonstratedEquivalent(equiv, REVISION,
						orderedTests, "Exact 32-bit identity"));

		final MutantSelectionReport report = MutantSelectionComparator.compare(
				CORPUS, EMPTY_BASELINE, executions,
				fixedSelector(PINNED_PROVENANCE, Map.of("m-killed", Set.of())));

		final String text = MutantSelectionReportFormatter.formatText(report);
		assertTrue(text.contains("Status: FAILED\n"));
		assertTrue(text.contains("Passing Selection Result: false\n"));
		assertTrue(text.contains("Corpus: tia-fixture-corpus-v1\n"));
		assertTrue(text.contains("Revision: " + REVISION + "\n"));
		assertTrue(text
				.contains("Claim Boundary: " + CORPUS.claimBoundary() + "\n"));
		assertTrue(text
				.contains("Selector: stub-selector (adapter=test-adapter)\n"));
		assertTrue(text.contains("Pinned Version: 1.2.3\n"));
		assertTrue(text.contains("Observed Version: 1.2.3\n"));
		assertTrue(text.contains(
				"Selector Configuration: cache=enabled, mode=strict\n"));
		assertTrue(text.contains("  Total Mutants: 4\n"));
		assertTrue(text.contains("  Killed: 1\n"));
		assertTrue(text.contains("  Survived: 1\n"));
		assertTrue(text.contains("  Invalid: 1\n"));
		assertTrue(text.contains("  Demonstrated Equivalent: 1\n"));
		assertTrue(text.contains("  Selection Misses: 2\n"));
		assertTrue(text.contains("  - mutant=m-killed test=testA "));
		assertTrue(text.contains("  - mutant=m-killed test=testB "));
		assertTrue(text.contains("Killed Mutants (1):\n"));
		assertTrue(text.contains("| selected=[] | missed=[testA, testB]\n"));
		assertTrue(text.contains("Survived Mutants (1):\n  - m-surv"));
		assertTrue(text.contains("Invalid Mutants (1):\n  - m-inv"));
		assertTrue(text.contains("VerifyError\\bad"));
		assertTrue(text
				.contains("Demonstrated Equivalent Mutants (1):\n  - m-eq"));
		assertTrue(text.contains("Exact 32-bit identity"));

		final String json = MutantSelectionReportFormatter.formatJson(report);
		assertTrue(json.contains("\"status\": \"FAILED\""));
		assertTrue(json.contains("\"passingSelectionResult\": false"));
		assertTrue(json.contains(
				"\"declaredFixtures\": [\"" + CORPUS.declaredFixtures().get(0)
						+ "\", \"" + CORPUS.declaredFixtures().get(1) + "\"]"));
		assertTrue(json.contains(
				"\"configuration\": {\"cache\": \"enabled\", \"mode\": \"strict\"}"));
		assertTrue(json.contains("\"killed\": 1"));
		assertTrue(json.contains("\"survived\": 1"));
		assertTrue(json.contains("\"invalid\": 1"));
		assertTrue(json.contains("\"demonstratedEquivalent\": 1"));
		assertTrue(json.contains("\"misses\": 2"));
		assertTrue(json.contains(
				"\"misses\": [\n    {\"mutantId\": \"m-killed\", \"invocationId\": \"testA\""));
		assertTrue(json.contains(
				"},\n    {\"mutantId\": \"m-killed\", \"invocationId\": \"testB\""));
		assertTrue(json.contains(
				"\n  ],\n  \"mutants\": [\n    {\n      \"mutantId\": \"m-killed\""));
		assertTrue(json.contains("},\n    {\n      \"mutantId\": \"m-surv\""));
		assertTrue(json.contains("\n  ]\n}\n"));
		assertTrue(json.contains("\\\"seed\\\"\\nline"));
		assertTrue(json.contains("VerifyError\\\\bad\\u001f"));

		MutantSelectionReportFormatter.writeReports(report, dir);
		final Path txtFile = dir.resolve("mutation-selection-report.txt");
		final Path jsonFile = dir.resolve("mutation-selection-report.json");
		assertTrue(Files.isRegularFile(txtFile));
		assertTrue(Files.isRegularFile(jsonFile));
		assertEquals(text, Files.readString(txtFile));
		assertEquals(json, Files.readString(jsonFile));

		// Also verify skipped report formatting displays empty sections,
		// unavailable observed version, and explicit non-passing status.
		final SelectorProvenance unavailableProv = new SelectorProvenance("ext",
				"9.0.0", null, Map.of(), "proc");
		final MutantSelectionReport skippedReport = MutantSelectionComparator
				.compare(CORPUS, EMPTY_BASELINE, List.of(executions.get(0)),
						new ExternalSelectorAdapter() {
							@Override
							public SelectorAvailability checkAvailability() {
								return SelectorAvailability.unavailable(
										unavailableProv, "not configured");
							}

							@Override
							public SelectionResult selectTests(
									final SelectionRequest request) {
								throw new AssertionError("unreachable");
							}
						});
		final String skippedText = MutantSelectionReportFormatter
				.formatText(skippedReport);
		assertTrue(skippedText.contains("SKIPPED_SELECTOR_UNAVAILABLE"));
		assertTrue(skippedText.contains("| selection=SKIPPED\n"));
		assertTrue(skippedText.contains("Passing Selection Result: false"));
		assertTrue(skippedText.contains("Observed Version: <unavailable>"));
		assertTrue(skippedText.contains("Selector Configuration: <none>\n"));
		assertTrue(skippedText.contains(
				"Selection Misses (by mutant and test):\n  <none>\n"));
		assertTrue(skippedText.contains("Survived Mutants (0):\n  <none>\n"));
		assertTrue(skippedText.contains("Invalid Mutants (0):\n  <none>\n"));
		assertTrue(skippedText
				.contains("Demonstrated Equivalent Mutants (0):\n  <none>\n"));
		final String skippedJson = MutantSelectionReportFormatter
				.formatJson(skippedReport);
		assertTrue(skippedJson.contains("\"observedVersion\": null"));
		assertTrue(skippedJson.contains("\"configuration\": {}"));
		assertTrue(skippedJson.contains("\"misses\": [],\n"));
		assertTrue(skippedJson.contains("\"passingSelectionResult\": false"));
	}

	private static ExternalSelectorAdapter fixedSelector(
			final SelectorProvenance provenance,
			final Map<String, Set<String>> selectionsByMutant) {
		return new ExternalSelectorAdapter() {
			@Override
			public SelectorAvailability checkAvailability() {
				return SelectorAvailability.available(provenance);
			}

			@Override
			public SelectionResult selectTests(final SelectionRequest request) {
				return SelectionResult.selected(provenance, selectionsByMutant
						.getOrDefault(request.mutant().mutantId(), Set.of()));
			}
		};
	}

}
