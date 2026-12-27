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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.internal.analysis.filter.Filters;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Tests for cross-class pre-filter Kotlin SMAP inline fragment attribution
 * through {@link ProbeMappingCache} (issue #33).
 */
class KotlinInlineFragmentTest {

	static final String CALLEE_ALPHA = "org/jacoco/tia/test/InlineCalleeAlphaKt";
	static final String CALLEE_BETA = "org/jacoco/tia/test/InlineCalleeBetaKt";
	static final String CALLEE_GAMMA = "org/jacoco/tia/test/InlineCalleeGamma";
	static final String CROSSINLINE_DECLARING = "org/jacoco/tia/test/CrossinlineTarget$example$1";

	@Test
	void single_inlined_class_resolves_declaring_class_and_original_lines_separately_from_filtered_lines()
			throws IOException {
		final byte[] classBytes = generateSingleClassMultiLineInlineCaller(
				"org/jacoco/tia/test/SingleInlineCallerKt");
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertEquals(3, probeCount);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		// Exhaustively verify all 2^3 probe vectors against stock analysis
		final int combinations = 1 << probeCount;
		for (int mask = 0; mask < combinations; mask++) {
			final boolean[] probes = probesFromMask(probeCount, mask);
			final ProbeMappingResult.Resolved resolved = resolve(cache,
					classBytes, FilterPolicy.STANDARD, EntryProbePolicy.NONE,
					probes, fp);
			final ProbeMappingCacheTest.StockCoverage expected = ProbeMappingCacheTest
					.stockCoverage(classBytes, probes);

			assertEquals(expected.methods(), resolved.hitMethods(),
					"Method mismatch mask " + mask);
			assertEquals(expected.lines(), resolved.hitLines(),
					"Filtered line mismatch mask " + mask);
			assertEquals(expected.fragments(), resolved.hitFragments(),
					"Fragment mismatch mask " + mask);

			// Synthetic output lines (50..52) and declaring class original
			// lines (100..102) must NEVER appear in caller's filtered hitLines.
			for (int synthetic = 50; synthetic <= 52; synthetic++) {
				assertFalse(resolved.hitLines().contains(synthetic),
						"Synthetic inlined line leaked into hitLines: "
								+ synthetic);
			}
			for (int orig = 100; orig <= 102; orig++) {
				assertFalse(resolved.hitLines().contains(orig),
						"Callee original line leaked into hitLines: " + orig);
			}
		}

		// Spot-check specific probe vectors:
		// Zero hits -> empty fragments, empty lines, empty methods
		final ProbeMappingResult.Resolved zeroRes = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE,
				new boolean[probeCount], fp);
		assertTrue(zeroRes.hitFragments().isEmpty());
		assertTrue(zeroRes.hitLines().isEmpty());
		assertTrue(zeroRes.hitMethods().isEmpty());

		// All hits -> caller line 15 in hitLines; CalleeAlpha original lines
		// 100, 101, 102 in hitFragments
		final boolean[] allHits = new boolean[probeCount];
		Arrays.fill(allHits, true);
		final ProbeMappingResult.Resolved allRes = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, allHits, fp);
		assertEquals(Set.of(15), allRes.hitLines());
		assertEquals(Map.of(CALLEE_ALPHA, Set.of(100, 101, 102)),
				allRes.hitFragments());

		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().stockFallbacks());
		assertEquals(combinations + 1L, cache.stats().hits());
	}

	@Test
	void multiple_inlined_classes_and_repeated_callsites_match_stock_analysis_exhaustively()
			throws IOException {
		final byte[] classBytes = generateMultiClassInlineCaller(
				"org/jacoco/tia/test/MultiInlineCallerKt");
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertTrue(probeCount >= 4 && probeCount <= 8,
				"Unexpected probe count: " + probeCount);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final int combinations = 1 << probeCount;
		for (int mask = 0; mask < combinations; mask++) {
			final boolean[] probes = probesFromMask(probeCount, mask);
			final ProbeMappingResult.Resolved resolved = resolve(cache,
					classBytes, FilterPolicy.STANDARD, EntryProbePolicy.NONE,
					probes, fp);
			final ProbeMappingCacheTest.StockCoverage expected = ProbeMappingCacheTest
					.stockCoverage(classBytes, probes);

			assertEquals(expected.methods(), resolved.hitMethods(),
					"Multi-class methods mask " + mask);
			assertEquals(expected.lines(), resolved.hitLines(),
					"Multi-class lines mask " + mask);
			assertEquals(expected.fragments(), resolved.hitFragments(),
					"Multi-class fragments mask " + mask);
		}

		// All probes hit attributes all three declaring classes and their
		// original lines (including repeated callsites to CALLEE_ALPHA)
		final boolean[] allHits = new boolean[probeCount];
		Arrays.fill(allHits, true);
		final ProbeMappingResult.Resolved allRes = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, allHits, fp);
		assertEquals(
				Map.of(CALLEE_ALPHA, Set.of(10, 11), CALLEE_BETA,
						Set.of(30, 31), CALLEE_GAMMA, Set.of(70)),
				allRes.hitFragments());
		// Caller lines only (12 and 20); none of the output lines (100+) or
		// declaring lines leak into hitLines
		assertEquals(Set.of(12, 20), allRes.hitLines());
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void crossinline_lambda_with_equal_input_and_output_lines_attributes_fragments_when_all_caller_lines_filtered()
			throws IOException {
		// Mirrors real kotlinc output (e.g.
		// KotlinCrossinlineTarget$main$$inlined$example$1): SMAP maps 1#1,40:1
		// to a DIFFERENT declaring class. KotlinInlineFilter sets
		// firstGeneratedLineNumber = 1 and ignores EVERY instruction in the
		// class, so hitMethods and hitLines are empty even when all probes hit,
		// while pre-filter hitFragments still resolves to declaringClass.
		final byte[] classBytes = generateCrossinlineLambdaClass(
				"org/jacoco/tia/test/CrossinlineTarget$main$$inlined$example$1");
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertTrue(probeCount > 0);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final int combinations = 1 << probeCount;
		for (int mask = 0; mask < combinations; mask++) {
			final boolean[] probes = probesFromMask(probeCount, mask);
			final ProbeMappingResult.Resolved resolved = resolve(cache,
					classBytes, FilterPolicy.STANDARD, EntryProbePolicy.NONE,
					probes, fp);
			final ProbeMappingCacheTest.StockCoverage expected = ProbeMappingCacheTest
					.stockCoverage(classBytes, probes);
			assertEquals(expected.methods(), resolved.hitMethods());
			assertEquals(expected.lines(), resolved.hitLines());
			assertEquals(expected.fragments(), resolved.hitFragments());
		}

		final boolean[] allHits = new boolean[probeCount];
		Arrays.fill(allHits, true);
		final ProbeMappingResult.Resolved allRes = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, allHits, fp);
		assertTrue(allRes.hitMethods().isEmpty(),
				"KotlinInlineFilter must exclude all methods");
		assertTrue(allRes.hitLines().isEmpty(),
				"KotlinInlineFilter must exclude all lines");
		assertEquals(Map.of(CROSSINLINE_DECLARING, Set.of(22, 24)),
				allRes.hitFragments());
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void fragments_are_computed_before_annotation_generated_filter_and_match_across_standard_and_tia_safe()
			throws IOException {
		final byte[] classBytes = generateGeneratedKotlinInlineCaller(
				"org/jacoco/tia/test/GeneratedKotlinInlineCaller");
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertTrue(probeCount > 0);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final boolean[] allHits = new boolean[probeCount];
		Arrays.fill(allHits, true);

		final ProbeMappingResult.Resolved std = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, allHits, fp);
		final ProbeMappingResult.Resolved tia = resolve(cache, classBytes,
				FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE, allHits, fp);

		final ProbeMappingCacheTest.StockCoverage stock = ProbeMappingCacheTest
				.stockCoverage(classBytes, allHits);
		assertEquals(stock.methods(), std.hitMethods());
		assertEquals(stock.lines(), std.hitLines());
		assertEquals(stock.fragments(), std.hitFragments());

		// Under STANDARD, AnnotationGeneratedFilter suppresses the entire
		// caller method and its lines, yet pre-filter fragments STILL resolve.
		assertTrue(std.hitMethods().isEmpty());
		assertTrue(std.hitLines().isEmpty());
		assertEquals(Map.of(CALLEE_ALPHA, Set.of(42)), std.hitFragments());

		// Under TIA_SAFE, caller method and non-inlined line 12 are retained
		// (while KotlinInlineFilter still filters synthetic line 60), and
		// pre-filter fragments are identical to STANDARD.
		assertEquals(Set.of(new MethodId("generatedCaller", "(Z)I")),
				tia.hitMethods());
		assertEquals(Set.of(12), tia.hitLines());
		assertEquals(std.hitFragments(), tia.hitFragments());
		assertEquals(2L, cache.stats().builds());
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void fragments_are_computed_before_finally_filter_merges_and_match_stock_analysis()
			throws IOException {
		final byte[] classBytes = generateTryFinallyWithInlinedCallee(
				"org/jacoco/tia/test/TryFinallyInlineCaller");
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertTrue(probeCount >= 2 && probeCount <= 8);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final int combinations = 1 << probeCount;
		for (int mask = 0; mask < combinations; mask++) {
			final boolean[] probes = probesFromMask(probeCount, mask);
			final ProbeMappingResult.Resolved resolved = resolve(cache,
					classBytes, FilterPolicy.STANDARD, EntryProbePolicy.NONE,
					probes, fp);
			final ProbeMappingCacheTest.StockCoverage expected = ProbeMappingCacheTest
					.stockCoverage(classBytes, probes);
			assertEquals(expected.methods(), resolved.hitMethods(),
					"Try-finally methods mask " + mask);
			assertEquals(expected.lines(), resolved.hitLines(),
					"Try-finally lines mask " + mask);
			assertEquals(expected.fragments(), resolved.hitFragments(),
					"Try-finally fragments mask " + mask);
		}
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void mixed_same_class_and_cross_class_inline_smap_matches_stock_fragments_via_fallback()
			throws IOException {
		// Mirrors KotlinInlineTarget.class: inlines both a cross-class top-
		// level function (CALLEE_ALPHA) and a same-class inline function.
		final String className = "org/jacoco/tia/test/MixedSameAndCrossInlineCaller";
		final byte[] classBytes = generateMixedSameAndCrossClassInlineCaller(
				className);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertTrue(probeCount >= 3 && probeCount <= 6);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final int combinations = 1 << probeCount;
		for (int mask = 0; mask < combinations; mask++) {
			final boolean[] probes = probesFromMask(probeCount, mask);
			final ProbeMappingResult.Resolved resolved = resolve(cache,
					classBytes, FilterPolicy.STANDARD, EntryProbePolicy.NONE,
					probes, fp);
			final ProbeMappingCacheTest.StockCoverage expected = ProbeMappingCacheTest
					.stockCoverage(classBytes, probes);
			assertEquals(expected.methods(), resolved.hitMethods(),
					"Mixed SMAP methods mask " + mask);
			assertEquals(expected.lines(), resolved.hitLines(),
					"Mixed SMAP lines mask " + mask);
			assertEquals(expected.fragments(), resolved.hitFragments(),
					"Mixed SMAP fragments mask " + mask);
		}

		final boolean[] allHits = new boolean[probeCount];
		Arrays.fill(allHits, true);
		final ProbeMappingResult.Resolved allRes = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, allHits, fp);
		assertEquals(
				Map.of(CALLEE_ALPHA, Set.of(26, 27), className, Set.of(32)),
				allRes.hitFragments());
		assertEquals(1L, cache.stats().builds());
		assertEquals(combinations + 1L, cache.stats().stockFallbacks());
	}

	@Test
	void chaining_filter_with_cross_class_smap_resolves_fragments_via_stock_fallback()
			throws IOException {
		final byte[] classBytes = generateChainingWhenStringWithCrossClassInline(
				"org/jacoco/tia/test/ChainingWithCrossClassSmap");
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertTrue(probeCount >= 2 && probeCount <= 8);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final int combinations = 1 << probeCount;
		for (int mask = 0; mask < combinations; mask++) {
			final boolean[] probes = probesFromMask(probeCount, mask);
			final ProbeMappingResult.Resolved resolved = resolve(cache,
					classBytes, FilterPolicy.STANDARD, EntryProbePolicy.NONE,
					probes, fp);
			final ProbeMappingCacheTest.StockCoverage expected = ProbeMappingCacheTest
					.stockCoverage(classBytes, probes);
			assertEquals(expected.methods(), resolved.hitMethods());
			assertEquals(expected.lines(), resolved.hitLines());
			assertEquals(expected.fragments(), resolved.hitFragments());
		}

		final boolean[] allHits = new boolean[probeCount];
		Arrays.fill(allHits, true);
		final ProbeMappingResult.Resolved allRes = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, allHits, fp);
		assertEquals(Map.of(CALLEE_ALPHA, Set.of(90)), allRes.hitFragments());
		assertEquals(1L, cache.stats().builds());
		assertEquals(combinations + 1L, cache.stats().stockFallbacks());
	}

	@Test
	void tail_method_entry_probes_never_leak_into_kotlin_fragments()
			throws IOException {
		final byte[] classBytes = generateMultiClassInlineCaller(
				"org/jacoco/tia/test/TailIsolatedInlineCaller");
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final ProbeCounter selective = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = selective.getStandardCount();
		final int totalCount = selective.getCount();
		assertTrue(totalCount > stdCount);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		// Hit ONLY tail entry probes -> enteredMethods populated, but
		// hitFragments, hitMethods and hitLines must all be empty.
		final boolean[] tailOnly = new boolean[totalCount];
		for (int p = stdCount; p < totalCount; p++) {
			tailOnly[p] = true;
		}
		final ProbeMappingResult.Resolved tailRes = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.SELECTIVE, tailOnly,
				fp);
		assertTrue(tailRes.entryEvidenceAvailable());
		assertFalse(tailRes.enteredMethods().isEmpty());
		assertTrue(tailRes.hitMethods().isEmpty());
		assertTrue(tailRes.hitLines().isEmpty());
		assertTrue(tailRes.hitFragments().isEmpty());

		// Hit standard + tail probes -> hitFragments matches stock standard
		final boolean[] allHits = new boolean[totalCount];
		Arrays.fill(allHits, true);
		final ProbeMappingResult.Resolved allRes = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.SELECTIVE, allHits, fp);
		final ProbeMappingCacheTest.StockCoverage stock = ProbeMappingCacheTest
				.stockCoverage(classBytes, Arrays.copyOf(allHits, stdCount));
		assertEquals(stock.fragments(), allRes.hitFragments());
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void classes_without_kotlin_source_map_yield_empty_fragments_and_no_error()
			throws IOException {
		final List<byte[]> noSmapFixtures = List.of(
				// 1. Plain Java class
				ProbeMappingCacheTest.classBytesOf(
						ProbeMappingCacheTest.PopulatedStandardRangeFixture.class),
				// 2. Kotlin class (@kotlin.Metadata) with no
				// SourceDebugExtension
				generateKotlinClassWithoutSmap(
						"org/jacoco/tia/test/KotlinNoSmapFixture"),
				// 3. Non-Kotlin class with non-Kotlin SourceDebugExtension
				// (JSP SMAP, no @kotlin.Metadata)
				generateNonKotlinClassWithJspSmap(
						"org/jacoco/tia/test/JspSmapFixture"),
				// 4. Kotlin class with self-identity-only SMAP (no inlined
				// code)
				generateKotlinSelfIdentityOnlySmap(
						"org/jacoco/tia/test/KotlinSelfIdentityOnlyFixture"),
				// 5. Skipped package-info class
				generatePackageInfoClass("org/jacoco/tia/test/package-info"),
				// 6. Abstract Kotlin interface with SMAP and zero standard
				// probes
				generateAbstractKotlinInterfaceWithSmap(
						"org/jacoco/tia/test/AbstractKotlinSmapInterface"));

		final ProbeMappingCache cache = new ProbeMappingCache();
		for (final byte[] classBytes : noSmapFixtures) {
			final ClassReader reader = InstrSupport.classReaderFor(classBytes);
			final String className = reader.getClassName();
			final boolean skipped = className.endsWith("/package-info");
			final int probeCount = skipped ? 0
					: ProbeCounter.count(reader,
							org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
							.getCount();
			final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
					.compute(classBytes, EntryProbePolicy.NONE);
			final boolean[] allHits = new boolean[probeCount];
			Arrays.fill(allHits, true);

			final ProbeMappingResult.Resolved std = resolve(cache, classBytes,
					FilterPolicy.STANDARD, EntryProbePolicy.NONE, allHits, fp);
			final ProbeMappingResult.Resolved tia = resolve(cache, classBytes,
					FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE, allHits, fp);

			assertTrue(std.hitFragments().isEmpty(),
					"Expected empty STANDARD fragments for " + className);
			assertTrue(tia.hitFragments().isEmpty(),
					"Expected empty TIA_SAFE fragments for " + className);
			assertEquals(
					ProbeMappingCacheTest.stockCoverage(classBytes, allHits)
							.fragments(),
					std.hitFragments(),
					"Stock fragment parity failed for " + className);
		}
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void smap_with_missing_file_id_or_zero_repeat_count_or_zero_line_handled_safely()
			throws IOException {
		final ProbeMappingCache cache = new ProbeMappingCache();

		// 1. SMAP referencing undefined file ID -> inputClassName is null ->
		// fails closed as Unavailable(INVALID_CLASS_BYTES)
		final byte[] missingFileIdBytes = generateSmapWithUndefinedFileId(
				"org/jacoco/tia/test/UndefinedFileIdSmapFixture");
		final ProbeLayoutFingerprint missingFp = ProbeLayoutFingerprint
				.compute(missingFileIdBytes, EntryProbePolicy.NONE);
		final ProbeMappingResult missingRes = cache.resolve(missingFileIdBytes,
				FilterPolicy.STANDARD,
				ProbeEvidence.from(new ExecutionData(
						CRC64.classId(missingFileIdBytes),
						"org/jacoco/tia/test/UndefinedFileIdSmapFixture",
						new boolean[] { true }), EntryProbePolicy.NONE,
						missingFp));
		final ProbeMappingResult.Unavailable unavail = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, missingRes);
		assertEquals(UnavailableReason.INVALID_CLASS_BYTES, unavail.reason());

		// 2. SMAP with repeatCount=0 mapping and valid line-0 original line
		final byte[] edgeSmapBytes = generateZeroRepeatAndZeroLineSmapFixture(
				"org/jacoco/tia/test/EdgeRepeatAndZeroLineFixture");
		final ProbeLayoutFingerprint edgeFp = ProbeLayoutFingerprint
				.compute(edgeSmapBytes, EntryProbePolicy.NONE);
		final boolean[] hits = new boolean[] { true, true };
		final ProbeMappingResult.Resolved edgeRes = resolve(cache,
				edgeSmapBytes, FilterPolicy.STANDARD, EntryProbePolicy.NONE,
				hits, edgeFp);
		final ProbeMappingCacheTest.StockCoverage expected = ProbeMappingCacheTest
				.stockCoverage(edgeSmapBytes, hits);
		assertEquals(expected.fragments(), edgeRes.hitFragments());
		assertEquals(Map.of(CALLEE_ALPHA, Set.of(0)), edgeRes.hitFragments());
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void resolved_hit_fragments_validates_inputs_and_is_deeply_immutable() {
		final ProbeMappingKey key = ProbeMappingKey.of(
				CacheRuntimeInfo.current(), FilterPolicy.STANDARD,
				EntryProbePolicy.NONE, 123L, "pkg/Caller", 1,
				new ProbeLayoutFingerprint(1, "abcd"));

		// Defensive copy and immutability
		final Set<Integer> mutableLines = new HashSet<>(Set.of(10, 11));
		final Map<String, Set<Integer>> mutableMap = new HashMap<>();
		mutableMap.put(CALLEE_ALPHA, mutableLines);
		final ProbeMappingResult.Resolved resolved = new ProbeMappingResult.Resolved(
				key, Set.of(), Set.of(), mutableMap, Set.of(), false);
		mutableLines.add(99);
		mutableMap.put(CALLEE_BETA, Set.of(20));

		assertEquals(Map.of(CALLEE_ALPHA, Set.of(10, 11)),
				resolved.hitFragments());
		assertThrows(UnsupportedOperationException.class,
				() -> resolved.hitFragments().put(CALLEE_BETA, Set.of(1)));
		assertThrows(UnsupportedOperationException.class,
				() -> resolved.hitFragments().get(CALLEE_ALPHA).add(12));

		// Null / empty / invalid entries rejected
		assertThrows(NullPointerException.class,
				() -> new ProbeMappingResult.Resolved(key, Set.of(), Set.of(),
						null, Set.of(), false));

		final Map<String, Set<Integer>> nullKeyMap = new HashMap<>();
		nullKeyMap.put(null, Set.of(1));
		assertThrows(NullPointerException.class,
				() -> new ProbeMappingResult.Resolved(key, Set.of(), Set.of(),
						nullKeyMap, Set.of(), false));

		assertThrows(IllegalArgumentException.class,
				() -> new ProbeMappingResult.Resolved(key, Set.of(), Set.of(),
						Map.of("", Set.of(1)), Set.of(), false));

		final Map<String, Set<Integer>> nullValMap = new HashMap<>();
		nullValMap.put(CALLEE_ALPHA, null);
		assertThrows(NullPointerException.class,
				() -> new ProbeMappingResult.Resolved(key, Set.of(), Set.of(),
						nullValMap, Set.of(), false));

		assertThrows(IllegalArgumentException.class,
				() -> new ProbeMappingResult.Resolved(key, Set.of(), Set.of(),
						Map.of(CALLEE_ALPHA, Set.of()), Set.of(), false));

		assertThrows(IllegalArgumentException.class,
				() -> new ProbeMappingResult.Resolved(key, Set.of(), Set.of(),
						Map.of(CALLEE_ALPHA, Set.of(ISourceNode.UNKNOWN_LINE)),
						Set.of(), false));

		final Set<Integer> setWithNull = new HashSet<>();
		setWithNull.add(null);
		assertThrows(NullPointerException.class,
				() -> new ProbeMappingResult.Resolved(key, Set.of(), Set.of(),
						Map.of(CALLEE_ALPHA, setWithNull), Set.of(), false));
	}

	@Test
	void concurrent_fragment_resolution_reuses_single_cached_mapping()
			throws Exception {
		final byte[] classBytes = generateMultiClassInlineCaller(
				"org/jacoco/tia/test/ConcurrentMultiInlineCaller");
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);

		final int threadCount = 12;
		final List<ProbeEvidence> evidences = new ArrayList<>(threadCount);
		final List<ProbeMappingCacheTest.StockCoverage> expected = new ArrayList<>(
				threadCount);
		final int combinations = 1 << probeCount;
		for (int i = 0; i < threadCount; i++) {
			final boolean[] probes = probesFromMask(probeCount,
					(i * 3) % combinations);
			evidences.add(ProbeEvidence.from(
					new ExecutionData(classId, className, probes),
					EntryProbePolicy.NONE, fp));
			expected.add(
					ProbeMappingCacheTest.stockCoverage(classBytes, probes));
		}

		final ProbeMappingCache cache = new ProbeMappingCache();
		final CyclicBarrier barrier = new CyclicBarrier(threadCount);
		final ExecutorService pool = Executors.newFixedThreadPool(threadCount);
		try {
			final List<Future<Void>> futures = new ArrayList<>(threadCount);
			for (int t = 0; t < threadCount; t++) {
				final int worker = t;
				futures.add(pool.submit((Callable<Void>) () -> {
					barrier.await(10, TimeUnit.SECONDS);
					for (int rep = 0; rep < 10; rep++) {
						final ProbeMappingResult.Resolved res = assertInstanceOf(
								ProbeMappingResult.Resolved.class,
								cache.resolve(classBytes, FilterPolicy.STANDARD,
										evidences.get(worker)));
						assertEquals(expected.get(worker).methods(),
								res.hitMethods());
						assertEquals(expected.get(worker).lines(),
								res.hitLines());
						assertEquals(expected.get(worker).fragments(),
								res.hitFragments());
					}
					return null;
				}));
			}
			for (final Future<Void> f : futures) {
				f.get(15, TimeUnit.SECONDS);
			}
			assertEquals(1L, cache.stats().builds());
			assertEquals(0L, cache.stats().stockFallbacks());
		} finally {
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
	}

	// === Fixture generators ===

	private static byte[] generateSingleClassMultiLineInlineCaller(
			final String internalName) {
		// CalleeAlpha lines 100..102 mapped to synthetic lines 50..52 with
		// *S KotlinDebug section as emitted by kotlinc.
		final String smap = "SMAP\nSingleInlineCaller.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 SingleInlineCaller.kt\n" + internalName + "\n"
				+ "+ 2 InlineCalleeAlpha.kt\n" + CALLEE_ALPHA + "\n" + "*L\n"
				+ "1#1,40:1\n" + "100#2,3:50\n" + "*S KotlinDebug\n" + "*F\n"
				+ "+ 1 SingleInlineCaller.kt\n" + internalName + "\n" + "*L\n"
				+ "15#1:50,3\n" + "*E\n";
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("SingleInlineCaller.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "(I)I", null,
				null);
		mv.visitCode();
		final Label lCaller = new Label();
		final Label lInlinedBranchA = new Label();
		final Label lInlinedBranchB = new Label();
		final Label lCallerReturn = new Label();

		// Caller line 15 branches into inlined code (lines 50..52) or direct
		// return
		mv.visitLabel(lCaller);
		mv.visitLineNumber(15, lCaller);
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitJumpInsn(Opcodes.IFEQ, lCallerReturn);

		// Inlined line 50 (-> CALLEE_ALPHA:100) checks second branch
		mv.visitLabel(lInlinedBranchA);
		mv.visitLineNumber(50, lInlinedBranchA);
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitJumpInsn(Opcodes.IF_ICMPNE, lInlinedBranchB);
		final Label lLine51 = new Label();
		mv.visitLabel(lLine51);
		mv.visitLineNumber(51, lLine51);
		mv.visitInsn(Opcodes.ICONST_2);
		mv.visitInsn(Opcodes.IRETURN);

		// Inlined line 52 (-> CALLEE_ALPHA:102)
		mv.visitLabel(lInlinedBranchB);
		mv.visitLineNumber(52, lInlinedBranchB);
		mv.visitInsn(Opcodes.ICONST_3);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitLabel(lCallerReturn);
		mv.visitLineNumber(15, lCallerReturn);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	static byte[] generateMultiClassInlineCaller(final String internalName) {
		// Three distinct inlined classes (CALLEE_ALPHA, CALLEE_BETA,
		// CALLEE_GAMMA), with CALLEE_ALPHA inlined at two callsites across two
		// caller methods.
		final String smap = "SMAP\nMultiInlineCaller.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 MultiInlineCaller.kt\n" + internalName + "\n"
				+ "+ 2 InlineCalleeAlpha.kt\n" + CALLEE_ALPHA + "\n"
				+ "+ 3 InlineCalleeBeta.kt\n" + CALLEE_BETA + "\n"
				+ "+ 4 InlineCalleeGamma.kt\n" + CALLEE_GAMMA + "\n" + "*L\n"
				+ "1#1,40:1\n" + "10#2,2:100\n" + "30#3,2:110\n" + "70#4:120\n"
				+ "10#2:130\n" + "*S KotlinDebug\n" + "*F\n"
				+ "+ 1 MultiInlineCaller.kt\n" + internalName + "\n" + "*L\n"
				+ "12#1:100,2\n" + "12#1:110,2\n" + "20#1:120\n" + "20#1:130\n"
				+ "*E\n";
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("MultiInlineCaller.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		// Method 1: inlines CALLEE_ALPHA (100..101 -> 10..11) and CALLEE_BETA
		// (110..111 -> 30..31)
		final MethodVisitor m1 = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "firstCaller", "(I)I",
				null, null);
		m1.visitCode();
		final Label m1Start = new Label();
		final Label m1Alpha = new Label();
		final Label m1Beta = new Label();
		final Label m1Fallback = new Label();

		m1.visitLabel(m1Start);
		m1.visitLineNumber(12, m1Start);
		m1.visitVarInsn(Opcodes.ILOAD, 0);
		m1.visitJumpInsn(Opcodes.IFGT, m1Alpha);
		m1.visitVarInsn(Opcodes.ILOAD, 0);
		m1.visitJumpInsn(Opcodes.IFLT, m1Beta);
		m1.visitJumpInsn(Opcodes.GOTO, m1Fallback);

		m1.visitLabel(m1Alpha);
		m1.visitLineNumber(100, m1Alpha);
		m1.visitInsn(Opcodes.ICONST_1);
		final Label m1Alpha2 = new Label();
		m1.visitLabel(m1Alpha2);
		m1.visitLineNumber(101, m1Alpha2);
		m1.visitInsn(Opcodes.IRETURN);

		m1.visitLabel(m1Beta);
		m1.visitLineNumber(110, m1Beta);
		m1.visitInsn(Opcodes.ICONST_2);
		final Label m1Beta2 = new Label();
		m1.visitLabel(m1Beta2);
		m1.visitLineNumber(111, m1Beta2);
		m1.visitInsn(Opcodes.IRETURN);

		m1.visitLabel(m1Fallback);
		m1.visitLineNumber(12, m1Fallback);
		m1.visitInsn(Opcodes.ICONST_0);
		m1.visitInsn(Opcodes.IRETURN);
		m1.visitMaxs(0, 0);
		m1.visitEnd();

		// Method 2: inlines CALLEE_GAMMA (120 -> 70) and second callsite of
		// CALLEE_ALPHA (130 -> 10)
		final MethodVisitor m2 = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "secondCaller", "(Z)I",
				null, null);
		m2.visitCode();
		final Label m2Start = new Label();
		final Label m2Gamma = new Label();
		final Label m2AlphaAgain = new Label();

		m2.visitLabel(m2Start);
		m2.visitLineNumber(20, m2Start);
		m2.visitVarInsn(Opcodes.ILOAD, 0);
		m2.visitJumpInsn(Opcodes.IFEQ, m2AlphaAgain);

		m2.visitLabel(m2Gamma);
		m2.visitLineNumber(120, m2Gamma);
		m2.visitInsn(Opcodes.ICONST_3);
		m2.visitInsn(Opcodes.IRETURN);

		m2.visitLabel(m2AlphaAgain);
		m2.visitLineNumber(130, m2AlphaAgain);
		m2.visitInsn(Opcodes.ICONST_4);
		m2.visitInsn(Opcodes.IRETURN);
		m2.visitMaxs(0, 0);
		m2.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	static byte[] generateCrossinlineLambdaClass(final String internalName) {
		final String smap = "SMAP\nCrossinlineTarget.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 CrossinlineTarget.kt\n" + CROSSINLINE_DECLARING + "\n"
				+ "*L\n" + "1#1,40:1\n" + "*E\n";
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("CrossinlineTarget.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "invoke",
				"(Z)I", null, null);
		mv.visitCode();
		final Label l1 = new Label();
		final Label l2 = new Label();

		mv.visitLabel(l1);
		mv.visitLineNumber(22, l1);
		mv.visitVarInsn(Opcodes.ILOAD, 1);
		mv.visitJumpInsn(Opcodes.IFEQ, l2);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitLabel(l2);
		mv.visitLineNumber(24, l2);
		mv.visitInsn(Opcodes.ICONST_2);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	static byte[] generateGeneratedKotlinInlineCaller(
			final String internalName) {
		final String smap = "SMAP\nGeneratedCaller.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 GeneratedCaller.kt\n" + internalName + "\n"
				+ "+ 2 InlineCalleeAlpha.kt\n" + CALLEE_ALPHA + "\n" + "*L\n"
				+ "1#1,40:1\n" + "42#2:60\n" + "*E\n";
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("GeneratedCaller.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "generatedCaller",
				"(Z)I", null, null);
		mv.visitAnnotation("Lorg/jacoco/tia/test/CustomGenerated;", true)
				.visitEnd();
		mv.visitCode();
		final Label lCaller = new Label();
		final Label lInlined = new Label();

		mv.visitLabel(lCaller);
		mv.visitLineNumber(12, lCaller);
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitJumpInsn(Opcodes.IFEQ, lInlined);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitLabel(lInlined);
		mv.visitLineNumber(60, lInlined);
		mv.visitInsn(Opcodes.ICONST_2);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateTryFinallyWithInlinedCallee(
			final String internalName) {
		final String smap = "SMAP\nTryFinallyInline.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 TryFinallyInline.kt\n" + internalName + "\n"
				+ "+ 2 InlineCalleeAlpha.kt\n" + CALLEE_ALPHA + "\n" + "*L\n"
				+ "1#1,40:1\n" + "80#2,2:90\n" + "*E\n";
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("TryFinallyInline.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "withFinally", "(Z)I",
				null, null);
		mv.visitCode();
		final Label tryStart = new Label();
		final Label tryEnd = new Label();
		final Label catchHandler = new Label();
		final Label elseBranch = new Label();

		mv.visitTryCatchBlock(tryStart, tryEnd, catchHandler, null);

		final Label lInit = new Label();
		mv.visitLabel(lInit);
		mv.visitLineNumber(9, lInit);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitVarInsn(Opcodes.ISTORE, 1);

		mv.visitLabel(tryStart);
		mv.visitLineNumber(10, tryStart);
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitJumpInsn(Opcodes.IFEQ, elseBranch);
		final Label lInlinedNormal = new Label();
		mv.visitLabel(lInlinedNormal);
		mv.visitLineNumber(90, lInlinedNormal);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitVarInsn(Opcodes.ISTORE, 1);
		mv.visitLabel(tryEnd);
		// Normal finally duplicate: caller line 20 + inlined line 91
		// (-> CALLEE_ALPHA:81), matching the exceptional handler so
		// FinallyFilter merges them.
		final Label lFin1 = new Label();
		mv.visitLabel(lFin1);
		mv.visitLineNumber(20, lFin1);
		mv.visitIincInsn(1, 1);
		final Label lFin1Inlined = new Label();
		mv.visitLabel(lFin1Inlined);
		mv.visitLineNumber(91, lFin1Inlined);
		mv.visitIincInsn(1, 2);
		mv.visitVarInsn(Opcodes.ILOAD, 1);
		mv.visitInsn(Opcodes.IRETURN);

		final Label elseTryStart = new Label();
		final Label elseTryEnd = new Label();
		mv.visitTryCatchBlock(elseTryStart, elseTryEnd, catchHandler, null);
		mv.visitLabel(elseBranch);
		mv.visitLabel(elseTryStart);
		mv.visitLineNumber(15, elseTryStart);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitVarInsn(Opcodes.ISTORE, 1);
		mv.visitLabel(elseTryEnd);
		final Label lFin2 = new Label();
		mv.visitLabel(lFin2);
		mv.visitLineNumber(20, lFin2);
		mv.visitIincInsn(1, 1);
		final Label lFin2Inlined = new Label();
		mv.visitLabel(lFin2Inlined);
		mv.visitLineNumber(91, lFin2Inlined);
		mv.visitIincInsn(1, 2);
		mv.visitVarInsn(Opcodes.ILOAD, 1);
		mv.visitInsn(Opcodes.IRETURN);

		// Exceptional finally duplicate with matching bytecode for
		// FinallyFilter
		mv.visitLabel(catchHandler);
		mv.visitVarInsn(Opcodes.ASTORE, 2);
		final Label lFin3 = new Label();
		mv.visitLabel(lFin3);
		mv.visitLineNumber(20, lFin3);
		mv.visitIincInsn(1, 1);
		final Label lFin3Inlined = new Label();
		mv.visitLabel(lFin3Inlined);
		mv.visitLineNumber(91, lFin3Inlined);
		mv.visitIincInsn(1, 2);
		mv.visitVarInsn(Opcodes.ALOAD, 2);
		mv.visitInsn(Opcodes.ATHROW);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateMixedSameAndCrossClassInlineCaller(
			final String internalName) {
		final String smap = "SMAP\nMixedInline.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 MixedInline.kt\n" + internalName + "\n"
				+ "+ 2 InlineCalleeAlpha.kt\n" + CALLEE_ALPHA + "\n" + "*L\n"
				+ "1#1,48:1\n" + "32#1:51\n" + "26#2,2:49\n"
				+ "*S KotlinDebug\n" + "*F\n" + "+ 1 MixedInline.kt\n"
				+ internalName + "\n" + "*L\n" + "40#1:51\n" + "38#1:49,2\n"
				+ "*E\n";
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("MixedInline.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		// Same-class inline function declared at line 32
		final MethodVisitor inlined = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "sameClassInline",
				"()I", null, null);
		inlined.visitCode();
		final Label l32 = new Label();
		inlined.visitLabel(l32);
		inlined.visitLineNumber(32, l32);
		inlined.visitInsn(Opcodes.ICONST_1);
		inlined.visitInsn(Opcodes.IRETURN);
		inlined.visitMaxs(0, 0);
		inlined.visitEnd();

		// Caller with branches into cross-class inlined code (49, 50 -> 26, 27)
		// and same-class inlined code (51 -> 32)
		final MethodVisitor caller = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "callBoth", "(I)I",
				null, null);
		caller.visitCode();
		final Label lStart = new Label();
		final Label lCross = new Label();
		final Label lSame = new Label();

		caller.visitLabel(lStart);
		caller.visitLineNumber(38, lStart);
		caller.visitVarInsn(Opcodes.ILOAD, 0);
		caller.visitJumpInsn(Opcodes.IFGT, lCross);
		caller.visitJumpInsn(Opcodes.GOTO, lSame);

		caller.visitLabel(lCross);
		caller.visitLineNumber(49, lCross);
		caller.visitInsn(Opcodes.ICONST_2);
		final Label lCross2 = new Label();
		caller.visitLabel(lCross2);
		caller.visitLineNumber(50, lCross2);
		caller.visitInsn(Opcodes.IRETURN);

		caller.visitLabel(lSame);
		caller.visitLineNumber(51, lSame);
		caller.visitInsn(Opcodes.ICONST_3);
		caller.visitInsn(Opcodes.IRETURN);
		caller.visitMaxs(0, 0);
		caller.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateChainingWhenStringWithCrossClassInline(
			final String internalName) {
		final String smap = "SMAP\nChainingInline.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 ChainingInline.kt\n" + internalName + "\n"
				+ "+ 2 InlineCalleeAlpha.kt\n" + CALLEE_ALPHA + "\n" + "*L\n"
				+ "1#1,40:1\n" + "90#2:60\n" + "*E\n";
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("ChainingInline.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		// Triggers StringSwitchFilter + KotlinWhenStringFilter chaining AND
		// executes cross-class inlined line 60 (-> CALLEE_ALPHA:90) on match
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "eval",
				"(Ljava/lang/String;)I", null, null);
		mv.visitCode();
		final Label lStart = new Label();
		final Label lCaseA = new Label();
		final Label lBodyA = new Label();
		final Label lDefault = new Label();

		mv.visitLabel(lStart);
		mv.visitLineNumber(10, lStart);
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitVarInsn(Opcodes.ASTORE, 1);
		mv.visitVarInsn(Opcodes.ALOAD, 1);
		mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String",
				"hashCode", "()I", false);
		mv.visitLookupSwitchInsn(lDefault, new int[] { "a".hashCode() },
				new Label[] { lCaseA });

		mv.visitLabel(lCaseA);
		mv.visitLineNumber(11, lCaseA);
		mv.visitVarInsn(Opcodes.ALOAD, 1);
		mv.visitLdcInsn("a");
		mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "equals",
				"(Ljava/lang/Object;)Z", false);
		mv.visitJumpInsn(Opcodes.IFEQ, lDefault);

		mv.visitLabel(lBodyA);
		mv.visitLineNumber(60, lBodyA);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitLabel(lDefault);
		mv.visitLineNumber(20, lDefault);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateKotlinClassWithoutSmap(
			final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("NoSmap.kt", null);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "()I", null,
				null);
		mv.visitCode();
		final Label l0 = new Label();
		mv.visitLabel(l0);
		mv.visitLineNumber(10, l0);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(1, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateNonKotlinClassWithJspSmap(
			final String internalName) {
		final String jspSmap = "SMAP\nPage.java\nJSP\n*S JSP\n*F\n+ 1 page.jsp\npage.jsp\n*L\n1#1:10\n*E\n";
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("Page.java", jspSmap);

		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "render", "()I", null,
				null);
		mv.visitCode();
		final Label l0 = new Label();
		mv.visitLabel(l0);
		mv.visitLineNumber(10, l0);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(1, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateKotlinSelfIdentityOnlySmap(
			final String internalName) {
		final String smap = "SMAP\nSelfOnly.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 SelfOnly.kt\n" + internalName + "\n" + "*L\n"
				+ "1#1,40:1\n" + "*E\n";
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("SelfOnly.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "()I", null,
				null);
		mv.visitCode();
		final Label l0 = new Label();
		mv.visitLabel(l0);
		mv.visitLineNumber(10, l0);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(1, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generatePackageInfoClass(final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21,
				Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT
						| Opcodes.ACC_SYNTHETIC,
				internalName, null, "java/lang/Object", null);
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateAbstractKotlinInterfaceWithSmap(
			final String internalName) {
		final String smap = "SMAP\nAbstractKt.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 AbstractKt.kt\n" + internalName + "\n"
				+ "+ 2 InlineCalleeAlpha.kt\n" + CALLEE_ALPHA + "\n" + "*L\n"
				+ "1#1,20:1\n" + "10#2:50\n" + "*E\n";
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21,
				Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE
						| Opcodes.ACC_ABSTRACT,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("AbstractKt.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "run", "()V",
				null, null).visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateSmapWithUndefinedFileId(
			final String internalName) {
		final String smap = "SMAP\nMissingId.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 MissingId.kt\n" + internalName + "\n" + "*L\n"
				+ "1#1,20:1\n" + "10#99:50\n" + "*E\n";
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("MissingId.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "()I", null,
				null);
		mv.visitCode();
		final Label l0 = new Label();
		mv.visitLabel(l0);
		mv.visitLineNumber(50, l0);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(1, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateZeroRepeatAndZeroLineSmapFixture(
			final String internalName) {
		// Mapping 10#2,0:40 has repeatCount=0 (matches nothing);
		// Mapping 0#2:50 maps output line 50 -> original line 0.
		final String smap = "SMAP\nEdgeSmap.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 EdgeSmap.kt\n" + internalName + "\n"
				+ "+ 2 InlineCalleeAlpha.kt\n" + CALLEE_ALPHA + "\n" + "*L\n"
				+ "1#1,30:1\n" + "10#2,0:40\n" + "0#2:50\n" + "*E\n";
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("EdgeSmap.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "(Z)I", null,
				null);
		mv.visitCode();
		final Label l40 = new Label();
		final Label l50 = new Label();

		mv.visitLabel(l40);
		mv.visitLineNumber(40, l40);
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitJumpInsn(Opcodes.IFEQ, l50);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitLabel(l50);
		mv.visitLineNumber(50, l50);
		mv.visitInsn(Opcodes.ICONST_2);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static ProbeMappingResult.Resolved resolve(
			final ProbeMappingCache cache, final byte[] classBytes,
			final FilterPolicy filterPolicy,
			final EntryProbePolicy entryProbePolicy, final boolean[] probes,
			final ProbeLayoutFingerprint fp) {
		final long classId = CRC64.classId(classBytes);
		final String className = InstrSupport.classReaderFor(classBytes)
				.getClassName();
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(classId, className, probes.clone()),
				entryProbePolicy, fp);
		return assertInstanceOf(ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, filterPolicy, evidence));
	}

	private static boolean[] probesFromMask(final int count, final int mask) {
		final boolean[] probes = new boolean[count];
		for (int i = 0; i < count; i++) {
			probes[i] = (mask & (1 << i)) != 0;
		}
		return probes;
	}

}
