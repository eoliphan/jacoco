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
import java.util.List;
import java.util.Random;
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
			ProbeLayoutFingerprint fpNone, ProbeLayoutFingerprint fpSelective) {
	}

	private static final List<FixtureData> CORPUS = List.of(
			loadFixture(ProbeMappingCacheTest.EmptyStandardRangeFixture.class),
			loadFixture(
					ProbeMappingCacheTest.PopulatedStandardRangeFixture.class),
			loadFixture(ProbeMappingCacheTest.FilteredMethodsFixture.class),
			loadFixture(ProbeMappingCacheTest.TryFinallyLineFixture.class),
			loadFixture(
					ProbeMappingCacheTest.ExhaustiveEnumSwitchFixture.class),
			loadFixture(
					ProbeMappingCacheTest.MixedAbstractAndExecutableFixture.class),
			loadFixture(SampleRecord.class),
			loadFixture(ProbeMappingCacheTest.SampleEnum.class),
			loadFixture(ComplexJavaFiltersFixture.class),
			loadFixture(Analyzer.class), loadFixture(ClassAnalyzer.class),
			loadFixture(CRC64.class),
			loadBytes(ProbeMappingCacheTest.generateEcjStringSwitchClass(
					"org/jacoco/tia/test/PropEcjStringSwitch")),
			loadBytes(ProbeMappingCacheTest.generateKotlinSafeCallChainClass(
					"org/jacoco/tia/test/PropKotlinSafeCall")),
			loadBytes(
					ProbeMappingCacheTest.generateKotlinCrossClassInlineCaller(
							"org/jacoco/tia/test/PropKotlinInlineCaller",
							"PropCaller.kt", 80, 25)),
			loadBytes(
					ProbeMappingCacheTest.generateChainingKotlinWhenStringClass(
							"org/jacoco/tia/test/PropChainingWhenString")));

	private static final ProbeMappingCache SHARED_STANDARD_CACHE = new ProbeMappingCache();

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
				selectiveCount, fpNone, fpSelective);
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

		final ProbeMappingResult result = SHARED_STANDARD_CACHE
				.resolve(fixture.classBytes, FilterPolicy.STANDARD, evidence);
		final ProbeMappingResult.Resolved resolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class, result);

		final ProbeMappingCacheTest.StockCoverage expected = ProbeMappingCacheTest
				.stockCoverage(fixture.classBytes, probes);
		assertEquals(expected.methods(), resolved.hitMethods(),
				"Method mismatch for " + fixture.className);
		assertEquals(expected.lines(), resolved.hitLines(),
				"Line mismatch for " + fixture.className);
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
		final ProbeMappingResult result = SHARED_STANDARD_CACHE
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

		final boolean hasTail = fixture.totalSelectiveProbeCount > fixture.stdProbeCount;
		assertEquals(hasTail, resolved.entryEvidenceAvailable());
		assertEquals(anyTailHit, !resolved.enteredMethods().isEmpty());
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
