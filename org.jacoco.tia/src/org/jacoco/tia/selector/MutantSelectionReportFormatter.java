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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Formats {@link MutantSelectionReport} instances into human-readable text and
 * deterministic JSON reports for local runs and CI publication.
 */
public final class MutantSelectionReportFormatter {

	/** File name for the plain-text summary report. */
	public static final String TEXT_REPORT_FILE = "mutation-selection-report.txt";

	/** File name for the structured JSON report. */
	public static final String JSON_REPORT_FILE = "mutation-selection-report.json";

	private MutantSelectionReportFormatter() {
	}

	/**
	 * Writes both {@value #TEXT_REPORT_FILE} and {@value #JSON_REPORT_FILE}
	 * into the specified output directory.
	 *
	 * @param report
	 *            comparison report to write
	 * @param outputDir
	 *            target directory (created if absent)
	 * @throws IOException
	 *             if writing fails
	 */
	public static void writeReports(final MutantSelectionReport report,
			final Path outputDir) throws IOException {
		Objects.requireNonNull(report, "report must not be null");
		Objects.requireNonNull(outputDir, "outputDir must not be null");
		Files.createDirectories(outputDir);
		Files.writeString(outputDir.resolve(TEXT_REPORT_FILE),
				formatText(report), StandardCharsets.UTF_8);
		Files.writeString(outputDir.resolve(JSON_REPORT_FILE),
				formatJson(report), StandardCharsets.UTF_8);
	}

	/**
	 * Formats the report as human-readable text separating killed mutants,
	 * misses, survivors, invalid mutants, and demonstrated equivalents.
	 *
	 * @param report
	 *            comparison report
	 * @return formatted text report
	 */
	public static String formatText(final MutantSelectionReport report) {
		Objects.requireNonNull(report, "report must not be null");
		final StringBuilder sb = new StringBuilder();
		final CorpusScope scope = report.corpusScope();
		final SelectorProvenance prov = report.selectorProvenance();

		sb.append("TIA Mutant vs Selection Comparison Report\n");
		sb.append("Status: ").append(report.status()).append('\n');
		sb.append("Passing Selection Result: ")
				.append(report.isPassingSelectionResult()).append('\n');
		sb.append("Detail: ").append(report.statusDetail()).append('\n');
		sb.append("Corpus: ").append(scope.corpusId()).append('\n');
		sb.append("Revision: ").append(scope.revision()).append('\n');
		sb.append("Declared Fixtures: ").append(scope.declaredFixtures().size())
				.append('\n');
		sb.append("Claim Boundary: ").append(scope.claimBoundary())
				.append('\n');
		sb.append("Selector: ").append(prov.selectorName()).append(" (adapter=")
				.append(prov.adapterId()).append(")\n");
		sb.append("Pinned Version: ").append(prov.pinnedVersion()).append('\n');
		sb.append("Observed Version: ")
				.append(prov.observedVersion() == null ? "<unavailable>"
						: prov.observedVersion())
				.append('\n');
		sb.append("Selector Configuration: ");
		if (prov.configuration().isEmpty()) {
			sb.append("<none>\n");
		} else {
			boolean first = true;
			for (final Map.Entry<String, String> entry : prov.configuration()
					.entrySet()) {
				if (!first) {
					sb.append(", ");
				}
				sb.append(entry.getKey()).append('=').append(entry.getValue());
				first = false;
			}
			sb.append('\n');
		}
		sb.append("Summary Counts:\n");
		sb.append("  Total Mutants: ").append(report.totalMutants())
				.append('\n');
		sb.append("  Killed: ").append(report.killedCount()).append('\n');
		sb.append("  Survived: ").append(report.survivedCount()).append('\n');
		sb.append("  Invalid: ").append(report.invalidCount()).append('\n');
		sb.append("  Demonstrated Equivalent: ")
				.append(report.equivalentCount()).append('\n');
		sb.append("  Selection Misses: ").append(report.missCount())
				.append('\n');

		sb.append("Selection Misses (by mutant and test):\n");
		if (report.misses().isEmpty()) {
			sb.append("  <none>\n");
		} else {
			for (final SelectionMiss miss : report.misses()) {
				sb.append("  - mutant=").append(miss.mutantId())
						.append(" test=").append(miss.invocationId())
						.append(" (").append(miss.mutantDescription())
						.append(")\n");
			}
		}

		appendSection(sb, "Killed Mutants", report.killedMutants());
		appendSection(sb, "Survived Mutants", report.survivedMutants());
		appendSection(sb, "Invalid Mutants", report.invalidMutants());
		appendSection(sb, "Demonstrated Equivalent Mutants",
				report.equivalentMutants());
		return sb.toString();
	}

