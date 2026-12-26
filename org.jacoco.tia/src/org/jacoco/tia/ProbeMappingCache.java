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
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.jacoco.core.internal.data.CRC64;

/**
 * Thread-safe analysis-time cache that resolves per-test probe hits against
 * original class bytecode without repeating control-flow and filter analysis on
 * matching layouts.
 */
public final class ProbeMappingCache {

	@FunctionalInterface
	interface StockStandardAnalyzer {
		ClassProbeMap.StockStandardResult analyze(ProbeMappingKey key,
				int standardProbeCount, boolean skippedByAnalyzer,
				byte[] originalClassBytes, List<Integer> hitIds)
				throws IOException;
	}

	private final CacheRuntimeInfo runtimeInfo;
	private final ConcurrentHashMap<ProbeMappingKey, ClassProbeMap> entries;
	private final StockStandardAnalyzer stockAnalyzer;
	private final AtomicLong hits;
	private final AtomicLong misses;
	private final AtomicLong builds;
	private final AtomicLong stockFallbacks;

	/**
	 * Creates a new cache stamped with {@link CacheRuntimeInfo#current()}.
	 */
	public ProbeMappingCache() {
		this(CacheRuntimeInfo.current());
	}

	/**
	 * Creates a new cache stamped with the given runtime metadata.
	 *
	 * @param runtimeInfo
	 *            cache format, JaCoCo and ASM runtime identity
	 */
	public ProbeMappingCache(final CacheRuntimeInfo runtimeInfo) {
		this(Objects.requireNonNull(runtimeInfo,
				"runtimeInfo must not be null"), new ConcurrentHashMap<>(),
				ClassProbeMap::analyzeStandardStock);
	}

	ProbeMappingCache(final CacheRuntimeInfo runtimeInfo,
			final StockStandardAnalyzer stockAnalyzer) {
		this(Objects.requireNonNull(runtimeInfo,
				"runtimeInfo must not be null"), new ConcurrentHashMap<>(),
				Objects.requireNonNull(stockAnalyzer,
						"stockAnalyzer must not be null"));
	}

	private ProbeMappingCache(final CacheRuntimeInfo runtimeInfo,
			final ConcurrentHashMap<ProbeMappingKey, ClassProbeMap> entries,
			final StockStandardAnalyzer stockAnalyzer) {
		this.runtimeInfo = runtimeInfo;
		this.entries = entries;
		this.stockAnalyzer = stockAnalyzer;
		this.hits = new AtomicLong();
		this.misses = new AtomicLong();
		this.builds = new AtomicLong();
		this.stockFallbacks = new AtomicLong();
	}

	/**
	 * Returns a cache view backed by the same entry store under a different
	 * {@link CacheRuntimeInfo}. Useful for verifying that runtime or format
	 * version changes prevent entry reuse.
	 *
	 * @param otherRuntimeInfo
	 *            runtime identity for the returned view
	 * @return cache view sharing the underlying entry store
	 */
	public ProbeMappingCache withRuntimeInfo(
			final CacheRuntimeInfo otherRuntimeInfo) {
		Objects.requireNonNull(otherRuntimeInfo,
				"otherRuntimeInfo must not be null");
		return new ProbeMappingCache(otherRuntimeInfo, this.entries,
				this.stockAnalyzer);
	}

	/**
	 * Returns the runtime metadata stamped onto mappings in this cache.
	 *
	 * @return runtime identity
	 */
	public CacheRuntimeInfo runtimeInfo() {
		return runtimeInfo;
	}

	/**
	 * Returns an immutable snapshot of hit, miss, build and stock fallback
	 * counts for this cache instance.
	 *
	 * @return cache statistics snapshot
	 */
	public CacheStats stats() {
		return new CacheStats(hits.get(), misses.get(), builds.get(),
				stockFallbacks.get());
	}

