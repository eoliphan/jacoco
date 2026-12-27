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

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.ICoverageVisitor;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.tia.CacheStats;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.FilterPolicy;
import org.jacoco.tia.ProbeEvidence;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.ProbeMappingResult;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.infra.Blackhole;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

/**
 * Paired JMH benchmark comparing repeated stock {@link Analyzer} execution
 * against {@link ProbeMappingCache} across 100 and 1,000 populated per-test
 * sessions at representative class and probe hit densities.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class ProbeMappingCacheBenchmark {

	@Param(RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS)
	public String path;

	@Param({ "100", "1000" })
	public int sessionCount;

	@Param({ "10", "100" })
	public int hitClassPercent;

	@Param("25")
	public int probeHitPercent;

	@Param("NONE")
	public String entryProbePolicy;

	private EntryProbePolicy resolvedPolicy;

	private RepeatedAnalysisWorkload workload;

	private ProbeMappingCache warmCache;

	@Setup(Level.Trial)
	public void setup() throws IOException {
		resolvedPolicy = RepeatedAnalysisWorkload
				.parseEntryProbePolicy(entryProbePolicy);
		workload = RepeatedAnalysisWorkload.create(path, resolvedPolicy,
				sessionCount, hitClassPercent, probeHitPercent);

		warmCache = new ProbeMappingCache();
		for (int i = 0; i < workload.corpus.size(); i++) {
			final RepeatedAnalysisWorkload.ClassEntry entry = workload.corpus
					.get(i);
			final ProbeMappingResult result = warmCache.resolve(
					entry.classBytes.bytes, FilterPolicy.STANDARD,
					entry.zeroHitEvidence);
			if (!result.isAvailable()) {
				throw new IllegalStateException(
						"Failed to warm ProbeMappingCache for "
								+ entry.className + ": " + result);
			}
		}
		final CacheStats stats = warmCache.stats();
		if (stats.builds() != workload.corpus.size()) {
			throw new IllegalStateException("Expected " + workload.corpus.size()
					+ " cache builds during warmup, got " + stats.builds());
		}
	}

	RepeatedAnalysisWorkload getWorkload() {
		return workload;
	}

	ProbeMappingCache getWarmCache() {
		return warmCache;
	}

	/**
	 * Measures stock JaCoCo {@link Analyzer} across all configured sessions.
	 */
	@Benchmark
	public int stockRepeatedAnalysis(final Blackhole blackhole)
			throws IOException {
		return runStockRepeatedAnalysis(new ICoverageVisitor() {
			public void visitCoverage(final IClassCoverage coverage) {
				blackhole.consume(coverage);
			}
		});
	}

	/**
	 * Measures steady-state {@link ProbeMappingCache} reuse against a
	 * pre-warmed cache across all configured sessions.
	 */
	@Benchmark
	public int cachedRepeatedAnalysisReuse(final Blackhole blackhole) {
		return runCachedRepeatedAnalysis(warmCache, new ResultConsumer() {
			public void accept(final int sessionIndex, final int classIndex,
					final ProbeMappingResult result) {
				blackhole.consume(result);
			}
		});
	}

	/**
	 * Measures end-to-end {@link ProbeMappingCache} execution starting from a
	 * cold cache (lazy construction on first touch plus reuse on subsequent
	 * sessions).
	 */
	@Benchmark
	public int cachedRepeatedAnalysisCold(final Blackhole blackhole) {
		final ProbeMappingCache coldCache = new ProbeMappingCache();
		final int resolved = runCachedRepeatedAnalysis(coldCache,
				new ResultConsumer() {
					public void accept(final int sessionIndex,
							final int classIndex,
							final ProbeMappingResult result) {
						blackhole.consume(result);
					}
				});
		blackhole.consume(coldCache);
		return resolved;
	}

	int runStockRepeatedAnalysis(final ICoverageVisitor visitor)
			throws IOException {
		int analyzedClasses = 0;
		final RepeatedAnalysisWorkload.SessionWorkload[] sessions = workload.sessions;
		for (int i = 0; i < sessions.length; i++) {
			final RepeatedAnalysisWorkload.SessionWorkload session = sessions[i];
			final Analyzer analyzer = new Analyzer(session.store, visitor);
			final RepeatedAnalysisWorkload.ClassEntry[] classes = session.classes;
			for (int j = 0; j < classes.length; j++) {
				analyzer.analyzeClass(classes[j].classBytes.bytes,
						classes[j].classBytes.location);
				analyzedClasses++;
			}
		}
		return analyzedClasses;
	}

	int runCachedRepeatedAnalysis(final ProbeMappingCache cache,
			final ResultConsumer consumer) {
		int resolvedClasses = 0;
		final RepeatedAnalysisWorkload.SessionWorkload[] sessions = workload.sessions;
		for (int i = 0; i < sessions.length; i++) {
			final RepeatedAnalysisWorkload.SessionWorkload session = sessions[i];
			final RepeatedAnalysisWorkload.ClassEntry[] classes = session.classes;
			final ExecutionData[] executionData = session.executionData;
			for (int j = 0; j < classes.length; j++) {
				final ProbeEvidence evidence = ProbeEvidence.from(
						executionData[j], resolvedPolicy,
						classes[j].fingerprint);
				final ProbeMappingResult result = cache.resolve(
						classes[j].classBytes.bytes, FilterPolicy.STANDARD,
						evidence);
				if (!result.isAvailable()) {
					throw new IllegalStateException(
							"ProbeMappingCache resolution unavailable for "
									+ classes[j].className + ": " + result);
				}
				consumer.accept(i, j, result);
				resolvedClasses++;
			}
		}
		return resolvedClasses;
	}

	interface ResultConsumer {
		void accept(int sessionIndex, int classIndex,
				ProbeMappingResult result);
	}

	public static void main(final String[] args) throws Exception {
		new Runner(new OptionsBuilder() //
				.include(ProbeMappingCacheBenchmark.class.getName()) //
				.mode(Mode.AverageTime) //
				.timeUnit(TimeUnit.MILLISECONDS) //
				.warmupIterations(3) //
				.warmupTime(TimeValue.seconds(1)) //
				.measurementIterations(5) //
				.measurementTime(TimeValue.seconds(1)) //
				.forks(2) //
				.build()).run();
	}

}
