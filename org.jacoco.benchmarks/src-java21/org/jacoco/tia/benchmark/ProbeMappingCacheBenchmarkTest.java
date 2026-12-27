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
package org.jacoco.tia.benchmark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.ICoverageVisitor;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.tia.CacheStats;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.MethodId;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.ProbeMappingResult;
import org.junit.Test;

/**
 * Verification tests for {@link ProbeMappingCacheBenchmark},
 * {@link ProbeMappingCacheConstructionBenchmark}, and
 * {@link ProbeMappingCacheMemoryReport}.
 */
public class ProbeMappingCacheBenchmarkTest {

	@Test
	public void cached_reuse_and_cold_match_stock_method_and_line_hits_exactly()
			throws Exception {
		final ProbeMappingCacheBenchmark benchmark = new ProbeMappingCacheBenchmark();
		benchmark.path = RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS;
		benchmark.sessionCount = 10;
		benchmark.hitClassPercent = 100;
		benchmark.probeHitPercent = 25;
		benchmark.entryProbePolicy = "NONE";
		benchmark.setup();

		final int corpusClasses = benchmark.getWorkload().corpus.size();
		assertTrue("Expected > 150 coverable classes, got " + corpusClasses,
				corpusClasses > 150);

		final List<ClassHitSummary> stockResults = new ArrayList<ClassHitSummary>();
		final int stockCount = benchmark
				.runStockRepeatedAnalysis(new ICoverageVisitor() {
					public void visitCoverage(final IClassCoverage coverage) {
						assertEquals(false, coverage.isNoMatch());
						stockResults.add(fromStockCoverage(coverage));
					}
				});

		final List<ClassHitSummary> warmResults = new ArrayList<ClassHitSummary>();
		final int warmCount = benchmark.runCachedRepeatedAnalysis(
				benchmark.getWarmCache(),
				new ProbeMappingCacheBenchmark.ResultConsumer() {
					public void accept(final int sessionIndex,
							final int classIndex,
							final ProbeMappingResult result) {
						assertTrue("Expected Resolved result",
								result instanceof ProbeMappingResult.Resolved);
						warmResults.add(fromCachedResult(
								(ProbeMappingResult.Resolved) result));
					}
				});

		final ProbeMappingCache coldCache = new ProbeMappingCache();
		final List<ClassHitSummary> coldResults = new ArrayList<ClassHitSummary>();
		final int coldCount = benchmark.runCachedRepeatedAnalysis(coldCache,
				new ProbeMappingCacheBenchmark.ResultConsumer() {
					public void accept(final int sessionIndex,
							final int classIndex,
							final ProbeMappingResult result) {
						assertTrue("Expected Resolved result",
								result instanceof ProbeMappingResult.Resolved);
						coldResults.add(fromCachedResult(
								(ProbeMappingResult.Resolved) result));
					}
				});

		final int expectedTotal = 10 * corpusClasses;
		assertEquals(expectedTotal, stockCount);
		assertEquals(expectedTotal, warmCount);
		assertEquals(expectedTotal, coldCount);
		assertEquals(stockResults, warmResults);
		assertEquals(stockResults, coldResults);

		final CacheStats warmStats = benchmark.getWarmCache().stats();
		assertEquals(corpusClasses, warmStats.builds());
		assertEquals(expectedTotal, warmStats.hits());
		assertEquals(0L, warmStats.stockFallbacks());

		final CacheStats coldStats = coldCache.stats();
		assertEquals(corpusClasses, coldStats.builds());
		assertEquals(expectedTotal - corpusClasses, coldStats.hits());
		assertEquals(0L, coldStats.stockFallbacks());
	}

