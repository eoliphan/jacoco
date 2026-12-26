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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.jacoco.core.JaCoCo;
import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.jacoco.core.runtime.LoggerRuntime;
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
		assertFalse(zeroResolved.entryEvidenceAvailable());
		assertTrue(zeroResolved.enteredMethods().isEmpty());
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());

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
		}
		assertEquals(1L, cache.stats().builds());
		assertEquals(probeCount, cache.stats().hits());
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
		assertTrue(firstResolved.hitMethods().isEmpty());
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());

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
			}
			assertEquals(1L, cache.stats().builds());
			assertEquals(probeCount - 1L, cache.stats().hits());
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
		final ProbeMappingResult.Unavailable tiaSafeUnavail = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, tiaSafeRes);
		assertEquals(UnavailableReason.UNSUPPORTED_FILTER_POLICY,
				tiaSafeUnavail.reason());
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
		assertEquals(2L, cache.stats().builds());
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
		assertTrue(zeroRes.enteredMethods().isEmpty());

		// Hit only each tail probe: standard hitMethods must remain empty
		// (matching stock Analyzer), while enteredMethods identifies the exact
		// entered method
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
			assertTrue(res.hitMethods().isEmpty());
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
		assertTrue(res.hitMethods().isEmpty());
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

		// 5. Already-instrumented class bytes
		final Instrumenter instrumenter = new Instrumenter(new LoggerRuntime());
		final byte[] instrumentedBytes = instrumenter.instrument(classBytes,
				className);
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
			assertTrue(res.hitMethods().isEmpty());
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
		final List<Set<MethodId>> expectedResults = new ArrayList<>(
				threadCount);
		for (int i = 0; i < threadCount; i++) {
			final boolean[] probes = new boolean[probeCount];
			probes[i % probeCount] = true;
			probes[(i * 3 + 1) % probeCount] = true;
			evidences.add(ProbeEvidence.from(
					new ExecutionData(classId, className, probes),
					EntryProbePolicy.NONE, fp));
			expectedResults.add(stockHitMethods(classBytes, probes));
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
							assertEquals(expectedResults.get(workerIndex),
									resolved.hitMethods());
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

	static Set<MethodId> stockHitMethods(final byte[] classBytes,
			final boolean[] probes) throws IOException {
		final long classId = CRC64.classId(classBytes);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(classId, reader.getClassName(),
				probes.clone()));
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(classBytes, reader.getClassName());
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
