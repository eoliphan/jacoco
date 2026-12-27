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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.objectweb.asm.ClassReader;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Property-based tests verifying {@link ProbeMappingCache} disk persistence
 * round-trip equivalence and corruption recovery across diverse Java and Kotlin
 * bytecode fixtures.
 */
class ProbeMappingDiskPersistenceProperties {

	private record FixtureData(byte[] classBytes, long classId,
			String className, int noneProbeCount, int selectiveProbeCount,
			ProbeLayoutFingerprint fpNone, ProbeLayoutFingerprint fpSelective) {

		int probeCount(final EntryProbePolicy policy) {
			return policy == EntryProbePolicy.NONE ? noneProbeCount
					: selectiveProbeCount;
		}

		ProbeLayoutFingerprint fingerprint(final EntryProbePolicy policy) {
			return policy == EntryProbePolicy.NONE ? fpNone : fpSelective;
		}
	}

	private static final List<FixtureData> CORPUS = List.of(
			loadFixture(ProbeMappingCacheTest.EmptyStandardRangeFixture.class),
			loadFixture(
					ProbeMappingCacheTest.PopulatedStandardRangeFixture.class),
			loadFixture(ProbeMappingCacheTest.FilteredMethodsFixture.class),
			loadFixture(TiaSafeFilterPolicyTest.TiaRecordFixture.class),
			loadFixture(TiaSafeFilterPolicyTest.TiaEnumFixture.class),
			loadFixture(
					TiaSafeFilterPolicyTest.MethodLevelGeneratedFixture.class),
			loadFixture(Analyzer.class),
			loadBytes(KotlinInlineFragmentTest.generateMultiClassInlineCaller(
					"org/jacoco/tia/test/PropDiskMultiInlineKt")),
			loadBytes(KotlinInlineFragmentTest.generateCrossinlineLambdaClass(
					"org/jacoco/tia/test/PropDiskCrossinlineKt")),
			loadBytes(KotlinInlineFragmentTest
					.generateGeneratedKotlinInlineCaller(
							"org/jacoco/tia/test/PropDiskGeneratedInlineKt")),
			loadBytes(
					ProbeMappingCacheTest.generateChainingKotlinWhenStringClass(
							"org/jacoco/tia/test/PropDiskChainingWhenString")),
			loadBytes(ProbeMappingCodecTest.generateModuleInfoClass()));

	private static FixtureData loadFixture(final Class<?> type) {
		try {
			return loadBytes(ProbeMappingCacheTest.classBytesOf(type));
		} catch (final IOException e) {
			throw new AssertionError("Failed to load fixture " + type.getName(),
					e);
		}
	}

	private static FixtureData loadBytes(final byte[] bytes) {
		final long classId = CRC64.classId(bytes);
		final ClassReader reader = InstrSupport.classReaderFor(bytes);
		final String className = reader.getClassName();
		final int noneCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final int selCount = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		final ProbeLayoutFingerprint fpNone = ProbeLayoutFingerprint
				.compute(bytes, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpSel = ProbeLayoutFingerprint
				.compute(bytes, EntryProbePolicy.SELECTIVE);
		return new FixtureData(bytes, classId, className, noneCount, selCount,
				fpNone, fpSel);
	}

	@Provide
	Arbitrary<Integer> fixtureIndices() {
		return Arbitraries.integers().between(0, CORPUS.size() - 1);
	}

	@Provide
	Arbitrary<Integer> hitDensityPercent() {
		return Arbitraries.of(0, 10, 50, 100);
	}

	@Provide
	Arbitrary<Integer> corruptionModes() {
		return Arbitraries.integers().between(0, 3);
	}

	@Property(tries = 120)
	void disk_round_trip_matches_in_memory_evidence_for_arbitrary_fixtures_policies_and_hits(
			@ForAll("fixtureIndices") final int fixtureIndex,
			@ForAll final FilterPolicy filterPolicy,
			@ForAll final EntryProbePolicy entryPolicy,
			@ForAll("hitDensityPercent") final int densityPercent,
			@ForAll final long seed) throws IOException {
		final FixtureData fixture = CORPUS.get(fixtureIndex);
		final boolean[] probes = randomProbes(fixture.probeCount(entryPolicy),
				densityPercent, seed);
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(fixture.classId, fixture.className, probes),
				entryPolicy, fixture.fingerprint(entryPolicy));

		final Path cacheDir = Files.createTempDirectory("tia-disk-pbt-");
		try {
			final ProbeMappingCache cold = new ProbeMappingCache(cacheDir);
			final ProbeMappingResult before = cold.resolve(fixture.classBytes,
					filterPolicy, evidence);
			assertEquals(1L, cold.stats().builds());
			assertEquals(1L, cold.stats().diskWrites());

			final ProbeMappingCache warm = new ProbeMappingCache(cacheDir);
			final ProbeMappingResult after = warm.resolve(fixture.classBytes,
					filterPolicy, evidence);
			assertEquals(before, after,
					"Round-trip evidence mismatch for " + fixture.className
							+ " (" + filterPolicy + "/" + entryPolicy + ")");
			assertEquals(0L, warm.stats().builds());
			assertEquals(1L, warm.stats().diskHits());
			assertEquals(0L, warm.stats().diskInvalidations());
		} finally {
			deleteRecursively(cacheDir);
		}
	}

