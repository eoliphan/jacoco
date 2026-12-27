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
import java.util.HashSet;
import java.util.Set;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.tia.MethodId;

/**
 * Independent reference oracle for {@code STANDARD} binary method and line hits
 * backed solely by stock JaCoCo {@link Analyzer} and {@link CoverageBuilder}.
 */
public final class StockStandardOracle {

	private StockStandardOracle() {
	}

	/**
	 * Binary method and line coverage computed by stock JaCoCo analysis.
	 *
	 * @param hitMethods
	 *            methods with at least one covered instruction
	 * @param hitLines
	 *            source lines with at least one covered instruction
	 */
	public record StockCoverage(Set<MethodId> hitMethods,
			Set<Integer> hitLines) {

		public StockCoverage {
			hitMethods = Set.copyOf(hitMethods);
			hitLines = Set.copyOf(hitLines);
		}
	}

	/**
	 * Evaluates a probe hit vector against original class bytecode using stock
	 * {@link Analyzer} and {@link CoverageBuilder} without invoking any TIA
	 * cache logic.
	 *
	 * @param entry
	 *            corpus entry supplying original bytecode, class ID and class
	 *            name
	 * @param probes
	 *            probe hit vector
	 * @return exact binary method and line hits produced by stock analysis
	 * @throws IOException
	 *             if stock analysis fails to parse the class bytes
	 */
	public static StockCoverage analyze(final CorpusEntry entry,
			final boolean[] probes) throws IOException {
		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(entry.classId(), entry.className(),
				probes.clone()));
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(entry.classBytes(), entry.className());

		if (!builder.getNoMatchClasses().isEmpty()) {
			throw new AssertionError(
					"Stock Analyzer reported class ID mismatch for "
							+ entry.className() + ": "
							+ builder.getNoMatchClasses());
		}

		final Set<MethodId> hitMethods = new HashSet<>();
		final Set<Integer> hitLines = new HashSet<>();
		for (final IClassCoverage cc : builder.getClasses()) {
			for (final IMethodCoverage mc : cc.getMethods()) {
				if (mc.getMethodCounter().getCoveredCount() > 0) {
					hitMethods.add(new MethodId(mc.getName(), mc.getDesc()));
				}
			}
			final int firstLine = cc.getFirstLine();
			final int lastLine = cc.getLastLine();
			if (firstLine != ISourceNode.UNKNOWN_LINE) {
				for (int line = firstLine; line <= lastLine; line++) {
					if (cc.getLine(line).getInstructionCounter()
							.getCoveredCount() > 0) {
						hitLines.add(Integer.valueOf(line));
					}
				}
			}
		}
		return new StockCoverage(hitMethods, hitLines);
	}

}