	@Test
	public void selective_entry_probes_preserve_standard_parity_and_record_entered_methods_across_hit_densities()
			throws Exception {
		final int[] probeHitPercents = new int[] { 5, 25, 75 };
		for (int p = 0; p < probeHitPercents.length; p++) {
			final ProbeMappingCacheBenchmark benchmark = new ProbeMappingCacheBenchmark();
			benchmark.path = RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS;
			benchmark.sessionCount = 5;
			benchmark.hitClassPercent = 100;
			benchmark.probeHitPercent = probeHitPercents[p];
			benchmark.entryProbePolicy = "SELECTIVE";
			benchmark.setup();

			final List<ClassHitSummary> stockResults = new ArrayList<ClassHitSummary>();
			benchmark.runStockRepeatedAnalysis(new ICoverageVisitor() {
				public void visitCoverage(final IClassCoverage coverage) {
					assertEquals(false, coverage.isNoMatch());
					stockResults.add(fromStockCoverage(coverage));
				}
			});

			final List<ClassHitSummary> warmResults = new ArrayList<ClassHitSummary>();
			final long[] totalEntered = new long[1];
			benchmark.runCachedRepeatedAnalysis(benchmark.getWarmCache(),
					new ProbeMappingCacheBenchmark.ResultConsumer() {
						public void accept(final int sessionIndex,
								final int classIndex,
								final ProbeMappingResult result) {
							assertTrue("Expected Resolved result",
									result instanceof ProbeMappingResult.Resolved);
							final ProbeMappingResult.Resolved resolved = (ProbeMappingResult.Resolved) result;
							assertTrue("Expected entryEvidenceAvailable=true",
									resolved.entryEvidenceAvailable());
							totalEntered[0] += resolved.enteredMethods().size();
							warmResults.add(fromCachedResult(resolved));
						}
					});

			assertEquals(
					"Standard method/line hits must match stock under SELECTIVE at probeHitPercent="
							+ probeHitPercents[p],
					stockResults, warmResults);
			assertTrue(
					"Expected positive enteredMethods under SELECTIVE at probeHitPercent="
							+ probeHitPercents[p],
					totalEntered[0] > 0L);
			assertEquals(0L, benchmark.getWarmCache().stats().stockFallbacks());
		}
	}

	@Test
	public void setup_supports_100_and_1000_sessions_across_representative_hit_densities()
			throws Exception {
		final int[] sessionCounts = new int[] { 100, 1000 };
		final int[] classPercents = new int[] { 10, 100 };
		final int[] probePercents = new int[] { 5, 25, 75, 100 };

		for (int s = 0; s < sessionCounts.length; s++) {
			for (int c = 0; c < classPercents.length; c++) {
				final RepeatedAnalysisWorkload workload = RepeatedAnalysisWorkload
						.create(RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS,
								EntryProbePolicy.NONE, sessionCounts[s],
								classPercents[c], 25);
				assertEquals(sessionCounts[s], workload.sessions.length);
				if (classPercents[c] == 100) {
					assertEquals(workload.corpus.size(),
							workload.classesPerSession);
				} else {
					assertTrue(workload.classesPerSession > 0);
					assertTrue(workload.classesPerSession < workload.corpus
							.size());
				}
			}
		}

		long prevHits = 0L;
		for (int p = 0; p < probePercents.length; p++) {
			final RepeatedAnalysisWorkload workload = RepeatedAnalysisWorkload
					.create(RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS,
							EntryProbePolicy.NONE, 10, 10, probePercents[p]);
			assertTrue(workload.totalHitProbesAcrossSessions > prevHits);
			prevHits = workload.totalHitProbesAcrossSessions;
		}
	}

	@Test
	public void cache_construction_benchmark_builds_all_classes_for_none_and_selective()
			throws Exception {
		final ProbeMappingCacheConstructionBenchmark noneBenchmark = new ProbeMappingCacheConstructionBenchmark();
		noneBenchmark.path = RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS;
		noneBenchmark.entryProbePolicy = "NONE";
		noneBenchmark.setup();

		final ProbeMappingCacheBenchmark.ResultConsumer noop = new ProbeMappingCacheBenchmark.ResultConsumer() {
			public void accept(final int sessionIndex, final int classIndex,
					final ProbeMappingResult result) {
				assertTrue(result.isAvailable());
			}
		};
		assertTrue(noneBenchmark.getCorpusTotalBytes() > 100000L);
		assertTrue(noneBenchmark.getTotalStandardProbes() > 0);
		final ProbeMappingCache builtNone = noneBenchmark.buildCache(noop);
		assertEquals(noneBenchmark.getCorpusClassCount(),
				builtNone.stats().builds());
		assertEquals(0L, builtNone.stats().hits());
		assertEquals(0L, builtNone.stats().stockFallbacks());

		final ProbeMappingCacheConstructionBenchmark selectiveBenchmark = new ProbeMappingCacheConstructionBenchmark();
		selectiveBenchmark.path = RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS;
		selectiveBenchmark.entryProbePolicy = "SELECTIVE";
		selectiveBenchmark.setup();

		assertEquals(noneBenchmark.getCorpusClassCount(),
				selectiveBenchmark.getCorpusClassCount());
		assertEquals(noneBenchmark.getTotalStandardProbes(),
				selectiveBenchmark.getTotalStandardProbes());
		assertTrue(selectiveBenchmark.getTotalProbes() > noneBenchmark
				.getTotalProbes());

		final ProbeMappingCache builtSelective = selectiveBenchmark
				.buildCache(noop);
		assertEquals(selectiveBenchmark.getCorpusClassCount(),
				builtSelective.stats().builds());
		assertEquals(0L, builtSelective.stats().hits());
		assertEquals(0L, builtSelective.stats().stockFallbacks());
	}

