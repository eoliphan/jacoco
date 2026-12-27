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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.IntUnaryOperator;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.internal.analysis.ClassAnalyzer;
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
 * Differential property-based tests comparing {@link ProbeMappingCache} against
 * stock JaCoCo {@link Analyzer}.
 */
class ProbeMappingCacheProperties {

	record SampleRecord(int x, String label) {
		int doubled() {
			return x * 2;
		}
	}

	static final class ComplexJavaFiltersFixture {
		private final Object lock = new Object();

		int synchronizedAndTryWithResources(final byte[] input)
				throws IOException {
			synchronized (lock) {
				try (ByteArrayInputStream in = new ByteArrayInputStream(
						input)) {
					return in.read();
				}
			}
		}

		int assertAndLambda(final int value) {
			assert value >= 0 : "negative";
			final IntUnaryOperator op = v -> v > 10 ? v - 1 : v + 1;
			return op.applyAsInt(value);
		}
	}

	private record FixtureData(byte[] classBytes, long classId,
			String className, int stdProbeCount, int totalSelectiveProbeCount,
			ProbeLayoutFingerprint fpNone, ProbeLayoutFingerprint fpSelective,
			boolean staticSupported, boolean hasGeneratedCode) {
	}

	private static final List<FixtureData> CORPUS = List.of(
			loadFixture(ProbeMappingCacheTest.EmptyStandardRangeFixture.class,
					true, false),
			loadFixture(
					ProbeMappingCacheTest.PopulatedStandardRangeFixture.class,
					true, false),
			loadFixture(ProbeMappingCacheTest.FilteredMethodsFixture.class,
					true, false),
			loadFixture(ProbeMappingCacheTest.TryFinallyLineFixture.class, true,
					false),
			loadFixture(ProbeMappingCacheTest.ExhaustiveEnumSwitchFixture.class,
					true, false),
			loadFixture(
					ProbeMappingCacheTest.MixedAbstractAndExecutableFixture.class,
					true, false),
			loadFixture(SampleRecord.class, true, true),
			loadFixture(ProbeMappingCacheTest.SampleEnum.class, true, true),
			loadFixture(
					TiaSafeFilterPolicyTest.ClassLevelRuntimeGeneratedFixture.class,
					true, true),
			loadFixture(
					TiaSafeFilterPolicyTest.MethodLevelGeneratedFixture.class,
					true, true),
			loadFixture(ComplexJavaFiltersFixture.class, true, false),
			loadFixture(Analyzer.class, true, false),
			loadFixture(ClassAnalyzer.class, true, false),
			loadFixture(CRC64.class, true, false),
			loadBytes(
					ProbeMappingCacheTest.generateEcjStringSwitchClass(
							"org/jacoco/tia/test/PropEcjStringSwitch"),
					true, false),
			loadBytes(
					ProbeMappingCacheTest.generateKotlinSafeCallChainClass(
							"org/jacoco/tia/test/PropKotlinSafeCall"),
					true, false),
			loadBytes(
					ProbeMappingCacheTest.generateKotlinCrossClassInlineCaller(
							"org/jacoco/tia/test/PropKotlinInlineCaller",
							"PropCaller.kt", 80, 25),
					true, false),
			loadBytes(
					KotlinInlineFragmentTest.generateMultiClassInlineCaller(
							"org/jacoco/tia/test/PropMultiClassInlineCaller"),
					true, false),
			loadBytes(
					KotlinInlineFragmentTest.generateCrossinlineLambdaClass(
							"org/jacoco/tia/test/PropCrossinlineLambda"),
					true, false),
			loadBytes(KotlinInlineFragmentTest
					.generateGeneratedKotlinInlineCaller(
							"org/jacoco/tia/test/PropGeneratedInlineCaller"),
					true, true),
			loadBytes(
					ProbeMappingCacheTest.generateChainingKotlinWhenStringClass(
							"org/jacoco/tia/test/PropChainingWhenString"),
					false, false));

	private static final ProbeMappingCache SHARED_CACHE = new ProbeMappingCache();

