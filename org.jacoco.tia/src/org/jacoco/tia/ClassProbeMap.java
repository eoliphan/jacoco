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
package org.jacoco.tia;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;

/**
 * Immutable internal probe mapping for a single class layout.
 */
final class ClassProbeMap {

	private final ProbeMappingKey key;
	private final byte[] classBytesSha256;
	private final boolean skippedByAnalyzer;
	private final int standardProbeCount;
	private final MethodId[] methods;
	private final int[] methodProbeOffsets;
	private final boolean[] filteredMethods;
	private final int[] standardProbeToMethod;
	// Compressed sparse row (CSR) probe-to-line index, strictly internal:
	// probe p maps to probeLines[probeLineOffsets[p] .. probeLineOffsets[p+1]).
	private final int[] probeLineOffsets;
	private final int[] probeLines;
	private final int[] tailProbeToMethod;
	private final boolean staticMappingSupported;

	ClassProbeMap(final ProbeMappingKey key, final byte[] classBytesSha256,
			final boolean skippedByAnalyzer, final int standardProbeCount,
			final MethodId[] methods, final int[] methodProbeOffsets,
			final boolean[] filteredMethods, final int[] standardProbeToMethod,
			final int[] probeLineOffsets, final int[] probeLines,
			final int[] tailProbeToMethod,
			final boolean staticMappingSupported) {
		if (methodProbeOffsets.length != methods.length + 1
				|| methodProbeOffsets[methods.length] != standardProbeCount) {
			throw new IllegalArgumentException(
					"Inconsistent methodProbeOffsets for " + key.className());
		}
		if (staticMappingSupported) {
			if (standardProbeToMethod.length != standardProbeCount) {
				throw new IllegalArgumentException(
						"Inconsistent standardProbeToMethod length for "
								+ key.className());
			}
			validateLineIndex(key.className(), standardProbeCount,
					probeLineOffsets, probeLines);
		}
		this.key = key;
		this.classBytesSha256 = classBytesSha256;
		this.skippedByAnalyzer = skippedByAnalyzer;
		this.standardProbeCount = standardProbeCount;
		this.methods = methods;
		this.methodProbeOffsets = methodProbeOffsets;
		this.filteredMethods = filteredMethods;
		this.standardProbeToMethod = standardProbeToMethod;
		this.probeLineOffsets = probeLineOffsets;
		this.probeLines = probeLines;
		this.tailProbeToMethod = tailProbeToMethod;
		this.staticMappingSupported = staticMappingSupported;
	}

	private static void validateLineIndex(final String className,
			final int standardProbeCount, final int[] probeLineOffsets,
			final int[] probeLines) {
		if (probeLineOffsets.length != standardProbeCount + 1
				|| probeLineOffsets[0] != 0
				|| probeLineOffsets[standardProbeCount] != probeLines.length) {
			throw new IllegalArgumentException(
					"Inconsistent CSR probeLineOffsets for " + className);
		}
		for (int i = 0; i < standardProbeCount; i++) {
			if (probeLineOffsets[i] > probeLineOffsets[i + 1]) {
				throw new IllegalArgumentException(
						"Non-monotonic CSR probeLineOffsets for " + className);
			}
		}
	}

	ProbeMappingKey key() {
		return key;
	}

	boolean matchesClassBytesDigest(final byte[] candidateSha256) {
		return MessageDigest.isEqual(this.classBytesSha256, candidateSha256);
	}

	int totalProbeCount() {
		return standardProbeCount + tailProbeToMethod.length;
	}

