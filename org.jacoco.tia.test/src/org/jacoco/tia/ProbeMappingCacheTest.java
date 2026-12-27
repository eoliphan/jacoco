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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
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
import java.util.concurrent.atomic.AtomicInteger;

import org.jacoco.core.JaCoCo;
import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.internal.analysis.ClassCoverageImpl;
import org.jacoco.core.internal.analysis.SourceNodeImpl;
import org.jacoco.core.internal.analysis.filter.Filters;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Attribute;
import org.objectweb.asm.ByteVector;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Tests for {@link ProbeMappingCache} through its public lookup seam.
 */
class ProbeMappingCacheTest {

	private static final long CRC64_POLY64REV = 0xd800000000000000L;

	interface EmptyStandardRangeFixture {
		void abstractOnly();
	}

	static final class PopulatedStandardRangeFixture {
		int branch(final int value) {
			if (value > 0) {
				return value + 1;
			}
			return -value;
		}

		String helper() {
			return "ok";
		}
	}

	static final class FilteredMethodsFixture {
		private FilteredMethodsFixture() {
			// Filtered out by PrivateEmptyNoArgConstructorFilter
		}

		static int tryFinally(final int x) {
			int result = 0;
			try {
				if (x > 0) {
					result = x * 2;
				} else {
					result = -x;
				}
			} finally {
				result += 1;
			}
			return result;
		}

		static int stringSwitch(final String key) {
			return switch (key) {
			case "alpha" -> 1;
			case "beta" -> 2;
			default -> 0;
			};
		}
	}

	enum SampleEnum {
		ONE, TWO
	}

	static final class ExhaustiveEnumSwitchFixture {
		static int map(final SampleEnum e) {
			return switch (e) {
			case ONE -> 10;
			case TWO -> 20;
			};
		}
	}

	@Test
	void standard_method_hits_match_stock_analyzer_for_populated_range_and_reuse_mapping()
			throws IOException {
		final byte[] classBytes = classBytesOf(
				PopulatedStandardRangeFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertTrue(probeCount > 0);

		final ProbeLayoutFingerprint fingerprint = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		// Zero hits
		final boolean[] noHits = new boolean[probeCount];
		final ProbeMappingResult zeroResult = cache.resolve(classBytes,
				FilterPolicy.STANDARD,
				ProbeEvidence.from(
						new ExecutionData(classId, className, noHits),
						EntryProbePolicy.NONE, fingerprint));
		final ProbeMappingResult.Resolved zeroResolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class, zeroResult);
		assertTrue(zeroResolved.isAvailable());
		assertEquals(stockHitMethods(classBytes, noHits),
				zeroResolved.hitMethods());
		assertEquals(stockHitLines(classBytes, noHits),
				zeroResolved.hitLines());
		assertFalse(zeroResolved.entryEvidenceAvailable());
		assertTrue(zeroResolved.enteredMethods().isEmpty());
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());
		assertEquals(0L, cache.stats().stockFallbacks());

