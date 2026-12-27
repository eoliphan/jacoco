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
package org.jacoco.tia.attribution;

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
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;

/**
 * Independent reference oracle for Kotlin SMAP inline fragments backed solely
 * by stock {@link Analyzer} pre-filter fragment records. Kept strictly separate
 * from standard filtered coverage ({@link StandardCoverageReference}) and
 * per-invocation TIA attribution ({@link AttributionCorpusVerifier}).
 */
public final class KotlinFragmentReference {

	private KotlinFragmentReference() {
	}

	/**
	 * Kotlin SMAP inline fragment coverage extracted independently from stock
	 * analysis for one calling class.
	 *
	 * @param callerClassName
	 *            VM internal class name of the calling class containing inlined
	 *            bytecode
	 * @param fragmentsByDeclaringClass
	 *            immutable map from declaring VM class name to covered original
	 *            source line numbers
	 */
	public record FragmentCoverage(String callerClassName,
			Map<String, Set<Integer>> fragmentsByDeclaringClass) {

		public FragmentCoverage {
			Objects.requireNonNull(callerClassName,
					"callerClassName must not be null");
			Objects.requireNonNull(fragmentsByDeclaringClass,
					"fragmentsByDeclaringClass must not be null");
			final Map<String, Set<Integer>> copy = new LinkedHashMap<>();
			for (final Map.Entry<String, Set<Integer>> entry : fragmentsByDeclaringClass
					.entrySet()) {
				copy.put(entry.getKey(), Set.copyOf(entry.getValue()));
			}
			fragmentsByDeclaringClass = Collections.unmodifiableMap(copy);
		}
	}

	/**
	 * Extracts pre-filter Kotlin SMAP inline fragments directly via stock
	 * {@link Analyzer} without consulting {@code ProbeMappingCache} or any TIA
	 * collector state.
	 *
	 * @param callerClassName
	 *            VM internal class name of the calling class
	 * @param originalClassBytes
	 *            original uninstrumented class bytes of the calling class
	 * @param rawProbes
	 *            raw probe vector captured from the packaged agent
	 * @return independent fragment reference keyed by declaring VM class name
	 * @throws IOException
	 *             if class analysis fails
	 */
	public static FragmentCoverage analyze(final String callerClassName,
			final byte[] originalClassBytes, final boolean[] rawProbes)
			throws IOException {
		Objects.requireNonNull(callerClassName,
				"callerClassName must not be null");
		Objects.requireNonNull(originalClassBytes,
				"originalClassBytes must not be null");
		Objects.requireNonNull(rawProbes, "rawProbes must not be null");

		final int standardCount = ProbeCounter
				.count(InstrSupport.classReaderFor(originalClassBytes),
						EntryProbePolicy.NONE)
				.getCount();
		if (rawProbes.length < standardCount) {
			throw new IllegalArgumentException(
					"rawProbes length " + rawProbes.length
							+ " is shorter than standard probe count "
							+ standardCount + " for " + callerClassName);
		}
		final boolean[] standardProbes = Arrays.copyOf(rawProbes,
				standardCount);
		final long classId = CRC64.classId(originalClassBytes);

		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(classId, callerClassName, standardProbes));
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(originalClassBytes.clone(), callerClassName);

		if (!builder.getNoMatchClasses().isEmpty()) {
			throw new AssertionError(
					"Stock Analyzer reported class ID mismatch for "
							+ callerClassName + ": "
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
									+ callerClassName);
				}
				final int first = fragment.getFirstLine();
				final int last = fragment.getLastLine();
				if (first != ISourceNode.UNKNOWN_LINE) {
					for (int line = first; line <= last; line++) {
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
		return new FragmentCoverage(callerClassName, fragments);
	}

}