	/**
	 * Resolves TIA execution evidence for a class against its original
	 * uninstrumented class bytes under the requested filter policy.
	 *
	 * @param originalClassBytes
	 *            original uninstrumented class file bytes
	 * @param filterPolicy
	 *            coverage filter policy to apply
	 * @param evidence
	 *            class-level TIA execution evidence carrying probe hits, entry
	 *            probe policy and versioned probe layout fingerprint
	 * @return resolved method and line evidence or an explicit unavailable
	 *         result
	 */
	public ProbeMappingResult resolve(final byte[] originalClassBytes,
			final FilterPolicy filterPolicy, final ProbeEvidence evidence) {
		Objects.requireNonNull(originalClassBytes,
				"originalClassBytes must not be null");
		Objects.requireNonNull(filterPolicy, "filterPolicy must not be null");
		Objects.requireNonNull(evidence, "evidence must not be null");

		if (filterPolicy != FilterPolicy.STANDARD) {
			return new ProbeMappingResult.Unavailable(
					UnavailableReason.UNSUPPORTED_FILTER_POLICY,
					"Filter policy " + filterPolicy + " is not supported");
		}
		if (evidence.layoutFingerprint() == null) {
			return new ProbeMappingResult.Unavailable(
					UnavailableReason.MISSING_LAYOUT_FINGERPRINT,
					"Evidence is missing a versioned probe layout fingerprint");
		}
		if (originalClassBytes.length < 8) {
			return new ProbeMappingResult.Unavailable(
					UnavailableReason.INVALID_CLASS_BYTES,
					"Class bytes are too short to be a valid class file");
		}

		final ProbeHits probeHits = evidence.probeHits();
		for (final int probeId : probeHits.hitProbeIds()) {
			if (probeId < 0 || probeId >= probeHits.probeCount()) {
				return new ProbeMappingResult.Unavailable(
						UnavailableReason.INVALID_PROBE_ID,
						"Probe ID " + probeId + " out of bounds [0, "
								+ probeHits.probeCount() + ") for "
								+ probeHits.className());
			}
		}
		final long actualClassId = CRC64.classId(originalClassBytes);
		if (probeHits.classId() != actualClassId) {
			return new ProbeMappingResult.Unavailable(
					UnavailableReason.CLASS_ID_MISMATCH,
					"Evidence class ID " + probeHits.classId()
							+ " does not match class bytes ID "
							+ actualClassId);
		}

		final ProbeMappingKey requestedKey = ProbeMappingKey.of(runtimeInfo,
				filterPolicy, evidence.entryProbePolicy(), actualClassId,
				probeHits.className(), probeHits.probeCount(),
				evidence.layoutFingerprint());
		final byte[] classBytesSha256 = ClassProbeMapBuilder
				.sha256(originalClassBytes);

		final ClassProbeMap fastHit = entries.get(requestedKey);
		if (fastHit != null) {
			if (fastHit.matchesClassBytesDigest(classBytesSha256)) {
				hits.incrementAndGet();
				return fastHit.resolve(originalClassBytes, classBytesSha256,
						probeHits, stockAnalyzer, stockFallbacks);
			}
			// Do not hold the ConcurrentHashMap bucket lock while validating
			// mismatched class bytes (e.g., Java 8/9 header alias or CRC64
			// collision against an already-cached layout).
			misses.incrementAndGet();
			final ClassProbeMapBuilder.BuildOutcome outcome = ClassProbeMapBuilder
					.build(originalClassBytes, classBytesSha256, actualClassId,
							runtimeInfo, filterPolicy,
							evidence.entryProbePolicy());
			if (!outcome.isSuccess()) {
				return new ProbeMappingResult.Unavailable(outcome.errorReason(),
						outcome.errorDetail());
			}
			final ClassProbeMap built = outcome.map();
			final ProbeMappingResult.Unavailable mismatch = validateAgainstEvidence(
					built.key(), probeHits, evidence.layoutFingerprint());
			if (mismatch != null) {
				return mismatch;
			}
			builds.incrementAndGet();
			return built.resolve(originalClassBytes, classBytesSha256,
					probeHits, stockAnalyzer, stockFallbacks);
		}

		final AtomicReference<ClassProbeMap> resolvedMap = new AtomicReference<>();
		final AtomicReference<ProbeMappingResult.Unavailable> failure = new AtomicReference<>();

		entries.compute(requestedKey, (key, existing) -> {
			if (existing != null
					&& existing.matchesClassBytesDigest(classBytesSha256)) {
				hits.incrementAndGet();
				resolvedMap.set(existing);
				return existing;
			}
			misses.incrementAndGet();
			final ClassProbeMapBuilder.BuildOutcome outcome = ClassProbeMapBuilder
					.build(originalClassBytes, classBytesSha256, actualClassId,
							runtimeInfo, filterPolicy,
							evidence.entryProbePolicy());
			if (!outcome.isSuccess()) {
				failure.set(new ProbeMappingResult.Unavailable(
						outcome.errorReason(), outcome.errorDetail()));
				return existing;
			}
			final ClassProbeMap built = outcome.map();
			final ProbeMappingResult.Unavailable mismatch = validateAgainstEvidence(
					built.key(), probeHits, evidence.layoutFingerprint());
			if (mismatch != null) {
				failure.set(mismatch);
				return existing;
			}
			builds.incrementAndGet();
			resolvedMap.set(built);
			return built;
		});

		final ProbeMappingResult.Unavailable unavailable = failure.get();
		if (unavailable != null) {
			return unavailable;
		}
		return resolvedMap.get().resolve(originalClassBytes, classBytesSha256,
				probeHits, stockAnalyzer, stockFallbacks);
	}

	private static ProbeMappingResult.Unavailable validateAgainstEvidence(
			final ProbeMappingKey actualKey, final ProbeHits probeHits,
			final ProbeLayoutFingerprint evidenceFingerprint) {
		if (!actualKey.className().equals(probeHits.className())) {
			return new ProbeMappingResult.Unavailable(
					UnavailableReason.CLASS_NAME_MISMATCH,
					"Evidence class name " + probeHits.className()
							+ " does not match class bytes name "
							+ actualKey.className());
		}
		if (actualKey.probeCount() != probeHits.probeCount()) {
			return new ProbeMappingResult.Unavailable(
					UnavailableReason.PROBE_COUNT_MISMATCH,
					"Evidence probe count " + probeHits.probeCount()
							+ " does not match layout probe count "
							+ actualKey.probeCount() + " for "
							+ actualKey.className());
		}
		if (!actualKey.layoutFingerprint().equals(evidenceFingerprint)) {
			return new ProbeMappingResult.Unavailable(
					UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
					"Evidence layout fingerprint " + evidenceFingerprint
							+ " does not match computed layout fingerprint "
							+ actualKey.layoutFingerprint() + " for "
							+ actualKey.className());
		}
		return null;
	}

}
