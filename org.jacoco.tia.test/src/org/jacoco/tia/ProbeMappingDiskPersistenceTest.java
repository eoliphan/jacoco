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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassLayoutProvenance;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaCollectionStatus;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEntryProbePolicy;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.agent.rt.TiaEvidenceSnapshot;
import org.jacoco.core.JaCoCo;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Tests for disk persistence of {@link ProbeMappingCache} entries (issue #34):
 * round-trip evidence equivalence across cold JVM restarts, invalidation and
 * rebuild of stale/truncated/corrupt/wrong-version files, explicit
 * {@link ProbeMappingResult.Unavailable} when rebuild is impossible, and
 * concurrent reader/writer atomicity.
 */
class ProbeMappingDiskPersistenceTest {

	@TempDir
	Path tempDir;

	@Test
	void constructor_and_cacheDirectory_validation() throws IOException {
		final ProbeMappingCache inMemory = new ProbeMappingCache();
		assertEquals(Optional.empty(), inMemory.cacheDirectory());

		final Path cacheDir = tempDir.resolve("lazy-dir/sub");
		final ProbeMappingCache diskBacked = new ProbeMappingCache(cacheDir);
		assertEquals(Optional.of(cacheDir.toAbsolutePath().normalize()),
				diskBacked.cacheDirectory());
		assertFalse(Files.exists(cacheDir),
				"Cache directory should be created lazily on first write");

		assertThrows(NullPointerException.class,
				() -> new ProbeMappingCache((Path) null));
		assertThrows(NullPointerException.class,
				() -> new ProbeMappingCache(CacheRuntimeInfo.current(),
						(Path) null));

		final Path regularFile = tempDir.resolve("not-a-dir.txt");
		Files.writeString(regularFile, "hello");
		assertThrows(IllegalArgumentException.class,
				() -> new ProbeMappingCache(regularFile));
	}

	@Test
	void disk_store_key_paths_depend_on_all_ten_key_components_and_invalidate_bad_files()
			throws IOException {
		final Path cacheDir = tempDir.resolve("direct-store-test");
		final ProbeMappingDiskStore store = new ProbeMappingDiskStore(cacheDir);

		final ProbeLayoutFingerprint fp = new ProbeLayoutFingerprint(1,
				"abcd1234");
		final ProbeMappingKey base = new ProbeMappingKey(1, "0.8.17", "commit1",
				"9.11", FilterPolicy.STANDARD, EntryProbePolicy.NONE,
				0x0123456789ABCDEFL, "com/example/Alpha", 7, fp);
		final Path basePath = store.entryPathFor(base);

		final List<ProbeMappingKey> variants = List.of(
				new ProbeMappingKey(2, "0.8.17", "commit1", "9.11",
						FilterPolicy.STANDARD, EntryProbePolicy.NONE,
						0x0123456789ABCDEFL, "com/example/Alpha", 7, fp),
				new ProbeMappingKey(1, "0.8.18", "commit1", "9.11",
						FilterPolicy.STANDARD, EntryProbePolicy.NONE,
						0x0123456789ABCDEFL, "com/example/Alpha", 7, fp),
				new ProbeMappingKey(1, "0.8.17", "commit2", "9.11",
						FilterPolicy.STANDARD, EntryProbePolicy.NONE,
						0x0123456789ABCDEFL, "com/example/Alpha", 7, fp),
				new ProbeMappingKey(1, "0.8.17", "commit1", "9.12",
						FilterPolicy.STANDARD, EntryProbePolicy.NONE,
						0x0123456789ABCDEFL, "com/example/Alpha", 7, fp),
				new ProbeMappingKey(1, "0.8.17", "commit1", "9.11",
						FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE,
						0x0123456789ABCDEFL, "com/example/Alpha", 7, fp),
				new ProbeMappingKey(1, "0.8.17", "commit1", "9.11",
						FilterPolicy.STANDARD, EntryProbePolicy.SELECTIVE,
						0x0123456789ABCDEFL, "com/example/Alpha", 7, fp),
				new ProbeMappingKey(1, "0.8.17", "commit1", "9.11",
						FilterPolicy.STANDARD, EntryProbePolicy.NONE,
						0x1123456789ABCDEFL, "com/example/Alpha", 7, fp),
				new ProbeMappingKey(1, "0.8.17", "commit1", "9.11",
						FilterPolicy.STANDARD, EntryProbePolicy.NONE,
						0x0123456789ABCDEFL, "com/example/Beta", 7, fp),
				new ProbeMappingKey(1, "0.8.17", "commit1", "9.11",
						FilterPolicy.STANDARD, EntryProbePolicy.NONE,
						0x0123456789ABCDEFL, "com/example/Alpha", 8, fp),
				new ProbeMappingKey(1, "0.8.17", "commit1", "9.11",
						FilterPolicy.STANDARD, EntryProbePolicy.NONE,
						0x0123456789ABCDEFL, "com/example/Alpha", 7,
						new ProbeLayoutFingerprint(2, "abcd1234")),
				new ProbeMappingKey(1, "0.8.17", "commit1", "9.11",
						FilterPolicy.STANDARD, EntryProbePolicy.NONE,
						0x0123456789ABCDEFL, "com/example/Alpha", 7,
						new ProbeLayoutFingerprint(1, "abcd1235")));

		for (final ProbeMappingKey variant : variants) {
			assertNotEquals(basePath, store.entryPathFor(variant),
					"Key variant collided with base path: " + variant);
		}

		// Direct invalidation checks: corrupt, key mismatch, digest mismatch,
		// and directory at entry path are all removed from disk on load().
		final byte[] classBytes = ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class);
		final byte[] sha = ClassProbeMapBuilder.sha256(classBytes);
		final ClassProbeMapBuilder.BuildOutcome built = ClassProbeMapBuilder
				.build(classBytes, sha, CRC64.classId(classBytes),
						CacheRuntimeInfo.current(), FilterPolicy.STANDARD,
						EntryProbePolicy.NONE);
		assertTrue(built.isSuccess());
		final ClassProbeMap map = built.map();
		assertTrue(store.write(map));
		final Path mapPath = store.entryPathFor(map.key());
		assertTrue(Files.isRegularFile(mapPath));

		// Digest mismatch deletes file on disk.
		final byte[] wrongSha = sha.clone();
		wrongSha[0] ^= 0x01;
		assertEquals(ProbeMappingDiskStore.LoadStatus.INVALID,
				store.load(map.key(), wrongSha).status());
		assertFalse(Files.exists(mapPath));

		// Key mismatch deletes file on disk.
		assertTrue(store.write(map));
		final Path otherPath = store.entryPathFor(base);
		Files.createDirectories(otherPath.getParent());
		Files.copy(mapPath, otherPath, StandardCopyOption.REPLACE_EXISTING);
		assertEquals(ProbeMappingDiskStore.LoadStatus.INVALID,
				store.load(base, sha).status());
		assertFalse(Files.exists(otherPath));

		// Corrupt bytes delete file on disk.
		Files.write(otherPath, new byte[20]);
		assertEquals(ProbeMappingDiskStore.LoadStatus.INVALID,
				store.load(base, sha).status());
		assertFalse(Files.exists(otherPath));

		// Empty directory at entry path is removed on load().
		Files.createDirectory(otherPath);
		assertEquals(ProbeMappingDiskStore.LoadStatus.INVALID,
				store.load(base, sha).status());
		assertFalse(Files.exists(otherPath));

		// Unwritable target (non-empty directory at entry path) causes write()
		// to return false cleanly without leaking temp files.
		Files.createDirectory(mapPath.getParent().resolve("tmp-check"));
		Files.deleteIfExists(mapPath);
		Files.createDirectory(mapPath);
		Files.writeString(mapPath.resolve("blocker"), "block");
		assertFalse(store.write(map));
		assertNoTempFiles(cacheDir);
	}

	@Test
	void disk_round_trip_produces_identical_evidence_across_all_policies_fragments_and_fallbacks()
			throws IOException {
		final Path cacheDir = tempDir.resolve("round-trip-cache");
		final List<byte[]> fixtures = List.of(
				ProbeMappingCacheTest.classBytesOf(
						ProbeMappingCacheTest.EmptyStandardRangeFixture.class),
				ProbeMappingCacheTest.classBytesOf(
						ProbeMappingCacheTest.PopulatedStandardRangeFixture.class),
				ProbeMappingCacheTest.classBytesOf(
						ProbeMappingCacheTest.FilteredMethodsFixture.class),
				ProbeMappingCacheTest.classBytesOf(
						TiaSafeFilterPolicyTest.TiaRecordFixture.class),
				ProbeMappingCacheTest.classBytesOf(
						TiaSafeFilterPolicyTest.TiaEnumFixture.class),
				ProbeMappingCacheTest.classBytesOf(
						TiaSafeFilterPolicyTest.MethodLevelGeneratedFixture.class),
				KotlinInlineFragmentTest.generateMultiClassInlineCaller(
						"org/jacoco/tia/test/DiskMultiInlineKt"),
				KotlinInlineFragmentTest.generateCrossinlineLambdaClass(
						"org/jacoco/tia/test/DiskCrossinlineKt"),
				KotlinInlineFragmentTest.generateGeneratedKotlinInlineCaller(
						"org/jacoco/tia/test/DiskGeneratedInlineKt"),
				ProbeMappingCodecTest.generatePackageInfoClass(
						"org/jacoco/tia/test/disk/package-info"),
				ProbeMappingCodecTest.generateModuleInfoClass(),
				ProbeMappingCacheTest.generateChainingKotlinWhenStringClass(
						"org/jacoco/tia/test/DiskChainingWhenString"));

		final ProbeMappingCache coldBuildCache = new ProbeMappingCache(
				cacheDir);
		final ProbeMappingCache warmReloadCache = new ProbeMappingCache(
				cacheDir);

		long expectedBuilds = 0L;
		long expectedDiskHits = 0L;

		for (final byte[] classBytes : fixtures) {
			final long classId = CRC64.classId(classBytes);
			final ClassReader reader = InstrSupport.classReaderFor(classBytes);
			final String className = reader.getClassName();

			for (final FilterPolicy filterPolicy : FilterPolicy.values()) {
				for (final EntryProbePolicy entryPolicy : EntryProbePolicy
						.values()) {
					final ProbeCounter counter = ProbeCounter.count(reader,
							entryPolicy.toCorePolicy());
					final int totalProbes = counter.getCount();
					final int stdProbes = counter.getStandardCount();
					final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
							.compute(classBytes, entryPolicy);

					// Exercise zero hits, all hits, standard-only hits, and
					// tail-only hits (when entry probes exist).
					final List<boolean[]> vectors = new ArrayList<>();
					vectors.add(new boolean[totalProbes]);
					if (totalProbes > 0) {
						final boolean[] all = new boolean[totalProbes];
						Arrays.fill(all, true);
						vectors.add(all);
					}
					if (stdProbes > 0) {
						final boolean[] firstStd = new boolean[totalProbes];
						firstStd[0] = true;
						vectors.add(firstStd);
					}
					if (totalProbes > stdProbes) {
						final boolean[] tailOnly = new boolean[totalProbes];
						tailOnly[stdProbes] = true;
						vectors.add(tailOnly);
					}

					// First vector populates disk in coldBuildCache, then
					// warmReloadCache loads from disk with zero builds.
					boolean firstForLayout = true;
					for (final boolean[] probes : vectors) {
						final ProbeEvidence evidence = ProbeEvidence.from(
								new ExecutionData(classId, className, probes),
								entryPolicy, fp);
						final ProbeMappingResult before = coldBuildCache
								.resolve(classBytes, filterPolicy, evidence);
						final ProbeMappingResult after = warmReloadCache
								.resolve(classBytes, filterPolicy, evidence);
						assertEquals(before, after,
								"Disk round-trip mismatch for " + className
										+ " (" + filterPolicy + "/"
										+ entryPolicy + ")");
						if (firstForLayout) {
							expectedBuilds++;
							expectedDiskHits++;
							firstForLayout = false;
						}
					}
				}
			}
		}

		assertEquals(expectedBuilds, coldBuildCache.stats().builds());
		assertEquals(expectedBuilds, coldBuildCache.stats().diskWrites());
		assertEquals(0L, coldBuildCache.stats().diskHits());
		assertEquals(0L, coldBuildCache.stats().diskInvalidations());

		assertEquals(0L, warmReloadCache.stats().builds(),
				"Warm reload cache must not rebuild persisted mappings");
		assertEquals(0L, warmReloadCache.stats().misses());
		assertEquals(expectedDiskHits, warmReloadCache.stats().diskHits());
		assertEquals(0L, warmReloadCache.stats().diskWrites());
		assertEquals(0L, warmReloadCache.stats().diskInvalidations());
		assertTrue(warmReloadCache.stats().stockFallbacks() > 0L,
				"Chaining fixture under STANDARD must still exercise stock fallback after disk reload");
		assertNoTempFiles(cacheDir);
	}

	@Test
	void chaining_fallback_state_survives_disk_round_trip_for_standard_tia_safe_and_selective()
			throws IOException {
		final Path cacheDir = tempDir.resolve("chaining-cache");
		final byte[] chainingBytes = ProbeMappingCacheTest
				.generateChainingKotlinWhenStringClass(
						"org/jacoco/tia/test/ChainingDiskState");
		final long classId = CRC64.classId(chainingBytes);
		final ClassReader reader = InstrSupport.classReaderFor(chainingBytes);
		final String className = reader.getClassName();
		final ProbeCounter selCounter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = selCounter.getStandardCount();
		final int totalCount = selCounter.getCount();
		assertTrue(totalCount > stdCount);

		final ProbeLayoutFingerprint fpSel = ProbeLayoutFingerprint
				.compute(chainingBytes, EntryProbePolicy.SELECTIVE);
		final boolean[] probes = new boolean[totalCount];
		probes[0] = true;
		probes[stdCount] = true;
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(classId, className, probes),
				EntryProbePolicy.SELECTIVE, fpSel);

		// 1. Populate both STANDARD and TIA_SAFE in build 1.
		final ProbeMappingCache build1 = new ProbeMappingCache(cacheDir);
		final ProbeMappingResult.Resolved stdBefore = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				build1.resolve(chainingBytes, FilterPolicy.STANDARD, evidence));
		assertTrue(stdBefore.entryEvidenceAvailable());
		assertFalse(stdBefore.enteredMethods().isEmpty());
		assertEquals(1L, build1.stats().stockFallbacks());

		final ProbeMappingResult.Unavailable tiaBefore = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				build1.resolve(chainingBytes, FilterPolicy.TIA_SAFE, evidence));
		assertEquals(UnavailableReason.STOCK_FALLBACK_UNAVAILABLE,
				tiaBefore.reason());
		assertEquals(2L, build1.stats().builds());
		assertEquals(2L, build1.stats().diskWrites());

		// 2. Cold restart with warm disk cache.
		final ProbeMappingCache build2 = new ProbeMappingCache(cacheDir);
		final ProbeMappingResult.Resolved stdAfter = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				build2.resolve(chainingBytes, FilterPolicy.STANDARD, evidence));
		assertEquals(stdBefore, stdAfter);
		assertEquals(1L, build2.stats().stockFallbacks());

		final ProbeMappingResult.Unavailable tiaAfter = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				build2.resolve(chainingBytes, FilterPolicy.TIA_SAFE, evidence));
		assertEquals(UnavailableReason.STOCK_FALLBACK_UNAVAILABLE,
				tiaAfter.reason());
		assertEquals(0L, build2.stats().builds());
		assertEquals(2L, build2.stats().diskHits());

		// 3. Failing stock analyzer after disk reload returns explicit
		// Unavailable.
		final ProbeMappingCache failingStockCache = new ProbeMappingCache(
				CacheRuntimeInfo.current(), cacheDir,
				(key, stdProbes, skipped, bytes, hitIds) -> {
					throw new IOException("simulated stock failure");
				});
		final ProbeMappingResult.Unavailable stockFailed = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, failingStockCache.resolve(
						chainingBytes, FilterPolicy.STANDARD, evidence));
		assertEquals(UnavailableReason.STOCK_FALLBACK_UNAVAILABLE,
				stockFailed.reason());
		assertEquals(1L, failingStockCache.stats().diskHits());
		assertEquals(0L, failingStockCache.stats().builds());
	}

	@Test
	void warm_disk_hit_publishes_verified_standard_prefix_for_entry_policy_upgrade()
			throws IOException {
		final Path cacheDir = tempDir.resolve("prefix-reuse-cache");
		final byte[] classBytes = ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int noneCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final int selCount = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		final ProbeLayoutFingerprint fpNone = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpSel = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);

		// Build 1 persists only EntryProbePolicy.NONE.
		final ProbeMappingCache build1 = new ProbeMappingCache(cacheDir);
		final ProbeEvidence evNone = ProbeEvidence.from(
				new ExecutionData(classId, className, new boolean[noneCount]),
				EntryProbePolicy.NONE, fpNone);
		assertInstanceOf(ProbeMappingResult.Resolved.class,
				build1.resolve(classBytes, FilterPolicy.STANDARD, evNone));
		assertEquals(1L, build1.stats().builds());
		assertEquals(1L, build1.stats().diskWrites());

		// Build 2 loads NONE from disk, then upgrades to SELECTIVE reusing the
		// verified standard prefix without re-running filters.
		final ProbeMappingCache build2 = new ProbeMappingCache(cacheDir);
		assertInstanceOf(ProbeMappingResult.Resolved.class,
				build2.resolve(classBytes, FilterPolicy.STANDARD, evNone));
		assertEquals(1L, build2.stats().diskHits());
		assertEquals(0L, build2.stats().builds());

		final boolean[] selProbes = new boolean[selCount];
		selProbes[noneCount] = true;
		final ProbeEvidence evSel = ProbeEvidence.from(
				new ExecutionData(classId, className, selProbes),
				EntryProbePolicy.SELECTIVE, fpSel);
		final ProbeMappingResult.Resolved selRes = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				build2.resolve(classBytes, FilterPolicy.STANDARD, evSel));
		assertTrue(selRes.entryEvidenceAvailable());
		assertFalse(selRes.enteredMethods().isEmpty());
		assertEquals(1L, build2.stats().standardPrefixReuses());
		assertEquals(1L, build2.stats().builds());
		assertEquals(1L, build2.stats().diskWrites());
	}

	@Test
	void truncated_corrupt_checksum_mismatched_and_wrong_version_files_are_invalidated_and_rebuilt()
			throws IOException {
		final Path cacheDir = tempDir.resolve("corruption-recovery-cache");
		final byte[] classBytes = KotlinInlineFragmentTest
				.generateMultiClassInlineCaller(
						"org/jacoco/tia/test/RecoveryCallerKt");
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int totalCount = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);
		final boolean[] allHits = new boolean[totalCount];
		Arrays.fill(allHits, true);
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(classId, className, allHits),
				EntryProbePolicy.SELECTIVE, fp);

		final ProbeMappingCache initialCache = new ProbeMappingCache(cacheDir);
		final ProbeMappingResult.Resolved baseline = assertInstanceOf(
				ProbeMappingResult.Resolved.class, initialCache
						.resolve(classBytes, FilterPolicy.STANDARD, evidence));
		final Path entryPath = initialCache
				.diskEntryPathFor(baseline.identity());
		assertNotNull(entryPath);
		assertTrue(Files.isRegularFile(entryPath));
		final byte[] validDiskBytes = Files.readAllBytes(entryPath);

		// Build corruption scenarios:
		// 1. Empty file (0 bytes)
		// 2. Truncated header (5 bytes)
		// 3. Truncated payload (half length)
		// 4. Trailing garbage bytes
		// 5. Bad magic
		// 6. Bit-flipped checksum
		// 7. Bit-flipped payload byte
		// 8. Wrong codec version (with valid recomputed CRC)
		final byte[] trailing = Arrays.copyOf(validDiskBytes,
				validDiskBytes.length + 3);
		trailing[validDiskBytes.length] = 0x55;

		final byte[] badMagic = validDiskBytes.clone();
		badMagic[0] = 'Z';

		final byte[] badChecksum = validDiskBytes.clone();
		badChecksum[11] ^= 0x40;

		final byte[] badPayload = validDiskBytes.clone();
		badPayload[validDiskBytes.length - 1] ^= 0x01;

		final byte[] wrongCodecVersion = validDiskBytes.clone();
		wrongCodecVersion[4] = 0;
		wrongCodecVersion[5] = (byte) (ProbeMappingCodec.CODEC_VERSION + 1);
		ProbeMappingCodecTest.recomputeHeaderCrc(wrongCodecVersion);

		final List<byte[]> corruptPayloads = List.of(new byte[0],
				Arrays.copyOf(validDiskBytes, 5),
				Arrays.copyOf(validDiskBytes, validDiskBytes.length / 2),
				trailing, badMagic, badChecksum, badPayload, wrongCodecVersion);

		for (int i = 0; i < corruptPayloads.size(); i++) {
			Files.write(entryPath, corruptPayloads.get(i));

			final ProbeMappingCache recovering = new ProbeMappingCache(
					cacheDir);
			final ProbeMappingResult.Resolved recovered = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					recovering.resolve(classBytes, FilterPolicy.STANDARD,
							evidence),
					"Recovery failed for scenario " + i);
			assertEquals(baseline, recovered,
					"Recovered evidence drifted for scenario " + i);
			assertEquals(1L, recovering.stats().diskInvalidations(),
					"Expected invalidation for scenario " + i);
			assertEquals(1L, recovering.stats().misses(),
					"Expected miss for scenario " + i);
			assertEquals(1L, recovering.stats().builds(),
					"Expected rebuild for scenario " + i);
			assertEquals(1L, recovering.stats().diskWrites(),
					"Expected rewrite for scenario " + i);
			assertEquals(0L, recovering.stats().diskHits());

			// Next cold cache must hit the repaired disk entry cleanly.
			final ProbeMappingCache verifyWarm = new ProbeMappingCache(
					cacheDir);
			final ProbeMappingResult.Resolved warm = assertInstanceOf(
					ProbeMappingResult.Resolved.class, verifyWarm.resolve(
							classBytes, FilterPolicy.STANDARD, evidence));
			assertEquals(baseline, warm);
			assertEquals(1L, verifyWarm.stats().diskHits());
			assertEquals(0L, verifyWarm.stats().builds());
			assertEquals(0L, verifyWarm.stats().diskInvalidations());
		}

		// Directory placed at entry path does not crash resolution.
		Files.delete(entryPath);
		Files.createDirectory(entryPath);
		final ProbeMappingCache dirConflictCache = new ProbeMappingCache(
				cacheDir);
		final ProbeMappingResult.Resolved afterDirConflict = assertInstanceOf(
				ProbeMappingResult.Resolved.class, dirConflictCache
						.resolve(classBytes, FilterPolicy.STANDARD, evidence));
		assertEquals(baseline, afterDirConflict);
		assertEquals(1L, dirConflictCache.stats().diskInvalidations());
		assertEquals(1L, dirConflictCache.stats().builds());
	}

	@Test
	void stale_runtime_policy_and_swapped_disk_entries_are_rejected_and_rebuilt()
			throws IOException {
		final Path cacheDir = tempDir.resolve("stale-identity-cache");
		final byte[] classBytes = ProbeMappingCacheTest
				.classBytesOf(TiaSafeFilterPolicyTest.TiaRecordFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final boolean[] allHits = new boolean[probeCount];
		Arrays.fill(allHits, true);
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(classId, className, allHits),
				EntryProbePolicy.NONE, fp);

		final CacheRuntimeInfo current = CacheRuntimeInfo.current();
		final ProbeMappingCache v1Cache = new ProbeMappingCache(current,
				cacheDir);
		final ProbeMappingResult.Resolved stdResult = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				v1Cache.resolve(classBytes, FilterPolicy.STANDARD, evidence));
		final Path stdPath = v1Cache.diskEntryPathFor(stdResult.identity());

		// 1. Every CacheRuntimeInfo component isolates disk entries naturally
		// AND rejects a swapped entry placed at the new path.
		final List<CacheRuntimeInfo> alternateRuntimes = List.of(
				new CacheRuntimeInfo(current.formatVersion() + 1,
						current.jacocoVersion(), current.jacocoCommit(),
						current.asmVersion()),
				new CacheRuntimeInfo(current.formatVersion(),
						current.jacocoVersion() + "-next",
						current.jacocoCommit(), current.asmVersion()),
				new CacheRuntimeInfo(current.formatVersion(),
						current.jacocoVersion(),
						current.jacocoCommit() + "-other",
						current.asmVersion()),
				new CacheRuntimeInfo(current.formatVersion(),
						current.jacocoVersion(), current.jacocoCommit(),
						current.asmVersion() + "-next"));

		for (final CacheRuntimeInfo otherRuntime : alternateRuntimes) {
			final ProbeMappingKey otherKey = ProbeMappingKey.of(otherRuntime,
					FilterPolicy.STANDARD, EntryProbePolicy.NONE, classId,
					className, probeCount, fp);
			final ProbeMappingCache naturalCache = new ProbeMappingCache(
					otherRuntime, cacheDir);
			final Path otherPath = naturalCache.diskEntryPathFor(otherKey);
			assertNotEquals(stdPath, otherPath);

			// Copy stale v1 entry into the new runtime's path.
			Files.createDirectories(otherPath.getParent());
			Files.copy(stdPath, otherPath, StandardCopyOption.REPLACE_EXISTING);

			final ProbeMappingResult.Resolved rebuilt = assertInstanceOf(
					ProbeMappingResult.Resolved.class, naturalCache.resolve(
							classBytes, FilterPolicy.STANDARD, evidence));
			assertEquals(otherRuntime.formatVersion(),
					rebuilt.identity().formatVersion());
			assertEquals(otherRuntime.jacocoVersion(),
					rebuilt.identity().jacocoVersion());
			assertEquals(otherRuntime.jacocoCommit(),
					rebuilt.identity().jacocoCommit());
			assertEquals(otherRuntime.asmVersion(),
					rebuilt.identity().asmVersion());
			assertEquals(1L, naturalCache.stats().diskInvalidations());
			assertEquals(1L, naturalCache.stats().builds());
			assertEquals(0L, naturalCache.stats().diskHits());

			// withRuntimeInfo also shares the disk store cleanly.
			final ProbeMappingCache view = v1Cache
					.withRuntimeInfo(otherRuntime);
			final ProbeMappingResult.Resolved viewRes = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					view.resolve(classBytes, FilterPolicy.STANDARD, evidence));
			assertEquals(rebuilt, viewRes);
			assertEquals(1L, view.stats().diskHits());
			assertEquals(0L, view.stats().builds());
		}

		// 2. Swapping a STANDARD entry file onto the TIA_SAFE path is detected,
		// invalidated, and rebuilt with full TIA_SAFE record evidence.
		final ProbeMappingKey tiaKey = ProbeMappingKey.of(current,
				FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE, classId,
				className, probeCount, fp);
		final ProbeMappingCache tiaCache = new ProbeMappingCache(current,
				cacheDir);
		final Path tiaPath = tiaCache.diskEntryPathFor(tiaKey);
		Files.createDirectories(tiaPath.getParent());
		Files.copy(stdPath, tiaPath, StandardCopyOption.REPLACE_EXISTING);

		final ProbeMappingResult.Resolved tiaResult = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				tiaCache.resolve(classBytes, FilterPolicy.TIA_SAFE, evidence));
		assertEquals(FilterPolicy.TIA_SAFE,
				tiaResult.identity().filterPolicy());
		assertTrue(
				tiaResult.hitMethods().size() > stdResult.hitMethods().size());
		assertEquals(1L, tiaCache.stats().diskInvalidations());
		assertEquals(1L, tiaCache.stats().builds());
		assertEquals(0L, tiaCache.stats().diskHits());
	}

	@Test
	void unrebuildable_corrupt_or_mismatched_entries_return_explicit_unavailable_and_invalidate()
			throws IOException {
		final Path cacheDir = tempDir.resolve("unrebuildable-cache");
		final byte[] validBytes = ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class);
		final long classId = CRC64.classId(validBytes);
		final ClassReader reader = InstrSupport.classReaderFor(validBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(validBytes, EntryProbePolicy.NONE);
		final ProbeEvidence validEvidence = ProbeEvidence.from(
				new ExecutionData(classId, className, new boolean[probeCount]),
				EntryProbePolicy.NONE, fp);

		// Seed a valid disk entry first.
		final ProbeMappingCache seed = new ProbeMappingCache(cacheDir);
		final ProbeMappingResult.Resolved seeded = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				seed.resolve(validBytes, FilterPolicy.STANDARD, validEvidence));
		final Path entryPath = seed.diskEntryPathFor(seeded.identity());
		assertTrue(Files.isRegularFile(entryPath));

		// 1. Truncated/too-short class bytes -> INVALID_CLASS_BYTES
		final ProbeMappingCache c1 = new ProbeMappingCache(cacheDir);
		final ProbeMappingResult.Unavailable r1 = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				c1.resolve(new byte[] { 1, 2, 3 }, FilterPolicy.STANDARD,
						validEvidence));
		assertEquals(UnavailableReason.INVALID_CLASS_BYTES, r1.reason());

		// 2. Missing layout fingerprint -> MISSING_LAYOUT_FINGERPRINT
		final ProbeEvidence noFp = ProbeEvidence.from(
				new ExecutionData(classId, className, new boolean[probeCount]),
				EntryProbePolicy.NONE, null);
		final ProbeMappingResult.Unavailable r2 = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				c1.resolve(validBytes, FilterPolicy.STANDARD, noFp));
		assertEquals(UnavailableReason.MISSING_LAYOUT_FINGERPRINT, r2.reason());

		// 3. Class ID mismatch -> CLASS_ID_MISMATCH
		final ProbeEvidence wrongId = ProbeEvidence
				.from(new ExecutionData(classId ^ 1L, className,
						new boolean[probeCount]), EntryProbePolicy.NONE, fp);
		final ProbeMappingResult.Unavailable r3 = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				c1.resolve(validBytes, FilterPolicy.STANDARD, wrongId));
		assertEquals(UnavailableReason.CLASS_ID_MISMATCH, r3.reason());

		// 4. Corrupt file on disk + malformed class bytes with matching classId
		// -> INVALID_CLASS_BYTES and bad file is removed from disk!
		final byte[] corruptClassBytes = new byte[32];
		Arrays.fill(corruptClassBytes, (byte) 0x5A);
		final long corruptClassId = CRC64.classId(corruptClassBytes);
		final ProbeEvidence corruptEvidence = ProbeEvidence
				.from(new ExecutionData(corruptClassId, className,
						new boolean[probeCount]), EntryProbePolicy.NONE, fp);
		final ProbeMappingKey corruptKey = ProbeMappingKey.of(
				CacheRuntimeInfo.current(), FilterPolicy.STANDARD,
				EntryProbePolicy.NONE, corruptClassId, className, probeCount,
				fp);
		final ProbeMappingCache c4 = new ProbeMappingCache(cacheDir);
		final Path corruptPath = c4.diskEntryPathFor(corruptKey);
		Files.createDirectories(corruptPath.getParent());
		Files.write(corruptPath, new byte[] { 'B', 'A', 'D' });

		final ProbeMappingResult.Unavailable r4 = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				c4.resolve(corruptClassBytes, FilterPolicy.STANDARD,
						corruptEvidence));
		assertEquals(UnavailableReason.INVALID_CLASS_BYTES, r4.reason());
		assertEquals(1L, c4.stats().diskInvalidations());
		assertEquals(0L, c4.stats().builds());
		assertEquals(0L, c4.stats().diskWrites());
		assertFalse(Files.exists(corruptPath),
				"Invalid disk entry must be removed when rebuild fails");

		// 5. Corrupt file on disk + already-instrumented class bytes (synthetic
		// $jacocoData field, no Instrumenter call for PIT compatibility) ->
		// INSTRUMENTED_CLASS_BYTES and bad file removed!
		final byte[] instrumentedBytes = generateSyntheticInstrumentedClass(
				"org/jacoco/tia/test/SyntheticInstrumented");
		final long instrClassId = CRC64.classId(instrumentedBytes);
		final ProbeEvidence instrEvidence = ProbeEvidence
				.from(new ExecutionData(instrClassId,
						"org/jacoco/tia/test/SyntheticInstrumented",
						new boolean[1]), EntryProbePolicy.NONE, fp);
		final ProbeMappingKey instrKey = ProbeMappingKey.of(
				CacheRuntimeInfo.current(), FilterPolicy.STANDARD,
				EntryProbePolicy.NONE, instrClassId,
				"org/jacoco/tia/test/SyntheticInstrumented", 1, fp);
		final ProbeMappingCache c5 = new ProbeMappingCache(cacheDir);
		final Path instrPath = c5.diskEntryPathFor(instrKey);
		Files.createDirectories(instrPath.getParent());
		Files.write(instrPath, new byte[] { 'J', 'T', 'P', 'M', 0, 99 });

		final ProbeMappingResult.Unavailable r5 = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				c5.resolve(instrumentedBytes, FilterPolicy.STANDARD,
						instrEvidence));
		assertEquals(UnavailableReason.INSTRUMENTED_CLASS_BYTES, r5.reason());
		assertEquals(1L, c5.stats().diskInvalidations());
		assertFalse(Files.exists(instrPath));

		// 6. Corrupt file on disk + class name, probe count, and layout
		// fingerprint mismatches -> explicit Unavailable + bad file deleted!
		final ProbeEvidence wrongName = ProbeEvidence
				.from(new ExecutionData(classId, "com/example/WrongName",
						new boolean[probeCount]), EntryProbePolicy.NONE, fp);
		assertCorruptFileRejectedAndDeleted(cacheDir, validBytes, wrongName,
				UnavailableReason.CLASS_NAME_MISMATCH);

		final ProbeEvidence wrongCount = ProbeEvidence.from(
				new ExecutionData(classId, className,
						new boolean[probeCount + 1]),
				EntryProbePolicy.NONE, fp);
		assertCorruptFileRejectedAndDeleted(cacheDir, validBytes, wrongCount,
				UnavailableReason.PROBE_COUNT_MISMATCH);

		final ProbeEvidence wrongFp = ProbeEvidence.from(
				new ExecutionData(classId, className, new boolean[probeCount]),
				EntryProbePolicy.NONE, new ProbeLayoutFingerprint(
						ProbeLayoutFingerprint.CURRENT_VERSION, "deadbeef"));
		assertCorruptFileRejectedAndDeleted(cacheDir, validBytes, wrongFp,
				UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH);

		// 7. Java 8 vs Java 9 CRC64 header alias: valid v8 file on disk MUST
		// NOT be reused when Java 9 aliased class bytes are passed with v8's
		// fingerprint -> invalidated and rejected with
		// LAYOUT_FINGERPRINT_MISMATCH!
		final byte[] java8Bytes = ProbeMappingCacheTest.generateTwoMethodClass(
				Opcodes.V1_8, "org/jacoco/tia/test/DiskHeaderAlias", false,
				null);
		final byte[] java9AliasBytes = java8Bytes.clone();
		java9AliasBytes[7] = (byte) Opcodes.V9;
		assertEquals(CRC64.classId(java8Bytes), CRC64.classId(java9AliasBytes));
		final long aliasId = CRC64.classId(java8Bytes);
		final int aliasProbes = ProbeCounter
				.count(InstrSupport.classReaderFor(java8Bytes),
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint v8Fp = ProbeLayoutFingerprint
				.compute(java8Bytes, EntryProbePolicy.NONE);
		final ProbeEvidence v8Evidence = ProbeEvidence.from(new ExecutionData(
				aliasId, "org/jacoco/tia/test/DiskHeaderAlias",
				new boolean[aliasProbes]), EntryProbePolicy.NONE, v8Fp);

		final ProbeMappingCache v8Seed = new ProbeMappingCache(cacheDir);
		assertInstanceOf(ProbeMappingResult.Resolved.class,
				v8Seed.resolve(java8Bytes, FilterPolicy.STANDARD, v8Evidence));

		final ProbeMappingCache aliasCheck = new ProbeMappingCache(cacheDir);
		final ProbeMappingResult.Unavailable aliasRes = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, aliasCheck.resolve(
						java9AliasBytes, FilterPolicy.STANDARD, v8Evidence));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				aliasRes.reason());
		assertEquals(1L, aliasCheck.stats().diskInvalidations());
		assertEquals(0L, aliasCheck.stats().diskHits());
	}

	@Test
	void concurrent_readers_and_writers_never_observe_partial_entries()
			throws Exception {
		final Path cacheDir = tempDir.resolve("concurrent-disk-cache");
		final List<byte[]> classes = List.of(ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class),
				ProbeMappingCacheTest.classBytesOf(
						TiaSafeFilterPolicyTest.TiaRecordFixture.class),
				KotlinInlineFragmentTest.generateMultiClassInlineCaller(
						"org/jacoco/tia/test/ConcurrentDiskInlineKt"),
				ProbeMappingCacheTest.generateChainingKotlinWhenStringClass(
						"org/jacoco/tia/test/ConcurrentDiskChaining"));

		// Compute expected reference results single-threaded.
		final record Case(byte[] bytes, FilterPolicy filterPolicy,
				EntryProbePolicy entryPolicy, ProbeEvidence evidence,
				ProbeMappingResult expected) {
		}
		final ProbeMappingCache refCache = new ProbeMappingCache();
		final List<Case> cases = new ArrayList<>();
		for (final byte[] bytes : classes) {
			final long classId = CRC64.classId(bytes);
			final ClassReader reader = InstrSupport.classReaderFor(bytes);
			final String className = reader.getClassName();
			for (final FilterPolicy fp : FilterPolicy.values()) {
				for (final EntryProbePolicy ep : EntryProbePolicy.values()) {
					final int count = ProbeCounter
							.count(reader, ep.toCorePolicy()).getCount();
					final boolean[] all = new boolean[count];
					Arrays.fill(all, true);
					final ProbeLayoutFingerprint layoutFp = ProbeLayoutFingerprint
							.compute(bytes, ep);
					final ProbeEvidence ev = ProbeEvidence.from(
							new ExecutionData(classId, className, all), ep,
							layoutFp);
					final ProbeMappingResult expected = refCache.resolve(bytes,
							fp, ev);
					cases.add(new Case(bytes, fp, ep, ev, expected));
				}
			}
		}

		// Phase 1: 12 independent threads simulating separate JVMs (fresh
		// ProbeMappingCache instances per iteration) racing to read and write
		// the exact same disk entries simultaneously, while a writer thread
		// continuously re-persists valid entries via ProbeMappingDiskStore.
		final int threadCount = 12;
		final int iterationsPerThread = 25;
		final ProbeMappingDiskStore directStore = new ProbeMappingDiskStore(
				cacheDir);
		final List<ClassProbeMap> directMaps = new ArrayList<>();
		for (final Case c : cases) {
			final ClassProbeMapBuilder.BuildOutcome built = ClassProbeMapBuilder
					.build(c.bytes, ClassProbeMapBuilder.sha256(c.bytes),
							CRC64.classId(c.bytes), CacheRuntimeInfo.current(),
							c.filterPolicy, c.entryPolicy);
			assertTrue(built.isSuccess());
			directMaps.add(built.map());
		}

		final ExecutorService pool = Executors.newFixedThreadPool(threadCount);
		final CyclicBarrier barrier = new CyclicBarrier(threadCount);
		final AtomicBoolean stopWriter = new AtomicBoolean(false);
		try {
			final List<Callable<Void>> tasks = new ArrayList<>();
			// 2 dedicated writer threads continuously overwriting entries
			// atomically while readers load them.
			for (int w = 0; w < 2; w++) {
				final int writerId = w;
				tasks.add(() -> {
					barrier.await(10, TimeUnit.SECONDS);
					final Random rng = new Random(1000L + writerId);
					while (!stopWriter.get()) {
						final ClassProbeMap map = directMaps
								.get(rng.nextInt(directMaps.size()));
						assertTrue(directStore.write(map));
					}
					return null;
				});
			}
			// 10 reader/builder threads alternating fresh caches and a shared
			// cache.
			final ProbeMappingCache sharedCache = new ProbeMappingCache(
					cacheDir);
			for (int t = 0; t < threadCount - 2; t++) {
				final int threadId = t;
				tasks.add(() -> {
					barrier.await(10, TimeUnit.SECONDS);
					final Random rng = new Random(2000L + threadId);
					for (int iter = 0; iter < iterationsPerThread; iter++) {
						final Case c = cases.get(rng.nextInt(cases.size()));
						final ProbeMappingCache cache = (iter % 2 == 0)
								? new ProbeMappingCache(cacheDir)
								: sharedCache;
						final ProbeMappingResult actual = cache.resolve(c.bytes,
								c.filterPolicy, c.evidence);
						assertEquals(c.expected, actual,
								"Concurrent disk result mismatch on thread "
										+ threadId + " iter " + iter);
					}
					return null;
				});
			}

			final List<Future<Void>> futures = new ArrayList<>();
			for (final Callable<Void> task : tasks) {
				futures.add(pool.submit(task));
			}
			// Wait for all reader/builder threads (indices 2..threadCount-1)
			for (int i = 2; i < futures.size(); i++) {
				futures.get(i).get(60, TimeUnit.SECONDS);
			}
			stopWriter.set(true);
			futures.get(0).get(30, TimeUnit.SECONDS);
			futures.get(1).get(30, TimeUnit.SECONDS);
		} finally {
			stopWriter.set(true);
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}

		// Phase 2: Concurrent corruption injection while readers continuously
		// resolve from fresh caches -> every reader still gets exact evidence!
		final Case target = cases.get(0);
		final ProbeMappingResult.Resolved targetResolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class, target.expected);
		final Path targetPath = directStore
				.entryPathFor(targetResolved.identity());

		final ExecutorService pool2 = Executors.newFixedThreadPool(8);
		final CyclicBarrier barrier2 = new CyclicBarrier(8);
		final AtomicBoolean stopCorrupter = new AtomicBoolean(false);
		try {
			final List<Future<Void>> futures = new ArrayList<>();
			futures.add(pool2.submit(() -> {
				barrier2.await(10, TimeUnit.SECONDS);
				final Path parent = targetPath.getParent();
				Files.createDirectories(parent);
				int step = 0;
				while (!stopCorrupter.get()) {
					final Path tmp = Files.createTempFile(parent, ".corrupt.",
							".tmp");
					try {
						Files.write(tmp, (step++ % 2 == 0)
								? new byte[] { 'J', 'T', 'P', 'M', 0, 99 }
								: new byte[] { 1, 2, 3 });
						Files.move(tmp, targetPath,
								StandardCopyOption.ATOMIC_MOVE,
								StandardCopyOption.REPLACE_EXISTING);
					} finally {
						Files.deleteIfExists(tmp);
					}
				}
				return null;
			}));
			for (int t = 0; t < 7; t++) {
				futures.add(pool2.submit(() -> {
					barrier2.await(10, TimeUnit.SECONDS);
					for (int i = 0; i < 30; i++) {
						final ProbeMappingCache fresh = new ProbeMappingCache(
								cacheDir);
						final ProbeMappingResult res = fresh.resolve(
								target.bytes, target.filterPolicy,
								target.evidence);
						assertEquals(target.expected, res);
					}
					return null;
				}));
			}
			for (int i = 1; i < futures.size(); i++) {
				futures.get(i).get(60, TimeUnit.SECONDS);
			}
			stopCorrupter.set(true);
			futures.get(0).get(30, TimeUnit.SECONDS);
		} finally {
			stopCorrupter.set(true);
			pool2.shutdownNow();
			assertTrue(pool2.awaitTermination(10, TimeUnit.SECONDS));
		}

		assertNoTempFiles(cacheDir);
	}

	@Test
	void tia_evidence_collector_reuses_warm_disk_cache_across_instances()
			throws IOException {
		final Path cacheDir = tempDir.resolve("collector-warm-cache");
		final byte[] classBytes = ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);

		final boolean[] probes = new boolean[probeCount];
		Arrays.fill(probes, true);
		final TiaClassLayoutProvenance provenance = TiaClassLayoutProvenance.of(
				TiaEntryProbePolicy.SELECTIVE, probeCount, fp.version(),
				fp.value());
		final ITiaAgent fakeAgent = new ITiaAgent() {
			@Override
			public String getVersion() {
				return JaCoCo.VERSION;
			}

			@Override
			public String getCommitId() {
				return JaCoCo.COMMITID;
			}

			@Override
			public String getSessionId() {
				return "sess-1";
			}

			@Override
			public void setSessionId(final String id) {
			}

			@Override
			public String getJvmId() {
				return "jvm-1";
			}

			@Override
			public TiaEntryProbePolicy getEntryProbePolicy() {
				return TiaEntryProbePolicy.SELECTIVE;
			}

			@Override
			public TiaCollectionOutcome collectHitsAndReset(
					final TiaCollectionRequest request,
					final ITiaEvidenceListener listener) {
				final TiaEvidenceMetadata metadata = new TiaEvidenceMetadata(1L,
						"sess-1", "jvm-1", request.getTestRunId(),
						request.getInvocationId(), request.getAttemptId(), 1L,
						2L, request.getScope(), request.isQuiescent(), true, 1,
						JaCoCo.VERSION, JaCoCo.COMMITID,
						TiaEntryProbePolicy.SELECTIVE, fp.version());
				listener.onCollectionStart(metadata);
				listener.onClassHits(classId, className, probes, provenance);
				listener.onCollectionEnd(metadata);
				final TiaEvidenceSnapshot snapshot = new TiaEvidenceSnapshot(
						metadata, Collections.emptyList());
				return new TiaCollectionOutcome(TiaCollectionStatus.COMPLETE,
						TiaDeliveryOutcome.DELIVERED,
						TiaEvidenceCompleteness.COMPLETE, null, snapshot,
						metadata, null);
			}

			@Override
			public TiaEvidenceSnapshot captureHitsAndReset(
					final TiaCollectionRequest request) {
				throw new UnsupportedOperationException();
			}

			@Override
			public List<TiaEvidenceSnapshot> getPendingSnapshots() {
				return List.of();
			}

			@Override
			public TiaEvidenceSnapshot getPendingSnapshot(
					final long snapshotId) {
				return null;
			}

			@Override
			public TiaCollectionOutcome acknowledgeDelivery(
					final long snapshotId) {
				throw new UnsupportedOperationException();
			}

			@Override
			public TiaCollectionOutcome recordKnownLoss(final long snapshotId,
					final Throwable cause) {
				throw new UnsupportedOperationException();
			}

			@Override
			public TiaCollectionOutcome recordUncertainDelivery(
					final long collectionSeq, final Throwable failure) {
				throw new UnsupportedOperationException();
			}
		};
		final ClassBytesProvider provider = ClassBytesProvider
				.fromMap(Map.of(className, classBytes));

		final ProbeMappingCache coldCache = new ProbeMappingCache(cacheDir);
		final TiaEvidenceCollector coldCollector = new TiaEvidenceCollector(
				coldCache, provider, FilterPolicy.STANDARD, name -> true);
		final AttemptEvidence coldAttempt = coldCollector.collectAttempt(
				fakeAgent, "run-1", "inv-1", "att-1", 1,
				TestAttemptOutcome.SUCCESSFUL, true);
		assertEquals(TiaEvidenceCompleteness.COMPLETE,
				coldAttempt.completeness());
		assertEquals(1L, coldCache.stats().builds());
		assertEquals(1L, coldCache.stats().diskWrites());

		final ProbeMappingCache warmCache = new ProbeMappingCache(cacheDir);
		final TiaEvidenceCollector warmCollector = new TiaEvidenceCollector(
				warmCache, provider, FilterPolicy.STANDARD, name -> true);
		final AttemptEvidence warmAttempt = warmCollector.collectAttempt(
				fakeAgent, "run-1", "inv-1", "att-2", 2,
				TestAttemptOutcome.SUCCESSFUL, true);
		assertEquals(TiaEvidenceCompleteness.COMPLETE,
				warmAttempt.completeness());
		assertEquals(coldAttempt.classEvidence(), warmAttempt.classEvidence());
		assertEquals(0L, warmCache.stats().builds());
		assertEquals(1L, warmCache.stats().diskHits());
	}

	private static void assertCorruptFileRejectedAndDeleted(final Path cacheDir,
			final byte[] classBytes, final ProbeEvidence mismatchedEvidence,
			final UnavailableReason expectedReason) throws IOException {
		final ProbeHits hits = mismatchedEvidence.probeHits();
		final ProbeMappingKey key = ProbeMappingKey.of(
				CacheRuntimeInfo.current(), FilterPolicy.STANDARD,
				mismatchedEvidence.entryProbePolicy(), hits.classId(),
				hits.className(), hits.probeCount(),
				mismatchedEvidence.layoutFingerprint());
		final ProbeMappingCache cache = new ProbeMappingCache(cacheDir);
		final Path path = cache.diskEntryPathFor(key);
		Files.createDirectories(path.getParent());
		Files.write(path, new byte[] { 'C', 'O', 'R', 'R', 'U', 'P', 'T' });

		final ProbeMappingResult.Unavailable result = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, cache.resolve(classBytes,
						FilterPolicy.STANDARD, mismatchedEvidence));
		assertEquals(expectedReason, result.reason());
		assertEquals(1L, cache.stats().diskInvalidations());
		assertEquals(0L, cache.stats().builds());
		assertEquals(0L, cache.stats().diskWrites());
		assertFalse(Files.exists(path),
				"Corrupt file should be invalidated even when rebuild fails for "
						+ expectedReason);
	}

	private static void assertNoTempFiles(final Path cacheDir)
			throws IOException {
		if (!Files.exists(cacheDir)) {
			return;
		}
		try (Stream<Path> walk = Files.walk(cacheDir)) {
			final List<Path> tempFiles = walk.filter(Files::isRegularFile)
					.filter(p -> p.getFileName().toString().endsWith(".tmp"))
					.toList();
			assertTrue(tempFiles.isEmpty(),
					"Found leaked temporary files: " + tempFiles);
		}
	}

	private static byte[] generateSyntheticInstrumentedClass(
			final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, internalName, null,
				"java/lang/Object", null);
		cw.visitField(
				Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC
						| Opcodes.ACC_SYNTHETIC,
				InstrSupport.DATAFIELD_NAME, InstrSupport.DATAFIELD_DESC, null,
				null).visitEnd();
		final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "work",
				"()V", null, null);
		mv.visitCode();
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 1);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

}
