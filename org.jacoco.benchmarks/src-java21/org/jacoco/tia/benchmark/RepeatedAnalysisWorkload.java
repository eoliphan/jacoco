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

import org.jacoco.core.ClassBytes;
import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.ProbeEvidence;
import org.jacoco.tia.ProbeLayoutFingerprint;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;

/**
 * Deterministic corpus and multi-session workload shared across stock
 * {@link Analyzer} and {@link org.jacoco.tia.ProbeMappingCache} benchmarks.
 */
final class RepeatedAnalysisWorkload {

	/**
	 * Default self-contained corpus loaded from {@code org.jacoco.core} on the
	 * runtime classpath (directory or shaded benchmark JAR).
	 */
	static final String CLASSPATH_CORE_CORPUS = "classpath:org/jacoco/core/";

	private static final String CLASSPATH_PREFIX = "classpath:";

	private static final long RANDOM_SEED = 0x5EED1234L;

	final List<ClassEntry> corpus;
	final long corpusTotalBytes;
	final int totalStandardProbes;
	final int totalProbes;
	final int classesPerSession;
	final SessionWorkload[] sessions;
	final long totalHitProbesAcrossSessions;
	final long totalProbesAcrossSessions;

	private RepeatedAnalysisWorkload(final List<ClassEntry> corpus,
			final long corpusTotalBytes, final int totalStandardProbes,
			final int totalProbes, final int classesPerSession,
			final SessionWorkload[] sessions,
			final long totalHitProbesAcrossSessions,
			final long totalProbesAcrossSessions) {
		this.corpus = corpus;
		this.corpusTotalBytes = corpusTotalBytes;
		this.totalStandardProbes = totalStandardProbes;
		this.totalProbes = totalProbes;
		this.classesPerSession = classesPerSession;
		this.sessions = sessions;
		this.totalHitProbesAcrossSessions = totalHitProbesAcrossSessions;
		this.totalProbesAcrossSessions = totalProbesAcrossSessions;
	}

	static RepeatedAnalysisWorkload create(final String corpusPath,
			final EntryProbePolicy entryProbePolicy, final int sessionCount,
			final int hitClassPercent, final int probeHitPercent)
			throws IOException {
		if (corpusPath == null) {
			throw new IllegalArgumentException("corpusPath must not be null");
		}
		if (entryProbePolicy == null) {
			throw new IllegalArgumentException(
					"entryProbePolicy must not be null");
		}
		if (sessionCount <= 0) {
			throw new IllegalArgumentException(
					"sessionCount must be positive: " + sessionCount);
		}
		if (hitClassPercent <= 0 || hitClassPercent > 100) {
			throw new IllegalArgumentException(
					"hitClassPercent must be in [1, 100]: " + hitClassPercent);
		}
		if (probeHitPercent <= 0 || probeHitPercent > 100) {
			throw new IllegalArgumentException(
					"probeHitPercent must be in [1, 100]: " + probeHitPercent);
		}

		final List<ClassEntry> corpus = loadCorpus(corpusPath,
				entryProbePolicy);
		if (corpus.isEmpty()) {
			throw new IllegalStateException(
					"No coverable classes found for path: " + corpusPath);
		}

		final int corpusClassCount = corpus.size();
		long totalBytes = 0L;
		int totalStandard = 0;
		int totalAll = 0;
		for (int i = 0; i < corpusClassCount; i++) {
			final ClassEntry entry = corpus.get(i);
			totalBytes += entry.classBytes.bytes.length;
			totalStandard += entry.standardProbeCount;
			totalAll += entry.totalProbeCount;
		}

		final int classesPerSession = Math.min(corpusClassCount,
				Math.max(1,
						(int) (((long) corpusClassCount * hitClassPercent + 50L)
								/ 100L)));

		final SessionWorkload[] sessions = new SessionWorkload[sessionCount];
		final Random random = new Random(RANDOM_SEED);
		long totalHitProbes = 0L;
		long totalSessionProbes = 0L;

		for (int s = 0; s < sessionCount; s++) {
			final ExecutionDataStore store = new ExecutionDataStore();
			final ClassEntry[] sessionClasses = new ClassEntry[classesPerSession];
			final ExecutionData[] sessionData = new ExecutionData[classesPerSession];
			final int start = (int) (((long) s * 17L) % corpusClassCount);
			for (int i = 0; i < classesPerSession; i++) {
				final int index = (start + (int) ((long) i * corpusClassCount
						/ classesPerSession)) % corpusClassCount;
				final ClassEntry entry = corpus.get(index);
				sessionClasses[i] = entry;
				final boolean[] probes = new boolean[entry.totalProbeCount];
				final int hits = markRepresentativeProbes(probes,
						entry.standardProbeCount, probeHitPercent, random);
				totalHitProbes += hits;
				totalSessionProbes += entry.totalProbeCount;
				final ExecutionData data = new ExecutionData(entry.classId,
						entry.className, probes);
				sessionData[i] = data;
				store.put(data);
			}
			sessions[s] = new SessionWorkload(store, sessionClasses,
					sessionData);
		}

		return new RepeatedAnalysisWorkload(corpus, totalBytes, totalStandard,
				totalAll, classesPerSession, sessions, totalHitProbes,
				totalSessionProbes);
	}

