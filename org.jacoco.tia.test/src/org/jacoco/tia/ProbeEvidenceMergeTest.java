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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;

/**
 * Dedicated merge-compatibility tests for TIA {@link ProbeEvidence#merge} and
 * stock {@link ExecutionData#merge} / {@link ExecutionDataStore#put}, tested
 * separately from stock coverage analysis (issue #49, ADR-0010, ADR-0014).
 */
class ProbeEvidenceMergeTest {

	static final class MergeTargetFixture {
		int alpha(final int x) {
			return x + 1;
		}

		int beta(final int x) {
			return x * 2;
		}
	}

	@Test
	void compatible_probe_evidence_merges_standard_and_tail_hits_with_set_union_semantics()
			throws IOException {
		final byte[] classBytes = ProbeMappingCacheTest
				.classBytesOf(MergeTargetFixture.class);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final long classId = CRC64.classId(classBytes);
		final ProbeCounter counter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = counter.getStandardCount();
		final int totalCount = counter.getCount();
		assertEquals(3, stdCount);
		assertEquals(3, counter.getEntryCount());

		final ProbeLayoutFingerprint fpSelective = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);

		// Attempt 1: standard hit in alpha (probe 1)
		final boolean[] attempt1Probes = new boolean[totalCount];
		attempt1Probes[1] = true;
		final ProbeEvidence attempt1 = ProbeEvidence.from(
				new ExecutionData(classId, className, attempt1Probes),
				EntryProbePolicy.SELECTIVE, fpSelective);

		// Attempt 2: entry-only hit in beta (tail probe stdCount + 2)
		final boolean[] attempt2Probes = new boolean[totalCount];
		attempt2Probes[stdCount + 2] = true;
		final ProbeEvidence attempt2 = ProbeEvidence.from(
				new ExecutionData(classId, className, attempt2Probes),
				EntryProbePolicy.SELECTIVE, fpSelective);

		assertTrue(attempt1.isLayoutCompatibleWith(attempt2));
		assertTrue(attempt2.isLayoutCompatibleWith(attempt1));

		final ProbeEvidence merged = attempt1.merge(attempt2);
		final ProbeEvidence mergedReverse = attempt2.merge(attempt1);
		assertEquals(merged, mergedReverse);
		assertEquals(attempt1, attempt1.merge(attempt1));
		assertEquals(List.of(1, stdCount + 2),
				merged.probeHits().hitProbeIds());
		// Inputs remain immutable
		assertEquals(List.of(1), attempt1.probeHits().hitProbeIds());
		assertEquals(List.of(stdCount + 2), attempt2.probeHits().hitProbeIds());