	/**
	 * Formats the report as deterministic JSON.
	 *
	 * @param report
	 *            comparison report
	 * @return formatted JSON report
	 */
	public static String formatJson(final MutantSelectionReport report) {
		Objects.requireNonNull(report, "report must not be null");
		final CorpusScope scope = report.corpusScope();
		final SelectorProvenance prov = report.selectorProvenance();
		final StringBuilder sb = new StringBuilder();
		sb.append("{\n");
		sb.append("  \"status\": \"").append(report.status().name())
				.append("\",\n");
		sb.append("  \"passingSelectionResult\": ")
				.append(report.isPassingSelectionResult()).append(",\n");
		sb.append("  \"statusDetail\": ")
				.append(jsonString(report.statusDetail())).append(",\n");
		sb.append("  \"corpusScope\": {\n");
		sb.append("    \"corpusId\": ").append(jsonString(scope.corpusId()))
				.append(",\n");
		sb.append("    \"revision\": ").append(jsonString(scope.revision()))
				.append(",\n");
		sb.append("    \"claimBoundary\": ")
				.append(jsonString(scope.claimBoundary())).append(",\n");
		sb.append("    \"declaredFixtures\": ")
				.append(jsonStringArray(scope.declaredFixtures())).append("\n");
		sb.append("  },\n");
		sb.append("  \"selectorProvenance\": {\n");
		sb.append("    \"selectorName\": ")
				.append(jsonString(prov.selectorName())).append(",\n");
		sb.append("    \"adapterId\": ").append(jsonString(prov.adapterId()))
				.append(",\n");
		sb.append("    \"pinnedVersion\": ")
				.append(jsonString(prov.pinnedVersion())).append(",\n");
		sb.append("    \"observedVersion\": ")
				.append(prov.observedVersion() == null ? "null"
						: jsonString(prov.observedVersion()))
				.append(",\n");
		sb.append("    \"configuration\": ")
				.append(jsonStringMap(prov.configuration())).append("\n");
		sb.append("  },\n");
		sb.append("  \"counts\": {\n");
		sb.append("    \"total\": ").append(report.totalMutants())
				.append(",\n");
		sb.append("    \"killed\": ").append(report.killedCount())
				.append(",\n");
		sb.append("    \"survived\": ").append(report.survivedCount())
				.append(",\n");
		sb.append("    \"invalid\": ").append(report.invalidCount())
				.append(",\n");
		sb.append("    \"demonstratedEquivalent\": ")
				.append(report.equivalentCount()).append(",\n");
		sb.append("    \"misses\": ").append(report.missCount()).append("\n");
		sb.append("  },\n");
		sb.append("  \"misses\": [");
		for (int i = 0; i < report.misses().size(); i++) {
			final SelectionMiss miss = report.misses().get(i);
			if (i > 0) {
				sb.append(',');
			}
			sb.append("\n    {\"mutantId\": ")
					.append(jsonString(miss.mutantId()))
					.append(", \"invocationId\": ")
					.append(jsonString(miss.invocationId()))
					.append(", \"mutantDescription\": ")
					.append(jsonString(miss.mutantDescription())).append('}');
		}
		if (!report.misses().isEmpty()) {
			sb.append("\n  ");
		}
		sb.append("],\n");
		sb.append("  \"mutants\": [");
		for (int i = 0; i < report.entries().size(); i++) {
			final MutantComparisonEntry entry = report.entries().get(i);
			final MutantExecutionResult exec = entry.executionResult();
			final MutantDescriptor m = exec.mutant();
			if (i > 0) {
				sb.append(',');
			}
			sb.append("\n    {\n");
			sb.append("      \"mutantId\": ").append(jsonString(m.mutantId()))
					.append(",\n");
			sb.append("      \"language\": ").append(jsonString(m.language()))
					.append(",\n");
			sb.append("      \"category\": ").append(jsonString(m.category()))
					.append(",\n");
			sb.append("      \"description\": ")
					.append(jsonString(m.description())).append(",\n");
			sb.append("      \"classification\": \"")
					.append(exec.classification().name()).append("\",\n");
			sb.append("      \"selectionAttempted\": ")
					.append(entry.selectionAttempted()).append(",\n");
			sb.append("      \"killingInvocations\": ")
					.append(jsonStringArray(exec.killingInvocations()))
					.append(",\n");
			sb.append("      \"selectedInvocations\": ")
					.append(jsonStringArray(entry.selectedInvocations()))
					.append(",\n");
			sb.append("      \"missedInvocations\": ")
					.append(jsonStringArray(entry.missedInvocations()))
					.append(",\n");
			sb.append("      \"diagnostic\": ")
					.append(jsonString(exec.diagnostic())).append("\n");
			sb.append("    }");
		}
		if (!report.entries().isEmpty()) {
			sb.append("\n  ");
		}
		sb.append("]\n");
		sb.append("}\n");
		return sb.toString();
	}

