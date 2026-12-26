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

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;

/**
 * Immutable internal probe mapping for a single class layout.
 */
final class ClassProbeMap {

	private final ProbeMappingKey key;
	private final byte[] classBytesSha256;
	private final int standardProbeCount;
	private final MethodId[] methods;
	private final int[] methodProbeOffsets;
	private final boolean[] filteredMethods;
	private final int[] standardProbeToMethod;
	private final int[] tailProbeToMethod;
	private final boolean staticMappingSupported;

	ClassProbeMap(final ProbeMappingKey key, final byte[] classBytesSha256,
			final int standardProbeCount, final MethodId[] methods,
			final int[] methodProbeOffsets, final boolean[] filteredMethods,
			final int[] standardProbeToMethod, final int[] tailProbeToMethod,
			final boolean staticMappingSupported) {
		this.key = key;
		this.classBytesSha256 = classBytesSha256;
		this.standardProbeCount = standardProbeCount;
		this.methods = methods;
		this.methodProbeOffsets = methodProbeOffsets;
		this.filteredMethods = filteredMethods;
		this.standardProbeToMethod = standardProbeToMethod;
		this.tailProbeToMethod = tailProbeToMethod;
		this.staticMappingSupported = staticMappingSupported;
	}

	ProbeMappingKey key() {
		return key;
	}

	boolean matchesClassBytesDigest(final byte[] candidateSha256) {
		return MessageDigest.isEqual(this.classBytesSha256, candidateSha256);
	}

	int standardProbeCount() {
		return standardProbeCount;
	}

	int totalProbeCount() {
		return standardProbeCount + tailProbeToMethod.length;
	}

	int methodCount() {
		return methods.length;
	}

	int methodStandardProbeStart(final int methodIndex) {
		return methodProbeOffsets[methodIndex];
	}

	int methodStandardProbeEnd(final int methodIndex) {
		return methodProbeOffsets[methodIndex + 1];
	}

	boolean isMethodFiltered(final int methodIndex) {
		return filteredMethods[methodIndex];
	}

	boolean hasTailProbes() {
		return tailProbeToMethod.length > 0;
	}

	ProbeMappingResult resolve(final byte[] originalClassBytes,
			final ProbeHits probeHits) {
		final int totalCount = totalProbeCount();
		final List<Integer> hitIds = probeHits.hitProbeIds();
		for (final Integer boxedId : hitIds) {
			if (boxedId == null) {
				return new ProbeMappingResult.Unavailable(
						UnavailableReason.INVALID_PROBE_ID,
						"Null probe ID in hitProbeIds for " + key.className());
			}
			final int probeId = boxedId.intValue();
			if (probeId < 0 || probeId >= totalCount) {
				return new ProbeMappingResult.Unavailable(
						UnavailableReason.INVALID_PROBE_ID,
						"Probe ID " + probeId + " out of bounds [0, "
								+ totalCount + ") for " + key.className());
			}
		}

		final Set<MethodId> hitMethods;
		if (staticMappingSupported) {
			hitMethods = resolveStandardMethodsStatic(hitIds);
		} else {
			try {
				hitMethods = resolveStandardMethodsStock(originalClassBytes,
						hitIds);
			} catch (final IOException | RuntimeException e) {
				return new ProbeMappingResult.Unavailable(
						UnavailableReason.INVALID_CLASS_BYTES,
						"Stock fallback failed for " + key.className() + ": "
								+ e.getMessage());
			}
		}

		final boolean entryAvailable = tailProbeToMethod.length > 0;
		final Set<MethodId> enteredMethods = entryAvailable
				? resolveTailMethods(hitIds)
				: Set.of();

		return new ProbeMappingResult.Resolved(key, hitMethods, enteredMethods,
				entryAvailable);
	}

	private Set<MethodId> resolveStandardMethodsStatic(
			final List<Integer> hitIds) {
		if (hitIds.isEmpty() || standardProbeCount == 0) {
			return Set.of();
		}
		final Set<MethodId> result = new HashSet<>();
		for (final Integer boxedId : hitIds) {
			final int probeId = boxedId.intValue();
			if (probeId < standardProbeCount) {
				final int methodIndex = standardProbeToMethod[probeId];
				if (methodIndex >= 0) {
					result.add(methods[methodIndex]);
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
		for (final Integer boxedId : hitIds) {
			final int probeId = boxedId.intValue();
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

	private Set<MethodId> resolveStandardMethodsStock(
			final byte[] originalClassBytes, final List<Integer> hitIds)
			throws IOException {
		final boolean[] probes = new boolean[totalProbeCount()];
		for (final Integer boxedId : hitIds) {
			probes[boxedId.intValue()] = true;
		}
		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(key.classId(), key.className(), probes));
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(originalClassBytes, key.className());
		final Set<MethodId> result = new HashSet<>();
		for (final IClassCoverage cc : builder.getClasses()) {
			for (final IMethodCoverage mc : cc.getMethods()) {
				if (mc.getMethodCounter().getCoveredCount() > 0) {
					result.add(new MethodId(mc.getName(), mc.getDesc()));
				}
			}
		}
		return result;
	}

}