	ProbeMappingResult resolve(final byte[] originalClassBytes,
			final byte[] originalClassBytesSha256, final ProbeHits probeHits,
			final ProbeMappingCache.StockStandardAnalyzer stockAnalyzer,
			final AtomicLong stockFallbacks) {
		final List<Integer> hitIds = probeHits.hitProbeIds();

		final Set<MethodId> hitMethods;
		final Set<Integer> hitLines;
		if (staticMappingSupported) {
			hitMethods = resolveStandardMethodsStatic(hitIds);
			hitLines = resolveStandardLinesStatic(hitIds);
		} else {
			if (!canSafelyRunStockFallback(originalClassBytes,
					originalClassBytesSha256)) {
				return new ProbeMappingResult.Unavailable(
						UnavailableReason.STOCK_FALLBACK_UNAVAILABLE,
						"Safe stock fallback is unavailable for "
								+ key.className() + " under filter policy "
								+ key.filterPolicy());
			}
			final StockStandardResult stockResult;
			try {
				stockResult = stockAnalyzer.analyze(key, standardProbeCount,
						skippedByAnalyzer, originalClassBytes, hitIds);
			} catch (final IOException | RuntimeException | AssertionError e) {
				return new ProbeMappingResult.Unavailable(
						UnavailableReason.STOCK_FALLBACK_UNAVAILABLE,
						"Stock fallback failed for " + key.className() + ": "
								+ e.getMessage());
			}
			if (stockResult == null) {
				return new ProbeMappingResult.Unavailable(
						UnavailableReason.STOCK_FALLBACK_UNAVAILABLE,
						"Stock fallback produced incomplete or mismatched coverage for "
								+ key.className());
			}
			stockFallbacks.incrementAndGet();
			hitMethods = stockResult.hitMethods();
			hitLines = stockResult.hitLines();
		}

		final boolean entryAvailable = tailProbeToMethod.length > 0;
		final Set<MethodId> enteredMethods = entryAvailable
				? resolveTailMethods(hitIds)
				: Set.of();

		return new ProbeMappingResult.Resolved(key, hitMethods, hitLines,
				enteredMethods, entryAvailable);
	}

	private boolean canSafelyRunStockFallback(final byte[] originalClassBytes,
			final byte[] originalClassBytesSha256) {
		return key.filterPolicy() == FilterPolicy.STANDARD
				&& originalClassBytes != null
				&& originalClassBytesSha256 != null
				&& matchesClassBytesDigest(originalClassBytesSha256);
	}

	private Set<MethodId> resolveStandardMethodsStatic(
			final List<Integer> hitIds) {
		if (hitIds.isEmpty() || standardProbeCount == 0) {
			return Set.of();
		}
		final Set<MethodId> result = new HashSet<>();
		for (final int probeId : hitIds) {
			if (probeId < standardProbeCount) {
				final int methodIndex = standardProbeToMethod[probeId];
				if (methodIndex >= 0 && !filteredMethods[methodIndex]
						&& probeId >= methodProbeOffsets[methodIndex]
						&& probeId < methodProbeOffsets[methodIndex + 1]) {
					result.add(methods[methodIndex]);
				}
			}
		}
		return result;
	}

	private Set<Integer> resolveStandardLinesStatic(
			final List<Integer> hitIds) {
		if (hitIds.isEmpty() || standardProbeCount == 0
				|| probeLines.length == 0) {
			return Set.of();
		}
		final Set<Integer> result = new HashSet<>();
		for (final int probeId : hitIds) {
			if (probeId < standardProbeCount) {
				final int start = probeLineOffsets[probeId];
				final int end = probeLineOffsets[probeId + 1];
				for (int i = start; i < end; i++) {
					result.add(Integer.valueOf(probeLines[i]));
				}
			}
		}
		return result;
	}

	private Set<MethodId> resolveTailMethods(final List<Integer> hitIds) {
		if (hitIds.isEmpty()) {
			return Set.of();
		}
		final Set<MethodId> result = new HashSet<>();
		for (final int probeId : hitIds) {
			if (probeId >= standardProbeCount) {
				final int tailSlot = probeId - standardProbeCount;
				final int methodIndex = tailProbeToMethod[tailSlot];
				if (methodIndex >= 0) {
					result.add(methods[methodIndex]);
				}
			}
		}
		return result;
	}

	static StockStandardResult analyzeStandardStock(final ProbeMappingKey key,
			final int standardProbeCount, final boolean skippedByAnalyzer,
			final byte[] originalClassBytes, final List<Integer> hitIds)
			throws IOException {
		final boolean[] probes = new boolean[standardProbeCount];
		for (final int probeId : hitIds) {
			if (probeId < standardProbeCount) {
				probes[probeId] = true;
			}
		}
		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(key.classId(), key.className(), probes));
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(originalClassBytes.clone(), key.className());
		if (!builder.getNoMatchClasses().isEmpty()) {
			return null;
		}
		final Set<MethodId> hitMethods = new HashSet<>();
		final Set<Integer> hitLines = new HashSet<>();
		boolean foundClass = false;
		for (final IClassCoverage cc : builder.getClasses()) {
			if (!key.className().equals(cc.getName())
					|| key.classId() != cc.getId()) {
				return null;
			}
			foundClass = true;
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
		if (!foundClass && !skippedByAnalyzer) {
			return null;
		}
		return new StockStandardResult(hitMethods, hitLines);
	}

	record StockStandardResult(Set<MethodId> hitMethods,
			Set<Integer> hitLines) {
	}

}