	private static FixtureData loadFixture(final Class<?> type,
			final boolean staticSupported, final boolean hasGeneratedCode) {
		try {
			return loadBytes(ProbeMappingCacheTest.classBytesOf(type),
					staticSupported, hasGeneratedCode);
		} catch (final IOException e) {
			throw new AssertionError("Failed to load fixture " + type.getName(),
					e);
		}
	}

	private static FixtureData loadBytes(final byte[] bytes,
			final boolean staticSupported, final boolean hasGeneratedCode) {
		final long classId = CRC64.classId(bytes);
		final ClassReader reader = InstrSupport.classReaderFor(bytes);
		final String className = reader.getClassName();
		final int stdCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final int selectiveCount = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		final ProbeLayoutFingerprint fpNone = ProbeLayoutFingerprint
				.compute(bytes, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpSelective = ProbeLayoutFingerprint
				.compute(bytes, EntryProbePolicy.SELECTIVE);
		return new FixtureData(bytes, classId, className, stdCount,
				selectiveCount, fpNone, fpSelective, staticSupported,
				hasGeneratedCode);
	}

	@Provide
	Arbitrary<Integer> fixtureIndices() {
		return Arbitraries.integers().between(0, CORPUS.size() - 1);
	}

	@Provide
	Arbitrary<Integer> hitDensityPercent() {
		return Arbitraries.of(0, 5, 25, 50, 100);
	}

	@Property(tries = 250)
	void standard_method_and_line_hits_match_stock_analyzer_for_arbitrary_probe_vectors(
			@ForAll("fixtureIndices") final int fixtureIndex,
			@ForAll("hitDensityPercent") final int densityPercent,
			@ForAll final long seed) throws IOException {
		final FixtureData fixture = CORPUS.get(fixtureIndex);
		final boolean[] probes = randomProbes(fixture.stdProbeCount,
				densityPercent, seed);
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(fixture.classId, fixture.className, probes),
				EntryProbePolicy.NONE, fixture.fpNone);

		final ProbeMappingResult result = SHARED_CACHE
				.resolve(fixture.classBytes, FilterPolicy.STANDARD, evidence);
		final ProbeMappingResult.Resolved resolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class, result);