		// Single probe hit reuses the cached mapping
		for (int p = 0; p < probeCount; p++) {
			final boolean[] singleHit = new boolean[probeCount];
			singleHit[p] = true;
			final ProbeMappingResult result = cache.resolve(classBytes,
					FilterPolicy.STANDARD,
					ProbeEvidence.from(
							new ExecutionData(classId, className, singleHit),
							EntryProbePolicy.NONE, fingerprint));
			final ProbeMappingResult.Resolved resolved = assertInstanceOf(
					ProbeMappingResult.Resolved.class, result);
			assertEquals(stockHitMethods(classBytes, singleHit),
					resolved.hitMethods(), "Mismatch for probe " + p);
			assertEquals(stockHitLines(classBytes, singleHit),
					resolved.hitLines(), "Line mismatch for probe " + p);
		}
		assertEquals(1L, cache.stats().builds());
		assertEquals(probeCount, cache.stats().hits());
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void standard_method_hits_match_stock_analyzer_for_empty_standard_range()
			throws IOException {
		final byte[] classBytes = classBytesOf(EmptyStandardRangeFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertEquals(0, probeCount);

		final ProbeLayoutFingerprint fingerprint = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final boolean[] emptyProbes = new boolean[0];
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(classId, className, emptyProbes),
				EntryProbePolicy.NONE, fingerprint);

		final ProbeMappingResult first = cache.resolve(classBytes,
				FilterPolicy.STANDARD, evidence);
		final ProbeMappingResult.Resolved firstResolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class, first);
		assertEquals(stockHitMethods(classBytes, emptyProbes),
				firstResolved.hitMethods());
		assertEquals(stockHitLines(classBytes, emptyProbes),
				firstResolved.hitLines());
		assertTrue(firstResolved.hitMethods().isEmpty());
		assertTrue(firstResolved.hitLines().isEmpty());
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());
		assertEquals(0L, cache.stats().stockFallbacks());

		final ProbeMappingResult second = cache.resolve(classBytes,
				FilterPolicy.STANDARD, evidence);
		final ProbeMappingResult.Resolved secondResolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class, second);
		assertEquals(firstResolved, secondResolved);
		assertEquals(1L, cache.stats().builds());
		assertEquals(1L, cache.stats().hits());
	}

	@Test
	void standard_method_hits_match_stock_analyzer_with_filtered_methods_merges_and_switches()
			throws IOException {
		for (final Class<?> fixture : List.of(FilteredMethodsFixture.class,
				ExhaustiveEnumSwitchFixture.class)) {
			final byte[] classBytes = classBytesOf(fixture);
			final long classId = CRC64.classId(classBytes);
			final ClassReader reader = InstrSupport.classReaderFor(classBytes);
			final String className = reader.getClassName();
			final int probeCount = ProbeCounter
					.count(reader,
							org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
					.getCount();
			final ProbeLayoutFingerprint fingerprint = ProbeLayoutFingerprint
					.compute(classBytes, EntryProbePolicy.NONE);
			final ProbeMappingCache cache = new ProbeMappingCache();

			for (int p = 0; p < probeCount; p++) {
				final boolean[] singleHit = new boolean[probeCount];
				singleHit[p] = true;
				final ProbeMappingResult result = cache.resolve(classBytes,
						FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className,
										singleHit),
								EntryProbePolicy.NONE, fingerprint));
				final ProbeMappingResult.Resolved resolved = assertInstanceOf(
						ProbeMappingResult.Resolved.class, result);
				assertEquals(stockHitMethods(classBytes, singleHit),
						resolved.hitMethods(),
						fixture.getSimpleName() + " probe " + p);
				assertEquals(stockHitLines(classBytes, singleHit),
						resolved.hitLines(),
						fixture.getSimpleName() + " lines probe " + p);
			}
			assertEquals(1L, cache.stats().builds());
			assertEquals(probeCount - 1L, cache.stats().hits());
			assertEquals(0L, cache.stats().stockFallbacks());
		}
	}

	@Test
	void cache_identity_contains_all_ten_components() throws IOException {
		final byte[] classBytes = classBytesOf(
				PopulatedStandardRangeFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fingerprint = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);

		final ProbeMappingCache cache = new ProbeMappingCache();
		final ProbeMappingResult.Resolved resolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className,
										new boolean[probeCount]),
								EntryProbePolicy.NONE, fingerprint)));

		final ProbeMappingKey key = resolved.identity();
		assertEquals(CacheRuntimeInfo.FORMAT_VERSION, key.formatVersion());
		assertEquals(JaCoCo.VERSION, key.jacocoVersion());
		assertEquals(JaCoCo.COMMITID, key.jacocoCommit());
		assertEquals(CacheRuntimeInfo.current().asmVersion(), key.asmVersion());
		assertEquals(FilterPolicy.STANDARD, key.filterPolicy());
		assertEquals(EntryProbePolicy.NONE, key.entryProbePolicy());
		assertEquals(classId, key.classId());
		assertEquals(className, key.className());
		assertEquals(probeCount, key.probeCount());
		assertEquals(fingerprint, key.layoutFingerprint());
		assertEquals(ProbeLayoutFingerprint.CURRENT_VERSION,
				key.layoutFingerprint().version());
	}

	@Test
	void changing_any_runtime_identity_component_prevents_reuse()
			throws IOException {
		final byte[] classBytes = classBytesOf(
				PopulatedStandardRangeFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fingerprint = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(classId, className, new boolean[probeCount]),
				EntryProbePolicy.NONE, fingerprint);

		final CacheRuntimeInfo base = CacheRuntimeInfo.current();
		final ProbeMappingCache baseCache = new ProbeMappingCache(base);
		assertInstanceOf(ProbeMappingResult.Resolved.class,
				baseCache.resolve(classBytes, FilterPolicy.STANDARD, evidence));
		assertEquals(1L, baseCache.stats().builds());
		assertEquals(0L, baseCache.stats().hits());

		// Same runtime identity reuses the entry
		final ProbeMappingCache sameView = baseCache.withRuntimeInfo(base);
		assertInstanceOf(ProbeMappingResult.Resolved.class,
				sameView.resolve(classBytes, FilterPolicy.STANDARD, evidence));
		assertEquals(1L, sameView.stats().hits());
		assertEquals(0L, sameView.stats().builds());

		// Change format version
		final ProbeMappingCache diffFormat = baseCache
				.withRuntimeInfo(new CacheRuntimeInfo(base.formatVersion() + 1,
						base.jacocoVersion(), base.jacocoCommit(),
						base.asmVersion()));
		final ProbeMappingResult.Resolved diffFormatRes = assertInstanceOf(
				ProbeMappingResult.Resolved.class, diffFormat
						.resolve(classBytes, FilterPolicy.STANDARD, evidence));
		assertEquals(0L, diffFormat.stats().hits());
		assertEquals(1L, diffFormat.stats().builds());
		assertEquals(base.formatVersion() + 1,
				diffFormatRes.identity().formatVersion());

		// Change JaCoCo version
		final ProbeMappingCache diffJacocoVersion = baseCache
				.withRuntimeInfo(new CacheRuntimeInfo(base.formatVersion(),
						base.jacocoVersion() + "-other", base.jacocoCommit(),
						base.asmVersion()));
		assertInstanceOf(ProbeMappingResult.Resolved.class, diffJacocoVersion
				.resolve(classBytes, FilterPolicy.STANDARD, evidence));
		assertEquals(0L, diffJacocoVersion.stats().hits());
		assertEquals(1L, diffJacocoVersion.stats().builds());

		// Change JaCoCo commit
		final ProbeMappingCache diffCommit = baseCache.withRuntimeInfo(
				new CacheRuntimeInfo(base.formatVersion(), base.jacocoVersion(),
						"00000000000000000000000000000000", base.asmVersion()));
		assertInstanceOf(ProbeMappingResult.Resolved.class, diffCommit
				.resolve(classBytes, FilterPolicy.STANDARD, evidence));
		assertEquals(0L, diffCommit.stats().hits());
		assertEquals(1L, diffCommit.stats().builds());

		// Change ASM version
		final ProbeMappingCache diffAsm = baseCache.withRuntimeInfo(
				new CacheRuntimeInfo(base.formatVersion(), base.jacocoVersion(),
						base.jacocoCommit(), base.asmVersion() + "-other"));
		assertInstanceOf(ProbeMappingResult.Resolved.class,
				diffAsm.resolve(classBytes, FilterPolicy.STANDARD, evidence));
		assertEquals(0L, diffAsm.stats().hits());
		assertEquals(1L, diffAsm.stats().builds());
	}

	@Test
	void changing_filter_policy_or_entry_probe_policy_prevents_reuse()
			throws IOException {
		final byte[] classBytes = classBytesOf(
				PopulatedStandardRangeFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int stdCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final int totalWithEntry = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		assertTrue(totalWithEntry > stdCount);

		final ProbeLayoutFingerprint fpNone = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpSelective = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);
		assertNotEquals(fpNone, fpSelective);

		final ProbeMappingCache cache = new ProbeMappingCache();
		final ProbeEvidence noneEvidence = ProbeEvidence.from(
				new ExecutionData(classId, className, new boolean[stdCount]),
				EntryProbePolicy.NONE, fpNone);
		assertInstanceOf(ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD, noneEvidence));
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());

		// Filter policy change never reuses STANDARD entry
		final ProbeMappingResult tiaSafeRes = cache.resolve(classBytes,
				FilterPolicy.TIA_SAFE, noneEvidence);
		final ProbeMappingResult.Resolved tiaSafeResolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class, tiaSafeRes);
		assertEquals(FilterPolicy.TIA_SAFE,
				tiaSafeResolved.identity().filterPolicy());
		assertEquals(2L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());

		// Entry probe policy change never reuses NONE entry
		final ProbeEvidence selectiveEvidence = ProbeEvidence.from(
				new ExecutionData(classId, className,
						new boolean[totalWithEntry]),
				EntryProbePolicy.SELECTIVE, fpSelective);
		final ProbeMappingResult.Resolved selectiveRes = assertInstanceOf(
				ProbeMappingResult.Resolved.class, cache.resolve(classBytes,
						FilterPolicy.STANDARD, selectiveEvidence));
		assertEquals(EntryProbePolicy.SELECTIVE,
				selectiveRes.identity().entryProbePolicy());
		assertEquals(3L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());
	}

	@Test
	void java8_and_java9_header_alias_share_class_id_but_prevent_reuse()
			throws IOException {
		final byte[] bytesV8 = generateTwoMethodClass(Opcodes.V1_8,
				"org/jacoco/tia/test/HeaderAliasSample", true, null);
		final byte[] bytesV9 = bytesV8.clone();
		InstrSupport.setMajorVersion(Opcodes.V9, bytesV9);

		// Confirm JaCoCo's CRC64 Java 8 / Java 9 header alias
		assertEquals(CRC64.classId(bytesV8), CRC64.classId(bytesV9));

		final ProbeLayoutFingerprint fpV8 = ProbeLayoutFingerprint
				.compute(bytesV8, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpV9 = ProbeLayoutFingerprint
				.compute(bytesV9, EntryProbePolicy.NONE);
		assertNotEquals(fpV8, fpV9);

		final long sharedClassId = CRC64.classId(bytesV8);
		final String className = "org/jacoco/tia/test/HeaderAliasSample";
		final int probeCount = ProbeCounter
				.count(InstrSupport.classReaderFor(bytesV8),
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertEquals(probeCount,
				ProbeCounter.count(InstrSupport.classReaderFor(bytesV9),
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
						.getCount());

		final boolean[] hitProbe1 = new boolean[probeCount];
		hitProbe1[1] = true;
		final ProbeEvidence evidenceV8 = ProbeEvidence.from(
				new ExecutionData(sharedClassId, className, hitProbe1),
				EntryProbePolicy.NONE, fpV8);
		final ProbeEvidence evidenceV9 = ProbeEvidence.from(
				new ExecutionData(sharedClassId, className, hitProbe1),
				EntryProbePolicy.NONE, fpV9);

		final ProbeMappingCache cache = new ProbeMappingCache();

		// Warm cache with V8
		final ProbeMappingResult.Resolved resV8 = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(bytesV8, FilterPolicy.STANDARD, evidenceV8));
		assertEquals(stockHitMethods(bytesV8, hitProbe1), resV8.hitMethods());
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());

		// Applying V8 evidence to V9 bytes must NOT reuse V8 mapping
		final ProbeMappingResult.Unavailable crossHeader = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(bytesV9, FilterPolicy.STANDARD, evidenceV8));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				crossHeader.reason());
		assertEquals(0L, cache.stats().hits());

		// Resolving V9 bytes with V9 evidence must NOT reuse V8 mapping
		final ProbeMappingResult.Resolved resV9 = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(bytesV9, FilterPolicy.STANDARD, evidenceV9));
		assertEquals(stockHitMethods(bytesV9, hitProbe1), resV9.hitMethods());
		assertEquals(fpV9, resV9.identity().layoutFingerprint());
		assertEquals(2L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());
	}

	@Test
	void equal_class_id_and_probe_count_with_different_probe_meanings_prevents_reuse()
			throws IOException {
		final String className = "org/jacoco/tia/test/CollidingLayoutSample";
		final byte[] layoutA = generateTwoMethodClass(Opcodes.V21, className,
				true, new byte[8]);
		final byte[] layoutBTemplate = generateTwoMethodClass(Opcodes.V21,
				className, false, new byte[8]);
		final byte[] layoutB = forgeMatchingClassId(layoutBTemplate,
				CRC64.classId(layoutA));

		// Confirm equal Class ID, equal class name, equal probe count, but
		// different probe meanings
		assertEquals(CRC64.classId(layoutA), CRC64.classId(layoutB));
		final int countA = ProbeCounter
				.count(InstrSupport.classReaderFor(layoutA),
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final int countB = ProbeCounter
				.count(InstrSupport.classReaderFor(layoutB),
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertEquals(3, countA);
		assertEquals(countA, countB);

		final ProbeLayoutFingerprint fpA = ProbeLayoutFingerprint
				.compute(layoutA, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpB = ProbeLayoutFingerprint
				.compute(layoutB, EntryProbePolicy.NONE);
		assertNotEquals(fpA, fpB);

		final long sharedClassId = CRC64.classId(layoutA);
		final boolean[] probe1Hit = new boolean[] { false, true, false };
		final ProbeEvidence evidenceA = ProbeEvidence.from(
				new ExecutionData(sharedClassId, className, probe1Hit),
				EntryProbePolicy.NONE, fpA);
		final ProbeEvidence evidenceB = ProbeEvidence.from(
				new ExecutionData(sharedClassId, className, probe1Hit),
				EntryProbePolicy.NONE, fpB);

		final ProbeMappingCache cache = new ProbeMappingCache();

		// Layout A: probe 1 belongs to alpha()I
		final ProbeMappingResult.Resolved resA = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(layoutA, FilterPolicy.STANDARD, evidenceA));
		assertEquals(Set.of(new MethodId("alpha", "()I")), resA.hitMethods());
		assertEquals(stockHitMethods(layoutA, probe1Hit), resA.hitMethods());
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());

		// Cross-layout attempt: Layout B bytes with Layout A evidence must fail
		final ProbeMappingResult.Unavailable crossLayout = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(layoutB, FilterPolicy.STANDARD, evidenceA));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				crossLayout.reason());
		assertEquals(0L, cache.stats().hits());

		// Layout B: probe 1 belongs to beta()I — must not reuse Layout A
		final ProbeMappingResult.Resolved resB = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(layoutB, FilterPolicy.STANDARD, evidenceB));
		assertEquals(Set.of(new MethodId("beta", "()I")), resB.hitMethods());
		assertEquals(stockHitMethods(layoutB, probe1Hit), resB.hitMethods());
		assertEquals(2L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());
	}

	@Test
	void changing_class_id_class_name_probe_count_or_fingerprint_version_prevents_reuse()
			throws IOException {
		final String classNameA = "org/jacoco/tia/test/IdentityClassA";
		final String classNameB = "org/jacoco/tia/test/IdentityClassB";
		final byte[] bytesA = generateTwoMethodClass(Opcodes.V21, classNameA,
				true, new byte[8]);
		final byte[] bytesDifferentId = generateTwoMethodClass(Opcodes.V21,
				classNameA, true, new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 });
		assertNotEquals(CRC64.classId(bytesA), CRC64.classId(bytesDifferentId));

		final byte[] bytesDifferentNameSameId = forgeMatchingClassId(
				generateTwoMethodClass(Opcodes.V21, classNameB, true,
						new byte[8]),
				CRC64.classId(bytesA));
		assertEquals(CRC64.classId(bytesA),
				CRC64.classId(bytesDifferentNameSameId));

		final long idA = CRC64.classId(bytesA);
		final ProbeLayoutFingerprint fpA = ProbeLayoutFingerprint
				.compute(bytesA, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		// Warm cache with Class A
		final ProbeEvidence evidenceA = ProbeEvidence.from(
				new ExecutionData(idA, classNameA, new boolean[3]),
				EntryProbePolicy.NONE, fpA);
		assertInstanceOf(ProbeMappingResult.Resolved.class,
				cache.resolve(bytesA, FilterPolicy.STANDARD, evidenceA));
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());

		// 1. Different Class ID -> rebuilds, does not reuse
		final ProbeLayoutFingerprint fpDiffId = ProbeLayoutFingerprint
				.compute(bytesDifferentId, EntryProbePolicy.NONE);
		final ProbeEvidence evidenceDiffId = ProbeEvidence.from(
				new ExecutionData(CRC64.classId(bytesDifferentId), classNameA,
						new boolean[3]),
				EntryProbePolicy.NONE, fpDiffId);
		assertInstanceOf(ProbeMappingResult.Resolved.class, cache.resolve(
				bytesDifferentId, FilterPolicy.STANDARD, evidenceDiffId));
		assertEquals(2L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());

		// 2. Different Class Name (same Class ID) -> mismatched evidence fails
		// and valid Class B evidence rebuilds without reusing Class A
		final ProbeMappingResult.Unavailable wrongName = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(bytesDifferentNameSameId, FilterPolicy.STANDARD,
						evidenceA));
		assertEquals(UnavailableReason.CLASS_NAME_MISMATCH, wrongName.reason());
		assertEquals(0L, cache.stats().hits());

		final ProbeLayoutFingerprint fpB = ProbeLayoutFingerprint
				.compute(bytesDifferentNameSameId, EntryProbePolicy.NONE);
		final ProbeEvidence evidenceB = ProbeEvidence.from(
				new ExecutionData(idA, classNameB, new boolean[3]),
				EntryProbePolicy.NONE, fpB);
		assertInstanceOf(ProbeMappingResult.Resolved.class, cache.resolve(
				bytesDifferentNameSameId, FilterPolicy.STANDARD, evidenceB));
		assertEquals(3L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());

		// 3. Different Probe Count -> does not reuse, reports mismatch
		final ProbeEvidence wrongCountEvidence = ProbeEvidence.from(
				new ExecutionData(idA, classNameA, new boolean[4]),
				EntryProbePolicy.NONE, fpA);
		final ProbeMappingResult.Unavailable wrongCount = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, cache.resolve(bytesA,
						FilterPolicy.STANDARD, wrongCountEvidence));
		assertEquals(UnavailableReason.PROBE_COUNT_MISMATCH,
				wrongCount.reason());
		assertEquals(0L, cache.stats().hits());

		// 4. Different fingerprint version -> does not reuse, reports mismatch
		final ProbeLayoutFingerprint wrongFpVersion = new ProbeLayoutFingerprint(
				fpA.version() + 1, fpA.value());
		final ProbeEvidence wrongFpEvidence = ProbeEvidence.from(
				new ExecutionData(idA, classNameA, new boolean[3]),
				EntryProbePolicy.NONE, wrongFpVersion);
		final ProbeMappingResult.Unavailable wrongFp = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(bytesA, FilterPolicy.STANDARD, wrongFpEvidence));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				wrongFp.reason());
		assertEquals(0L, cache.stats().hits());
	}

	abstract static class MixedAbstractAndExecutableFixture {
		abstract void abstractMethod();

		int constantReturn() {
			return 42;
		}

		int eligibleMethod(final int x) {
			return x + 1;
		}
	}

	@Test
	void reserved_tail_index_resolves_method_entry_probes_separately_from_standard_hits()
			throws IOException {
		final byte[] classBytes = classBytesOf(
				MixedAbstractAndExecutableFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final ProbeCounter counter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = counter.getStandardCount();
		final int entryCount = counter.getEntryCount();
		final int totalCount = counter.getCount();
		assertTrue(stdCount > 0);
		// Only <init> and eligibleMethod receive entry probes; abstractMethod
		// and proven-safe constantReturn are skipped under SELECTIVE
		assertEquals(2, entryCount);
		assertEquals(stdCount + entryCount, totalCount);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		// Zero hits with present tail: entryEvidenceAvailable=true, both sets
		// empty
		final boolean[] zeroProbes = new boolean[totalCount];
		final ProbeMappingResult.Resolved zeroRes = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className,
										zeroProbes),
								EntryProbePolicy.SELECTIVE, fp)));
		assertTrue(zeroRes.entryEvidenceAvailable());
		assertTrue(zeroRes.hitMethods().isEmpty());
		assertTrue(zeroRes.hitLines().isEmpty());
		assertTrue(zeroRes.enteredMethods().isEmpty());

		// Hit only each tail probe: standard hitMethods and hitLines must
		// remain empty (matching stock Analyzer), while enteredMethods
		// identifies the exact entered method
		final Set<MethodId> observedEntered = new HashSet<>();
		for (int tailProbe = stdCount; tailProbe < totalCount; tailProbe++) {
			final boolean[] tailOnly = new boolean[totalCount];
			tailOnly[tailProbe] = true;
			final ProbeMappingResult.Resolved res = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					cache.resolve(classBytes, FilterPolicy.STANDARD,
							ProbeEvidence.from(
									new ExecutionData(classId, className,
											tailOnly),
									EntryProbePolicy.SELECTIVE, fp)));
			assertTrue(res.entryEvidenceAvailable());
			assertEquals(stockHitMethods(classBytes, tailOnly),
					res.hitMethods());
			assertEquals(stockHitLines(classBytes, tailOnly), res.hitLines());
			assertTrue(res.hitMethods().isEmpty());
			assertTrue(res.hitLines().isEmpty());
			assertEquals(1, res.enteredMethods().size());
			observedEntered.addAll(res.enteredMethods());
		}
		assertEquals(
				Set.of(new MethodId("<init>", "()V"),
						new MethodId("eligibleMethod", "(I)I")),
				observedEntered);
		assertEquals(1L, cache.stats().builds());
		assertEquals(entryCount, cache.stats().hits());
	}

	@Test
	void empty_standard_range_with_nonempty_tail_resolves_entry_hits_without_standard_hits()
			throws IOException {
		// Synthetic bytecode with an executable instruction and no standard
		// probe points yields N_std = 0 and M_entry = 1 under
		// EntryProbePolicy.SELECTIVE
		final String className = "org/jacoco/tia/test/ZeroStdWithTailFixture";
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, className,
				null, "java/lang/Object", null);
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "spin", "()V", null,
				null);
		mv.visitCode();
		mv.visitInsn(Opcodes.NOP);
		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		final byte[] classBytes = cw.toByteArray();

		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final ProbeCounter counter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		assertEquals(0, counter.getStandardCount());
		assertEquals(1, counter.getEntryCount());

		final long classId = CRC64.classId(classBytes);
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final boolean[] tailHit = new boolean[] { true };
		final ProbeMappingResult.Resolved res = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className, tailHit),
								EntryProbePolicy.SELECTIVE, fp)));
		assertTrue(res.entryEvidenceAvailable());
		assertEquals(stockHitMethods(classBytes, tailHit), res.hitMethods());
		assertTrue(res.hitMethods().isEmpty());
		assertEquals(Set.of(new MethodId("spin", "()V")), res.enteredMethods());
	}

	@Test
	void filtered_method_tail_entry_stays_separate_from_standard_filtered_hits()
			throws IOException {
		final byte[] classBytes = classBytesOf(FilteredMethodsFixture.class);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final long classId = CRC64.classId(classBytes);
		final ProbeCounter counter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = counter.getStandardCount();
		final int totalCount = counter.getCount();
		assertTrue(totalCount > stdCount);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		// First tail probe belongs to the private empty constructor (filtered
		// out under STANDARD)
		final boolean[] initTailHit = new boolean[totalCount];
		initTailHit[stdCount] = true;
		final ProbeMappingResult.Resolved res = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className,
										initTailHit),
								EntryProbePolicy.SELECTIVE, fp)));
		assertTrue(res.entryEvidenceAvailable());
		assertEquals(stockHitMethods(classBytes, initTailHit),
				res.hitMethods());
		assertEquals(stockHitLines(classBytes, initTailHit), res.hitLines());
		assertTrue(res.hitMethods().isEmpty());
		assertTrue(res.hitLines().isEmpty());
		assertEquals(Set.of(new MethodId("<init>", "()V")),
				res.enteredMethods());
	}

	@Test
	void unavailable_results_are_explicit_distinct_from_zero_hits_and_do_not_poison_cache()
			throws IOException {
		final byte[] classBytes = classBytesOf(
				PopulatedStandardRangeFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeEvidence validZeroHits = ProbeEvidence.from(
				new ExecutionData(classId, className, new boolean[probeCount]),
				EntryProbePolicy.NONE, fp);

		final ProbeMappingCache cache = new ProbeMappingCache();
		final ProbeMappingResult zeroResult = cache.resolve(classBytes,
				FilterPolicy.STANDARD, validZeroHits);
		assertTrue(zeroResult.isAvailable());
		assertEquals(1L, cache.stats().builds());

		// 1. Missing fingerprint
		final ProbeMappingResult missingFp = cache.resolve(classBytes,
				FilterPolicy.STANDARD,
				ProbeEvidence.from(
						new ExecutionData(classId, className,
								new boolean[probeCount]),
						EntryProbePolicy.NONE, null));
		assertUnavailableDistinctFromZeroHits(missingFp,
				UnavailableReason.MISSING_LAYOUT_FINGERPRINT, zeroResult);

		// 2. Class ID mismatch
		final ProbeMappingResult wrongId = cache.resolve(classBytes,
				FilterPolicy.STANDARD,
				ProbeEvidence.from(
						new ExecutionData(classId ^ 1L, className,
								new boolean[probeCount]),
						EntryProbePolicy.NONE, fp));
		assertUnavailableDistinctFromZeroHits(wrongId,
				UnavailableReason.CLASS_ID_MISMATCH, zeroResult);

		// 3. Out-of-bounds probe IDs (negative and >= probeCount)
		final ProbeMappingResult negativeProbe = cache
				.resolve(classBytes, FilterPolicy.STANDARD,
						new ProbeEvidence(
								new ProbeHits(classId, className, probeCount,
										List.of(-1)),
								EntryProbePolicy.NONE, fp));
		assertUnavailableDistinctFromZeroHits(negativeProbe,
				UnavailableReason.INVALID_PROBE_ID, zeroResult);

		final ProbeMappingResult overflowProbe = cache.resolve(classBytes,
				FilterPolicy.STANDARD,
				new ProbeEvidence(
						new ProbeHits(classId, className, probeCount,
								List.of(probeCount)),
						EntryProbePolicy.NONE, fp));
		assertUnavailableDistinctFromZeroHits(overflowProbe,
				UnavailableReason.INVALID_PROBE_ID, zeroResult);

		// 4. Short / corrupt class bytes
		final byte[] shortBytes = new byte[] { 1, 2, 3 };
		final ProbeMappingResult shortResult = cache.resolve(shortBytes,
				FilterPolicy.STANDARD, validZeroHits);
		assertUnavailableDistinctFromZeroHits(shortResult,
				UnavailableReason.INVALID_CLASS_BYTES, zeroResult);

		final byte[] corruptBytes = new byte[32];
		final ProbeMappingResult corruptResult = cache
				.resolve(corruptBytes, FilterPolicy.STANDARD,
						new ProbeEvidence(
								new ProbeHits(CRC64.classId(corruptBytes),
										className, 0, List.of()),
								EntryProbePolicy.NONE, fp));
		assertUnavailableDistinctFromZeroHits(corruptResult,
				UnavailableReason.INVALID_CLASS_BYTES, zeroResult);

		// 5. Already-instrumented class bytes (synthetic $jacocoData field so
		// this unit test stays compatible with PIT's DisableJacocoTransformer;
		// real Instrumenter output is also covered in
		// ProbeMappingInstrumenterIntegrationTest)
		final ClassWriter instrCw = new ClassWriter(0);
		instrCw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, className, null,
				"java/lang/Object", null);
		instrCw.visitField(
				Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC
						| Opcodes.ACC_SYNTHETIC,
				InstrSupport.DATAFIELD_NAME, "[Z", null, null).visitEnd();
		instrCw.visitEnd();
		final byte[] instrumentedBytes = instrCw.toByteArray();
		final IllegalArgumentException fpInstrumentedError = assertThrows(
				IllegalArgumentException.class, () -> ProbeLayoutFingerprint
						.compute(instrumentedBytes, EntryProbePolicy.NONE));
		assertTrue(fpInstrumentedError.getMessage()
				.contains("Cannot process instrumented class"));
		final ProbeMappingResult instrumentedResult = cache.resolve(
				instrumentedBytes, FilterPolicy.STANDARD,
				new ProbeEvidence(
						new ProbeHits(CRC64.classId(instrumentedBytes),
								className, probeCount, List.of()),
						EntryProbePolicy.NONE, fp));
		assertUnavailableDistinctFromZeroHits(instrumentedResult,
				UnavailableReason.INSTRUMENTED_CLASS_BYTES, zeroResult);

		// 6. Existing valid cache entry was not poisoned or evicted
		final ProbeMappingResult reused = cache.resolve(classBytes,
				FilterPolicy.STANDARD, validZeroHits);
		assertEquals(zeroResult, reused);
		assertEquals(1L, cache.stats().builds());
		assertEquals(1L, cache.stats().hits());
	}

	@Test
	void module_info_and_package_info_match_stock_analyzer()
			throws IOException {
		// Synthetic package-info interface
		final ClassWriter pkgCw = new ClassWriter(0);
		pkgCw.visit(Opcodes.V21,
				Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE
						| Opcodes.ACC_SYNTHETIC,
				"org/jacoco/tia/test/package-info", null, "java/lang/Object",
				null);
		pkgCw.visitEnd();
		final byte[] pkgBytes = pkgCw.toByteArray();

		// Synthetic module-info class
		final ClassWriter modCw = new ClassWriter(0);
		modCw.visit(Opcodes.V21, Opcodes.ACC_MODULE, "module-info", null, null,
				null);
		modCw.visitModule("org.jacoco.tia.sample", 0, null).visitEnd();
		modCw.visitEnd();
		final byte[] modBytes = modCw.toByteArray();

		final ProbeMappingCache cache = new ProbeMappingCache();
		for (final byte[] bytes : List.of(pkgBytes, modBytes)) {
			final long classId = CRC64.classId(bytes);
			final String name = InstrSupport.classReaderFor(bytes)
					.getClassName();
			final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
					.compute(bytes, EntryProbePolicy.NONE);
			final boolean[] emptyProbes = new boolean[0];
			final ProbeMappingResult.Resolved res = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					cache.resolve(bytes, FilterPolicy.STANDARD,
							ProbeEvidence.from(
									new ExecutionData(classId, name,
											emptyProbes),
									EntryProbePolicy.NONE, fp)));
			assertEquals(stockHitMethods(bytes, emptyProbes), res.hitMethods());
			assertEquals(stockHitLines(bytes, emptyProbes), res.hitLines());
			assertTrue(res.hitMethods().isEmpty());
			assertTrue(res.hitLines().isEmpty());
			assertFalse(res.entryEvidenceAvailable());
		}
	}

	@Test
	void many_threads_populate_and_read_same_entry_without_partial_mappings()
			throws Exception {
		final byte[] classBytes = classBytesOf(FilteredMethodsFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);

		final int threadCount = 16;
		final List<ProbeEvidence> evidences = new ArrayList<>(threadCount);
		final List<StockCoverage> expectedResults = new ArrayList<>(
				threadCount);
		for (int i = 0; i < threadCount; i++) {
			final boolean[] probes = new boolean[probeCount];
			probes[i % probeCount] = true;
			probes[(i * 3 + 1) % probeCount] = true;
			evidences.add(ProbeEvidence.from(
					new ExecutionData(classId, className, probes),
					EntryProbePolicy.NONE, fp));
			expectedResults.add(stockCoverage(classBytes, probes));
		}

		final ExecutorService pool = Executors.newFixedThreadPool(threadCount);
		try {
			for (int round = 0; round < 20; round++) {
				final ProbeMappingCache cache = new ProbeMappingCache();
				final CyclicBarrier startBarrier = new CyclicBarrier(
						threadCount);
				final List<Future<Void>> futures = new ArrayList<>(threadCount);
				for (int t = 0; t < threadCount; t++) {
					final int workerIndex = t;
					futures.add(pool.submit((Callable<Void>) () -> {
						startBarrier.await(10, TimeUnit.SECONDS);
						for (int rep = 0; rep < 4; rep++) {
							final ProbeMappingResult res = cache.resolve(
									classBytes, FilterPolicy.STANDARD,
									evidences.get(workerIndex));
							final ProbeMappingResult.Resolved resolved = assertInstanceOf(
									ProbeMappingResult.Resolved.class, res);
							assertEquals(
									expectedResults.get(workerIndex).methods(),
									resolved.hitMethods());
							assertEquals(
									expectedResults.get(workerIndex).lines(),
									resolved.hitLines());
							assertEquals(fp,
									resolved.identity().layoutFingerprint());
						}
						return null;
					}));
				}
				for (final Future<Void> future : futures) {
					future.get(15, TimeUnit.SECONDS);
				}
				assertEquals(1L, cache.stats().builds());
				assertEquals(threadCount * 4L - 1L, cache.stats().hits());
				assertEquals(0L, cache.stats().stockFallbacks());
			}
		} finally {
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
	}

	@Test
	void concurrent_valid_and_invalid_lookups_never_corrupt_cached_entry()
			throws Exception {
		final byte[] bytesV8 = generateTwoMethodClass(Opcodes.V1_8,
				"org/jacoco/tia/test/ConcurrentAliasSample", true, null);
		final byte[] bytesV9 = bytesV8.clone();
		InstrSupport.setMajorVersion(Opcodes.V9, bytesV9);

		final long classId = CRC64.classId(bytesV8);
		final String className = "org/jacoco/tia/test/ConcurrentAliasSample";
		final ProbeLayoutFingerprint fpV8 = ProbeLayoutFingerprint
				.compute(bytesV8, EntryProbePolicy.NONE);
		final boolean[] hitAlpha = new boolean[] { false, true, false };
		final ProbeEvidence validV8 = ProbeEvidence.from(
				new ExecutionData(classId, className, hitAlpha),
				EntryProbePolicy.NONE, fpV8);
		final Set<MethodId> expectedAlpha = stockHitMethods(bytesV8, hitAlpha);

		final ProbeMappingCache cache = new ProbeMappingCache();
		final int threadCount = 12;
		final CyclicBarrier barrier = new CyclicBarrier(threadCount);
		final ExecutorService pool = Executors.newFixedThreadPool(threadCount);
		try {
			final List<Future<Void>> futures = new ArrayList<>(threadCount);
			for (int t = 0; t < threadCount; t++) {
				final boolean validWorker = (t % 2 == 0);
				futures.add(pool.submit((Callable<Void>) () -> {
					barrier.await(10, TimeUnit.SECONDS);
					for (int i = 0; i < 20; i++) {
						if (validWorker) {
							final ProbeMappingResult.Resolved res = assertInstanceOf(
									ProbeMappingResult.Resolved.class,
									cache.resolve(bytesV8,
											FilterPolicy.STANDARD, validV8));
							assertEquals(expectedAlpha, res.hitMethods());
						} else {
							final ProbeMappingResult.Unavailable unavail = assertInstanceOf(
									ProbeMappingResult.Unavailable.class,
									cache.resolve(bytesV9,
											FilterPolicy.STANDARD, validV8));
							assertEquals(
									UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
									unavail.reason());
						}
					}
					return null;
				}));
			}
			for (final Future<Void> future : futures) {
				future.get(15, TimeUnit.SECONDS);
			}
			assertEquals(1L, cache.stats().builds());
		} finally {
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
	}

	private static void assertUnavailableDistinctFromZeroHits(
			final ProbeMappingResult result,
			final UnavailableReason expectedReason,
			final ProbeMappingResult zeroHitsResult) {
		assertFalse(result.isAvailable());
		assertNotEquals(zeroHitsResult, result);
		final ProbeMappingResult.Unavailable unavailable = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, result);
		assertEquals(expectedReason, unavailable.reason());
	}

	static byte[] generateTwoMethodClass(final int classVersion,
			final String internalName, final boolean alphaFirst,
			final byte[] padBytes) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(classVersion, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);

		final MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
				"()V", null, null);
		init.visitCode();
		final Label l0 = new Label();
		init.visitLabel(l0);
		init.visitLineNumber(10, l0);
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object",
				"<init>", "()V", false);
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(1, 1);
		init.visitEnd();

		if (alphaFirst) {
			emitIntConstMethod(cw, "alpha", 1, 20);
			emitIntConstMethod(cw, "beta", 2, 30);
		} else {
			emitIntConstMethod(cw, "beta", 2, 30);
			emitIntConstMethod(cw, "alpha", 1, 20);
		}

		if (padBytes != null) {
			cw.visitAttribute(new RawPaddingAttribute(padBytes));
		}

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static void emitIntConstMethod(final ClassWriter cw,
			final String name, final int value, final int line) {
		final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, name, "()I",
				null, null);
		mv.visitCode();
		final Label label = new Label();
		mv.visitLabel(label);
		mv.visitLineNumber(line, label);
		mv.visitIntInsn(Opcodes.BIPUSH, value);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(1, 1);
		mv.visitEnd();
	}

	/**
	 * Patches the trailing 8 bytes of a class file generated with
	 * {@link RawPaddingAttribute} so its {@link CRC64#classId(byte[])} equals
	 * {@code targetClassId}.
	 */
	static byte[] forgeMatchingClassId(final byte[] classBytes,
			final long targetClassId) {
		final byte[] patched = classBytes.clone();
		final int prefixLen = patched.length - 8;
		final byte[] prefix = new byte[prefixLen];
		System.arraycopy(patched, 0, prefix, 0, prefixLen);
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
		final long patchValue = state ^ prefixCrc;
		for (int i = 0; i < 8; i++) {
			patched[prefixLen + i] = (byte) ((patchValue >>> (i * 8)) & 0xffL);
		}
		return patched;
	}

	private static final class RawPaddingAttribute extends Attribute {
		private final byte[] payload;

		RawPaddingAttribute(final byte[] payload) {
			super("TiaTestCrc64Pad");
			this.payload = payload.clone();
		}

		@Override
		protected ByteVector write(final ClassWriter classWriter,
				final byte[] code, final int codeLength, final int maxStack,
				final int maxLocals) {
			final ByteVector out = new ByteVector(payload.length);
			out.putByteArray(payload, 0, payload.length);
			return out;
		}
	}

	static byte[] classBytesOf(final Class<?> type) throws IOException {
		final String resource = type.getName().replace('.', '/') + ".class";
		try (InputStream in = type.getClassLoader()
				.getResourceAsStream(resource)) {
			if (in == null) {
				throw new IOException("Resource not found: " + resource);
			}
			return in.readAllBytes();
		}
	}

	@Test
	void standard_line_hits_match_stock_for_merged_finally_branches_exhaustively()
			throws IOException {
		final byte[] classBytes = classBytesOf(TryFinallyLineFixture.class);
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertTrue(probeCount > 0 && probeCount <= 10,
				"Unexpected probe count: " + probeCount);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final int combinations = 1 << probeCount;
		for (int mask = 0; mask < combinations; mask++) {
			final boolean[] probes = probesFromMask(probeCount, mask);
			final ProbeMappingResult.Resolved resolved = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					cache.resolve(classBytes, FilterPolicy.STANDARD,
							ProbeEvidence.from(
									new ExecutionData(classId, className,
											probes),
									EntryProbePolicy.NONE, fp)));
			final StockCoverage expected = stockCoverage(classBytes, probes);
			assertEquals(expected.methods(), resolved.hitMethods(),
					"Methods mismatch for mask " + mask);
			assertEquals(expected.lines(), resolved.hitLines(),
					"Lines mismatch for mask " + mask);
		}
		assertEquals(1L, cache.stats().builds());
		assertEquals(combinations - 1L, cache.stats().hits());
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	static final class TryFinallyLineFixture {
		private TryFinallyLineFixture() {
			// Filtered out by PrivateEmptyNoArgConstructorFilter
		}

		static int run(final boolean flag) {
			int x = 0;
			try {
				if (flag) {
					return 1;
				}
				x = 2;
			} finally {
				x += 10;
			}
			return x;
		}
	}

	@Test
	void standard_line_hits_match_stock_for_non_chaining_replaced_branches()
			throws IOException {
		final List<byte[]> fixtures = List.of(
				generateEcjStringSwitchClass(
						"org/jacoco/tia/test/EcjStringSwitchFixture"),
				generateKotlinSafeCallChainClass(
						"org/jacoco/tia/test/KotlinSafeCallFixture"),
				classBytesOf(ExhaustiveEnumSwitchFixture.class));

		for (final byte[] classBytes : fixtures) {
			final long classId = CRC64.classId(classBytes);
			final ClassReader reader = InstrSupport.classReaderFor(classBytes);
			final String className = reader.getClassName();
			final int probeCount = ProbeCounter
					.count(reader,
							org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
					.getCount();
			assertTrue(probeCount > 0 && probeCount <= 10,
					className + " probeCount=" + probeCount);

			final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
					.compute(classBytes, EntryProbePolicy.NONE);
			final ProbeMappingCache cache = new ProbeMappingCache();

			final int combinations = 1 << probeCount;
			for (int mask = 0; mask < combinations; mask++) {
				final boolean[] probes = probesFromMask(probeCount, mask);
				final ProbeMappingResult.Resolved resolved = assertInstanceOf(
						ProbeMappingResult.Resolved.class,
						cache.resolve(classBytes, FilterPolicy.STANDARD,
								ProbeEvidence.from(
										new ExecutionData(classId, className,
												probes),
										EntryProbePolicy.NONE, fp)));
				final StockCoverage expected = stockCoverage(classBytes,
						probes);
				assertEquals(expected.methods(), resolved.hitMethods(),
						className + " methods mask " + mask);
				assertEquals(expected.lines(), resolved.hitLines(),
						className + " lines mask " + mask);
			}
			assertEquals(1L, cache.stats().builds(), className);
			assertEquals(combinations - 1L, cache.stats().hits(), className);
			assertEquals(0L, cache.stats().stockFallbacks(), className);
		}
	}

	@Test
	void standard_line_hits_handle_missing_line_numbers_zero_line_and_shared_lines()
			throws IOException {
		// 1. Class compiled without debug line numbers (-g:none)
		final byte[] noLinesBytes = generateClassWithoutLines(
				"org/jacoco/tia/test/NoLinesFixture");
		assertExhaustiveStaticEquivalence(noLinesBytes);

		// 2. Class with line number 0 (valid line != UNKNOWN_LINE)
		final byte[] zeroLineBytes = generateClassWithZeroLine(
				"org/jacoco/tia/test/ZeroLineFixture");
		final ProbeMappingCache zeroLineCache = new ProbeMappingCache();
		final long zeroLineId = CRC64.classId(zeroLineBytes);
		final ProbeLayoutFingerprint zeroLineFp = ProbeLayoutFingerprint
				.compute(zeroLineBytes, EntryProbePolicy.NONE);
		final boolean[] zeroLineHit = new boolean[] { true };
		final ProbeMappingResult.Resolved zeroLineRes = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				zeroLineCache.resolve(zeroLineBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(zeroLineId,
										"org/jacoco/tia/test/ZeroLineFixture",
										zeroLineHit),
								EntryProbePolicy.NONE, zeroLineFp)));
		assertEquals(Set.of(0), zeroLineRes.hitLines());
		assertEquals(stockHitLines(zeroLineBytes, zeroLineHit),
				zeroLineRes.hitLines());
		assertEquals(0L, zeroLineCache.stats().stockFallbacks());

		// 3. Shared line across a filtered method and a kept method
		final byte[] sharedLineBytes = generateSharedLineFilteredAndKeptClass(
				"org/jacoco/tia/test/SharedLineFixture");
		assertExhaustiveStaticEquivalence(sharedLineBytes);
	}

	@Test
	void fresh_filters_instance_per_class_prevents_mutable_filter_state_leak()
			throws IOException {
		// KotlinInlineFilter caches firstGeneratedLineNumber per filter
		// instance. Class A has firstGeneratedLineNumber = 50; Class B has
		// firstGeneratedLineNumber = 100 and real code on line 60.
		final byte[] kotlinA = generateKotlinCrossClassInlineCaller(
				"org/jacoco/tia/test/KotlinInlineCallerA", "CallerA.kt", 50,
				20);
		final byte[] kotlinB = generateKotlinCrossClassInlineCaller(
				"org/jacoco/tia/test/KotlinInlineCallerB", "CallerB.kt", 100,
				60);

		final ProbeMappingCache cache = new ProbeMappingCache();

		// Resolve A first: line 50 is filtered out, line 20 is kept
		final ProbeMappingResult.Resolved resA = resolveAllTrue(cache, kotlinA);
		assertEquals(stockHitLines(kotlinA, allTrueProbes(kotlinA)),
				resA.hitLines());
		assertEquals(Set.of(20), resA.hitLines());

		// Resolve B on the same cache: line 60 MUST NOT be filtered out by A's
		// threshold of 50
		final ProbeMappingResult.Resolved resB = resolveAllTrue(cache, kotlinB);
		assertEquals(stockHitLines(kotlinB, allTrueProbes(kotlinB)),
				resB.hitLines());
		assertEquals(Set.of(60), resB.hitLines());
		assertEquals(0L, cache.stats().stockFallbacks());
		assertEquals(2L, cache.stats().builds());

		// KotlinSerializableFilter caches <init> lineNumber on $Companion
		// classes. Companion A has <init> at line 10 and serializer() at line
		// 10 (filtered); Companion B has <init> at line 20 and serializer() at
		// line 10 (NOT filtered because 10 != 20).
		final byte[] companionA = generateKotlinSerializableCompanion(
				"org/jacoco/tia/test/SampleA$Companion", 10, 10);
		final byte[] companionB = generateKotlinSerializableCompanion(
				"org/jacoco/tia/test/SampleB$Companion", 20, 10);

		final ProbeMappingResult.Resolved compResA = resolveAllTrue(cache,
				companionA);
		assertEquals(stockHitMethods(companionA, allTrueProbes(companionA)),
				compResA.hitMethods());
		assertEquals(stockHitLines(companionA, allTrueProbes(companionA)),
				compResA.hitLines());
		assertFalse(compResA.hitMethods().contains(new MethodId("serializer",
				"()Lkotlinx/serialization/KSerializer;")));

		final ProbeMappingResult.Resolved compResB = resolveAllTrue(cache,
				companionB);
		assertEquals(stockHitMethods(companionB, allTrueProbes(companionB)),
				compResB.hitMethods());
		assertEquals(stockHitLines(companionB, allTrueProbes(companionB)),
				compResB.hitLines());
		assertTrue(compResB.hitMethods().contains(new MethodId("serializer",
				"()Lkotlinx/serialization/KSerializer;")));
		assertTrue(compResB.hitLines().contains(10));
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void chaining_kotlin_when_string_filter_is_detected_and_uses_safe_stock_fallback()
			throws IOException {
		// Triggers StringSwitchFilter (replaces ASTORE reading sw.0) +
		// KotlinWhenStringFilter (replaces sw): violates isNonChainingFilter
		final byte[] classBytes = generateChainingKotlinWhenStringClass(
				"org/jacoco/tia/test/ChainingKotlinWhenStringFixture");
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertTrue(probeCount > 0 && probeCount <= 8);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final int combinations = 1 << probeCount;
		for (int mask = 0; mask < combinations; mask++) {
			final boolean[] probes = probesFromMask(probeCount, mask);
			final ProbeMappingResult.Resolved resolved = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					cache.resolve(classBytes, FilterPolicy.STANDARD,
							ProbeEvidence.from(
									new ExecutionData(classId, className,
											probes),
									EntryProbePolicy.NONE, fp)));
			final StockCoverage expected = stockCoverage(classBytes, probes);
			assertEquals(expected.methods(), resolved.hitMethods(),
					"Chaining methods mask " + mask);
			assertEquals(expected.lines(), resolved.hitLines(),
					"Chaining lines mask " + mask);
			assertEquals(expected.fragments(), resolved.hitFragments(),
					"Chaining fragments mask " + mask);
		}
		assertEquals(1L, cache.stats().builds());
		assertEquals(combinations - 1L, cache.stats().hits());
		// Every lookup must use safe stock fallback, never the static mapping
		assertEquals(combinations, cache.stats().stockFallbacks());

		// Also verify tail method-entry probes stay separate under stock
		// fallback
		final ProbeCounter selectiveCounter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = selectiveCounter.getStandardCount();
		final int totalSelective = selectiveCounter.getCount();
		assertTrue(totalSelective > stdCount);

		final ProbeLayoutFingerprint fpSelective = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);
		final boolean[] tailOnly = new boolean[totalSelective];
		tailOnly[stdCount] = true;
		final ProbeMappingResult.Resolved tailRes = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className, tailOnly),
								EntryProbePolicy.SELECTIVE, fpSelective)));
		assertTrue(tailRes.entryEvidenceAvailable());
		assertEquals(Set.of(new MethodId("eval", "(Ljava/lang/String;)I")),
				tailRes.enteredMethods());
		assertTrue(tailRes.hitMethods().isEmpty());
		assertTrue(tailRes.hitLines().isEmpty());
		assertEquals(combinations + 1L, cache.stats().stockFallbacks());
	}

	@Test
	void chaining_string_switch_with_exhaustive_or_kotlin_when_filter_uses_stock_fallback()
			throws IOException {
		final List<byte[]> chainingFixtures = List.of(
				generateChainingStringSwitchExhaustiveClass(
						"org/jacoco/tia/test/ChainingStringSwitchExhaustiveFixture"),
				generateChainingStringSwitchKotlinWhenClass(
						"org/jacoco/tia/test/ChainingStringSwitchKotlinWhenFixture"));

		for (final byte[] classBytes : chainingFixtures) {
			final long classId = CRC64.classId(classBytes);
			final ClassReader reader = InstrSupport.classReaderFor(classBytes);
			final String className = reader.getClassName();
			final int probeCount = ProbeCounter
					.count(reader,
							org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
					.getCount();
			final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
					.compute(classBytes, EntryProbePolicy.NONE);
			final ProbeMappingCache cache = new ProbeMappingCache();

			// Zero hits and all hits are order-independent in stock analysis
			final boolean[] noHits = new boolean[probeCount];
			final boolean[] allHits = new boolean[probeCount];
			Arrays.fill(allHits, true);

			final ProbeMappingResult.Resolved zeroRes = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					cache.resolve(classBytes, FilterPolicy.STANDARD,
							ProbeEvidence.from(
									new ExecutionData(classId, className,
											noHits),
									EntryProbePolicy.NONE, fp)));
			assertEquals(stockHitMethods(classBytes, noHits),
					zeroRes.hitMethods(), className);
			assertEquals(stockHitLines(classBytes, noHits), zeroRes.hitLines(),
					className);

			final ProbeMappingResult.Resolved allRes = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					cache.resolve(classBytes, FilterPolicy.STANDARD,
							ProbeEvidence.from(
									new ExecutionData(classId, className,
											allHits),
									EntryProbePolicy.NONE, fp)));
			assertEquals(stockHitMethods(classBytes, allHits),
					allRes.hitMethods(), className);
			assertEquals(stockHitLines(classBytes, allHits), allRes.hitLines(),
					className);

			assertEquals(1L, cache.stats().builds(), className);
			assertEquals(1L, cache.stats().hits(), className);
			assertEquals(2L, cache.stats().stockFallbacks(), className);
		}
	}

	@Test
	void same_class_kotlin_smap_inline_uses_safe_stock_fallback_for_self_fragment_lines()
			throws IOException {
		final byte[] classBytes = generateKotlinSameClassInlineFixture(
				"org/jacoco/tia/test/KotlinSameClassInlineFixture");
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final int combinations = 1 << probeCount;
		for (int mask = 0; mask < combinations; mask++) {
			final boolean[] probes = probesFromMask(probeCount, mask);
			final ProbeMappingResult.Resolved resolved = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					cache.resolve(classBytes, FilterPolicy.STANDARD,
							ProbeEvidence.from(
									new ExecutionData(classId, className,
											probes),
									EntryProbePolicy.NONE, fp)));
			final StockCoverage expected = stockCoverage(classBytes, probes);
			assertEquals(expected.methods(), resolved.hitMethods(),
					"Same-class SMAP methods mask " + mask);
			assertEquals(expected.lines(), resolved.hitLines(),
					"Same-class SMAP lines mask " + mask);
			assertEquals(expected.fragments(), resolved.hitFragments(),
					"Same-class SMAP fragments mask " + mask);
		}
		assertEquals(1L, cache.stats().builds());
		assertEquals(combinations, cache.stats().stockFallbacks());
	}

	@Test
	void unsupported_operation_returns_explicit_unavailable_when_stock_fallback_is_unsafe()
			throws IOException {
		final byte[] chainingBytes = generateChainingKotlinWhenStringClass(
				"org/jacoco/tia/test/UnsafeFallbackChainingFixture");
		final long classId = CRC64.classId(chainingBytes);
		final String className = "org/jacoco/tia/test/UnsafeFallbackChainingFixture";
		final int probeCount = ProbeCounter
				.count(InstrSupport.classReaderFor(chainingBytes),
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(chainingBytes, EntryProbePolicy.NONE);
		final boolean[] noHits = new boolean[probeCount];
		final ProbeEvidence zeroEvidence = ProbeEvidence.from(
				new ExecutionData(classId, className, noHits),
				EntryProbePolicy.NONE, fp);

		// Reference valid zero-hit result
		final ProbeMappingCache healthyCache = new ProbeMappingCache();
		final ProbeMappingResult validZeroResult = healthyCache
				.resolve(chainingBytes, FilterPolicy.STANDARD, zeroEvidence);
		assertTrue(validZeroResult.isAvailable());

		// 1. Stock fallback throws IOException -> explicit Unavailable
		final AtomicInteger ioAttempts = new AtomicInteger();
		final ProbeMappingCache ioFailingCache = new ProbeMappingCache(
				CacheRuntimeInfo.current(),
				(key, stdCount, skipped, bytes, hitIds) -> {
					ioAttempts.incrementAndGet();
					throw new IOException("simulated stock analyzer failure");
				});
		final ProbeMappingResult ioFail = ioFailingCache.resolve(chainingBytes,
				FilterPolicy.STANDARD, zeroEvidence);
		assertUnavailableDistinctFromZeroHits(ioFail,
				UnavailableReason.STOCK_FALLBACK_UNAVAILABLE, validZeroResult);
		assertEquals(1, ioAttempts.get());
		assertEquals(0L, ioFailingCache.stats().stockFallbacks());

		// 2. Stock fallback throws RuntimeException -> explicit Unavailable
		final ProbeMappingCache runtimeFailingCache = new ProbeMappingCache(
				CacheRuntimeInfo.current(),
				(key, stdCount, skipped, bytes, hitIds) -> {
					throw new IllegalStateException("simulated filter failure");
				});
		final ProbeMappingResult runtimeFail = runtimeFailingCache
				.resolve(chainingBytes, FilterPolicy.STANDARD, zeroEvidence);
		assertUnavailableDistinctFromZeroHits(runtimeFail,
				UnavailableReason.STOCK_FALLBACK_UNAVAILABLE, validZeroResult);

		// 3. Stock fallback reports incomplete/mismatched coverage (null) ->
		// explicit Unavailable
		final ProbeMappingCache mismatchFallbackCache = new ProbeMappingCache(
				CacheRuntimeInfo.current(),
				(key, stdCount, skipped, bytes, hitIds) -> null);
		final ProbeMappingResult mismatchFail = mismatchFallbackCache
				.resolve(chainingBytes, FilterPolicy.STANDARD, zeroEvidence);
		assertUnavailableDistinctFromZeroHits(mismatchFail,
				UnavailableReason.STOCK_FALLBACK_UNAVAILABLE, validZeroResult);

		// 4. Chaining class under TIA_SAFE -> explicit Unavailable because
		// stock fallback uses STANDARD filters and cannot run safely for
		// TIA_SAFE
		final ProbeMappingCache policyCache = new ProbeMappingCache();
		final ProbeMappingResult tiaSafeRes = policyCache.resolve(chainingBytes,
				FilterPolicy.TIA_SAFE, zeroEvidence);
		assertUnavailableDistinctFromZeroHits(tiaSafeRes,
				UnavailableReason.STOCK_FALLBACK_UNAVAILABLE, validZeroResult);
		assertEquals(0L, policyCache.stats().stockFallbacks());

		// 5. Class with malformed Kotlin SMAP fails safely as Unavailable
		final byte[] badSmapBytes = generateMalformedSmapKotlinClass(
				"org/jacoco/tia/test/MalformedSmapFixture");
		final ProbeLayoutFingerprint badSmapFp = ProbeLayoutFingerprint
				.compute(badSmapBytes, EntryProbePolicy.NONE);
		final ProbeMappingResult badSmapRes = healthyCache.resolve(badSmapBytes,
				FilterPolicy.STANDARD,
				ProbeEvidence.from(
						new ExecutionData(CRC64.classId(badSmapBytes),
								"org/jacoco/tia/test/MalformedSmapFixture",
								new boolean[1]),
						EntryProbePolicy.NONE, badSmapFp));
		assertUnavailableDistinctFromZeroHits(badSmapRes,
				UnavailableReason.INVALID_CLASS_BYTES, validZeroResult);

		// 6. Legacy JSR/RET subroutine bytecode is sanitized identically to
		// stock Analyzer via JSRInlinerAdapter
		final byte[] jsrBytes = generateJsrSubroutineClass(
				"org/jacoco/tia/test/JsrSubroutineFixture");
		assertExhaustiveStaticEquivalence(jsrBytes);

		// 7. Resolved rejects UNKNOWN_LINE (-1) in hitLines
		final ProbeMappingKey key = assertInstanceOf(
				ProbeMappingResult.Resolved.class, validZeroResult).identity();
		assertThrows(IllegalArgumentException.class,
				() -> new ProbeMappingResult.Resolved(key, Set.of(),
						Set.of(ISourceNode.UNKNOWN_LINE), Map.of(), Set.of(),
						false));
	}

	@Test
	void concurrent_lookups_on_chaining_class_use_stock_fallback_consistently()
			throws Exception {
		final byte[] classBytes = generateChainingKotlinWhenStringClass(
				"org/jacoco/tia/test/ConcurrentChainingFixture");
		final long classId = CRC64.classId(classBytes);
		final String className = "org/jacoco/tia/test/ConcurrentChainingFixture";
		final int probeCount = ProbeCounter
				.count(InstrSupport.classReaderFor(classBytes),
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);

		final int threadCount = 12;
		final List<ProbeEvidence> evidences = new ArrayList<>(threadCount);
		final List<StockCoverage> expected = new ArrayList<>(threadCount);
		for (int i = 0; i < threadCount; i++) {
			final boolean[] probes = probesFromMask(probeCount,
					i % (1 << probeCount));
			evidences.add(ProbeEvidence.from(
					new ExecutionData(classId, className, probes),
					EntryProbePolicy.NONE, fp));
			expected.add(stockCoverage(classBytes, probes));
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
					for (int rep = 0; rep < 5; rep++) {
						final ProbeMappingResult.Resolved res = assertInstanceOf(
								ProbeMappingResult.Resolved.class,
								cache.resolve(classBytes, FilterPolicy.STANDARD,
										evidences.get(worker)));
						assertEquals(expected.get(worker).methods(),
								res.hitMethods());
						assertEquals(expected.get(worker).lines(),
								res.hitLines());
					}
					return null;
				}));
			}
			for (final Future<Void> f : futures) {
				f.get(15, TimeUnit.SECONDS);
			}
			assertEquals(1L, cache.stats().builds());
			assertEquals(threadCount * 5L, cache.stats().stockFallbacks());
		} finally {
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
	}

	private static void assertExhaustiveStaticEquivalence(
			final byte[] classBytes) throws IOException {
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final int probeCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final int combinations = 1 << probeCount;
		for (int mask = 0; mask < combinations; mask++) {
			final boolean[] probes = probesFromMask(probeCount, mask);
			final ProbeMappingResult.Resolved resolved = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					cache.resolve(classBytes, FilterPolicy.STANDARD,
							ProbeEvidence.from(
									new ExecutionData(classId, className,
											probes),
									EntryProbePolicy.NONE, fp)));
			final StockCoverage expected = stockCoverage(classBytes, probes);
			assertEquals(expected.methods(), resolved.hitMethods(),
					className + " methods mask " + mask);
			assertEquals(expected.lines(), resolved.hitLines(),
					className + " lines mask " + mask);
			assertEquals(expected.fragments(), resolved.hitFragments(),
					className + " fragments mask " + mask);
		}
		assertEquals(1L, cache.stats().builds(), className);
		assertEquals(0L, cache.stats().stockFallbacks(), className);
	}

	private static ProbeMappingResult.Resolved resolveAllTrue(
			final ProbeMappingCache cache, final byte[] classBytes) {
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final boolean[] probes = allTrueProbes(classBytes);
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		return assertInstanceOf(ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className, probes),
								EntryProbePolicy.NONE, fp)));
	}

	private static boolean[] allTrueProbes(final byte[] classBytes) {
		final int probeCount = ProbeCounter
				.count(InstrSupport.classReaderFor(classBytes),
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final boolean[] probes = new boolean[probeCount];
		Arrays.fill(probes, true);
		return probes;
	}

	private static boolean[] probesFromMask(final int probeCount,
			final int mask) {
		final boolean[] probes = new boolean[probeCount];
		for (int p = 0; p < probeCount; p++) {
			probes[p] = ((mask >>> p) & 1) != 0;
		}
		return probes;
	}

	static byte[] generateEcjStringSwitchClass(final String internalName) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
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
		mv.visitInsn(Opcodes.DUP);
		mv.visitVarInsn(Opcodes.ASTORE, 1);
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
		mv.visitJumpInsn(Opcodes.IFNE, lBodyA);
		mv.visitJumpInsn(Opcodes.GOTO, lDefault);

		mv.visitLabel(lBodyA);
		mv.visitLineNumber(20, lBodyA);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitLabel(lDefault);
		mv.visitLineNumber(30, lDefault);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	static byte[] generateKotlinSafeCallChainClass(final String internalName) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "chain",
				"(Ljava/lang/String;)Ljava/lang/String;", null, null);
		mv.visitCode();
		final Label l1 = new Label();
		final Label l2 = new Label();
		final Label lNull = new Label();
		final Label lEnd = new Label();

		mv.visitLabel(l1);
		mv.visitLineNumber(10, l1);
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitInsn(Opcodes.DUP);
		mv.visitJumpInsn(Opcodes.IFNULL, lNull);
		mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "trim",
				"()Ljava/lang/String;", false);

		mv.visitLabel(l2);
		mv.visitLineNumber(20, l2);
		mv.visitInsn(Opcodes.DUP);
		mv.visitJumpInsn(Opcodes.IFNULL, lNull);
		mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String",
				"toLowerCase", "()Ljava/lang/String;", false);
		mv.visitJumpInsn(Opcodes.GOTO, lEnd);

		mv.visitLabel(lNull);
		mv.visitLineNumber(30, lNull);
		mv.visitInsn(Opcodes.POP);
		mv.visitInsn(Opcodes.ACONST_NULL);

		mv.visitLabel(lEnd);
		mv.visitLineNumber(40, lEnd);
		mv.visitInsn(Opcodes.ARETURN);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	static byte[] generateChainingKotlinWhenStringClass(
			final String internalName) {
		// Triggers BOTH StringSwitchFilter (on ASTORE 1 reading LOOKUPSWITCH.0)
		// AND KotlinWhenStringFilter (on ALOAD 1 replacing LOOKUPSWITCH)
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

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
		mv.visitLineNumber(20, lBodyA);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitLabel(lDefault);
		mv.visitLineNumber(30, lDefault);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateChainingStringSwitchExhaustiveClass(
			final String internalName) {
		// Triggers BOTH StringSwitchFilter (replaces ASTORE reading sw.0) AND
		// ExhaustiveSwitchFilter (replaces sw via ignoreDefaultBranch on same
		// line)
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);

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
		mv.visitInsn(Opcodes.DUP);
		mv.visitVarInsn(Opcodes.ASTORE, 1);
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
		mv.visitJumpInsn(Opcodes.IFNE, lBodyA);
		mv.visitJumpInsn(Opcodes.GOTO, lDefault);

		mv.visitLabel(lBodyA);
		mv.visitLineNumber(20, lBodyA);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitLabel(lDefault);
		mv.visitLineNumber(10, lDefault);
		mv.visitTypeInsn(Opcodes.NEW, "java/lang/MatchException");
		mv.visitInsn(Opcodes.DUP);
		mv.visitInsn(Opcodes.ACONST_NULL);
		mv.visitInsn(Opcodes.ACONST_NULL);
		mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/MatchException",
				"<init>", "(Ljava/lang/String;Ljava/lang/Throwable;)V", false);
		mv.visitInsn(Opcodes.ATHROW);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateChainingStringSwitchKotlinWhenClass(
			final String internalName) {
		// Triggers StringSwitchFilter (replaces ASTORE reading sw.0) AND
		// KotlinWhenFilter (replaces sw via ignoreDefaultBranch)
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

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
		mv.visitInsn(Opcodes.DUP);
		mv.visitVarInsn(Opcodes.ASTORE, 1);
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
		mv.visitJumpInsn(Opcodes.IFNE, lBodyA);
		mv.visitJumpInsn(Opcodes.GOTO, lDefault);

		mv.visitLabel(lBodyA);
		mv.visitLineNumber(20, lBodyA);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitLabel(lDefault);
		mv.visitLineNumber(30, lDefault);
		mv.visitTypeInsn(Opcodes.NEW, "kotlin/NoWhenBranchMatchedException");
		mv.visitInsn(Opcodes.DUP);
		mv.visitMethodInsn(Opcodes.INVOKESPECIAL,
				"kotlin/NoWhenBranchMatchedException", "<init>", "()V", false);
		mv.visitInsn(Opcodes.ATHROW);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateClassWithoutLines(final String internalName) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "branch", "(Z)I", null,
				null);
		mv.visitCode();
		final Label lFalse = new Label();
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitJumpInsn(Opcodes.IFEQ, lFalse);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitLabel(lFalse);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateClassWithZeroLine(final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "zero", "()I", null,
				null);
		mv.visitCode();
		final Label l0 = new Label();
		mv.visitLabel(l0);
		mv.visitLineNumber(0, l0);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(1, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateSharedLineFilteredAndKeptClass(
			final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);

		// Private empty no-arg constructor at line 20 (filtered out by
		// PrivateEmptyNoArgConstructorFilter)
		final MethodVisitor init = cw.visitMethod(Opcodes.ACC_PRIVATE, "<init>",
				"()V", null, null);
		init.visitCode();
		final Label lInit = new Label();
		init.visitLabel(lInit);
		init.visitLineNumber(20, lInit);
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object",
				"<init>", "()V", false);
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(1, 1);
		init.visitEnd();

		// Kept static method sharing line 20
		final MethodVisitor kept = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "kept", "()I", null,
				null);
		kept.visitCode();
		final Label lKept = new Label();
		kept.visitLabel(lKept);
		kept.visitLineNumber(20, lKept);
		kept.visitInsn(Opcodes.ICONST_1);
		kept.visitInsn(Opcodes.IRETURN);
		kept.visitMaxs(1, 0);
		kept.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	static byte[] generateKotlinCrossClassInlineCaller(
			final String internalName, final String sourceFile,
			final int inlinedOutputLine, final int callerLine) {
		final String smap = "SMAP\n" + sourceFile + "\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 " + sourceFile + "\n" + internalName + "\n"
				+ "+ 2 Callee.kt\norg/jacoco/tia/test/KotlinInlineCallee\n"
				+ "*L\n" + "1#1,40:1\n" + "10#2,2:" + inlinedOutputLine + "\n"
				+ "*E\n";
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource(sourceFile, smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "call", "(Z)I", null,
				null);
		mv.visitCode();
		final Label lCaller = new Label();
		final Label lInlined = new Label();

		mv.visitLabel(lCaller);
		mv.visitLineNumber(callerLine, lCaller);
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitJumpInsn(Opcodes.IFEQ, lInlined);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitLabel(lInlined);
		mv.visitLineNumber(inlinedOutputLine, lInlined);
		mv.visitInsn(Opcodes.ICONST_2);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitMaxs(1, 1);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateKotlinSerializableCompanion(
			final String internalName, final int initLine,
			final int serializerLine) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		final MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
				"()V", null, null);
		init.visitCode();
		final Label lInit = new Label();
		init.visitLabel(lInit);
		init.visitLineNumber(initLine, lInit);
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object",
				"<init>", "()V", false);
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(1, 1);
		init.visitEnd();

		final MethodVisitor ser = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"serializer", "()Lkotlinx/serialization/KSerializer;", null,
				null);
		ser.visitCode();
		final Label lSer = new Label();
		ser.visitLabel(lSer);
		ser.visitLineNumber(serializerLine, lSer);
		ser.visitFieldInsn(Opcodes.GETSTATIC, internalName + "$Serializer",
				"INSTANCE", "L" + internalName + "$Serializer;");
		ser.visitTypeInsn(Opcodes.CHECKCAST,
				"kotlinx/serialization/KSerializer");
		ser.visitInsn(Opcodes.ARETURN);
		ser.visitMaxs(1, 1);
		ser.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateKotlinSameClassInlineFixture(
			final String internalName) {
		final String smap = "SMAP\nSameClass.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 SameClass.kt\n" + internalName + "\n" + "*L\n"
				+ "1#1,30:1\n" + "15#1:100\n" + "*E\n";
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("SameClass.kt", smap);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();

		// Original inline function at line 15
		final MethodVisitor inlined = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "helper", "()I", null,
				null);
		inlined.visitCode();
		final Label lHelper = new Label();
		inlined.visitLabel(lHelper);
		inlined.visitLineNumber(15, lHelper);
		inlined.visitInsn(Opcodes.ICONST_1);
		inlined.visitInsn(Opcodes.IRETURN);
		inlined.visitMaxs(1, 0);
		inlined.visitEnd();

		// Caller in same class with inlined body mapped from output line 100 ->
		// input line 15
		final MethodVisitor caller = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "caller", "(Z)I", null,
				null);
		caller.visitCode();
		final Label lCaller = new Label();
		final Label lInlinedCopy = new Label();
		caller.visitLabel(lCaller);
		caller.visitLineNumber(25, lCaller);
		caller.visitVarInsn(Opcodes.ILOAD, 0);
		caller.visitJumpInsn(Opcodes.IFEQ, lInlinedCopy);
		caller.visitInsn(Opcodes.ICONST_0);
		caller.visitInsn(Opcodes.IRETURN);

		caller.visitLabel(lInlinedCopy);
		caller.visitLineNumber(100, lInlinedCopy);
		caller.visitInsn(Opcodes.ICONST_2);
		caller.visitInsn(Opcodes.IRETURN);
		caller.visitMaxs(1, 1);
		caller.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateMalformedSmapKotlinClass(
			final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("Broken.kt", "NOT_A_VALID_SMAP");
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

	private static byte[] generateJsrSubroutineClass(
			final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V1_5, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "legacy", "()V", null,
				null);
		mv.visitCode();
		final Label sub = new Label();
		mv.visitJumpInsn(Opcodes.JSR, sub);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitLabel(sub);
		mv.visitVarInsn(Opcodes.ASTORE, 0);
		mv.visitVarInsn(Opcodes.RET, 0);
		mv.visitMaxs(1, 1);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	record StockCoverage(Set<MethodId> methods, Set<Integer> lines,
			Map<String, Set<Integer>> fragments) {
	}

	static StockCoverage stockCoverage(final byte[] classBytes,
			final boolean[] probes) throws IOException {
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(classId, reader.getClassName(),
				probes.clone()));
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(classBytes.clone(), reader.getClassName());
		final Set<MethodId> methods = new HashSet<>();
		final Set<Integer> lines = new HashSet<>();
		final Map<String, Set<Integer>> fragments = new HashMap<>();
		for (final IClassCoverage cc : builder.getClasses()) {
			for (final IMethodCoverage mc : cc.getMethods()) {
				if (mc.getMethodCounter().getCoveredCount() > 0) {
					methods.add(new MethodId(mc.getName(), mc.getDesc()));
				}
			}
			final int firstLine = cc.getFirstLine();
			final int lastLine = cc.getLastLine();
			if (firstLine != ISourceNode.UNKNOWN_LINE) {
				for (int line = firstLine; line <= lastLine; line++) {
					if (cc.getLine(line).getInstructionCounter()
							.getCoveredCount() > 0) {
						lines.add(Integer.valueOf(line));
					}
				}
			}
			for (final SourceNodeImpl fragment : ((ClassCoverageImpl) cc)
					.getFragments()) {
				final String declaringClass = fragment.getName();
				final int fragFirst = fragment.getFirstLine();
				final int fragLast = fragment.getLastLine();
				if (declaringClass != null
						&& fragFirst != ISourceNode.UNKNOWN_LINE) {
					for (int line = fragFirst; line <= fragLast; line++) {
						if (fragment.getLine(line).getInstructionCounter()
								.getCoveredCount() > 0) {
							fragments
									.computeIfAbsent(declaringClass,
											k -> new HashSet<>())
									.add(Integer.valueOf(line));
						}
					}
				}
			}
		}
		return new StockCoverage(methods, lines, fragments);
	}

	static Set<MethodId> stockHitMethods(final byte[] classBytes,
			final boolean[] probes) throws IOException {
		return stockCoverage(classBytes, probes).methods();
	}

	static Set<Integer> stockHitLines(final byte[] classBytes,
			final boolean[] probes) throws IOException {
		return stockCoverage(classBytes, probes).lines();
	}

}
