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
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.FilterPolicy;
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
 * Isolated JMH benchmark measuring one-time {@link ProbeMappingCache}
 * construction across all coverable classes in a corpus, separate from
 * repeated-session reuse.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class ProbeMappingCacheConstructionBenchmark {

	@Param(RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS)
	public String path;

	@Param({ "NONE", "SELECTIVE" })
	public String entryProbePolicy;

	private List<RepeatedAnalysisWorkload.ClassEntry> corpus;

	private long corpusTotalBytes;

	private int totalStandardProbes;

	private int totalProbes;

	@Setup(Level.Trial)
	public void setup() throws IOException {
		final EntryProbePolicy policy = RepeatedAnalysisWorkload
				.parseEntryProbePolicy(entryProbePolicy);
		corpus = RepeatedAnalysisWorkload.loadCorpus(path, policy);
		if (corpus.isEmpty()) {
			throw new IllegalStateException(
					"No coverable classes found for path: " + path);
		}
		long bytes = 0L;
		int stdProbes = 0;
		int allProbes = 0;
		for (int i = 0; i < corpus.size(); i++) {
			final RepeatedAnalysisWorkload.ClassEntry entry = corpus.get(i);
			bytes += entry.classBytes.bytes.length;
			stdProbes += entry.standardProbeCount;
			allProbes += entry.totalProbeCount;
		}
		corpusTotalBytes = bytes;
		totalStandardProbes = stdProbes;
		totalProbes = allProbes;
	}

	int getCorpusClassCount() {
		return corpus.size();
	}

	long getCorpusTotalBytes() {
		return corpusTotalBytes;
	}

	int getTotalStandardProbes() {
		return totalStandardProbes;
	}

	int getTotalProbes() {
		return totalProbes;
	}

	/**
	 * Constructs a fresh {@link ProbeMappingCache} and populates one cached
	 * mapping per class in the corpus.
	 */
	@Benchmark
	public ProbeMappingCache buildCache(final Blackhole blackhole) {
		return buildCache(new ProbeMappingCacheBenchmark.ResultConsumer() {
			public void accept(final int sessionIndex, final int classIndex,
					final ProbeMappingResult result) {
				blackhole.consume(result);
			}
		});
	}

	ProbeMappingCache buildCache(
			final ProbeMappingCacheBenchmark.ResultConsumer consumer) {
		final ProbeMappingCache cache = new ProbeMappingCache();
		for (int i = 0; i < corpus.size(); i++) {
			final RepeatedAnalysisWorkload.ClassEntry entry = corpus.get(i);
			final ProbeMappingResult result = cache.resolve(
					entry.classBytes.bytes, FilterPolicy.STANDARD,
					entry.zeroHitEvidence);
			if (!result.isAvailable()) {
				throw new IllegalStateException("Failed to build mapping for "
						+ entry.className + ": " + result);
			}
			consumer.accept(0, i, result);
		}
		return cache;
	}

	public static void main(final String[] args) throws Exception {
		new Runner(new OptionsBuilder() //
				.include(ProbeMappingCacheConstructionBenchmark.class.getName()) //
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
