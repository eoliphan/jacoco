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
package org.jacoco.tia.corpus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import org.jacoco.tia.CacheRuntimeInfo;

/**
 * Immutable discovered corpus with deterministic text and JSON manifest
 * publication.
 */
public final class ValidationCorpus {

	public static final String TEXT_MANIFEST_FILE = "corpus-manifest.txt";
	public static final String JSON_MANIFEST_FILE = "corpus-manifest.json";

	private final Path repoRoot;
	private final List<CorpusEntry> entries;
	private final Map<LanguageGroup, List<CorpusEntry>> entriesByGroup;
	private final Map<String, Integer> compiledModuleCounts;
	private final List<String> uncompiledValidationModules;

	ValidationCorpus(final Path repoRoot, final List<CorpusEntry> entries,
			final Map<LanguageGroup, List<CorpusEntry>> entriesByGroup,
			final Map<String, Integer> compiledModuleCounts,
			final List<String> uncompiledValidationModules) {
		this.repoRoot = Objects.requireNonNull(repoRoot);
		this.entries = List.copyOf(entries);
		final EnumMap<LanguageGroup, List<CorpusEntry>> copyByGroup = new EnumMap<>(
				LanguageGroup.class);
		for (final Map.Entry<LanguageGroup, List<CorpusEntry>> e : entriesByGroup
				.entrySet()) {
			copyByGroup.put(e.getKey(), List.copyOf(e.getValue()));
		}
		this.entriesByGroup = Collections.unmodifiableMap(copyByGroup);
		this.compiledModuleCounts = Collections
				.unmodifiableMap(new TreeMap<>(compiledModuleCounts));
		this.uncompiledValidationModules = List
				.copyOf(uncompiledValidationModules);
	}

	public Path repoRoot() {
		return repoRoot;
	}

	public List<CorpusEntry> entries() {
		return entries;
	}

	public List<CorpusEntry> entriesFor(final LanguageGroup group) {
		return entriesByGroup.getOrDefault(group, List.of());
	}

	public Map<LanguageGroup, List<CorpusEntry>> entriesByGroup() {
		return entriesByGroup;
	}

	public Map<String, Integer> compiledModuleCounts() {
		return compiledModuleCounts;
	}

	public List<String> uncompiledValidationModules() {
		return uncompiledValidationModules;
	}

	public int totalStandardProbes() {
		int total = 0;
		for (final CorpusEntry entry : entries) {
			total += entry.standardProbeCount();
		}
		return total;
	}

	/**
	 * Formats a concise human-readable corpus summary suitable for stdout or CI
	 * step summaries.
	 *
	 * @return formatted summary text
	 */
	public String formatSummary() {
		final CacheRuntimeInfo runtime = CacheRuntimeInfo.current();
		final StringBuilder sb = new StringBuilder();
		sb.append("TIA Differential Corpus Summary\n");
		sb.append("  JDK runtime: ").append(Runtime.version()).append('\n');
		sb.append("  JaCoCo: ").append(runtime.jacocoVersion()).append(" (")
				.append(runtime.jacocoCommit()).append("), ASM: ")
				.append(runtime.asmVersion()).append('\n');
		sb.append("  Total classes: ").append(entries.size())
				.append(", total standard probes: ")
				.append(totalStandardProbes()).append('\n');
		sb.append("  Language groups:\n");
		for (final LanguageGroup group : LanguageGroup.values()) {
			final List<CorpusEntry> groupEntries = entriesFor(group);
			if (!groupEntries.isEmpty()
					|| LanguageGroup.REQUIRED_GROUPS.contains(group)) {
				int groupProbes = 0;
				for (final CorpusEntry entry : groupEntries) {
					groupProbes += entry.standardProbeCount();
				}
				sb.append("    - ").append(group).append(": ")
						.append(groupEntries.size()).append(" classes, ")
						.append(groupProbes).append(" standard probes\n");
			}
		}
		sb.append("  Compiled validation modules:\n");
		for (final Map.Entry<String, Integer> module : compiledModuleCounts
				.entrySet()) {
			sb.append("    - ").append(module.getKey()).append(": ")
					.append(module.getValue()).append(" target classes\n");
		}
		if (!uncompiledValidationModules.isEmpty()) {
			sb.append(
					"  Uncompiled validation modules (not active for this build):\n");
			for (final String module : uncompiledValidationModules) {
				sb.append("    - ").append(module).append('\n');
			}
		}
		return sb.toString();
	}

	/**
	 * Publishes both human-readable ({@value #TEXT_MANIFEST_FILE}) and
	 * structured JSON ({@value #JSON_MANIFEST_FILE}) corpus manifests into the
	 * given directory.
	 *
	 * @param reportDir
	 *            output directory for the published manifest files
	 * @return path to the written text manifest
	 * @throws IOException
	 *             if writing fails
	 */
	public Path publishManifest(final Path reportDir) throws IOException {
		Objects.requireNonNull(reportDir, "reportDir must not be null");
		Files.createDirectories(reportDir);

		final Path textFile = reportDir.resolve(TEXT_MANIFEST_FILE);
		final Path jsonFile = reportDir.resolve(JSON_MANIFEST_FILE);

		Files.writeString(textFile, formatTextManifest(),
				StandardCharsets.UTF_8);
		Files.writeString(jsonFile, formatJsonManifest(),
				StandardCharsets.UTF_8);
		return textFile;
	}

