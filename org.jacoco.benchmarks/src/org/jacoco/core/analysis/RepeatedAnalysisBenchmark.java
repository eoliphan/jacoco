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

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.jacoco.core.ClassBytes;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.ClassProbesAdapter;
import org.jacoco.core.internal.flow.ClassProbesVisitor;
import org.jacoco.core.internal.flow.MethodProbesVisitor;
import org.jacoco.core.internal.instr.InstrSupport;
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
import org.openjdk.jmh.infra.Blackhole;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

/**
 * Baseline JMH benchmark for repeated stock {@link Analyzer} invocations across
 * 100 and 1,000 populated per-test sessions.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class RepeatedAnalysisBenchmark {

	/**
	 * Default self-contained corpus loaded from {@code org.jacoco.core} on the
	 * runtime classpath (directory or shaded benchmark JAR).
	 */
	public static final String CLASSPATH_CORE_CORPUS = "classpath:org/jacoco/core/";

	private static final String CLASSPATH_PREFIX = "classpath:";

	private static final long RANDOM_SEED = 0x5EED1234L;

	@Param(CLASSPATH_CORE_CORPUS)
	public String path;

	@Param({ "100", "1000" })
	public int sessionCount;

	@Param({ "10", "100" })
	public int hitClassPercent;

	private int corpusClassCount;

	private long corpusTotalBytes;

	private int classesPerSession;

	private SessionWorkload[] sessions;

	@Setup(Level.Trial)
	public void setup() throws IOException {
		if (sessionCount <= 0) {
			throw new IllegalArgumentException(
					"sessionCount must be positive: " + sessionCount);
		}
		if (hitClassPercent <= 0 || hitClassPercent > 100) {
			throw new IllegalArgumentException(
					"hitClassPercent must be in [1, 100]: " + hitClassPercent);
		}

		final List<AnalyzableClass> corpus = loadCorpus(path);
		if (corpus.isEmpty()) {
			throw new IllegalStateException(
					"No coverable classes found for path: " + path);
		}
		corpusClassCount = corpus.size();
		long bytes = 0L;
		for (final AnalyzableClass entry : corpus) {
			bytes += entry.classBytes.bytes.length;
		}
		corpusTotalBytes = bytes;

		classesPerSession = Math.min(corpusClassCount,
				Math.max(1,
						(int) (((long) corpusClassCount * hitClassPercent + 50L)
								/ 100L)));

		sessions = new SessionWorkload[sessionCount];
		final Random random = new Random(RANDOM_SEED);
		for (int s = 0; s < sessionCount; s++) {
			final ExecutionDataStore store = new ExecutionDataStore();
			final ClassBytes[] sessionClasses = new ClassBytes[classesPerSession];
			final int start = (s * 17) % corpusClassCount;
			for (int i = 0; i < classesPerSession; i++) {
				final int index = (start + (int) ((long) i * corpusClassCount
						/ classesPerSession)) % corpusClassCount;
				final AnalyzableClass entry = corpus.get(index);
				sessionClasses[i] = entry.classBytes;
				final boolean[] probes = new boolean[entry.probeCount];
				markRepresentativeProbes(probes, random);
				store.put(new ExecutionData(entry.classId, entry.className,
						probes));
			}
			sessions[s] = new SessionWorkload(store, sessionClasses);
		}
	}

	private static void markRepresentativeProbes(final boolean[] probes,
			final Random random) {
		final int targetHits = Math.max(1, probes.length / 4);
		int hits = 0;
		for (int i = 0; i < probes.length; i++) {
			if (random.nextInt(4) == 0) {
				probes[i] = true;
				hits++;
			}
		}
		while (hits < targetHits) {
			final int index = random.nextInt(probes.length);
			if (!probes[index]) {
				probes[index] = true;
				hits++;
			}
		}
	}

	private static List<AnalyzableClass> loadCorpus(final String corpusPath)
			throws IOException {
		final List<ClassBytes> raw;
		final String requiredPrefix;
		final boolean excludeTestAndBenchmarkHelpers;
		if (corpusPath.startsWith(CLASSPATH_PREFIX)) {
			requiredPrefix = corpusPath.substring(CLASSPATH_PREFIX.length());
			excludeTestAndBenchmarkHelpers = true;
			raw = ClassBytes.collect(resolveCoreCodeSourcePath());
		} else {
			requiredPrefix = "";
			excludeTestAndBenchmarkHelpers = false;
			raw = ClassBytes.collect(corpusPath);
		}

		final List<AnalyzableClass> corpus = new ArrayList<AnalyzableClass>();
		final Set<String> seenNames = new HashSet<String>();
		final Set<Long> seenIds = new HashSet<Long>();
		for (final ClassBytes classBytes : raw) {
			final ClassReader reader = InstrSupport
					.classReaderFor(classBytes.bytes);
			if ((reader.getAccess() & Opcodes.ACC_MODULE) != 0) {
				continue;
			}
			final String className = reader.getClassName();
			if (className.endsWith("/package-info")) {
				continue;
			}
			if (!className.startsWith(requiredPrefix)) {
				continue;
			}
			if (excludeTestAndBenchmarkHelpers
					&& isTestOrBenchmarkClass(className)) {
				continue;
			}
			final int probeCount = countProbes(reader);
			if (probeCount <= 0) {
				continue;
			}
			final long classId = CRC64.classId(classBytes.bytes);
			final Long boxedId = Long.valueOf(classId);
			if (seenNames.contains(className) || seenIds.contains(boxedId)) {
				continue;
			}
			seenNames.add(className);
			seenIds.add(boxedId);
			corpus.add(new AnalyzableClass(classBytes, classId, className,
					probeCount));
		}

		Collections.sort(corpus, new Comparator<AnalyzableClass>() {
			public int compare(final AnalyzableClass a,
					final AnalyzableClass b) {
				return a.className.compareTo(b.className);
			}
		});
		return corpus;
	}

	private static String resolveCoreCodeSourcePath() throws IOException {
		final CodeSource codeSource = Analyzer.class.getProtectionDomain()
				.getCodeSource();
		final URL location = codeSource == null ? null
				: codeSource.getLocation();
		if (location == null) {
			throw new IOException("Unable to resolve Analyzer code source.");
		}
		try {
			return new File(location.toURI()).getPath();
		} catch (final URISyntaxException e) {
			throw new IOException(
					"Unable to resolve Analyzer code source: " + location, e);
		}
	}

	private static boolean isTestOrBenchmarkClass(final String className) {
		if (className.startsWith("org/jacoco/core/test/")
				|| className.indexOf("/jmh_generated/") >= 0) {
			return true;
		}
		final String simpleName = className
				.substring(className.lastIndexOf('/') + 1);
		final int dollar = simpleName.indexOf('$');
		final String outerName = dollar >= 0 ? simpleName.substring(0, dollar)
				: simpleName;
		return outerName.endsWith("Test") || outerName.endsWith("Benchmark")
				|| "ClassBytes".equals(outerName)
				|| "MethodRecorder".equals(outerName)
				|| "FilterContextMock".equals(outerName);
	}

	private static int countProbes(final ClassReader reader) {
		final int[] probeCount = new int[1];
		final ClassProbesVisitor counter = new ClassProbesVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(final int access,
					final String name, final String desc,
					final String signature, final String[] exceptions) {
				return null;
			}

			@Override
			public void visitTotalProbeCount(final int count) {
				probeCount[0] = count;
			}
		};
		reader.accept(new ClassProbesAdapter(counter, false), 0);
		return probeCount[0];
	}

	int getCorpusClassCount() {
		return corpusClassCount;
	}

	long getCorpusTotalBytes() {
		return corpusTotalBytes;
	}

	int getSessionCount() {
		return sessions.length;
	}

	int getClassesPerSession() {
		return classesPerSession;
	}

	@Benchmark
	public int analyzeRepeatedSessions(final Blackhole blackhole)
			throws IOException {
		return analyzeRepeatedSessions(new ICoverageVisitor() {
			public void visitCoverage(final IClassCoverage coverage) {
				blackhole.consume(coverage);
			}
		});
	}

	int analyzeRepeatedSessions(final ICoverageVisitor visitor)
			throws IOException {
		int analyzedClasses = 0;
		for (int i = 0; i < sessions.length; i++) {
			final SessionWorkload session = sessions[i];
			final Analyzer analyzer = new Analyzer(session.store, visitor);
			final ClassBytes[] classes = session.classes;
			for (int j = 0; j < classes.length; j++) {
				analyzer.analyzeClass(classes[j].bytes, classes[j].location);
				analyzedClasses++;
			}
		}
		return analyzedClasses;
	}

	private static final class AnalyzableClass {

		final ClassBytes classBytes;
		final long classId;
		final String className;
		final int probeCount;

		AnalyzableClass(final ClassBytes classBytes, final long classId,
				final String className, final int probeCount) {
			this.classBytes = classBytes;
			this.classId = classId;
			this.className = className;
			this.probeCount = probeCount;
		}

	}

	private static final class SessionWorkload {

		final ExecutionDataStore store;
		final ClassBytes[] classes;

		SessionWorkload(final ExecutionDataStore store,
				final ClassBytes[] classes) {
			this.store = store;
			this.classes = classes;
		}

	}

	public static void main(final String[] args) throws Exception {
		new Runner(new OptionsBuilder() //
				.include(RepeatedAnalysisBenchmark.class.getName()) //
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
