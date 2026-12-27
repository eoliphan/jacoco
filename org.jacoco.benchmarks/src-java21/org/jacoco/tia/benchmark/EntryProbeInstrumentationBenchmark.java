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
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.IProbeLayoutObserver;
import org.jacoco.core.internal.flow.ProbeLayoutInfo;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.SystemPropertiesRuntime;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.benchmark.forked.SyntheticServiceJarBuilder;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.infra.Blackhole;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

/**
 * Paired JMH benchmark measuring class-loading bytecode instrumentation
 * overhead for two-pass selective method-entry probes
 * ({@code entryprobes=true}) against stock single-pass instrumentation
 * ({@code entryprobes=false}), both with and without runtime
 * {@link ProbeLayoutInfo} fingerprinting.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class EntryProbeInstrumentationBenchmark {

	static final String CORPUS_CORE = "CORE";

	static final String CORPUS_SYNTHETIC_512 = "SYNTHETIC_512";

	private static final int SYNTHETIC_MODULE_COUNT = 512;

	@Param({ CORPUS_CORE, CORPUS_SYNTHETIC_512 })
	public String corpus;

	private ClassInput[] inputs;

	private int interfaceCount;

	private long rawBytes;

	private int standardProbes;

	private int entryProbes;

	private SystemPropertiesRuntime runtime;

	private Instrumenter stockInstrumenter;

	private Instrumenter twoPassInstrumenter;

	@Setup(Level.Trial)
	public void setup() throws Exception {
		loadCorpusInputs(corpus);
		runtime = new SystemPropertiesRuntime();
		stockInstrumenter = new Instrumenter(runtime);
		stockInstrumenter.setEntryProbes(false);
		twoPassInstrumenter = new Instrumenter(runtime);
		twoPassInstrumenter.setEntryProbes(true);
	}

	@TearDown(Level.Trial)
	public void tearDown() {
		if (runtime != null) {
			runtime.shutdown();
			runtime = null;
		}
	}

	private void loadCorpusInputs(final String corpusName) throws IOException {
		if (CORPUS_CORE.equals(corpusName)) {
			final List<RepeatedAnalysisWorkload.ClassEntry> entries = RepeatedAnalysisWorkload
					.loadCorpus(RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS,
							EntryProbePolicy.SELECTIVE);
			if (entries.isEmpty()) {
				throw new IllegalStateException(
						"No coverable classes found for corpus: " + corpusName);
			}
			inputs = new ClassInput[entries.size()];
			int interfaces = 0;
			long bytes = 0L;
			int std = 0;
			int entry = 0;
			for (int i = 0; i < entries.size(); i++) {
				final RepeatedAnalysisWorkload.ClassEntry e = entries.get(i);
				final byte[] raw = e.classBytes.bytes;
				final ClassReader reader = InstrSupport.classReaderFor(raw);
				if ((reader.getAccess() & Opcodes.ACC_INTERFACE) != 0) {
					interfaces++;
				}
				inputs[i] = new ClassInput(e.classId, e.className, raw);
				bytes += raw.length;
				std += e.standardProbeCount;
				entry += (e.totalProbeCount - e.standardProbeCount);
			}
			interfaceCount = interfaces;
			rawBytes = bytes;
			standardProbes = std;
			entryProbes = entry;
		} else if (CORPUS_SYNTHETIC_512.equals(corpusName)) {
			inputs = new ClassInput[SYNTHETIC_MODULE_COUNT];
			int interfaces = 0;
			long bytes = 0L;
			int std = 0;
			int entry = 0;
			for (int i = 0; i < SYNTHETIC_MODULE_COUNT; i++) {
				final byte[] raw = SyntheticServiceJarBuilder
						.generateClassBytes(i);
				final ClassReader reader = InstrSupport.classReaderFor(raw);
				if ((reader.getAccess() & Opcodes.ACC_INTERFACE) != 0) {
					interfaces++;
				}
				final ProbeCounter counter = ProbeCounter.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
				final long classId = CRC64.classId(raw);
				final String className = reader.getClassName();
				inputs[i] = new ClassInput(classId, className, raw);
				bytes += raw.length;
				std += counter.getStandardCount();
				entry += counter.getEntryCount();
			}
			interfaceCount = interfaces;
			rawBytes = bytes;
			standardProbes = std;
			entryProbes = entry;
		} else {
			throw new IllegalArgumentException("Unknown corpus: " + corpusName);
		}
	}

	long getClassId(final int index) {
		return inputs[index].classId;
	}

	/**
	 * Measures stock single-pass instrumentation ({@code entryprobes=false}, no
	 * layout observer).
	 */
	@Benchmark
	public long stockSinglePass(final Blackhole blackhole) throws IOException {
		long totalBytes = 0L;
		for (int i = 0; i < inputs.length; i++) {
			final ClassInput input = inputs[i];
			final byte[] instrumented = stockInstrumenter
					.instrument(input.bytes, input.className);
			totalBytes += instrumented.length;
			blackhole.consume(instrumented);
		}
		return totalBytes;
	}

	/**
	 * Measures single-pass instrumentation with runtime {@link ProbeLayoutInfo}
	 * fingerprinting ({@code entryprobes=false}, matching
	 * {@code CoverageTransformer} in #46).
	 */
	@Benchmark
	public long singlePassWithFingerprint(final Blackhole blackhole)
			throws IOException {
		final RuntimeData data = new RuntimeData();
		final Instrumenter instrumenter = createInstrumenter(false, data);
		long totalBytes = 0L;
		for (int i = 0; i < inputs.length; i++) {
			final ClassInput input = inputs[i];
			final byte[] instrumented = instrumenter.instrument(input.bytes,
					input.className);
			totalBytes += instrumented.length;
			blackhole.consume(instrumented);
		}
		blackhole.consume(data);
		return totalBytes;
	}

	/**
	 * Measures two-pass selective method-entry instrumentation
	 * ({@code entryprobes=true}, no layout observer), isolating the
	 * {@link ProbeCounter} pre-pass and tail entry-probe emission cost.
	 */
	@Benchmark
	public long twoPassEntryProbes(final Blackhole blackhole)
			throws IOException {
		long totalBytes = 0L;
		for (int i = 0; i < inputs.length; i++) {
			final ClassInput input = inputs[i];
			final byte[] instrumented = twoPassInstrumenter
					.instrument(input.bytes, input.className);
			totalBytes += instrumented.length;
			blackhole.consume(instrumented);
		}
		return totalBytes;
	}

	/**
	 * Measures two-pass selective method-entry instrumentation with runtime
	 * {@link ProbeLayoutInfo} fingerprinting ({@code entryprobes=true},
	 * matching {@code CoverageTransformer} in #54).
	 */
	@Benchmark
	public long twoPassEntryProbesWithFingerprint(final Blackhole blackhole)
			throws IOException {
		final RuntimeData data = new RuntimeData();
		final Instrumenter instrumenter = createInstrumenter(true, data);
		long totalBytes = 0L;
		for (int i = 0; i < inputs.length; i++) {
			final ClassInput input = inputs[i];
			final byte[] instrumented = instrumenter.instrument(input.bytes,
					input.className);
			totalBytes += instrumented.length;
			blackhole.consume(instrumented);
		}
		blackhole.consume(data);
		return totalBytes;
	}

	long runInstrumentation(final boolean enableEntryProbes,
			final RuntimeData layoutTarget, final Consumer<byte[]> consumer)
			throws IOException {
		final Instrumenter instrumenter = createInstrumenter(enableEntryProbes,
				layoutTarget);
		long totalBytes = 0L;
		for (int i = 0; i < inputs.length; i++) {
			final ClassInput input = inputs[i];
			final byte[] instrumented = instrumenter.instrument(input.bytes,
					input.className);
			totalBytes += instrumented.length;
			if (consumer != null) {
				consumer.accept(instrumented);
			}
		}
		return totalBytes;
	}

	CorpusStats measureCorpusStats() throws IOException {
		final long singleBytes = runInstrumentation(false, null, null);
		final long twoBytes = runInstrumentation(true, null, null);
		return new CorpusStats(corpus, inputs.length, interfaceCount, rawBytes,
				singleBytes, twoBytes, standardProbes, entryProbes);
	}

	private Instrumenter createInstrumenter(final boolean enableEntryProbes,
			final RuntimeData layoutTarget) {
		final Instrumenter instrumenter = new Instrumenter(runtime);
		instrumenter.setEntryProbes(enableEntryProbes);
		if (layoutTarget != null) {
			instrumenter.setProbeLayoutObserver(new IProbeLayoutObserver() {
				public void onProbeLayout(final ProbeLayoutInfo layout) {
					layoutTarget.recordProbeLayout(layout);
				}
			});
		}
		return instrumenter;
	}

	static final class ClassInput {

		final long classId;
		final String className;
		final byte[] bytes;

		ClassInput(final long classId, final String className,
				final byte[] bytes) {
			this.classId = classId;
			this.className = className;
			this.bytes = bytes;
		}

	}

	static final class CorpusStats {

		final String corpusName;
		final int classCount;
		final int interfaceCount;
		final long rawBytes;
		final long singlePassInstrumentedBytes;
		final long twoPassInstrumentedBytes;
		final int standardProbes;
		final int entryProbes;
		final int totalProbes;

		CorpusStats(final String corpusName, final int classCount,
				final int interfaceCount, final long rawBytes,
				final long singlePassInstrumentedBytes,
				final long twoPassInstrumentedBytes, final int standardProbes,
				final int entryProbes) {
			this.corpusName = corpusName;
			this.classCount = classCount;
			this.interfaceCount = interfaceCount;
			this.rawBytes = rawBytes;
			this.singlePassInstrumentedBytes = singlePassInstrumentedBytes;
			this.twoPassInstrumentedBytes = twoPassInstrumentedBytes;
			this.standardProbes = standardProbes;
			this.entryProbes = entryProbes;
			this.totalProbes = standardProbes + entryProbes;
		}

		String formatLine() {
			final double singleGrowthPct = 100.0
					* (singlePassInstrumentedBytes - rawBytes) / rawBytes;
			final double twoVsSinglePct = 100.0
					* (twoPassInstrumentedBytes - singlePassInstrumentedBytes)
					/ singlePassInstrumentedBytes;
			final double entrySharePct = 100.0 * entryProbes / standardProbes;
			return String.format(Locale.ROOT,
					"%s | classes=%d (interfaces=%d) | raw=%,d B (%.1f B/class) | "
							+ "singlePass=%,d B (%+.2f%% vs raw) | twoPass=%,d B (%+.2f%% vs singlePass, +%d B/class) | "
							+ "probes=%d std + %d entry (+%.2f%%) = %d total",
					corpusName, Integer.valueOf(classCount),
					Integer.valueOf(interfaceCount), Long.valueOf(rawBytes),
					Double.valueOf((double) rawBytes / classCount),
					Long.valueOf(singlePassInstrumentedBytes),
					Double.valueOf(singleGrowthPct),
					Long.valueOf(twoPassInstrumentedBytes),
					Double.valueOf(twoVsSinglePct),
					Long.valueOf((twoPassInstrumentedBytes
							- singlePassInstrumentedBytes) / classCount),
					Integer.valueOf(standardProbes),
					Integer.valueOf(entryProbes), Double.valueOf(entrySharePct),
					Integer.valueOf(totalProbes));
		}

	}

	public static void main(final String[] args) throws Exception {
		if (args.length == 1 && "--stats".equals(args[0])) {
			final String[] corpora = new String[] { CORPUS_CORE,
					CORPUS_SYNTHETIC_512 };
			for (int i = 0; i < corpora.length; i++) {
				final EntryProbeInstrumentationBenchmark b = new EntryProbeInstrumentationBenchmark();
				b.corpus = corpora[i];
				b.setup();
				try {
					System.out.println(b.measureCorpusStats().formatLine());
				} finally {
					b.tearDown();
				}
			}
			return;
		}
		new Runner(new OptionsBuilder() //
				.include(EntryProbeInstrumentationBenchmark.class.getName()) //
				.mode(Mode.AverageTime) //
				.timeUnit(TimeUnit.MILLISECONDS) //
				.warmupIterations(3) //
				.warmupTime(TimeValue.milliseconds(500)) //
				.measurementIterations(5) //
				.measurementTime(TimeValue.milliseconds(500)) //
				.forks(3) //
				.build()).run();
	}

}
