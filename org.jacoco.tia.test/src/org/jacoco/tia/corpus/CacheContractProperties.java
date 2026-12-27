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
package org.jacoco.tia.corpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.FilterPolicy;
import org.jacoco.tia.ProbeEvidence;
import org.jacoco.tia.ProbeHits;
import org.jacoco.tia.ProbeLayoutFingerprint;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.ProbeMappingResult;
import org.jacoco.tia.UnavailableReason;
import org.objectweb.asm.Attribute;
import org.objectweb.asm.ByteVector;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import net.jqwik.api.AfterFailureMode;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Property-based verification suite for the remaining {@link ProbeMappingCache}
 * contracts beyond standard coverage parity (issue #36, parent #7):
 * <ul>
 * <li>Pre-filter Kotlin SMAP inline fragments verified against an independent
 * fragment reference separate from filtered line results.</li>
 * <li>Per-invocation evidence verified against an independent per-invocation
 * reference across multiple tests with different dependencies, detecting
 * swapped dependencies even when aggregate totals and union coverage are
 * identical.</li>
 * <li>Disk persistence round-trip equality across generated corpus mappings,
 * filter policies, entry probe policies, and probe hit vectors.</li>
 * <li>Rejection of generated class name, probe length, and incompatible layout
 * mismatches without poisoning valid cached mappings.</li>
 * </ul>
 */
class CacheContractProperties {

	private static final long CRC64_POLY64REV = 0xd800000000000000L;

	enum VectorProfile {
		EMPTY, SINGLETON, SPARSE, BALANCED, DENSE, FULL
	}

	enum NameMismatchKind {
		APPEND_SUFFIX, CHANGE_PACKAGE, SWAP_OTHER_CORPUS_CLASS, SINGLE_CHAR_FLIP
	}

	enum LengthMismatchKind {
		ZERO_OR_ONE, MINUS_ONE, PLUS_ONE, RANDOM_DIFFERENT
	}

	enum LayoutMismatchKind {
		MUTATE_FINGERPRINT_HEX, WRONG_FINGERPRINT_VERSION, OTHER_CORPUS_FINGERPRINT, OPPOSITE_ENTRY_POLICY_FINGERPRINT, MISSING_FINGERPRINT
	}

	private static final ValidationCorpus CORPUS = loadCorpus();
	private static final List<CorpusEntry> KOTLIN_ENTRIES = CORPUS
			.entriesFor(LanguageGroup.KOTLIN);
	private static final List<CorpusEntry> KOTLIN_FRAGMENT_ENTRIES = discoverKotlinFragmentEntries(
			KOTLIN_ENTRIES);
	private static final List<CorpusEntry> MULTI_PROBE_ENTRIES = CORPUS
			.entries().stream().filter(e -> e.standardProbeCount() >= 2)
			.toList();
	private static final ProbeMappingCache SHARED_CACHE = new ProbeMappingCache();

	private static ValidationCorpus loadCorpus() {
		try {
			return ValidationCorpusDiscovery.discoverDefault();
		} catch (final IOException e) {
			throw new AssertionError(
					"Failed to discover validation corpus for cache contract properties",
					e);
		}
	}

	private static List<CorpusEntry> discoverKotlinFragmentEntries(
			final List<CorpusEntry> kotlinEntries) {
		final List<CorpusEntry> result = new ArrayList<>();
		try {
			for (final CorpusEntry entry : kotlinEntries) {
				if (StockKotlinFragmentOracle.hasInlineFragments(entry)) {
					result.add(entry);
				}
			}
		} catch (final IOException e) {
			throw new AssertionError(
					"Failed to scan Kotlin corpus entries for SMAP fragments",
					e);
		}
		return List.copyOf(result);
	}

	@Provide
	Arbitrary<CorpusEntry> corpusEntries() {
		return Arbitraries.of(CORPUS.entries());
	}

	@Provide
	Arbitrary<CorpusEntry> kotlinFragmentEntries() {
		return Arbitraries.of(KOTLIN_FRAGMENT_ENTRIES);
	}

	@Provide
	Arbitrary<CorpusEntry> multiProbeEntries() {
		return Arbitraries.of(MULTI_PROBE_ENTRIES);
	}

	@Provide
	Arbitrary<VectorProfile> vectorProfiles() {
		return Arbitraries.of(VectorProfile.class);
	}

	@Provide
	Arbitrary<EntryProbePolicy> entryPolicies() {
		return Arbitraries.of(EntryProbePolicy.NONE,
				EntryProbePolicy.SELECTIVE);
	}

	@Provide
	Arbitrary<FilterPolicy> filterPolicies() {
		return Arbitraries.of(FilterPolicy.STANDARD, FilterPolicy.TIA_SAFE);
	}

	@Provide
	Arbitrary<NameMismatchKind> nameMismatchKinds() {
		return Arbitraries.of(NameMismatchKind.class);
	}

	@Provide
	Arbitrary<LengthMismatchKind> lengthMismatchKinds() {
		return Arbitraries.of(LengthMismatchKind.class);
	}

	@Provide
	Arbitrary<LayoutMismatchKind> layoutMismatchKinds() {
		return Arbitraries.of(LayoutMismatchKind.class);
	}

	// =========================================================================
	// 1. Pre-filter Kotlin SMAP inline fragments vs separate reference
	// =========================================================================

	@Example
	void discovered_kotlin_corpus_has_smap_fragments_and_matches_separate_reference_exhaustively()
			throws IOException {
		assertFalse(KOTLIN_FRAGMENT_ENTRIES.isEmpty(),
				"Discovered Kotlin validation corpus must include SMAP inline fragment classes");

		final ProbeMappingCache cache = new ProbeMappingCache();
		int classesWithFragmentFilteredLineDivergence = 0;

		for (final CorpusEntry entry : KOTLIN_FRAGMENT_ENTRIES) {
			final int stdCount = entry.standardProbeCount();

			// Empty vector
			assertKotlinFragmentParity(cache, entry, EntryProbePolicy.NONE,
					new boolean[stdCount], "EMPTY", 0L);

			// Every singleton vector
			for (int p = 0; p < stdCount; p++) {
				final boolean[] singleton = new boolean[stdCount];
				singleton[p] = true;
				assertKotlinFragmentParity(cache, entry, EntryProbePolicy.NONE,
						singleton, "SINGLETON[" + p + "/" + stdCount + "]", p);
			}

			// Full vector: verify parity AND observe divergence from filtered
			// line coverage where KotlinInlineFilter suppresses caller lines.
			final boolean[] full = new boolean[stdCount];
			Arrays.fill(full, true);
			final ProbeMappingResult.Resolved fullResolved = assertKotlinFragmentParity(
					cache, entry, EntryProbePolicy.NONE, full, "FULL", 0L);
			final StockStandardOracle.StockCoverage stdCoverage = StockStandardOracle
					.analyze(entry, full);
			assertEquals(stdCoverage.hitLines(), fullResolved.hitLines());
			if (!fullResolved.hitFragments().isEmpty()
					&& (fullResolved.hitLines().isEmpty()
							|| !fullResolved.hitFragments().keySet()
									.equals(Set.of(entry.className())))) {
				classesWithFragmentFilteredLineDivergence++;
			}
		}

		assertTrue(classesWithFragmentFilteredLineDivergence > 0,
				"Expected at least one Kotlin SMAP fixture where pre-filter fragments diverge from filtered caller lines");

		// Confirm non-fragment Kotlin corpus classes produce empty fragments
		// matching StockKotlinFragmentOracle (no false-positive fragments).
		for (final CorpusEntry entry : KOTLIN_ENTRIES) {
			if (!KOTLIN_FRAGMENT_ENTRIES.contains(entry)) {
				final boolean[] full = new boolean[entry.standardProbeCount()];
				Arrays.fill(full, true);
				final ProbeMappingResult.Resolved resolved = assertKotlinFragmentParity(
						cache, entry, EntryProbePolicy.NONE, full,
						"NON_FRAGMENT_FULL", 0L);
				assertTrue(resolved.hitFragments().isEmpty(),
						() -> "Unexpected non-empty fragments for non-SMAP Kotlin entry "
								+ entry);
			}
		}
	}

	@Property(tries = 300, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void kotlin_inline_fragments_match_separate_reference_for_generated_vectors_and_policies(
			@ForAll("kotlinFragmentEntries") final CorpusEntry entry,
			@ForAll("entryPolicies") final EntryProbePolicy entryPolicy,
			@ForAll("vectorProfiles") final VectorProfile stdProfile,
			@ForAll("vectorProfiles") final VectorProfile tailProfile,
			@ForAll final long seed) throws IOException {
		final boolean[] probes = generateVectorWithPolicy(entry, entryPolicy,
				stdProfile, tailProfile, seed);
		final ProbeMappingResult.Resolved stdResolved = assertKotlinFragmentParity(
				SHARED_CACHE, entry, entryPolicy, probes,
				stdProfile + "/" + tailProfile, seed);

		// Under TIA_SAFE, pre-filter Kotlin fragments must match the same
		// independent reference whenever static mapping is supported.
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(entry.classId(), entry.className(),
						probes.clone()),
				entryPolicy, entry.fingerprint(entryPolicy));
		final ProbeMappingResult tiaResult = SHARED_CACHE
				.resolve(entry.classBytes(), FilterPolicy.TIA_SAFE, evidence);
		if (tiaResult instanceof ProbeMappingResult.Resolved tiaResolved) {
			assertEquals(stdResolved.hitFragments(), tiaResolved.hitFragments(),
					() -> "TIA_SAFE fragments diverged from STANDARD/reference for "
							+ entry + " [seed=" + seed + "]");
		} else {
			final ProbeMappingResult.Unavailable unavail = assertInstanceOf(
					ProbeMappingResult.Unavailable.class, tiaResult);
			assertEquals(UnavailableReason.STOCK_FALLBACK_UNAVAILABLE,
					unavail.reason());
		}
	}

	@Property(tries = 200, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void kotlin_inline_fragments_are_monotonic_within_fixed_policy(
			@ForAll("kotlinFragmentEntries") final CorpusEntry entry,
			@ForAll("entryPolicies") final EntryProbePolicy entryPolicy,
			@ForAll final long seed) {
		final int totalProbes = entry.probeCount(entryPolicy);
		final Random rng = new Random(seed);
		final boolean[] base = new boolean[totalProbes];
		final boolean[] superset = new boolean[totalProbes];
		for (int i = 0; i < totalProbes; i++) {
			final boolean b = rng.nextInt(100) < 35;
			final boolean extra = rng.nextInt(100) < 40;
			base[i] = b;
			superset[i] = b || extra;
		}

		final ProbeMappingResult.Resolved baseRes = resolveChecked(SHARED_CACHE,
				entry, FilterPolicy.STANDARD, entryPolicy, base);
		final ProbeMappingResult.Resolved superRes = resolveChecked(
				SHARED_CACHE, entry, FilterPolicy.STANDARD, entryPolicy,
				superset);

		for (final Map.Entry<String, Set<Integer>> e : baseRes.hitFragments()
				.entrySet()) {
			final Set<Integer> superLines = superRes.hitFragments()
					.get(e.getKey());
			assertTrue(
					superLines != null && superLines.containsAll(e.getValue()),
					() -> "Fragment monotonicity violated for " + entry
							+ " declaringClass=" + e.getKey() + " [policy="
							+ entryPolicy + ", seed=" + seed + "]");
		}
	}

	// =========================================================================
	// 2. Per-invocation evidence & swap detection with equal totals
	// =========================================================================

	@Example
	void per_invocation_check_detects_swapped_dependencies_with_identical_aggregate_totals()
			throws IOException {
		// Find two distinct corpus entries that each have at least one
		// singleton probe producing a single hit method and identical hit line
		// count (or pick two distinct singletons in distinct classes with equal
		// method and line counts).
		EqualTotalPair pair = findEqualTotalDistinctObservations();
		assertTrue(pair != null,
				"Discovered corpus must yield two distinct observations with equal method/line counts");

		final Map<String, List<PerInvocationReferenceOracle.ClassProbeObservation>> plan = new LinkedHashMap<>();
		plan.put("testAlpha", List.of(pair.obsA()));
		plan.put("testBeta", List.of(pair.obsB()));

		// Independent reference computed solely by stock Analyzer
		final Map<String, PerInvocationReferenceOracle.InvocationDependencies> expected = PerInvocationReferenceOracle
				.analyzePlan(plan);

		// Sanity check: the two invocations have different dependencies yet
		// strictly equal per-invocation counts (equal hit classes, methods,
		// lines, and fragments).
		final PerInvocationReferenceOracle.InvocationDependencies expA = expected
				.get("testAlpha");
		final PerInvocationReferenceOracle.InvocationDependencies expB = expected
				.get("testBeta");
		assertNotEquals(expA, expB,
				"The two tests must have different dependencies");
		assertEquals(expA.hitClassCount(), expB.hitClassCount());
		assertEquals(expA.hitMethodCount(), expB.hitMethodCount());
		assertEquals(expA.hitLineCount(), expB.hitLineCount());
		assertEquals(expA.hitFragmentLineCount(), expB.hitFragmentLineCount());

		// Cached per-invocation resolution through a single shared cache
		final ProbeMappingCache cache = new ProbeMappingCache();
		final Map<String, PerInvocationReferenceOracle.InvocationDependencies> actual = resolvePlanWithCache(
				cache, plan);
		PerInvocationReferenceOracle.assertPerInvocationEquivalence(expected,
				actual);

		// Swap testAlpha and testBeta dependencies: aggregate totals and union
		// coverage remain 100% identical (Coverage equivalence preserved), yet
		// per-invocation TIA equivalence MUST fail!
		final Map<String, PerInvocationReferenceOracle.InvocationDependencies> swapped = new LinkedHashMap<>();
		swapped.put("testAlpha", actual.get("testBeta"));
		swapped.put("testBeta", actual.get("testAlpha"));

		assertEquals(PerInvocationReferenceOracle.summarizeAggregate(expected),
				PerInvocationReferenceOracle.summarizeAggregate(swapped),
				"Swapping two tests' dependencies must preserve aggregate totals and union coverage");
		assertThrows(AssertionError.class,
				() -> PerInvocationReferenceOracle
						.assertPerInvocationEquivalence(expected, swapped),
				"Per-invocation check must reject swapped dependencies even with identical aggregate totals");
	}

	@Property(tries = 120, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void per_invocation_evidence_matches_independent_reference_for_distinct_tests_and_detects_swaps(
			@ForAll("multiProbeEntries") final CorpusEntry entryA,
			@ForAll("multiProbeEntries") final CorpusEntry entryB,
			@ForAll final long seed) throws IOException {
		final Random rng = new Random(seed);
		final boolean[] probesA = generateVector(entryA.standardProbeCount(),
				VectorProfile.SPARSE, seed);
		boolean[] probesB = generateVector(entryB.standardProbeCount(),
				VectorProfile.SPARSE, seed ^ 0x9E3779B97F4A7C15L);

		// Ensure testA and testB carry distinct probe inputs when sampling the
		// same class.
		if (entryA.className().equals(entryB.className())
				&& Arrays.equals(probesA, probesB)) {
			final int flipIdx = rng.nextInt(probesB.length);
			probesB[flipIdx] = !probesB[flipIdx];
		}

		final Map<String, List<PerInvocationReferenceOracle.ClassProbeObservation>> plan = new LinkedHashMap<>();
		plan.put("invocation-A",
				List.of(new PerInvocationReferenceOracle.ClassProbeObservation(
						entryA, probesA)));
		plan.put("invocation-B",
				List.of(new PerInvocationReferenceOracle.ClassProbeObservation(
						entryB, probesB)));

		final Map<String, PerInvocationReferenceOracle.InvocationDependencies> expected = PerInvocationReferenceOracle
				.analyzePlan(plan);
		final Map<String, PerInvocationReferenceOracle.InvocationDependencies> actual = resolvePlanWithCache(
				SHARED_CACHE, plan);

		PerInvocationReferenceOracle.assertPerInvocationEquivalence(expected,
				actual);

		// Whenever the two tests resolved to genuinely different dependencies,
		// swapping them preserves aggregate totals & union coverage and MUST be
		// rejected by the per-invocation oracle.
		if (!expected.get("invocation-A")
				.equals(expected.get("invocation-B"))) {
			final Map<String, PerInvocationReferenceOracle.InvocationDependencies> swapped = new LinkedHashMap<>();
			swapped.put("invocation-A", actual.get("invocation-B"));
			swapped.put("invocation-B", actual.get("invocation-A"));

			assertEquals(
					PerInvocationReferenceOracle.summarizeAggregate(expected),
					PerInvocationReferenceOracle.summarizeAggregate(swapped));
			assertThrows(AssertionError.class,
					() -> PerInvocationReferenceOracle
							.assertPerInvocationEquivalence(expected, swapped));
		}
	}

	// =========================================================================
	// 3. Persistence round-trip equality over generated corpus mappings
	// =========================================================================

	@Property(tries = 120, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void generated_corpus_mappings_give_equal_evidence_after_persistence_round_trip(
			@ForAll("corpusEntries") final CorpusEntry entry,
			@ForAll("filterPolicies") final FilterPolicy filterPolicy,
			@ForAll("entryPolicies") final EntryProbePolicy entryPolicy,
			@ForAll final long seed) throws IOException {
		assertDiskRoundTripMatchesInMemory(entry, filterPolicy, entryPolicy,
				seed);
	}

	@Property(tries = 60, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void kotlin_fragment_mappings_give_equal_evidence_after_persistence_round_trip(
			@ForAll("kotlinFragmentEntries") final CorpusEntry entry,
			@ForAll("filterPolicies") final FilterPolicy filterPolicy,
			@ForAll("entryPolicies") final EntryProbePolicy entryPolicy,
			@ForAll final long seed) throws IOException {
		assertDiskRoundTripMatchesInMemory(entry, filterPolicy, entryPolicy,
				seed);
	}

	private static void assertDiskRoundTripMatchesInMemory(
			final CorpusEntry entry, final FilterPolicy filterPolicy,
			final EntryProbePolicy entryPolicy, final long seed)
			throws IOException {
		final List<ProbeEvidence> vectors = List.of(
				makeEvidence(entry, entryPolicy,
						generateVectorWithPolicy(entry, entryPolicy,
								VectorProfile.EMPTY, VectorProfile.EMPTY,
								seed)),
				makeEvidence(entry, entryPolicy,
						generateVectorWithPolicy(entry, entryPolicy,
								VectorProfile.SINGLETON,
								VectorProfile.SINGLETON, seed + 1L)),
				makeEvidence(entry, entryPolicy,
						generateVectorWithPolicy(entry, entryPolicy,
								VectorProfile.SPARSE, VectorProfile.SPARSE,
								seed + 2L)),
				makeEvidence(entry, entryPolicy,
						generateVectorWithPolicy(entry, entryPolicy,
								VectorProfile.DENSE, VectorProfile.DENSE,
								seed + 3L)),
				makeEvidence(entry, entryPolicy,
						generateVectorWithPolicy(entry, entryPolicy,
								VectorProfile.FULL, VectorProfile.FULL,
								seed + 4L)));

		final Path cacheDir = Files.createTempDirectory("tia-corpus-disk-rt-");
		try {
			final ProbeMappingCache cold = new ProbeMappingCache(cacheDir);
			final List<ProbeMappingResult> before = new ArrayList<>(
					vectors.size());
			for (final ProbeEvidence ev : vectors) {
				before.add(cold.resolve(entry.classBytes(), filterPolicy, ev));
			}
			assertEquals(1L, cold.stats().builds());
			assertEquals(1L, cold.stats().diskWrites());
			assertEquals(0L, cold.stats().diskHits());

			final ProbeMappingCache warm = new ProbeMappingCache(cacheDir);
			final List<ProbeMappingResult> after = new ArrayList<>(
					vectors.size());
			for (final ProbeEvidence ev : vectors) {
				after.add(warm.resolve(entry.classBytes(), filterPolicy, ev));
			}
			assertEquals(0L, warm.stats().builds());
			assertEquals(1L, warm.stats().diskHits());
			assertEquals(0L, warm.stats().diskInvalidations());
			assertEquals(before, after,
					() -> "Disk persistence round-trip evidence mismatch for "
							+ entry + " (" + filterPolicy + "/" + entryPolicy
							+ ", seed=" + seed + ")");
		} finally {
			deleteRecursively(cacheDir);
		}
	}

	// =========================================================================
	// 4. Generated mismatches of names, lengths and incompatible layouts
	// =========================================================================

	@Property(tries = 200, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void generated_mismatched_class_names_are_rejected_without_poisoning_cache(
			@ForAll("corpusEntries") final CorpusEntry entry,
			@ForAll("filterPolicies") final FilterPolicy filterPolicy,
			@ForAll("entryPolicies") final EntryProbePolicy entryPolicy,
			@ForAll("nameMismatchKinds") final NameMismatchKind kind,
			@ForAll final long seed) {
		final ProbeMappingCache cache = new ProbeMappingCache();
		final int probeCount = entry.probeCount(entryPolicy);
		final ProbeLayoutFingerprint fp = entry.fingerprint(entryPolicy);
		final ProbeEvidence validZero = makeEvidence(entry, entryPolicy,
				new boolean[probeCount]);
		final ProbeMappingResult baseline = cache.resolve(entry.classBytes(),
				filterPolicy, validZero);
		assertEquals(1L, cache.stats().builds());

		final String wrongName = generateMismatchedClassName(entry.className(),
				kind, new Random(seed));
		assertNotEquals(entry.className(), wrongName);

		final ProbeEvidence wrongNameEvidence = ProbeEvidence
				.from(new ExecutionData(entry.classId(), wrongName,
						new boolean[probeCount]), entryPolicy, fp);
		final ProbeMappingResult rejected = cache.resolve(entry.classBytes(),
				filterPolicy, wrongNameEvidence);
		final ProbeMappingResult.Unavailable unavail = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, rejected);
		assertFalse(unavail.isAvailable());
		assertEquals(UnavailableReason.CLASS_NAME_MISMATCH, unavail.reason());
		assertNotEquals(baseline, rejected);

		// Existing valid cache entry must remain unpoisoned and reusable
		assertEquals(baseline,
				cache.resolve(entry.classBytes(), filterPolicy, validZero));
		assertEquals(1L, cache.stats().builds());
		assertEquals(1L, cache.stats().hits());
	}

	@Property(tries = 200, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void generated_mismatched_probe_lengths_are_rejected_without_poisoning_cache(
			@ForAll("corpusEntries") final CorpusEntry entry,
			@ForAll("filterPolicies") final FilterPolicy filterPolicy,
			@ForAll("entryPolicies") final EntryProbePolicy entryPolicy,
			@ForAll("lengthMismatchKinds") final LengthMismatchKind kind,
			@ForAll final long seed) {
		final ProbeMappingCache cache = new ProbeMappingCache();
		final int actualCount = entry.probeCount(entryPolicy);
		final ProbeLayoutFingerprint fp = entry.fingerprint(entryPolicy);
		final ProbeEvidence validZero = makeEvidence(entry, entryPolicy,
				new boolean[actualCount]);
		final ProbeMappingResult baseline = cache.resolve(entry.classBytes(),
				filterPolicy, validZero);
		assertEquals(1L, cache.stats().builds());

		final int wrongLength = generateMismatchedLength(actualCount, kind,
				new Random(seed));
		assertNotEquals(actualCount, wrongLength);

		final ProbeEvidence wrongLengthEvidence = ProbeEvidence
				.from(new ExecutionData(entry.classId(), entry.className(),
						new boolean[wrongLength]), entryPolicy, fp);
		final ProbeMappingResult rejected = cache.resolve(entry.classBytes(),
				filterPolicy, wrongLengthEvidence);
		final ProbeMappingResult.Unavailable unavail = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, rejected);
		assertFalse(unavail.isAvailable());
		assertEquals(UnavailableReason.PROBE_COUNT_MISMATCH, unavail.reason());
		assertNotEquals(baseline, rejected);

		// Out-of-bounds probe ID with matching probeCount is also rejected
		final Random rng = new Random(seed ^ 0x55AA55AAL);
		final int badProbeId = rng.nextBoolean() ? -(1 + rng.nextInt(16))
				: actualCount + rng.nextInt(16);
		final ProbeEvidence oobEvidence = new ProbeEvidence(
				new ProbeHits(entry.classId(), entry.className(), actualCount,
						List.of(Integer.valueOf(badProbeId))),
				entryPolicy, fp);
		final ProbeMappingResult oobRejected = cache.resolve(entry.classBytes(),
				filterPolicy, oobEvidence);
		final ProbeMappingResult.Unavailable oobUnavail = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, oobRejected);
		assertEquals(UnavailableReason.INVALID_PROBE_ID, oobUnavail.reason());

		// Existing valid cache entry must remain unpoisoned and reusable
		assertEquals(baseline,
				cache.resolve(entry.classBytes(), filterPolicy, validZero));
		assertEquals(1L, cache.stats().builds());
		assertEquals(1L, cache.stats().hits());
	}

	@Property(tries = 200, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void generated_incompatible_layouts_are_rejected_without_poisoning_cache(
			@ForAll("corpusEntries") final CorpusEntry entry,
			@ForAll("filterPolicies") final FilterPolicy filterPolicy,
			@ForAll("entryPolicies") final EntryProbePolicy entryPolicy,
			@ForAll("layoutMismatchKinds") final LayoutMismatchKind kind,
			@ForAll final long seed) {
		final ProbeMappingCache cache = new ProbeMappingCache();
		final int probeCount = entry.probeCount(entryPolicy);
		final ProbeLayoutFingerprint validFp = entry.fingerprint(entryPolicy);
		final ProbeEvidence validZero = makeEvidence(entry, entryPolicy,
				new boolean[probeCount]);
		final ProbeMappingResult baseline = cache.resolve(entry.classBytes(),
				filterPolicy, validZero);
		assertEquals(1L, cache.stats().builds());

		final Random rng = new Random(seed);
		final ProbeLayoutFingerprint badFp;
		final UnavailableReason expectedReason;
		switch (kind) {
		case MUTATE_FINGERPRINT_HEX -> {
			badFp = new ProbeLayoutFingerprint(validFp.version(),
					mutateHexDigest(validFp.value(), rng));
			expectedReason = UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH;
		}
		case WRONG_FINGERPRINT_VERSION -> {
			badFp = new ProbeLayoutFingerprint(
					validFp.version() + 1 + rng.nextInt(100), validFp.value());
			expectedReason = UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH;
		}
		case OTHER_CORPUS_FINGERPRINT -> {
			final CorpusEntry other = pickDifferentEntry(entry, rng);
			badFp = other.fingerprint(entryPolicy);
			assertNotEquals(validFp, badFp);
			expectedReason = UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH;
		}
		case OPPOSITE_ENTRY_POLICY_FINGERPRINT -> {
			final EntryProbePolicy opposite = entryPolicy == EntryProbePolicy.NONE
					? EntryProbePolicy.SELECTIVE
					: EntryProbePolicy.NONE;
			badFp = entry.fingerprint(opposite);
			assertNotEquals(validFp, badFp);
			expectedReason = UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH;
		}
		case MISSING_FINGERPRINT -> {
			badFp = null;
			expectedReason = UnavailableReason.MISSING_LAYOUT_FINGERPRINT;
		}
		default -> throw new AssertionError("Unhandled kind: " + kind);
		}

		final ProbeEvidence badLayoutEvidence = ProbeEvidence
				.from(new ExecutionData(entry.classId(), entry.className(),
						new boolean[probeCount]), entryPolicy, badFp);
		final ProbeMappingResult rejected = cache.resolve(entry.classBytes(),
				filterPolicy, badLayoutEvidence);
		final ProbeMappingResult.Unavailable unavail = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, rejected);
		assertFalse(unavail.isAvailable());
		assertEquals(expectedReason, unavail.reason());
		assertNotEquals(baseline, rejected);

		// ProbeEvidence layout compatibility and merge must also reject the
		// mismatched layout.
		assertFalse(validZero.isLayoutCompatibleWith(badLayoutEvidence));
		assertFalse(badLayoutEvidence.isLayoutCompatibleWith(validZero));
		assertThrows(IllegalStateException.class,
				() -> validZero.merge(badLayoutEvidence));
		assertThrows(IllegalStateException.class,
				() -> badLayoutEvidence.merge(validZero));

		// Existing valid cache entry must remain unpoisoned and reusable
		assertEquals(baseline,
				cache.resolve(entry.classBytes(), filterPolicy, validZero));
		assertEquals(1L, cache.stats().builds());
		assertEquals(1L, cache.stats().hits());
	}

	@Property(tries = 120, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void generated_equal_class_id_name_and_probe_count_incompatible_layouts_are_rejected(
			@ForAll final long seed) {
		final Random rng = new Random(seed);
		final String className = "org/jacoco/tia/corpus/GeneratedLayout"
				+ Math.abs(seed % 10_000L);
		final int methodPairs = 1 + rng.nextInt(4);

		// Generate two classes with the same VM name, same total probe count
		// under SELECTIVE, and forged identical CRC64 classId, but different
		// method probe assignments (swapped eligible vs constant-return
		// methods).
		final byte[] layoutA = generateEqualCountSwappedClass(className,
				methodPairs, false, new byte[8]);
		final byte[] layoutB = forgeMatchingClassId(
				generateEqualCountSwappedClass(className, methodPairs, true,
						new byte[8]),
				CRC64.classId(layoutA));

		final long sharedClassId = CRC64.classId(layoutA);
		assertEquals(sharedClassId, CRC64.classId(layoutB));
		final int probeCountA = ProbeCounter.count(
				InstrSupport.classReaderFor(layoutA),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		final int probeCountB = ProbeCounter.count(
				InstrSupport.classReaderFor(layoutB),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		assertEquals(probeCountA, probeCountB);

		final ProbeLayoutFingerprint fpA = ProbeLayoutFingerprint
				.compute(layoutA, EntryProbePolicy.SELECTIVE);
		final ProbeLayoutFingerprint fpB = ProbeLayoutFingerprint
				.compute(layoutB, EntryProbePolicy.SELECTIVE);
		assertNotEquals(fpA, fpB);

		final ProbeEvidence evA = ProbeEvidence.from(
				new ExecutionData(sharedClassId, className,
						new boolean[probeCountA]),
				EntryProbePolicy.SELECTIVE, fpA);
		final ProbeEvidence evB = ProbeEvidence.from(
				new ExecutionData(sharedClassId, className,
						new boolean[probeCountB]),
				EntryProbePolicy.SELECTIVE, fpB);

		final ProbeMappingCache cache = new ProbeMappingCache();
		final ProbeMappingResult.Resolved resA = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(layoutA, FilterPolicy.STANDARD, evA));
		final ProbeMappingResult.Resolved resB = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(layoutB, FilterPolicy.STANDARD, evB));
		assertNotEquals(resA.identity(), resB.identity());

		// Cross-layout resolution (evB against layoutA, evA against layoutB)
		// must be rejected despite equal classId, className, and probeCount.
		final ProbeMappingResult.Unavailable crossAB = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(layoutA, FilterPolicy.STANDARD, evB));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				crossAB.reason());

		final ProbeMappingResult.Unavailable crossBA = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(layoutB, FilterPolicy.STANDARD, evA));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				crossBA.reason());

		// Cross-layout merge must also be rejected.
		assertFalse(evA.isLayoutCompatibleWith(evB));
		assertThrows(IllegalStateException.class, () -> evA.merge(evB));
		assertThrows(IllegalStateException.class, () -> evB.merge(evA));
	}

	// =========================================================================
	// Helpers
	// =========================================================================

	private static ProbeMappingResult.Resolved assertKotlinFragmentParity(
			final ProbeMappingCache cache, final CorpusEntry entry,
			final EntryProbePolicy policy, final boolean[] probes,
			final String vectorKind, final long seed) throws IOException {
		final ProbeMappingResult.Resolved resolved = resolveChecked(cache,
				entry, FilterPolicy.STANDARD, policy, probes);
		final StockKotlinFragmentOracle.FragmentCoverage expected = StockKotlinFragmentOracle
				.analyze(entry, probes);
		assertEquals(expected.hitFragments(), resolved.hitFragments(),
				() -> "Pre-filter Kotlin inline fragment mismatch for " + entry
						+ " [policy=" + policy + ", vector=" + vectorKind
						+ ", seed=" + seed + "]");
		return resolved;
	}

	private static ProbeMappingResult.Resolved resolveChecked(
			final ProbeMappingCache cache, final CorpusEntry entry,
			final FilterPolicy filterPolicy, final EntryProbePolicy entryPolicy,
			final boolean[] probes) {
		final ProbeEvidence evidence = makeEvidence(entry, entryPolicy, probes);
		final ProbeMappingResult result = cache.resolve(entry.classBytes(),
				filterPolicy, evidence);
		return assertInstanceOf(ProbeMappingResult.Resolved.class, result,
				() -> "Expected Resolved for " + entry + " under "
						+ filterPolicy + "/" + entryPolicy + " but got "
						+ result);
	}

	private static ProbeEvidence makeEvidence(final CorpusEntry entry,
			final EntryProbePolicy policy, final boolean[] probes) {
		return ProbeEvidence.from(new ExecutionData(entry.classId(),
				entry.className(), probes.clone()), policy,
				entry.fingerprint(policy));
	}

	private static Map<String, PerInvocationReferenceOracle.InvocationDependencies> resolvePlanWithCache(
			final ProbeMappingCache cache,
			final Map<String, List<PerInvocationReferenceOracle.ClassProbeObservation>> plan) {
		final Map<String, PerInvocationReferenceOracle.InvocationDependencies> result = new LinkedHashMap<>();
		for (final Map.Entry<String, List<PerInvocationReferenceOracle.ClassProbeObservation>> invEntry : plan
				.entrySet()) {
			final Map<String, PerInvocationReferenceOracle.ClassDependency> byClass = new LinkedHashMap<>();
			for (final PerInvocationReferenceOracle.ClassProbeObservation obs : invEntry
					.getValue()) {
				final ProbeMappingResult.Resolved resolved = resolveChecked(
						cache, obs.entry(), FilterPolicy.STANDARD,
						EntryProbePolicy.NONE, obs.probes());
				final PerInvocationReferenceOracle.ClassDependency dep = new PerInvocationReferenceOracle.ClassDependency(
						resolved.hitMethods(), resolved.hitLines(),
						resolved.hitFragments());
				byClass.merge(obs.entry().className(), dep,
						PerInvocationReferenceOracle.ClassDependency::union);
			}
			result.put(invEntry.getKey(),
					new PerInvocationReferenceOracle.InvocationDependencies(
							byClass));
		}
		return result;
	}

	private record EqualTotalPair(
			PerInvocationReferenceOracle.ClassProbeObservation obsA,
			PerInvocationReferenceOracle.ClassProbeObservation obsB) {
	}

	private static EqualTotalPair findEqualTotalDistinctObservations()
			throws IOException {
		// Group singleton observations by (methodCount, lineCount, fragCount)
		// signature to find two distinct non-empty observations with strictly
		// equal totals across different classes or methods.
		final Map<String, PerInvocationReferenceOracle.ClassProbeObservation> seen = new LinkedHashMap<>();
		for (final CorpusEntry entry : CORPUS.entries()) {
			final int count = entry.standardProbeCount();
			for (int p = 0; p < count; p++) {
				final boolean[] probes = new boolean[count];
				probes[p] = true;
				final StockStandardOracle.StockCoverage std = StockStandardOracle
						.analyze(entry, probes);
				if (std.hitMethods().isEmpty() || std.hitLines().isEmpty()) {
					continue;
				}
				final StockKotlinFragmentOracle.FragmentCoverage frags = StockKotlinFragmentOracle
						.analyze(entry, probes);
				int fragLines = 0;
				for (final Set<Integer> lines : frags.hitFragments().values()) {
					fragLines += lines.size();
				}
				final String sig = std.hitMethods().size() + ":"
						+ std.hitLines().size() + ":" + fragLines;
				final PerInvocationReferenceOracle.ClassProbeObservation candidate = new PerInvocationReferenceOracle.ClassProbeObservation(
						entry, probes);
				final PerInvocationReferenceOracle.ClassProbeObservation previous = seen
						.get(sig);
				if (previous != null && !previous.entry().className()
						.equals(entry.className())) {
					return new EqualTotalPair(previous, candidate);
				}
				seen.putIfAbsent(sig, candidate);
			}
		}
		return null;
	}

	private static boolean[] generateVectorWithPolicy(final CorpusEntry entry,
			final EntryProbePolicy policy, final VectorProfile stdProfile,
			final VectorProfile tailProfile, final long seed) {
		final int stdCount = entry.standardProbeCount();
		final int totalCount = entry.probeCount(policy);
		final boolean[] result = new boolean[totalCount];
		final boolean[] std = generateVector(stdCount, stdProfile, seed);
		System.arraycopy(std, 0, result, 0, stdCount);
		final int tailCount = totalCount - stdCount;
		if (tailCount > 0) {
			final boolean[] tail = generateVector(tailCount, tailProfile,
					seed ^ 0x123456789ABCDEF0L);
			System.arraycopy(tail, 0, result, stdCount, tailCount);
		}
		return result;
	}

	private static boolean[] generateVector(final int count,
			final VectorProfile profile, final long seed) {
		final boolean[] probes = new boolean[count];
		if (count == 0) {
			return probes;
		}
		final Random rng = new Random(seed);
		return switch (profile) {
		case EMPTY -> probes;
		case SINGLETON -> {
			probes[rng.nextInt(count)] = true;
			yield probes;
		}
		case SPARSE -> generateBoundedDensityVector(count, 15, seed);
		case BALANCED -> generateBoundedDensityVector(count, 50, seed);
		case DENSE -> generateBoundedDensityVector(count, 85, seed);
		case FULL -> {
			Arrays.fill(probes, true);
			yield probes;
		}
		};
	}

	private static boolean[] generateBoundedDensityVector(final int count,
			final int densityPercent, final long seed) {
		final boolean[] probes = new boolean[count];
		if (count == 0 || densityPercent <= 0) {
			return probes;
		}
		final Random rng = new Random(seed);
		int hits = 0;
		for (int i = 0; i < count; i++) {
			final boolean hit = rng.nextInt(100) < densityPercent;
			probes[i] = hit;
			if (hit) {
				hits++;
			}
		}
		if (count >= 2) {
			if (hits == 0) {
				probes[rng.nextInt(count)] = true;
			} else if (hits == count) {
				probes[rng.nextInt(count)] = false;
			}
		}
		return probes;
	}

	private static String generateMismatchedClassName(final String actualName,
			final NameMismatchKind kind, final Random rng) {
		return switch (kind) {
		case APPEND_SUFFIX -> actualName + "$Mismatch" + rng.nextInt(1000);
		case CHANGE_PACKAGE -> "mismatch/pkg" + rng.nextInt(100) + "/"
				+ actualName.substring(actualName.lastIndexOf('/') + 1);
		case SWAP_OTHER_CORPUS_CLASS -> {
			for (int i = 0; i < CORPUS.entries().size(); i++) {
				final String candidate = CORPUS.entries()
						.get(rng.nextInt(CORPUS.entries().size())).className();
				if (!candidate.equals(actualName)) {
					yield candidate;
				}
			}
			yield actualName + "_Other";
		}
		case SINGLE_CHAR_FLIP -> {
			final char[] chars = actualName.toCharArray();
			final int idx = rng.nextInt(chars.length);
			chars[idx] = chars[idx] == 'X' ? 'Y' : 'X';
			yield new String(chars);
		}
		};
	}

	private static int generateMismatchedLength(final int actualCount,
			final LengthMismatchKind kind, final Random rng) {
		return switch (kind) {
		case ZERO_OR_ONE -> actualCount == 0 ? 1 : 0;
		case MINUS_ONE -> actualCount > 0 ? actualCount - 1 : 2;
		case PLUS_ONE -> actualCount + 1;
		case RANDOM_DIFFERENT -> {
			final int delta = 1 + rng.nextInt(Math.max(4, actualCount + 2));
			yield (rng.nextBoolean() && actualCount >= delta)
					? actualCount - delta
					: actualCount + delta;
		}
		};
	}

	private static String mutateHexDigest(final String hex, final Random rng) {
		final char[] chars = hex.toCharArray();
		final int idx = rng.nextInt(chars.length);
		chars[idx] = chars[idx] == '0' ? '1' : '0';
		return new String(chars);
	}

	private static CorpusEntry pickDifferentEntry(final CorpusEntry current,
			final Random rng) {
		final List<CorpusEntry> entries = CORPUS.entries();
		final int start = rng.nextInt(entries.size());
		for (int i = 0; i < entries.size(); i++) {
			final CorpusEntry candidate = entries
					.get((start + i) % entries.size());
			if (candidate.classId() != current.classId()) {
				return candidate;
			}
		}
		throw new AssertionError(
				"Corpus must contain at least two distinct entries");
	}

	private static byte[] generateEqualCountSwappedClass(
			final String internalName, final int methodPairs,
			final boolean swapOrder, final byte[] padPayload) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		for (int i = 0; i < methodPairs; i++) {
			final boolean firstEligible = !swapOrder;
			emitSyntheticMethod(cw, "m" + i + "A", firstEligible, 10 + i * 2);
			emitSyntheticMethod(cw, "m" + i + "B", !firstEligible, 11 + i * 2);
		}
		if (padPayload != null) {
			cw.visitAttribute(new RawByteAttribute("TiaCrcPad", padPayload));
		}
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static void emitSyntheticMethod(final ClassWriter cw,
			final String name, final boolean eligibleForEntryProbe,
			final int line) {
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, name, "(I)I", null,
				null);
		mv.visitCode();
		final Label l = new Label();
		mv.visitLabel(l);
		mv.visitLineNumber(line, l);
		if (eligibleForEntryProbe) {
			// ILOAD + ICONST_1 + IADD is eligible for SELECTIVE entry probe
			mv.visitVarInsn(Opcodes.ILOAD, 0);
			mv.visitInsn(Opcodes.ICONST_1);
			mv.visitInsn(Opcodes.IADD);
			mv.visitInsn(Opcodes.IRETURN);
		} else {
			// Straight-line constant return is skipped by SELECTIVE entry probe
			mv.visitInsn(Opcodes.ICONST_0);
			mv.visitInsn(Opcodes.IRETURN);
		}
		mv.visitMaxs(0, 0);
		mv.visitEnd();
	}

	private static byte[] forgeMatchingClassId(final byte[] bytesWithZeroPad,
			final long targetClassId) {
		final byte[] forged = bytesWithZeroPad.clone();
		final int prefixLen = forged.length - 8;
		final byte[] prefix = Arrays.copyOf(forged, prefixLen);
		final long prefixCrc = CRC64.classId(prefix);

		// Invert 64 reflected CRC64 steps from targetClassId back to the state
		// right before the 8-byte suffix was absorbed.
		long state = targetClassId;
		for (int bit = 0; bit < 64; bit++) {
			if ((state & Long.MIN_VALUE) != 0) {
				state = ((state ^ CRC64_POLY64REV) << 1) | 1L;
			} else {
				state = state << 1;
			}
		}
		final long patch = state ^ prefixCrc;
		for (int i = 0; i < 8; i++) {
			forged[prefixLen + i] = (byte) ((patch >>> (i * 8)) & 0xFFL);
		}
		assertEquals(targetClassId, CRC64.classId(forged),
				"Forged class bytes must match target CRC64 class ID");
		return forged;
	}

	private static final class RawByteAttribute extends Attribute {

		private final byte[] content;

		RawByteAttribute(final String type, final byte[] content) {
			super(type);
			this.content = content.clone();
		}

		@Override
		protected ByteVector write(final ClassWriter classWriter,
				final byte[] code, final int codeLength, final int maxStack,
				final int maxLocals) {
			final ByteVector bv = new ByteVector(content.length);
			bv.putByteArray(content, 0, content.length);
			return bv;
		}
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