	private static void appendSection(final StringBuilder sb,
			final String title, final List<MutantComparisonEntry> entries) {
		sb.append(title).append(" (").append(entries.size()).append("):\n");
		if (entries.isEmpty()) {
			sb.append("  <none>\n");
			return;
		}
		for (final MutantComparisonEntry entry : entries) {
			final MutantExecutionResult exec = entry.executionResult();
			final MutantDescriptor m = exec.mutant();
			sb.append("  - ").append(m.mutantId()).append(" [")
					.append(m.language()).append('/').append(m.category())
					.append("]: ").append(m.description());
			if (exec.classification() == MutantClassification.KILLED) {
				sb.append(" | killedBy=").append(exec.killingInvocations());
				if (entry.selectionAttempted()) {
					sb.append(" | selected=")
							.append(entry.selectedInvocations())
							.append(" | missed=")
							.append(entry.missedInvocations());
				} else {
					sb.append(" | selection=SKIPPED");
				}
			} else if (!exec.diagnostic().isEmpty()) {
				sb.append(" | detail=").append(exec.diagnostic());
			}
			sb.append('\n');
		}
	}

	private static String jsonStringArray(final Iterable<String> values) {
		final StringBuilder sb = new StringBuilder("[");
		boolean first = true;
		for (final String value : values) {
			if (!first) {
				sb.append(", ");
			}
			sb.append(jsonString(value));
			first = false;
		}
		sb.append(']');
		return sb.toString();
	}

	private static String jsonStringMap(final Map<String, String> values) {
		final StringBuilder sb = new StringBuilder("{");
		boolean first = true;
		for (final Map.Entry<String, String> entry : values.entrySet()) {
			if (!first) {
				sb.append(", ");
			}
			sb.append(jsonString(entry.getKey())).append(": ")
					.append(jsonString(entry.getValue()));
			first = false;
		}
		sb.append('}');
		return sb.toString();
	}

	private static String jsonString(final String value) {
		final StringBuilder sb = new StringBuilder("\"");
		for (int i = 0; i < value.length(); i++) {
			final char c = value.charAt(i);
			switch (c) {
			case '"':
				sb.append("\\\"");
				break;
			case '\\':
				sb.append("\\\\");
				break;
			case '\n':
				sb.append("\\n");
				break;
			case '\r':
				sb.append("\\r");
				break;
			case '\t':
				sb.append("\\t");
				break;
			default:
				if (c < 0x20) {
					sb.append(String.format("\\u%04x", Integer.valueOf(c)));
				} else {
					sb.append(c);
				}
				break;
			}
		}
		sb.append('"');
		return sb.toString();
	}

}
