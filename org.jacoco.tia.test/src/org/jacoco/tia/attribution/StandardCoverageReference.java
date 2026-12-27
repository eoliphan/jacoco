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
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.jacoco.tia.MethodId;

/**
 * Independent reference oracle for standard JaCoCo coverage ({@code STANDARD}
 * filters only), backed solely by stock {@link Analyzer} and
 * {@link CoverageBuilder}. Kept strictly separate from Kotlin inline fragments
 * and per-invocation TIA attribution.
 */
public final class StandardCoverageReference {

	private StandardCoverageReference() {
	}

	/**
	 * Standard coverage result for a single class under upstream filters.
	 *
	 * @param className
	 *            VM internal class name
	 * @param coveredMethods
	 *            methods with at least one covered instruction under standard
	 *            filters
	 * @param coveredLines
	 *            source lines with at least one covered instruction under
	 *            standard filters
	 */
	public record StandardClassCoverage(String className,
			Set<MethodId> coveredMethods, Set<Integer> coveredLines) {

		public StandardClassCoverage {
			Objects.requireNonNull(className, "className must not be null");
			Objects.requireNonNull(coveredMethods,
					"coveredMethods must not be null");
			Objects.requireNonNull(coveredLines,
					"coveredLines must not be null");
			coveredMethods = Set.copyOf(coveredMethods);
			coveredLines = Set.copyOf(coveredLines);
		}
	}

	/**
	 * Analyzes raw runtime probe hits against original class bytes using stock
	 * {@link Analyzer}. Any trailing entry-probe tail beyond the standard probe
	 * prefix is truncated before passing probes to stock {@link Analyzer},
	 * preserving upstream standard-coverage semantics.
	 *
	 * @param className
	 *            VM internal class name
	 * @param originalClassBytes
	 *            original uninstrumented class bytes
	 * @param rawProbes
	 *            raw probe vector captured from the packaged agent
	 * @return standard covered methods and lines
	 * @throws IOException
	 *             if class analysis fails
	 */
	public static StandardClassCoverage analyze(final String className,
			final byte[] originalClassBytes, final boolean[] rawProbes)
			throws IOException {
		Objects.requireNonNull(className, "className must not be null");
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
							+ standardCount + " for " + className);
		}
		final boolean[] standardProbes = Arrays.copyOf(rawProbes,
				standardCount);
		final long classId = CRC64.classId(originalClassBytes);

		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(classId, className, standardProbes));
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(originalClassBytes.clone(), className);

		if (!builder.getNoMatchClasses().isEmpty()) {
			throw new AssertionError(
					"Stock Analyzer reported class ID mismatch for " + className
							+ ": " + builder.getNoMatchClasses());
		}

		final Set<MethodId> methods = new LinkedHashSet<>();
		final Set<Integer> lines = new LinkedHashSet<>();
		for (final IClassCoverage cc : builder.getClasses()) {
			for (final IMethodCoverage mc : cc.getMethods()) {
				if (mc.getMethodCounter().getCoveredCount() > 0) {
					methods.add(new MethodId(mc.getName(), mc.getDesc()));
				}
			}
			final int firstLine = cc.getFirstLine();
			final int lastLine = cc.getLastLine();
			if (firstLine != ISourceNode.UNKNOWN_LINE) {
				for (int line = firstLine; line <= lastLine; line++) {
					if (cc.getLine(line).getInstructionCounter()
							.getCoveredCount() > 0) {
						lines.add(Integer.valueOf(line));
					}
				}
			}
		}
		return new StandardClassCoverage(className, methods, lines);
	}

}