		// Resolve merged evidence through ProbeMappingCache
		final ProbeMappingCache cache = new ProbeMappingCache();
		final ProbeMappingResult.Resolved resolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD, merged));
		assertTrue(resolved.entryEvidenceAvailable());
		assertEquals(Set.of(new MethodId("alpha", "(I)I")),
				resolved.hitMethods());
		assertEquals(Set.of(new MethodId("beta", "(I)I")),
				resolved.enteredMethods());
	}

	@Test
	void compatible_merge_sorts_deduplicates_and_handles_zero_probe_layouts() {
		final ProbeLayoutFingerprint fp = new ProbeLayoutFingerprint(1,
				"abcdef");
		final ProbeEvidence a = new ProbeEvidence(
				new ProbeHits(7L, "pkg/Sample", 5, List.of(4, 1, 4)),
				EntryProbePolicy.NONE, fp);
		final ProbeEvidence b = new ProbeEvidence(
				new ProbeHits(7L, "pkg/Sample", 5, List.of(2, 1)),
				EntryProbePolicy.NONE, fp);
		final ProbeEvidence merged = a.merge(b);
		assertEquals(List.of(1, 2, 4), merged.probeHits().hitProbeIds());

		// Zero-probe layout
		final ProbeEvidence emptyA = new ProbeEvidence(
				new ProbeHits(8L, "pkg/Empty", 0, List.of()),
				EntryProbePolicy.NONE, fp);
		final ProbeEvidence emptyB = new ProbeEvidence(
				new ProbeHits(8L, "pkg/Empty", 0, List.of()),
				EntryProbePolicy.NONE, fp);
		assertEquals(emptyA, emptyA.merge(emptyB));
	}

	@Test
	void probe_evidence_merge_rejects_different_probe_counts_between_none_and_selective()
			throws IOException {
		final byte[] classBytes = ProbeMappingCacheTest
				.classBytesOf(MergeTargetFixture.class);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final long classId = CRC64.classId(classBytes);
		final ProbeCounter counter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);

		final ProbeEvidence noneEv = ProbeEvidence.from(
				new ExecutionData(classId, className,
						new boolean[counter.getStandardCount()]),
				EntryProbePolicy.NONE, ProbeLayoutFingerprint
						.compute(classBytes, EntryProbePolicy.NONE));
		final ProbeEvidence selectiveEv = ProbeEvidence.from(
				new ExecutionData(classId, className,
						new boolean[counter.getCount()]),
				EntryProbePolicy.SELECTIVE, ProbeLayoutFingerprint
						.compute(classBytes, EntryProbePolicy.SELECTIVE));

		assertFalse(noneEv.isLayoutCompatibleWith(selectiveEv));
		assertFalse(selectiveEv.isLayoutCompatibleWith(noneEv));
		assertThrows(IllegalStateException.class,
				() -> noneEv.merge(selectiveEv));
		assertThrows(IllegalStateException.class,
				() -> selectiveEv.merge(noneEv));
	}

	@Test
	void probe_evidence_merge_rejects_incompatible_layouts_with_equal_class_id_and_probe_count() {
		// 1. NONE vs SELECTIVE with M_entry == 0 (equal Class ID, equal name,
		// equal probe count)
		final String skippedName = "org/jacoco/tia/test/MergeEqualCountPolicy";
		final byte[] skippedBytes = EntryProbeMappingTest
				.generateAllSkippedClass(skippedName);
		final long skippedId = CRC64.classId(skippedBytes);
		final int skippedCount = ProbeCounter
				.count(InstrSupport.classReaderFor(skippedBytes),
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		assertEquals(skippedCount, ProbeCounter.count(
				InstrSupport.classReaderFor(skippedBytes),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount());

		final ProbeEvidence skippedNone = ProbeEvidence.from(
				new ExecutionData(skippedId, skippedName,
						new boolean[skippedCount]),
				EntryProbePolicy.NONE, ProbeLayoutFingerprint
						.compute(skippedBytes, EntryProbePolicy.NONE));
		final ProbeEvidence skippedSelective = ProbeEvidence.from(
				new ExecutionData(skippedId, skippedName,
						new boolean[skippedCount]),
				EntryProbePolicy.SELECTIVE, ProbeLayoutFingerprint
						.compute(skippedBytes, EntryProbePolicy.SELECTIVE));

		assertFalse(skippedNone.isLayoutCompatibleWith(skippedSelective));
		assertThrows(IllegalStateException.class,
				() -> skippedNone.merge(skippedSelective));

		// 2. Swapped tail probe meanings with equal Class ID, class name,
		// SELECTIVE policy, and probe count
		final String swappedName = "org/jacoco/tia/test/MergeSwappedTail";
		final byte[] swapA = EntryProbeMappingTest
				.generateSwappedEligibleClass(swappedName, true, new byte[8]);
		final byte[] swapB = ProbeMappingCacheTest
				.forgeMatchingClassId(
						EntryProbeMappingTest.generateSwappedEligibleClass(
								swappedName, false, new byte[8]),
						CRC64.classId(swapA));
		final long swappedId = CRC64.classId(swapA);
		assertEquals(swappedId, CRC64.classId(swapB));
		final int swappedCount = ProbeCounter.count(
				InstrSupport.classReaderFor(swapA),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		assertEquals(swappedCount, ProbeCounter.count(
				InstrSupport.classReaderFor(swapB),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount());

		final ProbeLayoutFingerprint fpSwapA = ProbeLayoutFingerprint
				.compute(swapA, EntryProbePolicy.SELECTIVE);
		final ProbeLayoutFingerprint fpSwapB = ProbeLayoutFingerprint
				.compute(swapB, EntryProbePolicy.SELECTIVE);
		assertNotEquals(fpSwapA, fpSwapB);

		final ProbeEvidence evSwapA = ProbeEvidence.from(
				new ExecutionData(swappedId, swappedName,
						new boolean[swappedCount]),
				EntryProbePolicy.SELECTIVE, fpSwapA);
		final ProbeEvidence evSwapB = ProbeEvidence.from(
				new ExecutionData(swappedId, swappedName,
						new boolean[swappedCount]),
				EntryProbePolicy.SELECTIVE, fpSwapB);

		assertFalse(evSwapA.isLayoutCompatibleWith(evSwapB));
		assertThrows(IllegalStateException.class, () -> evSwapA.merge(evSwapB));

		// Confirm stock ExecutionData.merge cannot detect equal-count swapped
		// layouts (ADR-0010/ADR-0014 motivation for fingerprint-checked merge)
		final ExecutionData stockSwapA = new ExecutionData(swappedId,
				swappedName, new boolean[swappedCount]);
		final ExecutionData stockSwapB = new ExecutionData(swappedId,
				swappedName, new boolean[swappedCount]);
		stockSwapB.getProbes()[0] = true;
		stockSwapA.merge(stockSwapB);
		assertTrue(stockSwapA.getProbes()[0]);

		// 3. Shifted (N_std, M_entry) split with equal Class ID, class name,
		// SELECTIVE policy, and equal total probe count (5)
		final String splitName = "org/jacoco/tia/test/MergeShiftedSplit";
		final byte[] splitA = EntryProbeMappingTest
				.generateSplitLayoutClass(splitName, true, new byte[8]);
		final byte[] splitB = ProbeMappingCacheTest
				.forgeMatchingClassId(
						EntryProbeMappingTest.generateSplitLayoutClass(
								splitName, false, new byte[8]),
						CRC64.classId(splitA));
		final long splitId = CRC64.classId(splitA);
		assertEquals(splitId, CRC64.classId(splitB));

		final ProbeEvidence evSplitA = ProbeEvidence.from(
				new ExecutionData(splitId, splitName, new boolean[5]),
				EntryProbePolicy.SELECTIVE, ProbeLayoutFingerprint
						.compute(splitA, EntryProbePolicy.SELECTIVE));
		final ProbeEvidence evSplitB = ProbeEvidence.from(
				new ExecutionData(splitId, splitName, new boolean[5]),
				EntryProbePolicy.SELECTIVE, ProbeLayoutFingerprint
						.compute(splitB, EntryProbePolicy.SELECTIVE));

		assertFalse(evSplitA.isLayoutCompatibleWith(evSplitB));
		assertThrows(IllegalStateException.class,
				() -> evSplitA.merge(evSplitB));

		// 4. Java 8 vs Java 9 header alias with equal Class ID, class name,
		// policy, and probe count
		final byte[] v8 = EntryProbeMappingTest.generateSwappedEligibleClass(
				Opcodes.V1_8, "org/jacoco/tia/test/MergeHeaderAlias", true,
				null);
		final byte[] v9 = v8.clone();
		InstrSupport.setMajorVersion(Opcodes.V9, v9);
		assertEquals(CRC64.classId(v8), CRC64.classId(v9));
		final ProbeEvidence evV8 = ProbeEvidence.from(
				new ExecutionData(CRC64.classId(v8),
						"org/jacoco/tia/test/MergeHeaderAlias",
						new boolean[swappedCount]),
				EntryProbePolicy.SELECTIVE,
				ProbeLayoutFingerprint.compute(v8, EntryProbePolicy.SELECTIVE));
		final ProbeEvidence evV9 = ProbeEvidence.from(
				new ExecutionData(CRC64.classId(v9),
						"org/jacoco/tia/test/MergeHeaderAlias",
						new boolean[swappedCount]),
				EntryProbePolicy.SELECTIVE,
				ProbeLayoutFingerprint.compute(v9, EntryProbePolicy.SELECTIVE));

		assertFalse(evV8.isLayoutCompatibleWith(evV9));
		assertThrows(IllegalStateException.class, () -> evV8.merge(evV9));
	}

	@Test
	void probe_evidence_merge_rejects_missing_fingerprints_version_mismatch_identity_mismatch_and_invalid_probes() {
		final ProbeLayoutFingerprint fpV1 = new ProbeLayoutFingerprint(1,
				"abcd");
		final ProbeLayoutFingerprint fpV2 = new ProbeLayoutFingerprint(2,
				"abcd");
		final ProbeEvidence valid = new ProbeEvidence(
				new ProbeHits(10L, "pkg/A", 3, List.of(0)),
				EntryProbePolicy.SELECTIVE, fpV1);
		final ProbeEvidence missingFp = new ProbeEvidence(
				new ProbeHits(10L, "pkg/A", 3, List.of(1)),
				EntryProbePolicy.SELECTIVE, null);

		// Missing fingerprints (left, right, or both)
		assertFalse(valid.isLayoutCompatibleWith(null));
		assertFalse(valid.isLayoutCompatibleWith(missingFp));
		assertFalse(missingFp.isLayoutCompatibleWith(valid));
		assertFalse(missingFp.isLayoutCompatibleWith(missingFp));
		assertThrows(NullPointerException.class, () -> valid.merge(null));
		assertThrows(IllegalStateException.class, () -> valid.merge(missingFp));
		assertThrows(IllegalStateException.class, () -> missingFp.merge(valid));
		assertThrows(IllegalStateException.class,
				() -> missingFp.merge(missingFp));

		// Different fingerprint schema version
		final ProbeEvidence diffVersion = new ProbeEvidence(
				new ProbeHits(10L, "pkg/A", 3, List.of(1)),
				EntryProbePolicy.SELECTIVE, fpV2);
		assertFalse(valid.isLayoutCompatibleWith(diffVersion));
		assertThrows(IllegalStateException.class,
				() -> valid.merge(diffVersion));

		// Different class ID
		final ProbeEvidence diffId = new ProbeEvidence(
				new ProbeHits(11L, "pkg/A", 3, List.of(1)),
				EntryProbePolicy.SELECTIVE, fpV1);
		assertFalse(valid.isLayoutCompatibleWith(diffId));
		assertThrows(IllegalStateException.class, () -> valid.merge(diffId));

		// Different class name with same class ID
		final ProbeEvidence diffName = new ProbeEvidence(
				new ProbeHits(10L, "pkg/B", 3, List.of(1)),
				EntryProbePolicy.SELECTIVE, fpV1);
		assertFalse(valid.isLayoutCompatibleWith(diffName));
		assertThrows(IllegalStateException.class, () -> valid.merge(diffName));

		// Same policy/fingerprint/name/id but mismatched probeCount
		final ProbeEvidence diffCount = new ProbeEvidence(
				new ProbeHits(10L, "pkg/A", 4, List.of(1)),
				EntryProbePolicy.SELECTIVE, fpV1);
		assertFalse(valid.isLayoutCompatibleWith(diffCount));
		assertThrows(IllegalStateException.class, () -> valid.merge(diffCount));

		// Out-of-bounds probe IDs (negative and >= probeCount)
		final ProbeEvidence negativeHit = new ProbeEvidence(
				new ProbeHits(10L, "pkg/A", 3, List.of(-1)),
				EntryProbePolicy.SELECTIVE, fpV1);
		final ProbeEvidence overflowHit = new ProbeEvidence(
				new ProbeHits(10L, "pkg/A", 3, List.of(3)),
				EntryProbePolicy.SELECTIVE, fpV1);
		assertThrows(IllegalStateException.class,
				() -> valid.merge(negativeHit));
		assertThrows(IllegalStateException.class,
				() -> negativeHit.merge(valid));
		assertThrows(IllegalStateException.class,
				() -> valid.merge(overflowHit));
		assertThrows(IllegalStateException.class,
				() -> overflowHit.merge(valid));
	}

	@Test
	void stock_execution_data_and_store_reject_mismatched_probe_counts_separately_from_stock_analysis()
			throws IOException {
		final byte[] classBytes = ProbeMappingCacheTest
				.classBytesOf(MergeTargetFixture.class);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final long classId = CRC64.classId(classBytes);
		final ProbeCounter counter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = counter.getStandardCount();
		final int totalCount = counter.getCount();
		assertTrue(totalCount > stdCount);

		final boolean[] stdProbes = new boolean[stdCount];
		stdProbes[0] = true;
		final boolean[] extProbes = new boolean[totalCount];
		extProbes[stdCount] = true;

		// Direct ExecutionData.merge rejects NONE + SELECTIVE probe count
		// mismatch without mutating either array
		final ExecutionData stdData = new ExecutionData(classId, className,
				stdProbes.clone());
		final ExecutionData extData = new ExecutionData(classId, className,
				extProbes.clone());
		assertThrows(IllegalStateException.class, () -> stdData.merge(extData));
		assertThrows(IllegalStateException.class, () -> extData.merge(stdData));
		assertArrayEquals(stdProbes, stdData.getProbes());
		assertArrayEquals(extProbes, extData.getProbes());

		// ExecutionDataStore.put rejects merging NONE and SELECTIVE execution
		// data in either order
		final ExecutionDataStore storeStdFirst = new ExecutionDataStore();
		storeStdFirst
				.put(new ExecutionData(classId, className, stdProbes.clone()));
		assertThrows(IllegalStateException.class, () -> storeStdFirst
				.put(new ExecutionData(classId, className, extProbes.clone())));
		assertArrayEquals(stdProbes, storeStdFirst.get(classId).getProbes());

		final ExecutionDataStore storeExtFirst = new ExecutionDataStore();
		storeExtFirst
				.put(new ExecutionData(classId, className, extProbes.clone()));
		assertThrows(IllegalStateException.class, () -> storeExtFirst
				.put(new ExecutionData(classId, className, stdProbes.clone())));
		assertArrayEquals(extProbes, storeExtFirst.get(classId).getProbes());
	}

}
