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
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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

	private record StandardPrefixScope(CacheRuntimeInfo runtimeInfo,
			FilterPolicy filterPolicy, long classId, String className) {
	}

	private record StandardPrefixKey(CacheRuntimeInfo runtimeInfo,
			FilterPolicy filterPolicy, long classId, String className,
			int standardProbeCount, String standardPrefixHex) {
	}

	private static final HexFormat HEX = HexFormat.of();

	private final CacheRuntimeInfo runtimeInfo;
	private final ConcurrentHashMap<ProbeMappingKey, ClassProbeMap> entries;
	private final ConcurrentHashMap<StandardPrefixKey, StandardProbeMapping> standardPrefixes;
	private final Set<StandardPrefixScope> knownPrefixScopes;
	private final ProbeMappingDiskStore diskStore;
	private final StockStandardAnalyzer stockAnalyzer;
	private final AtomicLong hits;
	private final AtomicLong misses;
	private final AtomicLong builds;
	private final AtomicLong stockFallbacks;
	private final AtomicLong standardPrefixReuses;
	private final AtomicLong diskHits;
	private final AtomicLong diskWrites;
	private final AtomicLong diskInvalidations;

	/**
	 * Creates a new in-memory cache stamped with
	 * {@link CacheRuntimeInfo#current()}.
	 */
	public ProbeMappingCache() {
		this(CacheRuntimeInfo.current());
	}

	/**
	 * Creates a new in-memory cache stamped with the given runtime metadata.
	 *
	 * @param runtimeInfo
	 *            cache format, JaCoCo and ASM runtime identity
	 */
	public ProbeMappingCache(final CacheRuntimeInfo runtimeInfo) {
		this(Objects.requireNonNull(runtimeInfo,
				"runtimeInfo must not be null"), new ConcurrentHashMap<>(),
				new ConcurrentHashMap<>(), ConcurrentHashMap.newKeySet(), null,
				ClassProbeMap::analyzeStandardStock);
	}

	/**
	 * Creates a new disk-backed cache stamped with
	 * {@link CacheRuntimeInfo#current()}.
	 *
	 * @param cacheDirectory
	 *            local directory used to persist and reload verified probe
	 *            mappings across builds
	 */
	public ProbeMappingCache(final Path cacheDirectory) {
		this(CacheRuntimeInfo.current(), cacheDirectory);
	}

	/**
	 * Creates a new disk-backed cache stamped with the given runtime metadata.
	 *
	 * @param runtimeInfo
	 *            cache format, JaCoCo and ASM runtime identity
	 * @param cacheDirectory
	 *            local directory used to persist and reload verified probe
	 *            mappings across builds
	 */
	public ProbeMappingCache(final CacheRuntimeInfo runtimeInfo,
			final Path cacheDirectory) {
		this(Objects.requireNonNull(runtimeInfo,
				"runtimeInfo must not be null"), new ConcurrentHashMap<>(),
				new ConcurrentHashMap<>(), ConcurrentHashMap.newKeySet(),
				new ProbeMappingDiskStore(cacheDirectory),
				ClassProbeMap::analyzeStandardStock);
	}

	ProbeMappingCache(final CacheRuntimeInfo runtimeInfo,
			final StockStandardAnalyzer stockAnalyzer) {
		this(Objects.requireNonNull(runtimeInfo,
				"runtimeInfo must not be null"), new ConcurrentHashMap<>(),
				new ConcurrentHashMap<>(), ConcurrentHashMap.newKeySet(), null,
				Objects.requireNonNull(stockAnalyzer,
						"stockAnalyzer must not be null"));
	}

	ProbeMappingCache(final CacheRuntimeInfo runtimeInfo,
			final Path cacheDirectory,
			final StockStandardAnalyzer stockAnalyzer) {
		this(Objects.requireNonNull(runtimeInfo,
				"runtimeInfo must not be null"), new ConcurrentHashMap<>(),
				new ConcurrentHashMap<>(), ConcurrentHashMap.newKeySet(),
				new ProbeMappingDiskStore(cacheDirectory),
				Objects.requireNonNull(stockAnalyzer,
						"stockAnalyzer must not be null"));
	}

	private ProbeMappingCache(final CacheRuntimeInfo runtimeInfo,
			final ConcurrentHashMap<ProbeMappingKey, ClassProbeMap> entries,
			final ConcurrentHashMap<StandardPrefixKey, StandardProbeMapping> standardPrefixes,
			final Set<StandardPrefixScope> knownPrefixScopes,
			final ProbeMappingDiskStore diskStore,
			final StockStandardAnalyzer stockAnalyzer) {
		this.runtimeInfo = runtimeInfo;
		this.entries = entries;
		this.standardPrefixes = standardPrefixes;
		this.knownPrefixScopes = knownPrefixScopes;
		this.diskStore = diskStore;
		this.stockAnalyzer = stockAnalyzer;
		this.hits = new AtomicLong();
		this.misses = new AtomicLong();
		this.builds = new AtomicLong();
		this.stockFallbacks = new AtomicLong();
		this.standardPrefixReuses = new AtomicLong();
		this.diskHits = new AtomicLong();
		this.diskWrites = new AtomicLong();
		this.diskInvalidations = new AtomicLong();
	}

	/**
	 * Returns a cache view backed by the same entry store (and disk store, if
	 * configured) under a different {@link CacheRuntimeInfo}. Useful for
	 * verifying that runtime or format version changes prevent entry reuse.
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
				this.standardPrefixes, this.knownPrefixScopes, this.diskStore,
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
	 * Returns the normalized disk cache directory backing this cache, if
	 * configured.
	 *
	 * @return optional disk cache directory
	 */
	public Optional<Path> cacheDirectory() {
		return diskStore == null ? Optional.empty()
				: Optional.of(diskStore.cacheDirectory());
	}

	Path diskEntryPathFor(final ProbeMappingKey key) {
		return diskStore == null ? null : diskStore.entryPathFor(key);
	}

	/**
	 * Returns an immutable snapshot of hit, miss, build, stock fallback,
	 * verified standard-prefix reuse and disk persistence counts for this cache
	 * instance.
	 *
	 * @return cache statistics snapshot
	 */
	public CacheStats stats() {
		return new CacheStats(hits.get(), misses.get(), builds.get(),
				stockFallbacks.get(), standardPrefixReuses.get(),
				diskHits.get(), diskWrites.get(), diskInvalidations.get());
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
	 * @return resolved method, line, Kotlin inline fragment and method-entry
	 *         evidence or an explicit unavailable result
	 */
	public ProbeMappingResult resolve(final byte[] originalClassBytes,
			final FilterPolicy filterPolicy, final ProbeEvidence evidence) {
		Objects.requireNonNull(originalClassBytes,
				"originalClassBytes must not be null");
		Objects.requireNonNull(filterPolicy, "filterPolicy must not be null");
		Objects.requireNonNull(evidence, "evidence must not be null");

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
			final BuildOrFailure built = buildValidatedMap(originalClassBytes,
					classBytesSha256, actualClassId, filterPolicy, evidence,
					false);
			if (built.failure() != null) {
				return built.failure();
			}
			builds.incrementAndGet();
			return built.map().resolve(originalClassBytes, classBytesSha256,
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
			if (existing == null && diskStore != null) {
				final ProbeMappingDiskStore.LoadResult loaded = diskStore
						.load(requestedKey, classBytesSha256);
				if (loaded.status() == ProbeMappingDiskStore.LoadStatus.HIT) {
					final ClassProbeMap diskMap = loaded.map();
					publishStandardPrefix(diskMap);
					hits.incrementAndGet();
					diskHits.incrementAndGet();
					resolvedMap.set(diskMap);
					return diskMap;
				}
				if (loaded
						.status() == ProbeMappingDiskStore.LoadStatus.INVALID) {
					diskInvalidations.incrementAndGet();
				}
			}
			misses.incrementAndGet();
			final BuildOrFailure built = buildValidatedMap(originalClassBytes,
					classBytesSha256, actualClassId, filterPolicy, evidence,
					existing == null);
			if (built.failure() != null) {
				failure.set(built.failure());
				return existing;
			}
			builds.incrementAndGet();
			final ClassProbeMap builtMap = built.map();
			if (existing == null) {
				if (diskStore != null && diskStore.write(builtMap)) {
					diskWrites.incrementAndGet();
				}
				resolvedMap.set(builtMap);
				return builtMap;
			}
			resolvedMap.set(builtMap);
			return existing;
		});

		final ProbeMappingResult.Unavailable unavailable = failure.get();
		if (unavailable != null) {
			return unavailable;
		}
		return resolvedMap.get().resolve(originalClassBytes, classBytesSha256,
				probeHits, stockAnalyzer, stockFallbacks);
	}

	private BuildOrFailure buildValidatedMap(final byte[] originalClassBytes,
			final byte[] classBytesSha256, final long actualClassId,
			final FilterPolicy filterPolicy, final ProbeEvidence evidence,
			final boolean publishStandardPrefix) {
		final ProbeHits probeHits = evidence.probeHits();
		final EntryProbePolicy entryProbePolicy = evidence.entryProbePolicy();
		final StandardPrefixScope scope = new StandardPrefixScope(runtimeInfo,
				filterPolicy, actualClassId, probeHits.className());

		if (knownPrefixScopes.contains(scope)) {
			final ClassProbeMapBuilder.MetadataOutcome metaOutcome = ClassProbeMapBuilder
					.analyzeMetadata(originalClassBytes, actualClassId,
							entryProbePolicy);
			if (!metaOutcome.isSuccess()) {
				return BuildOrFailure
						.failure(new ProbeMappingResult.Unavailable(
								metaOutcome.errorReason(),
								metaOutcome.errorDetail()));
			}
			final ClassProbeMapBuilder.LayoutMetadata meta = metaOutcome
					.metadata();
			final ProbeMappingKey actualKey = ProbeMappingKey.of(runtimeInfo,
					filterPolicy, entryProbePolicy, actualClassId,
					meta.className(), meta.totalProbeCount(),
					meta.fingerprint());
			final ProbeMappingResult.Unavailable mismatch = validateAgainstEvidence(
					actualKey, probeHits, evidence.layoutFingerprint());
			if (mismatch != null) {
				return BuildOrFailure.failure(mismatch);
			}
			final StandardPrefixKey prefixKey = new StandardPrefixKey(
					runtimeInfo, filterPolicy, actualClassId, meta.className(),
					meta.standardProbeCount(),
					HEX.formatHex(meta.standardPrefixSha256()));
			final StandardProbeMapping candidate = standardPrefixes
					.get(prefixKey);
			if (candidate != null && candidate.isCompatibleStandardPrefix(
					classBytesSha256, meta.standardProbeCount(),
					meta.standardPrefixSha256(), meta.methods(),
					meta.methodProbeOffsets())) {
				standardPrefixReuses.incrementAndGet();
				return BuildOrFailure.success(new ClassProbeMap(actualKey,
						candidate, meta.tailProbeToMethod()));
			}
		}

		final ClassProbeMapBuilder.BuildOutcome outcome = ClassProbeMapBuilder
				.build(originalClassBytes, classBytesSha256, actualClassId,
						runtimeInfo, filterPolicy, entryProbePolicy);
		if (!outcome.isSuccess()) {
			return BuildOrFailure.failure(new ProbeMappingResult.Unavailable(
					outcome.errorReason(), outcome.errorDetail()));
		}
		final ClassProbeMap built = outcome.map();
		final ProbeMappingResult.Unavailable mismatch = validateAgainstEvidence(
				built.key(), probeHits, evidence.layoutFingerprint());
		if (mismatch != null) {
			return BuildOrFailure.failure(mismatch);
		}
		if (publishStandardPrefix) {
			publishStandardPrefix(built);
		}
		return BuildOrFailure.success(built);
	}

	private void publishStandardPrefix(final ClassProbeMap map) {
		final StandardProbeMapping standardMapping = map.standardMapping();
		final ProbeMappingKey key = map.key();
		final StandardPrefixKey prefixKey = new StandardPrefixKey(runtimeInfo,
				key.filterPolicy(), key.classId(), key.className(),
				standardMapping.standardProbeCount(),
				HEX.formatHex(standardMapping.standardPrefixSha256()));
		standardPrefixes.putIfAbsent(prefixKey, standardMapping);
		knownPrefixScopes.add(new StandardPrefixScope(runtimeInfo,
				key.filterPolicy(), key.classId(), key.className()));
	}

	private record BuildOrFailure(ClassProbeMap map,
			ProbeMappingResult.Unavailable failure) {

		static BuildOrFailure success(final ClassProbeMap map) {
			return new BuildOrFailure(map, null);
		}

		static BuildOrFailure failure(
				final ProbeMappingResult.Unavailable failure) {
			return new BuildOrFailure(null, failure);
		}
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
