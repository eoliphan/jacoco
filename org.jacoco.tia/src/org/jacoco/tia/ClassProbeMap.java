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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.internal.analysis.ClassCoverageImpl;
import org.jacoco.core.internal.analysis.SourceNodeImpl;

/**
 * Immutable internal probe mapping for a single class layout, combining a
 * verified {@link StandardProbeMapping} with its layout-specific tail
 * method-entry index.
 */
final class ClassProbeMap {

	static final String[] EMPTY_STRINGS = new String[0];
	static final int[] EMPTY_INTS = new int[0];

	private final ProbeMappingKey key;
	private final StandardProbeMapping standardMapping;
	private final int[] tailProbeToMethod;

	ClassProbeMap(final ProbeMappingKey key,
			final StandardProbeMapping standardMapping,
			final int[] tailProbeToMethod) {
		Objects.requireNonNull(key, "key must not be null");
		Objects.requireNonNull(standardMapping,
				"standardMapping must not be null");
		Objects.requireNonNull(tailProbeToMethod,
				"tailProbeToMethod must not be null");
		final int standardProbeCount = standardMapping.standardProbeCount();
		if (key.entryProbePolicy() == EntryProbePolicy.NONE
				&& tailProbeToMethod.length > 0) {
			throw new IllegalArgumentException(
					"Standard-only layout must not carry tail probes for "
							+ key.className());
		}
		if (key.probeCount() != standardProbeCount + tailProbeToMethod.length) {
			throw new IllegalArgumentException("Inconsistent total probe count "
					+ key.probeCount() + " != " + standardProbeCount + " + "
					+ tailProbeToMethod.length + " for " + key.className());
		}
		final int methodCount = standardMapping.methodCount();
		for (int i = 0; i < tailProbeToMethod.length; i++) {
			final int methodIndex = tailProbeToMethod[i];
			if (methodIndex < 0 || methodIndex >= methodCount) {
				throw new IllegalArgumentException("Invalid tail method index "
						+ methodIndex + " for tail slot " + i + " in "
						+ key.className());
			}
		}
		this.key = key;
		this.standardMapping = standardMapping;
		this.tailProbeToMethod = tailProbeToMethod;
	}

	ProbeMappingKey key() {
		return key;
	}

	StandardProbeMapping standardMapping() {
		return standardMapping;
	}

	boolean matchesClassBytesDigest(final byte[] candidateSha256) {
		return standardMapping.matchesClassBytesDigest(candidateSha256);
	}

	int standardProbeCount() {
		return standardMapping.standardProbeCount();
	}

	int totalProbeCount() {
		return standardMapping.standardProbeCount() + tailProbeToMethod.length;
	}

	ProbeMappingResult resolve(final byte[] originalClassBytes,
			final byte[] originalClassBytesSha256, final ProbeHits probeHits,
			final ProbeMappingCache.StockStandardAnalyzer stockAnalyzer,
			final AtomicLong stockFallbacks) {
		final List<Integer> hitIds = probeHits.hitProbeIds();

		final Set<MethodId> hitMethods;
		final Set<Integer> hitLines;
		final Map<String, Set<Integer>> hitFragments;
		if (standardMapping.staticMappingSupported()) {
			hitMethods = standardMapping.resolveStandardMethodsStatic(hitIds);
			hitLines = standardMapping.resolveStandardLinesStatic(hitIds);
			hitFragments = standardMapping.resolveFragmentsStatic(hitIds);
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
				stockResult = stockAnalyzer.analyze(key,
						standardMapping.standardProbeCount(),
						standardMapping.skippedByAnalyzer(), originalClassBytes,
						hitIds);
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
			hitFragments = stockResult.hitFragments();
		}

		final boolean entryAvailable = tailProbeToMethod.length > 0;
		final Set<MethodId> enteredMethods = entryAvailable
				? resolveTailMethods(hitIds)
				: Set.of();

		return new ProbeMappingResult.Resolved(key, hitMethods, hitLines,
				hitFragments, enteredMethods, entryAvailable);
	}

	private boolean canSafelyRunStockFallback(final byte[] originalClassBytes,
			final byte[] originalClassBytesSha256) {
		return key.filterPolicy() == FilterPolicy.STANDARD
				&& originalClassBytes != null
				&& originalClassBytesSha256 != null
				&& matchesClassBytesDigest(originalClassBytesSha256);
	}

	private Set<MethodId> resolveTailMethods(final List<Integer> hitIds) {
		if (hitIds.isEmpty()) {
			return Set.of();
		}
		final int standardProbeCount = standardMapping.standardProbeCount();
		final Set<MethodId> result = new HashSet<>();
		for (final int probeId : hitIds) {
			if (probeId >= standardProbeCount) {
				final int tailSlot = probeId - standardProbeCount;
				result.add(
						standardMapping.methodAt(tailProbeToMethod[tailSlot]));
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
		final Map<String, Set<Integer>> hitFragments = new HashMap<>();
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
			for (final SourceNodeImpl fragment : ((ClassCoverageImpl) cc)
					.getFragments()) {
				final String declaringClass = fragment.getName();
				if (declaringClass == null || declaringClass.isEmpty()) {
					return null;
				}
				final int fragFirst = fragment.getFirstLine();
				final int fragLast = fragment.getLastLine();
				if (fragFirst != ISourceNode.UNKNOWN_LINE) {
					if (fragFirst < 0) {
						return null;
					}
					for (int line = fragFirst; line <= fragLast; line++) {
						if (fragment.getLine(line).getInstructionCounter()
								.getCoveredCount() > 0) {
							hitFragments
									.computeIfAbsent(declaringClass,
											k -> new HashSet<>())
									.add(Integer.valueOf(line));
						}
					}
				}
			}
		}
		if (!foundClass && !skippedByAnalyzer) {
			return null;
		}
		return new StockStandardResult(hitMethods, hitLines, hitFragments);
	}

	record StockStandardResult(Set<MethodId> hitMethods, Set<Integer> hitLines,
			Map<String, Set<Integer>> hitFragments) {
	}

}