	@Test
	public void memory_report_measures_positive_per_class_footprint()
			throws Exception {
		final ProbeMappingCacheMemoryReport.MemorySnapshot noneSnapshot = ProbeMappingCacheMemoryReport
				.measure(RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS,
						EntryProbePolicy.NONE);
		assertTrue(noneSnapshot.classCount > 150);
		assertTrue(noneSnapshot.netEntriesBytes > 0L);
		assertTrue(noneSnapshot.bytesPerClass() > 100.0);
		assertEquals(noneSnapshot.classCount, noneSnapshot.stats.builds());
		assertEquals(0L, noneSnapshot.stats.stockFallbacks());
		assertTrue(
				noneSnapshot.formatReport().contains("Mean memory per class"));

		final ProbeMappingCacheMemoryReport.MemorySnapshot selectiveSnapshot = ProbeMappingCacheMemoryReport
				.measure(RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS,
						EntryProbePolicy.SELECTIVE);
		assertEquals(noneSnapshot.classCount, selectiveSnapshot.classCount);
		assertTrue(selectiveSnapshot.totalProbes > noneSnapshot.totalProbes);
		assertTrue(
				selectiveSnapshot.netEntriesBytes >= noneSnapshot.netEntriesBytes);
		assertEquals(selectiveSnapshot.classCount,
				selectiveSnapshot.stats.builds());
		assertEquals(0L, selectiveSnapshot.stats.stockFallbacks());
	}

	private static ClassHitSummary fromStockCoverage(
			final IClassCoverage coverage) {
		final Set<MethodId> hitMethods = new HashSet<MethodId>();
		for (final IMethodCoverage method : coverage.getMethods()) {
			if (method.getMethodCounter().getCoveredCount() > 0) {
				hitMethods
						.add(new MethodId(method.getName(), method.getDesc()));
			}
		}
		final Set<Integer> hitLines = new HashSet<Integer>();
		final int firstLine = coverage.getFirstLine();
		final int lastLine = coverage.getLastLine();
		if (firstLine != ISourceNode.UNKNOWN_LINE) {
			for (int line = firstLine; line <= lastLine; line++) {
				if (coverage.getLine(line).getInstructionCounter()
						.getCoveredCount() > 0) {
					hitLines.add(Integer.valueOf(line));
				}
			}
		}
		return new ClassHitSummary(coverage.getName(), hitMethods, hitLines);
	}

	private static ClassHitSummary fromCachedResult(
			final ProbeMappingResult.Resolved resolved) {
		return new ClassHitSummary(resolved.identity().className(),
				resolved.hitMethods(), resolved.hitLines());
	}

	private static final class ClassHitSummary {

		final String className;
		final Set<MethodId> hitMethods;
		final Set<Integer> hitLines;

		ClassHitSummary(final String className, final Set<MethodId> hitMethods,
				final Set<Integer> hitLines) {
			this.className = className;
			this.hitMethods = hitMethods;
			this.hitLines = hitLines;
		}

		@Override
		public boolean equals(final Object obj) {
			if (!(obj instanceof ClassHitSummary)) {
				return false;
			}
			final ClassHitSummary other = (ClassHitSummary) obj;
			return className.equals(other.className)
					&& hitMethods.equals(other.hitMethods)
					&& hitLines.equals(other.hitLines);
		}

		@Override
		public int hashCode() {
			int result = className.hashCode();
			result = 31 * result + hitMethods.hashCode();
			result = 31 * result + hitLines.hashCode();
			return result;
		}

		@Override
		public String toString() {
			return className + "[methods=" + hitMethods.size() + ", lines="
					+ hitLines.size() + "]";
		}

	}

}