	@Property(tries = 80)
	void random_disk_corruption_always_invalidates_and_rebuilds_exact_evidence(
			@ForAll("fixtureIndices") final int fixtureIndex,
			@ForAll final FilterPolicy filterPolicy,
			@ForAll final EntryProbePolicy entryPolicy,
			@ForAll("corruptionModes") final int corruptionMode,
			@ForAll final long seed) throws IOException {
		final FixtureData fixture = CORPUS.get(fixtureIndex);
		final Random rng = new Random(seed);
		final boolean[] probes = randomProbes(fixture.probeCount(entryPolicy),
				50, seed);
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(fixture.classId, fixture.className, probes),
				entryPolicy, fixture.fingerprint(entryPolicy));

		final Path cacheDir = Files.createTempDirectory("tia-corrupt-pbt-");
		try {
			final ProbeMappingCache initial = new ProbeMappingCache(cacheDir);
			final ProbeMappingResult expected = initial
					.resolve(fixture.classBytes, filterPolicy, evidence);
			final ProbeMappingKey key = ProbeMappingKey.of(
					CacheRuntimeInfo.current(), filterPolicy, entryPolicy,
					fixture.classId, fixture.className,
					fixture.probeCount(entryPolicy),
					fixture.fingerprint(entryPolicy));
			final Path entryPath = initial.diskEntryPathFor(key);
			assertNotNull(entryPath);
			assertTrue(Files.isRegularFile(entryPath));

			final byte[] original = Files.readAllBytes(entryPath);
			final byte[] mutated = mutateBytes(original, corruptionMode, rng);
			Files.write(entryPath, mutated);

			final ProbeMappingCache recovered = new ProbeMappingCache(cacheDir);
			final ProbeMappingResult actual = recovered
					.resolve(fixture.classBytes, filterPolicy, evidence);
			assertEquals(expected, actual);
			assertEquals(1L, recovered.stats().diskInvalidations());
			assertEquals(1L, recovered.stats().misses());
			assertEquals(1L, recovered.stats().builds());
			assertEquals(1L, recovered.stats().diskWrites());
			assertEquals(0L, recovered.stats().diskHits());

			final ProbeMappingCache warm = new ProbeMappingCache(cacheDir);
			assertEquals(expected,
					warm.resolve(fixture.classBytes, filterPolicy, evidence));
			assertEquals(1L, warm.stats().diskHits());
			assertEquals(0L, warm.stats().builds());
		} finally {
			deleteRecursively(cacheDir);
		}
	}

	private static byte[] mutateBytes(final byte[] original, final int mode,
			final Random rng) {
		return switch (mode) {
		case 0 -> {
			// Truncation
			final int newLen = rng.nextInt(original.length);
			yield Arrays.copyOf(original, newLen);
		}
		case 1 -> {
			// Single-bit flip
			final byte[] copy = original.clone();
			final int idx = rng.nextInt(copy.length);
			copy[idx] ^= (byte) (1 << rng.nextInt(8));
			yield copy;
		}
		case 2 -> {
			// Trailing garbage
			final byte[] copy = Arrays.copyOf(original,
					original.length + 1 + rng.nextInt(8));
			copy[original.length] = (byte) 0xAB;
			yield copy;
		}
		default -> {
			// Wrong codec version with valid recomputed CRC
			final byte[] copy = original.clone();
			final int badVer = ProbeMappingCodec.CODEC_VERSION + 1
					+ rng.nextInt(100);
			copy[4] = (byte) (badVer >>> 8);
			copy[5] = (byte) badVer;
			ProbeMappingCodecTest.recomputeHeaderCrc(copy);
			yield copy;
		}
		};
	}

	private static boolean[] randomProbes(final int count,
			final int densityPercent, final long seed) {
		final boolean[] probes = new boolean[count];
		if (densityPercent <= 0 || count == 0) {
			return probes;
		}
		final Random rng = new Random(seed);
		for (int i = 0; i < count; i++) {
			probes[i] = rng.nextInt(100) < densityPercent;
		}
		return probes;
	}

	private static void deleteRecursively(final Path root) throws IOException {
		if (!Files.exists(root)) {
			return;
		}
		try (Stream<Path> walk = Files.walk(root)) {
			for (final Path p : walk.sorted(Comparator.reverseOrder())
					.toList()) {
				Files.deleteIfExists(p);
			}
		}
	}

}