		final ProbeMappingCacheTest.StockCoverage expected = ProbeMappingCacheTest
				.stockCoverage(fixture.classBytes, probes);
		assertEquals(expected.methods(), resolved.hitMethods(),
				"Method mismatch for " + fixture.className);
		assertEquals(expected.lines(), resolved.hitLines(),
				"Line mismatch for " + fixture.className);
		assertEquals(expected.fragments(), resolved.hitFragments(),
				"Fragment mismatch for " + fixture.className);
		assertTrue(resolved.enteredMethods().isEmpty());
	}

	@Property(tries = 180)
	void tail_probe_hits_never_interfere_with_standard_method_and_line_hits(
			@ForAll("fixtureIndices") final int fixtureIndex,
			@ForAll("hitDensityPercent") final int stdDensity,
			@ForAll("hitDensityPercent") final int tailDensity,
			@ForAll final long seed) throws IOException {
		final FixtureData fixture = CORPUS.get(fixtureIndex);
		final Random rng = new Random(seed);
		final boolean[] probes = new boolean[fixture.totalSelectiveProbeCount];
		for (int i = 0; i < fixture.stdProbeCount; i++) {
			probes[i] = rng.nextInt(100) < stdDensity;
		}
		boolean anyTailHit = false;
		for (int i = fixture.stdProbeCount; i < fixture.totalSelectiveProbeCount; i++) {
			final boolean hit = rng.nextInt(100) < tailDensity;
			probes[i] = hit;
			anyTailHit |= hit;
		}

		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(fixture.classId, fixture.className, probes),
				EntryProbePolicy.SELECTIVE, fixture.fpSelective);
		final ProbeMappingResult result = SHARED_CACHE
				.resolve(fixture.classBytes, FilterPolicy.STANDARD, evidence);
		final ProbeMappingResult.Resolved resolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class, result);

		final ProbeMappingCacheTest.StockCoverage expectedStandard = ProbeMappingCacheTest
				.stockCoverage(fixture.classBytes, probes);
		assertEquals(expectedStandard.methods(), resolved.hitMethods(),
				"Standard method mismatch under SELECTIVE for "
						+ fixture.className);
		assertEquals(expectedStandard.lines(), resolved.hitLines(),
				"Standard line mismatch under SELECTIVE for "
						+ fixture.className);
		assertEquals(expectedStandard.fragments(), resolved.hitFragments(),
				"Standard fragment mismatch under SELECTIVE for "
						+ fixture.className);

		final boolean hasTail = fixture.totalSelectiveProbeCount > fixture.stdProbeCount;
		assertEquals(hasTail, resolved.entryEvidenceAvailable());
		assertEquals(anyTailHit, !resolved.enteredMethods().isEmpty());
	}

	@Property(tries = 250)
	void tia_safe_is_superset_of_standard_and_isolated_on_shared_cache(
			@ForAll("fixtureIndices") final int fixtureIndex,
			@ForAll("hitDensityPercent") final int densityPercent,
			@ForAll final long seed, @ForAll final boolean tiaSafeFirst)
			throws IOException {
		final FixtureData fixture = CORPUS.get(fixtureIndex);
		final boolean[] probes = randomProbes(fixture.stdProbeCount,
				densityPercent, seed);
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(fixture.classId, fixture.className, probes),
				EntryProbePolicy.NONE, fixture.fpNone);

		final ProbeMappingResult first;
		final ProbeMappingResult second;
		if (tiaSafeFirst) {
			first = SHARED_CACHE.resolve(fixture.classBytes,
					FilterPolicy.TIA_SAFE, evidence);
			second = SHARED_CACHE.resolve(fixture.classBytes,
					FilterPolicy.STANDARD, evidence);
		} else {
			second = SHARED_CACHE.resolve(fixture.classBytes,
					FilterPolicy.STANDARD, evidence);
			first = SHARED_CACHE.resolve(fixture.classBytes,
					FilterPolicy.TIA_SAFE, evidence);
		}

		final ProbeMappingResult.Resolved std = assertInstanceOf(
				ProbeMappingResult.Resolved.class, second);
		final ProbeMappingCacheTest.StockCoverage stock = ProbeMappingCacheTest
				.stockCoverage(fixture.classBytes, probes);
		assertEquals(FilterPolicy.STANDARD, std.identity().filterPolicy());
		assertEquals(stock.methods(), std.hitMethods(),
				"STANDARD methods drifted after TIA_SAFE lookup for "
						+ fixture.className);
		assertEquals(stock.lines(), std.hitLines(),
				"STANDARD lines drifted after TIA_SAFE lookup for "
						+ fixture.className);
		assertEquals(stock.fragments(), std.hitFragments(),
				"STANDARD fragments drifted after TIA_SAFE lookup for "
						+ fixture.className);

		if (!fixture.staticSupported) {
			final ProbeMappingResult.Unavailable unavail = assertInstanceOf(
					ProbeMappingResult.Unavailable.class, first);
			assertEquals(UnavailableReason.STOCK_FALLBACK_UNAVAILABLE,
					unavail.reason());
			return;
		}

		final ProbeMappingResult.Resolved tia = assertInstanceOf(
				ProbeMappingResult.Resolved.class, first);
		assertEquals(FilterPolicy.TIA_SAFE, tia.identity().filterPolicy());
		assertEquals(std.hitFragments(), tia.hitFragments(),
				"Pre-filter Kotlin fragments must be identical across STANDARD and TIA_SAFE for "
						+ fixture.className);
		assertTrue(tia.hitMethods().containsAll(std.hitMethods()),
				"TIA_SAFE methods must be a superset of STANDARD for "
						+ fixture.className);
		assertTrue(tia.hitLines().containsAll(std.hitLines()),
				"TIA_SAFE lines must be a superset of STANDARD for "
						+ fixture.className);
		if (!fixture.hasGeneratedCode) {
			assertEquals(std.hitMethods(), tia.hitMethods(),
					"Non-generated class methods must match STANDARD for "
							+ fixture.className);
			assertEquals(std.hitLines(), tia.hitLines(),
					"Non-generated class lines must match STANDARD for "
							+ fixture.className);
		}
	}

	@Property(tries = 150)
	void compatible_selective_merge_unions_standard_and_entry_evidence_and_shares_verified_prefix(
			@ForAll("fixtureIndices") final int fixtureIndex,
			@ForAll("hitDensityPercent") final int densityA,
			@ForAll("hitDensityPercent") final int densityB,
			@ForAll final long seedA, @ForAll final long seedB) {
		final FixtureData fixture = CORPUS.get(fixtureIndex);
		assertTrue(ProbeLayoutFingerprint.hasCompatibleStandardPrefix(
				fixture.classBytes, EntryProbePolicy.NONE, fixture.classBytes,
				EntryProbePolicy.SELECTIVE));

		final boolean[] probesA = randomProbes(fixture.totalSelectiveProbeCount,
				densityA, seedA);
		final boolean[] probesB = randomProbes(fixture.totalSelectiveProbeCount,
				densityB, seedB);
		final ProbeEvidence evA = ProbeEvidence.from(
				new ExecutionData(fixture.classId, fixture.className, probesA),
				EntryProbePolicy.SELECTIVE, fixture.fpSelective);
		final ProbeEvidence evB = ProbeEvidence.from(
				new ExecutionData(fixture.classId, fixture.className, probesB),
				EntryProbePolicy.SELECTIVE, fixture.fpSelective);

		assertTrue(evA.isLayoutCompatibleWith(evB));
		final ProbeEvidence merged = evA.merge(evB);
		assertEquals(merged, evB.merge(evA));

		final ProbeMappingResult.Resolved resA = assertInstanceOf(
				ProbeMappingResult.Resolved.class, SHARED_CACHE.resolve(
						fixture.classBytes, FilterPolicy.STANDARD, evA));
		final ProbeMappingResult.Resolved resB = assertInstanceOf(
				ProbeMappingResult.Resolved.class, SHARED_CACHE.resolve(
						fixture.classBytes, FilterPolicy.STANDARD, evB));
		final ProbeMappingResult.Resolved resMerged = assertInstanceOf(
				ProbeMappingResult.Resolved.class, SHARED_CACHE.resolve(
						fixture.classBytes, FilterPolicy.STANDARD, merged));

		final Set<MethodId> expectedEntered = new HashSet<>(
				resA.enteredMethods());
		expectedEntered.addAll(resB.enteredMethods());
		assertEquals(expectedEntered, resMerged.enteredMethods(),
				"Merged enteredMethods mismatch for " + fixture.className);
		assertEquals(fixture.totalSelectiveProbeCount > fixture.stdProbeCount,
				resMerged.entryEvidenceAvailable());

		if (fixture.staticSupported) {
			final Set<MethodId> expectedMethods = new HashSet<>(
					resA.hitMethods());
			expectedMethods.addAll(resB.hitMethods());
			assertEquals(expectedMethods, resMerged.hitMethods(),
					"Merged hitMethods mismatch for " + fixture.className);

			final Set<Integer> expectedLines = new HashSet<>(resA.hitLines());
			expectedLines.addAll(resB.hitLines());
			assertEquals(expectedLines, resMerged.hitLines(),
					"Merged hitLines mismatch for " + fixture.className);

			final Map<String, Set<Integer>> expectedFragments = new HashMap<>();
			resA.hitFragments().forEach(
					(k, v) -> expectedFragments.put(k, new HashSet<>(v)));
			resB.hitFragments().forEach((k, v) -> expectedFragments
					.computeIfAbsent(k, ignored -> new HashSet<>()).addAll(v));
			assertEquals(expectedFragments, resMerged.hitFragments(),
					"Merged hitFragments mismatch for " + fixture.className);
		}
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

}
