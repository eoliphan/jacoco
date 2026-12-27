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
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.internal.analysis.ClassCoverageImpl;
import org.jacoco.core.internal.analysis.SourceNodeImpl;

/**
 * Independent reference oracle for pre-filter Kotlin SMAP inline fragments
 * backed solely by stock JaCoCo {@link Analyzer} and {@link CoverageBuilder}.
 * <p>
 * Kept strictly separate from {@link StockStandardOracle} filtered method and
 * line coverage so filtered line results cannot hide inline fragment defects.
 */
public final class StockKotlinFragmentOracle {

	private StockKotlinFragmentOracle() {
	}

	/**
	 * Pre-filter Kotlin SMAP inline fragment hits computed independently by
	 * stock JaCoCo analysis.
	 *
	 * @param hitFragments
	 *            immutable map from declaring VM class name to immutable
	 *            non-empty set of covered original source line numbers
	 */
	public record FragmentCoverage(Map<String, Set<Integer>> hitFragments) {

		public FragmentCoverage {
			Objects.requireNonNull(hitFragments,
					"hitFragments must not be null");
			final Map<String, Set<Integer>> copy = new LinkedHashMap<>();
			for (final Map.Entry<String, Set<Integer>> entry : hitFragments
					.entrySet()) {
				copy.put(entry.getKey(), Set.copyOf(entry.getValue()));
			}
			hitFragments = Collections.unmodifiableMap(copy);
		}
	}

	/**
	 * Evaluates a probe hit vector against original class bytecode using stock
	 * {@link Analyzer} and extracts only pre-filter SMAP inline fragments
	 * without consulting {@code ProbeMappingCache} or filtered line coverage.
	 *
	 * @param entry
	 *            corpus entry supplying original bytecode, class ID and class
	 *            name
	 * @param rawProbes
	 *            probe hit vector (either standard-only or extended with a
	 *            method-entry tail; only the standard prefix is passed to stock
	 *            analysis)
	 * @return independent pre-filter Kotlin inline fragment hits
	 * @throws IOException
	 *             if stock analysis fails to parse the class bytes
	 */
	public static FragmentCoverage analyze(final CorpusEntry entry,
			final boolean[] rawProbes) throws IOException {
		Objects.requireNonNull(entry, "entry must not be null");
		Objects.requireNonNull(rawProbes, "rawProbes must not be null");

		final int standardCount = entry.standardProbeCount();
		if (rawProbes.length < standardCount) {
			throw new IllegalArgumentException(
					"rawProbes length " + rawProbes.length
							+ " is shorter than standard probe count "
							+ standardCount + " for " + entry.className());
		}
		final boolean[] standardProbes = Arrays.copyOf(rawProbes,
				standardCount);

		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(entry.classId(), entry.className(),
				standardProbes));
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(entry.classBytes(), entry.className());

		if (!builder.getNoMatchClasses().isEmpty()) {
			throw new AssertionError(
					"Stock Analyzer reported class ID mismatch for "
							+ entry.className() + ": "
							+ builder.getNoMatchClasses());
		}

		final Map<String, Set<Integer>> fragments = new LinkedHashMap<>();
		for (final IClassCoverage cc : builder.getClasses()) {
			for (final SourceNodeImpl fragment : ((ClassCoverageImpl) cc)
					.getFragments()) {
				final String declaringClass = fragment.getName();
				if (declaringClass == null || declaringClass.isEmpty()) {
					throw new AssertionError(
							"Malformed Kotlin fragment with empty declaring class in "
									+ entry.className());
				}
				final int firstLine = fragment.getFirstLine();
				final int lastLine = fragment.getLastLine();
				if (firstLine != ISourceNode.UNKNOWN_LINE) {
					for (int line = firstLine; line <= lastLine; line++) {
						if (fragment.getLine(line).getInstructionCounter()
								.getCoveredCount() > 0) {
							fragments
									.computeIfAbsent(declaringClass,
											k -> new LinkedHashSet<>())
									.add(Integer.valueOf(line));
						}
					}
				}
			}
		}
		return new FragmentCoverage(fragments);
	}

	/**
	 * Determines via stock analysis of the full standard probe vector whether
	 * the given corpus entry carries any pre-filter Kotlin SMAP inline
	 * fragments.
	 *
	 * @param entry
	 *            corpus entry to inspect
	 * @return {@code true} if stock analysis yields at least one inline
	 *         fragment line
	 * @throws IOException
	 *             if stock analysis fails to parse the class bytes
	 */
	public static boolean hasInlineFragments(final CorpusEntry entry)
			throws IOException {
		final boolean[] allHits = new boolean[entry.standardProbeCount()];
		Arrays.fill(allHits, true);
		return !analyze(entry, allHits).hitFragments().isEmpty();
	}

}