	static List<ClassEntry> loadCorpus(final String corpusPath,
			final EntryProbePolicy entryProbePolicy) throws IOException {
		if (corpusPath == null) {
			throw new IllegalArgumentException("corpusPath must not be null");
		}
		if (entryProbePolicy == null) {
			throw new IllegalArgumentException(
					"entryProbePolicy must not be null");
		}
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

		final org.jacoco.core.internal.flow.EntryProbePolicy corePolicy = toCorePolicy(
				entryProbePolicy);
		final List<ClassEntry> corpus = new ArrayList<ClassEntry>();
		final Set<String> seenNames = new HashSet<String>();
		final Set<Long> seenIds = new HashSet<Long>();

		for (int i = 0; i < raw.size(); i++) {
			final ClassBytes classBytes = raw.get(i);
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
			final ProbeCounter counter = ProbeCounter.count(reader, corePolicy);
			final int standardCount = counter.getStandardCount();
			final int totalCount = counter.getCount();
			if (standardCount <= 0) {
				continue;
			}
			final long classId = CRC64.classId(classBytes.bytes);
			final Long boxedId = Long.valueOf(classId);
			if (seenNames.contains(className) || seenIds.contains(boxedId)) {
				continue;
			}
			seenNames.add(className);
			seenIds.add(boxedId);

			final ProbeLayoutFingerprint fingerprint = ProbeLayoutFingerprint
					.compute(classBytes.bytes, entryProbePolicy);
			final ProbeEvidence zeroHitEvidence = ProbeEvidence.from(
					new ExecutionData(classId, className,
							new boolean[totalCount]),
					entryProbePolicy, fingerprint);
			corpus.add(new ClassEntry(classBytes, classId, className,
					standardCount, totalCount, fingerprint, zeroHitEvidence));
		}

		Collections.sort(corpus, new Comparator<ClassEntry>() {
			public int compare(final ClassEntry a, final ClassEntry b) {
				return a.className.compareTo(b.className);
			}
		});
		return corpus;
	}

	static EntryProbePolicy parseEntryProbePolicy(final String policyName) {
		return EntryProbePolicy.valueOf(policyName);
	}

	private static org.jacoco.core.internal.flow.EntryProbePolicy toCorePolicy(
			final EntryProbePolicy policy) {
		if (policy == EntryProbePolicy.NONE) {
			return org.jacoco.core.internal.flow.EntryProbePolicy.NONE;
		}
		if (policy == EntryProbePolicy.SELECTIVE) {
			return org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE;
		}
		throw new IllegalArgumentException(
				"Unsupported entryProbePolicy: " + policy);
	}

	private static int markRepresentativeProbes(final boolean[] probes,
			final int standardProbeCount, final int probeHitPercent,
			final Random random) {
		final int targetStandardHits = Math.min(standardProbeCount, Math.max(1,
				(int) (((long) standardProbeCount * probeHitPercent + 50L)
						/ 100L)));
		int hits = markExactCount(probes, 0, standardProbeCount,
				targetStandardHits, random);
		final int tailCount = probes.length - standardProbeCount;
		if (tailCount > 0) {
			final int targetTailHits = Math.min(tailCount, Math.max(1,
					(int) (((long) tailCount * probeHitPercent + 50L) / 100L)));
			hits += markExactCount(probes, standardProbeCount, tailCount,
					targetTailHits, random);
		}
		return hits;
	}

	private static int markExactCount(final boolean[] probes, final int offset,
			final int length, final int targetHits, final Random random) {
		if (targetHits <= 0 || length <= 0) {
			return 0;
		}
		if (targetHits >= length) {
			for (int i = 0; i < length; i++) {
				probes[offset + i] = true;
			}
			return length;
		}
		final int[] indices = new int[length];
		for (int i = 0; i < length; i++) {
			indices[i] = i;
		}
		for (int i = 0; i < targetHits; i++) {
			final int swap = i + random.nextInt(length - i);
			final int chosen = indices[swap];
			indices[swap] = indices[i];
			probes[offset + chosen] = true;
		}
		return targetHits;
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

	static final class ClassEntry {

		final ClassBytes classBytes;
		final long classId;
		final String className;
		final int standardProbeCount;
		final int totalProbeCount;
		final ProbeLayoutFingerprint fingerprint;
		final ProbeEvidence zeroHitEvidence;

		ClassEntry(final ClassBytes classBytes, final long classId,
				final String className, final int standardProbeCount,
				final int totalProbeCount,
				final ProbeLayoutFingerprint fingerprint,
				final ProbeEvidence zeroHitEvidence) {
			this.classBytes = classBytes;
			this.classId = classId;
			this.className = className;
			this.standardProbeCount = standardProbeCount;
			this.totalProbeCount = totalProbeCount;
			this.fingerprint = fingerprint;
			this.zeroHitEvidence = zeroHitEvidence;
		}

	}

	static final class SessionWorkload {

		final ExecutionDataStore store;
		final ClassEntry[] classes;
		final ExecutionData[] executionData;

		SessionWorkload(final ExecutionDataStore store,
				final ClassEntry[] classes,
				final ExecutionData[] executionData) {
			this.store = store;
			this.classes = classes;
			this.executionData = executionData;
		}

	}

}
