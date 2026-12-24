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
package org.jacoco.core.analysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;

import org.junit.Test;

/**
 * Verification tests for {@link RepeatedAnalysisBenchmark}.
 */
public class RepeatedAnalysisBenchmarkTest {

	@Test
	public void default_classpath_corpus_analyzes_100_sessions_deterministically()
			throws Exception {
		final RepeatedAnalysisBenchmark benchmark = new RepeatedAnalysisBenchmark();
		benchmark.path = RepeatedAnalysisBenchmark.CLASSPATH_CORE_CORPUS;
		benchmark.sessionCount = 100;
		benchmark.hitClassPercent = 10;
		benchmark.setup();

		assertTrue(
				"Expected > 150 coverable classes in core corpus, got "
						+ benchmark.getCorpusClassCount(),
				benchmark.getCorpusClassCount() > 150);
		assertTrue(benchmark.getCorpusTotalBytes() > 100000L);

		final SummaryVisitor first = new SummaryVisitor();
		final int analyzedFirst = benchmark.analyzeRepeatedSessions(first);

		final SummaryVisitor second = new SummaryVisitor();
		final int analyzedSecond = benchmark.analyzeRepeatedSessions(second);

		assertEquals(analyzedFirst, analyzedSecond);
		assertEquals(first.classes, analyzedFirst);
		assertEquals(first.coveredInstructions, second.coveredInstructions);
		assertEquals(first.coveredLines, second.coveredLines);
		assertEquals(first.coveredMethods, second.coveredMethods);
		assertEquals(first.coveredBranches, second.coveredBranches);
		assertEquals(0, first.noMatchClasses);
		assertTrue("Expected > 1000 analyzed classes across 100 sessions",
				analyzedFirst > 1000);
		assertTrue(first.coveredInstructions > 0);
		assertTrue(first.coveredLines > 0);
		assertTrue(first.coveredMethods > 0);
		assertTrue(first.coveredBranches > 0);
	}

	@Test
	public void setup_supports_1000_sessions_and_full_hit_density()
			throws Exception {
		final RepeatedAnalysisBenchmark benchmark = new RepeatedAnalysisBenchmark();
		benchmark.path = RepeatedAnalysisBenchmark.CLASSPATH_CORE_CORPUS;
		benchmark.sessionCount = 1000;
		benchmark.hitClassPercent = 100;
		benchmark.setup();

		assertEquals(1000, benchmark.getSessionCount());
		assertEquals(benchmark.getCorpusClassCount(),
				benchmark.getClassesPerSession());
	}

	@Test
	public void explicit_filesystem_path_loads_and_analyzes_sessions()
			throws Exception {
		final String codeSourcePath = new File(Analyzer.class
				.getProtectionDomain().getCodeSource().getLocation().toURI())
				.getPath();
		final RepeatedAnalysisBenchmark benchmark = new RepeatedAnalysisBenchmark();
		benchmark.path = codeSourcePath;
		benchmark.sessionCount = 5;
		benchmark.hitClassPercent = 10;
		benchmark.setup();

		assertTrue(benchmark.getCorpusClassCount() > 150);
		final SummaryVisitor visitor = new SummaryVisitor();
		final int analyzed = benchmark.analyzeRepeatedSessions(visitor);
		assertEquals(5 * benchmark.getClassesPerSession(), analyzed);
		assertEquals(analyzed, visitor.classes);
		assertTrue(visitor.coveredInstructions > 0);
	}

	private static final class SummaryVisitor implements ICoverageVisitor {

		int classes;
		int noMatchClasses;
		int coveredInstructions;
		int coveredBranches;
		int coveredLines;
		int coveredMethods;

		public void visitCoverage(final IClassCoverage coverage) {
			classes++;
			if (coverage.isNoMatch()) {
				noMatchClasses++;
			}
			coveredInstructions += coverage.getInstructionCounter()
					.getCoveredCount();
			coveredBranches += coverage.getBranchCounter().getCoveredCount();
			coveredLines += coverage.getLineCounter().getCoveredCount();
			coveredMethods += coverage.getMethodCounter().getCoveredCount();
		}

	}

}