	private String formatTextManifest() {
		final StringBuilder sb = new StringBuilder();
		sb.append(formatSummary());
		sb.append("\nExercised classes (").append(entries.size())
				.append("):\n");
		for (final CorpusEntry entry : entries) {
			sb.append(entry.languageGroup()).append(" | ")
					.append(entry.sourceModule()).append(" | ")
					.append(entry.className()).append(" | classId=")
					.append(Long.toHexString(entry.classId()))
					.append(" | stdProbes=").append(entry.standardProbeCount())
					.append(" | selectiveProbes=")
					.append(entry.selectiveTotalProbeCount()).append('\n');
		}
		return sb.toString();
	}

	private String formatJsonManifest() {
		final CacheRuntimeInfo runtime = CacheRuntimeInfo.current();
		final StringBuilder sb = new StringBuilder();
		sb.append("{\n");
		sb.append("  \"jdkRuntime\": ")
				.append(jsonString(Runtime.version().toString())).append(",\n");
		sb.append("  \"jacocoVersion\": ")
				.append(jsonString(runtime.jacocoVersion())).append(",\n");
		sb.append("  \"jacocoCommit\": ")
				.append(jsonString(runtime.jacocoCommit())).append(",\n");
		sb.append("  \"asmVersion\": ").append(jsonString(runtime.asmVersion()))
				.append(",\n");
		sb.append("  \"totalClasses\": ").append(entries.size()).append(",\n");
		sb.append("  \"totalStandardProbes\": ").append(totalStandardProbes())
				.append(",\n");

		sb.append("  \"languageGroups\": {\n");
		int groupIdx = 0;
		final List<LanguageGroup> listedGroups = entriesByGroup.keySet()
				.stream().toList();
		for (final LanguageGroup group : listedGroups) {
			final List<CorpusEntry> groupEntries = entriesFor(group);
			int groupProbes = 0;
			for (final CorpusEntry entry : groupEntries) {
				groupProbes += entry.standardProbeCount();
			}
			sb.append("    ").append(jsonString(group.name())).append(": { ")
					.append("\"classes\": ").append(groupEntries.size())
					.append(", \"standardProbes\": ").append(groupProbes)
					.append(" }");
			if (++groupIdx < listedGroups.size()) {
				sb.append(',');
			}
			sb.append('\n');
		}
		sb.append("  },\n");

		sb.append("  \"compiledValidationModules\": {\n");
		int modIdx = 0;
		for (final Map.Entry<String, Integer> module : compiledModuleCounts
				.entrySet()) {
			sb.append("    ").append(jsonString(module.getKey())).append(": ")
					.append(module.getValue());
			if (++modIdx < compiledModuleCounts.size()) {
				sb.append(',');
			}
			sb.append('\n');
		}
		sb.append("  },\n");

		sb.append("  \"uncompiledValidationModules\": [");
		for (int i = 0; i < uncompiledValidationModules.size(); i++) {
			if (i > 0) {
				sb.append(", ");
			}
			sb.append(jsonString(uncompiledValidationModules.get(i)));
		}
		sb.append("],\n");

		sb.append("  \"entries\": [\n");
		for (int i = 0; i < entries.size(); i++) {
			final CorpusEntry entry = entries.get(i);
			sb.append("    { \"languageGroup\": ")
					.append(jsonString(entry.languageGroup().name()))
					.append(", \"sourceModule\": ")
					.append(jsonString(entry.sourceModule()))
					.append(", \"className\": ")
					.append(jsonString(entry.className()))
					.append(", \"classId\": ")
					.append(jsonString(Long.toHexString(entry.classId())))
					.append(", \"standardProbeCount\": ")
					.append(entry.standardProbeCount())
					.append(", \"selectiveTotalProbeCount\": ")
					.append(entry.selectiveTotalProbeCount()).append(" }");
			if (i + 1 < entries.size()) {
				sb.append(',');
			}
			sb.append('\n');
		}
		sb.append("  ]\n");
		sb.append("}\n");
		return sb.toString();
	}

	private static String jsonString(final String value) {
		final StringBuilder sb = new StringBuilder(value.length() + 2);
		sb.append('"');
		for (int i = 0; i < value.length(); i++) {
			final char c = value.charAt(i);
			switch (c) {
			case '"' -> sb.append("\\\"");
			case '\\' -> sb.append("\\\\");
			case '\b' -> sb.append("\\b");
			case '\f' -> sb.append("\\f");
			case '\n' -> sb.append("\\n");
			case '\r' -> sb.append("\\r");
			case '\t' -> sb.append("\\t");
			default -> {
				if (c < 0x20) {
					sb.append(String.format("\\u%04x", Integer.valueOf(c)));
				} else {
					sb.append(c);
				}
			}
			}
		}
		sb.append('"');
		return sb.toString();
	}

}
