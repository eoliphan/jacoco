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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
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

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.internal.analysis.filter.Filters;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Tests for {@link FilterPolicy#TIA_SAFE} retaining generated-code evidence
 * suppressed by {@code RecordsFilter}, {@code EnumFilter} and
 * {@code AnnotationGeneratedFilter} while keeping {@link FilterPolicy#STANDARD}
 * unchanged and isolating cache entries by policy (ADR-0012).
 */
class TiaSafeFilterPolicyTest {

	@Retention(RetentionPolicy.RUNTIME)
	@interface RuntimeGenerated {
	}

	@Retention(RetentionPolicy.CLASS)
	@interface ClassRetentionGenerated {
	}

	@interface NestedGeneratedHolder {
		@Retention(RetentionPolicy.RUNTIME)
		@interface NestedCustomGenerated {
		}
	}

	record TiaRecordFixture(int id, String name) {
		String summary() {
			return id + ":" + name;
		}
	}

	private record EmptyPrivateRecord() {
	}

	enum TiaEnumFixture {
		ALPHA, BETA;

		int weight() {
			return ordinal() + 1;
		}
	}

	@RuntimeGenerated
	static final class ClassLevelRuntimeGeneratedFixture {
		private ClassLevelRuntimeGeneratedFixture() {
			// Still filtered by PrivateEmptyNoArgConstructorFilter under
			// TIA_SAFE
		}

		static int compute(final int x) {
			if (x > 0) {
				return x + 1;
			}
			return -x;
		}

		static String helper() {
			return "generated";
		}
	}

	@ClassRetentionGenerated
	static final class ClassLevelClassRetentionGeneratedFixture {
		static int value() {
			return 7;
		}
	}

	static final class MethodLevelGeneratedFixture {
		static int regular() {
			return 1;
		}

		@RuntimeGenerated
		static int runtimeGenerated() {
			return 2;
		}

		@ClassRetentionGenerated
		static int classRetentionGenerated() {
			return 3;
		}

		@NestedGeneratedHolder.NestedCustomGenerated
		static int nestedGenerated() {
			return 4;
		}

		@RuntimeGenerated
		static int generatedWithTryFinally(final boolean flag) {
			int x = 0;
			try {
				if (flag) {
					return 10;
				}
				x = 20;
			} finally {
				x += 1;
			}
			return x;
		}
	}

	@Test
	void tia_safe_retains_records_filter_methods_and_lines_for_javac_record()
			throws IOException {
		final byte[] classBytes = ProbeMappingCacheTest
				.classBytesOf(TiaRecordFixture.class);
		final boolean[] allHits = allTrueProbes(classBytes);
		final Map<MethodId, Set<Integer>> asmLines = extractMethodLinesFromBytecode(
				classBytes);

		final MethodId init = new MethodId("<init>", "(ILjava/lang/String;)V");
		final MethodId summary = new MethodId("summary",
				"()Ljava/lang/String;");
		final MethodId idAccessor = new MethodId("id", "()I");
		final MethodId nameAccessor = new MethodId("name",
				"()Ljava/lang/String;");
		final MethodId equalsMethod = new MethodId("equals",
				"(Ljava/lang/Object;)Z");
		final MethodId hashCodeMethod = new MethodId("hashCode", "()I");
		final MethodId toStringMethod = new MethodId("toString",
				"()Ljava/lang/String;");

		final Set<MethodId> expectedStandardMethods = Set.of(init, summary);
		final Set<MethodId> expectedTiaSafeMethods = Set.of(init, summary,
				idAccessor, nameAccessor, equalsMethod, hashCodeMethod,
				toStringMethod);

		final Set<Integer> expectedStandardLines = unionLines(asmLines,
				expectedStandardMethods);
		final Set<Integer> expectedTiaSafeLines = unionLines(asmLines,
				expectedTiaSafeMethods);

		final ProbeMappingCache cache = new ProbeMappingCache();
		final ProbeMappingResult.Resolved standard = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, allHits);
		final ProbeMappingResult.Resolved tiaSafe = resolve(cache, classBytes,
				FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE, allHits);

		// STANDARD matches stock Analyzer and hides record boilerplate
		final ProbeMappingCacheTest.StockCoverage stock = ProbeMappingCacheTest
				.stockCoverage(classBytes, allHits);
		assertEquals(expectedStandardMethods, stock.methods());
		assertEquals(expectedStandardMethods, standard.hitMethods());
		assertEquals(expectedStandardLines, standard.hitLines());
		assertEquals(stock.lines(), standard.hitLines());

		// TIA_SAFE retains accessors, equals, hashCode and toString
		assertEquals(expectedTiaSafeMethods, tiaSafe.hitMethods());
		assertEquals(expectedTiaSafeLines, tiaSafe.hitLines());
		assertEquals(2L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void tia_safe_retains_records_filter_methods_and_lines_independently_per_probe()
			throws IOException {
		final String className = "org/jacoco/tia/test/AsmRecordFixture";
		final byte[] classBytes = generateAsmRecordFixture(className);
		final int probeCount = standardProbeCount(classBytes);
		assertEquals(7, probeCount);

		final MethodId init = new MethodId("<init>", "(ILjava/lang/String;)V");
		final MethodId idAccessor = new MethodId("id", "()I");
		final MethodId nameAccessor = new MethodId("name",
				"()Ljava/lang/String;");
		final MethodId equalsMethod = new MethodId("equals",
				"(Ljava/lang/Object;)Z");
		final MethodId hashCodeMethod = new MethodId("hashCode", "()I");
		final MethodId toStringMethod = new MethodId("toString",
				"()Ljava/lang/String;");
		final MethodId customMethod = new MethodId("custom", "()I");

		// Probe order matches method declaration order (1 probe per linear
		// method):
		// 0: <init> (line 10)
		// 1: id() (line 11) - filtered by RecordsFilter
		// 2: name() (line 12) - filtered by RecordsFilter
		// 3: equals() (line 13) - filtered by RecordsFilter
		// 4: hashCode() (line 14) - filtered by RecordsFilter
		// 5: toString() (line 15) - filtered by RecordsFilter
		// 6: custom() (line 20)
		final List<MethodId> methodsByProbe = List.of(init, idAccessor,
				nameAccessor, equalsMethod, hashCodeMethod, toStringMethod,
				customMethod);
		final List<Integer> linesByProbe = List.of(10, 11, 12, 13, 14, 15, 20);
		final Set<Integer> recordBoilerplateProbes = Set.of(1, 2, 3, 4, 5);

		final ProbeMappingCache cache = new ProbeMappingCache();

		// Zero hits produce empty results in both policies
		final boolean[] noHits = new boolean[probeCount];
		final ProbeMappingResult.Resolved stdZero = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, noHits);
		final ProbeMappingResult.Resolved tiaZero = resolve(cache, classBytes,
				FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE, noHits);
		assertTrue(stdZero.hitMethods().isEmpty());
		assertTrue(stdZero.hitLines().isEmpty());
		assertTrue(tiaZero.hitMethods().isEmpty());
		assertTrue(tiaZero.hitLines().isEmpty());

		// Each single probe hit checked against independent hardcoded ground
		// truth
		for (int p = 0; p < probeCount; p++) {
			final boolean[] singleHit = new boolean[probeCount];
			singleHit[p] = true;

			final ProbeMappingResult.Resolved std = resolve(cache, classBytes,
					FilterPolicy.STANDARD, EntryProbePolicy.NONE, singleHit);
			final ProbeMappingResult.Resolved tia = resolve(cache, classBytes,
					FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE, singleHit);

			final ProbeMappingCacheTest.StockCoverage stock = ProbeMappingCacheTest
					.stockCoverage(classBytes, singleHit);
			assertEquals(stock.methods(), std.hitMethods(),
					"STANDARD probe " + p);
			assertEquals(stock.lines(), std.hitLines(), "STANDARD lines " + p);

			if (recordBoilerplateProbes.contains(p)) {
				assertTrue(std.hitMethods().isEmpty(),
						"STANDARD should suppress probe " + p);
				assertTrue(std.hitLines().isEmpty(),
						"STANDARD should suppress line for probe " + p);
			} else {
				assertEquals(Set.of(methodsByProbe.get(p)), std.hitMethods());
				assertEquals(Set.of(linesByProbe.get(p)), std.hitLines());
			}

			assertEquals(Set.of(methodsByProbe.get(p)), tia.hitMethods(),
					"TIA_SAFE should retain method for probe " + p);
			assertEquals(Set.of(linesByProbe.get(p)), tia.hitLines(),
					"TIA_SAFE should retain line for probe " + p);
		}

		// All probes hit
		final boolean[] allHits = allTrueProbes(classBytes);
		final ProbeMappingResult.Resolved stdAll = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, allHits);
		final ProbeMappingResult.Resolved tiaAll = resolve(cache, classBytes,
				FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE, allHits);
		assertEquals(Set.of(init, customMethod), stdAll.hitMethods());
		assertEquals(Set.of(10, 20), stdAll.hitLines());
		assertEquals(Set.copyOf(methodsByProbe), tiaAll.hitMethods());
		assertEquals(Set.of(10, 11, 12, 13, 14, 15, 20), tiaAll.hitLines());

		assertEquals(2L, cache.stats().builds());
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void tia_safe_on_private_empty_record_keeps_private_empty_constructor_filter_active()
			throws IOException {
		final byte[] classBytes = ProbeMappingCacheTest
				.classBytesOf(EmptyPrivateRecord.class);
		final boolean[] allHits = allTrueProbes(classBytes);

		final ProbeMappingCache cache = new ProbeMappingCache();
		final ProbeMappingResult.Resolved std = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, allHits);
		final ProbeMappingResult.Resolved tia = resolve(cache, classBytes,
				FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE, allHits);

		final ProbeMappingCacheTest.StockCoverage stock = ProbeMappingCacheTest
				.stockCoverage(classBytes, allHits);
		assertEquals(stock.methods(), std.hitMethods());
		assertTrue(std.hitMethods().isEmpty());

		// equals, hashCode, toString are retained, while private <init>()V is
		// still suppressed by PrivateEmptyNoArgConstructorFilter
		assertEquals(
				Set.of(new MethodId("equals", "(Ljava/lang/Object;)Z"),
						new MethodId("hashCode", "()I"),
						new MethodId("toString", "()Ljava/lang/String;")),
				tia.hitMethods());
		assertFalse(tia.hitMethods().contains(new MethodId("<init>", "()V")));
	}

	@Test
	void tia_safe_retains_enum_filter_methods_and_lines_for_javac_enum()
			throws IOException {
		final byte[] classBytes = ProbeMappingCacheTest
				.classBytesOf(TiaEnumFixture.class);
		final String className = InstrSupport.classReaderFor(classBytes)
				.getClassName();
		final boolean[] allHits = allTrueProbes(classBytes);
		final Map<MethodId, Set<Integer>> asmLines = extractMethodLinesFromBytecode(
				classBytes);

		final MethodId clinit = new MethodId("<clinit>", "()V");
		final MethodId weight = new MethodId("weight", "()I");
		final MethodId values = new MethodId("values",
				"()[L" + className + ";");
		final MethodId valueOf = new MethodId("valueOf",
				"(Ljava/lang/String;)L" + className + ";");
		final MethodId emptyInit = new MethodId("<init>",
				"(Ljava/lang/String;I)V");
		final MethodId synthValues = new MethodId("$values",
				"()[L" + className + ";");

		final Set<MethodId> expectedStandardMethods = Set.of(clinit, weight);
		final Set<MethodId> expectedTiaSafeMethods = Set.of(clinit, weight,
				values, valueOf);

		final ProbeMappingCache cache = new ProbeMappingCache();
		final ProbeMappingResult.Resolved standard = resolve(cache, classBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, allHits);
		final ProbeMappingResult.Resolved tiaSafe = resolve(cache, classBytes,
				FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE, allHits);

		final ProbeMappingCacheTest.StockCoverage stock = ProbeMappingCacheTest
				.stockCoverage(classBytes, allHits);
		assertEquals(expectedStandardMethods, stock.methods());
		assertEquals(expectedStandardMethods, standard.hitMethods());
		assertEquals(stock.lines(), standard.hitLines());

		// TIA_SAFE retains values() and valueOf(String) while keeping
		// EnumEmptyConstructorFilter (<init>) and SyntheticFilter ($values)
		// active
		assertEquals(expectedTiaSafeMethods, tiaSafe.hitMethods());
		assertFalse(tiaSafe.hitMethods().contains(emptyInit));
		assertFalse(tiaSafe.hitMethods().contains(synthValues));
		assertEquals(unionLines(asmLines, expectedTiaSafeMethods),
				tiaSafe.hitLines());
		assertEquals(2L, cache.stats().builds());
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void tia_safe_retains_enum_filter_methods_and_lines_independently_and_keeps_other_enum_filters()
			throws IOException {
		// 1. Java enum (non-Kotlin): verifies EnumFilter is suppressed while
		// EnumEmptyConstructorFilter and SyntheticFilter stay active
		final String javaEnumName = "org/jacoco/tia/test/AsmJavaEnumFixture";
		final byte[] javaEnumBytes = generateAsmEnumFixture(javaEnumName,
				false);
		final int javaProbeCount = standardProbeCount(javaEnumBytes);
		assertEquals(5, javaProbeCount);

		final MethodId javaValues = new MethodId("values",
				"()[L" + javaEnumName + ";");
		final MethodId javaValueOf = new MethodId("valueOf",
				"(Ljava/lang/String;)L" + javaEnumName + ";");
		final MethodId javaLabel = new MethodId("label", "()I");

		// Probe order:
		// 0: values() (line 11) - filtered by EnumFilter -> RETAINED in
		// TIA_SAFE
		// 1: valueOf(String) (line 12) - filtered by EnumFilter -> RETAINED in
		// TIA_SAFE
		// 2: <init>(String, int) (line 13) - filtered by
		// EnumEmptyConstructorFilter -> STILL FILTERED
		// 3: $values() (line 14) - ACC_SYNTHETIC -> filtered by SyntheticFilter
		// -> STILL FILTERED
		// 4: label() (line 20) - normal method -> RETAINED in both
		final ProbeMappingCache cache = new ProbeMappingCache();

		for (int p = 0; p < javaProbeCount; p++) {
			final boolean[] singleHit = new boolean[javaProbeCount];
			singleHit[p] = true;

			final ProbeMappingResult.Resolved std = resolve(cache,
					javaEnumBytes, FilterPolicy.STANDARD, EntryProbePolicy.NONE,
					singleHit);
			final ProbeMappingResult.Resolved tia = resolve(cache,
					javaEnumBytes, FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE,
					singleHit);
			final ProbeMappingCacheTest.StockCoverage stock = ProbeMappingCacheTest
					.stockCoverage(javaEnumBytes, singleHit);
			assertEquals(stock.methods(), std.hitMethods(),
					"STANDARD probe " + p);
			assertEquals(stock.lines(), std.hitLines(), "STANDARD lines " + p);

			switch (p) {
			case 0 -> {
				assertTrue(std.hitMethods().isEmpty());
				assertTrue(std.hitLines().isEmpty());
				assertEquals(Set.of(javaValues), tia.hitMethods());
				assertEquals(Set.of(11), tia.hitLines());
			}
			case 1 -> {
				assertTrue(std.hitMethods().isEmpty());
				assertTrue(std.hitLines().isEmpty());
				assertEquals(Set.of(javaValueOf), tia.hitMethods());
				assertEquals(Set.of(12), tia.hitLines());
			}
			case 2, 3 -> {
				assertTrue(std.hitMethods().isEmpty());
				assertTrue(std.hitLines().isEmpty());
				assertTrue(tia.hitMethods().isEmpty(),
						"EnumEmptyConstructorFilter and SyntheticFilter must remain active for probe "
								+ p);
				assertTrue(tia.hitLines().isEmpty());
			}
			case 4 -> {
				assertEquals(Set.of(javaLabel), std.hitMethods());
				assertEquals(Set.of(20), std.hitLines());
				assertEquals(Set.of(javaLabel), tia.hitMethods());
				assertEquals(Set.of(20), tia.hitLines());
			}
			default -> throw new AssertionError("Unexpected probe " + p);
			}
		}

		final boolean[] javaAllHits = allTrueProbes(javaEnumBytes);
		final ProbeMappingResult.Resolved javaStdAll = resolve(cache,
				javaEnumBytes, FilterPolicy.STANDARD, EntryProbePolicy.NONE,
				javaAllHits);
		final ProbeMappingResult.Resolved javaTiaAll = resolve(cache,
				javaEnumBytes, FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE,
				javaAllHits);
		assertEquals(Set.of(javaLabel), javaStdAll.hitMethods());
		assertEquals(Set.of(20), javaStdAll.hitLines());
		assertEquals(Set.of(javaValues, javaValueOf, javaLabel),
				javaTiaAll.hitMethods());
		assertEquals(Set.of(11, 12, 20), javaTiaAll.hitLines());

		// 2. Kotlin enum: verifies EnumFilter is suppressed while
		// KotlinEnumFilter (getEntries) and KotlinGeneratedFilter stay active
		final String ktEnumName = "org/jacoco/tia/test/AsmKotlinEnumFixture";
		final byte[] ktEnumBytes = generateAsmEnumFixture(ktEnumName, true);
		final int ktProbeCount = standardProbeCount(ktEnumBytes);
		assertEquals(6, ktProbeCount);

		final MethodId ktValues = new MethodId("values",
				"()[L" + ktEnumName + ";");
		final MethodId ktValueOf = new MethodId("valueOf",
				"(Ljava/lang/String;)L" + ktEnumName + ";");
		final MethodId ktLabel = new MethodId("label", "()I");

		final boolean[] ktAllHits = allTrueProbes(ktEnumBytes);
		final ProbeMappingResult.Resolved ktStdAll = resolve(cache, ktEnumBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, ktAllHits);
		final ProbeMappingResult.Resolved ktTiaAll = resolve(cache, ktEnumBytes,
				FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE, ktAllHits);
		final ProbeMappingCacheTest.StockCoverage ktStock = ProbeMappingCacheTest
				.stockCoverage(ktEnumBytes, ktAllHits);
		assertEquals(ktStock.methods(), ktStdAll.hitMethods());
		assertEquals(ktStock.lines(), ktStdAll.hitLines());
		assertEquals(Set.of(ktLabel), ktStdAll.hitMethods());
		assertEquals(Set.of(20), ktStdAll.hitLines());
		assertEquals(Set.of(ktValues, ktValueOf, ktLabel),
				ktTiaAll.hitMethods());
		assertEquals(Set.of(11, 12, 20), ktTiaAll.hitLines());
	}

	@Test
	void tia_safe_retains_annotation_generated_filter_class_and_method_evidence_for_javac_fixtures()
			throws IOException {
		final ProbeMappingCache cache = new ProbeMappingCache();

		// 1. Class-level runtime @Generated with private empty no-arg
		// constructor
		final byte[] classRuntimeBytes = ProbeMappingCacheTest
				.classBytesOf(ClassLevelRuntimeGeneratedFixture.class);
		final boolean[] classRuntimeHits = allTrueProbes(classRuntimeBytes);
		final Map<MethodId, Set<Integer>> classRuntimeLines = extractMethodLinesFromBytecode(
				classRuntimeBytes);

		final MethodId compute = new MethodId("compute", "(I)I");
		final MethodId helper = new MethodId("helper", "()Ljava/lang/String;");
		final Set<MethodId> expectedClassRuntimeTia = Set.of(compute, helper);

		final ProbeMappingResult.Resolved stdClassRt = resolve(cache,
				classRuntimeBytes, FilterPolicy.STANDARD, EntryProbePolicy.NONE,
				classRuntimeHits);
		final ProbeMappingResult.Resolved tiaClassRt = resolve(cache,
				classRuntimeBytes, FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE,
				classRuntimeHits);

		final ProbeMappingCacheTest.StockCoverage stockClassRt = ProbeMappingCacheTest
				.stockCoverage(classRuntimeBytes, classRuntimeHits);
		assertEquals(stockClassRt.methods(), stdClassRt.hitMethods());
		assertEquals(stockClassRt.lines(), stdClassRt.hitLines());
		assertTrue(stdClassRt.hitMethods().isEmpty());
		assertTrue(stdClassRt.hitLines().isEmpty());

		// Private empty <init>()V stays filtered by
		// PrivateEmptyNoArgConstructorFilter
		assertEquals(expectedClassRuntimeTia, tiaClassRt.hitMethods());
		assertEquals(unionLines(classRuntimeLines, expectedClassRuntimeTia),
				tiaClassRt.hitLines());

		// 2. Class-level CLASS-retention (invisible) @Generated
		final byte[] classInvisibleBytes = ProbeMappingCacheTest
				.classBytesOf(ClassLevelClassRetentionGeneratedFixture.class);
		final boolean[] classInvisibleHits = allTrueProbes(classInvisibleBytes);
		final Map<MethodId, Set<Integer>> classInvisibleLines = extractMethodLinesFromBytecode(
				classInvisibleBytes);

		final Set<MethodId> expectedClassInvTia = Set.of(
				new MethodId("<init>", "()V"), new MethodId("value", "()I"));

		final ProbeMappingResult.Resolved stdClassInv = resolve(cache,
				classInvisibleBytes, FilterPolicy.STANDARD,
				EntryProbePolicy.NONE, classInvisibleHits);
		final ProbeMappingResult.Resolved tiaClassInv = resolve(cache,
				classInvisibleBytes, FilterPolicy.TIA_SAFE,
				EntryProbePolicy.NONE, classInvisibleHits);
		assertTrue(stdClassInv.hitMethods().isEmpty());
		assertTrue(stdClassInv.hitLines().isEmpty());
		assertEquals(expectedClassInvTia, tiaClassInv.hitMethods());
		assertEquals(unionLines(classInvisibleLines, expectedClassInvTia),
				tiaClassInv.hitLines());

		// 3. Method-level RUNTIME, CLASS-retention, nested ($), and try-finally
		// @Generated annotations
		final byte[] methodBytes = ProbeMappingCacheTest
				.classBytesOf(MethodLevelGeneratedFixture.class);
		final boolean[] methodHits = allTrueProbes(methodBytes);
		final Map<MethodId, Set<Integer>> methodLines = extractMethodLinesFromBytecode(
				methodBytes);

		final MethodId init = new MethodId("<init>", "()V");
		final MethodId regular = new MethodId("regular", "()I");
		final MethodId runtimeGen = new MethodId("runtimeGenerated", "()I");
		final MethodId classRetentionGen = new MethodId(
				"classRetentionGenerated", "()I");
		final MethodId nestedGen = new MethodId("nestedGenerated", "()I");
		final MethodId genTryFinally = new MethodId("generatedWithTryFinally",
				"(Z)I");

		final Set<MethodId> expectedStdMethods = Set.of(init, regular);
		final Set<MethodId> expectedTiaMethods = Set.of(init, regular,
				runtimeGen, classRetentionGen, nestedGen, genTryFinally);

		final ProbeMappingResult.Resolved stdMethod = resolve(cache,
				methodBytes, FilterPolicy.STANDARD, EntryProbePolicy.NONE,
				methodHits);
		final ProbeMappingResult.Resolved tiaMethod = resolve(cache,
				methodBytes, FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE,
				methodHits);

		final ProbeMappingCacheTest.StockCoverage stockMethod = ProbeMappingCacheTest
				.stockCoverage(methodBytes, methodHits);
		assertEquals(expectedStdMethods, stockMethod.methods());
		assertEquals(expectedStdMethods, stdMethod.hitMethods());
		assertEquals(stockMethod.lines(), stdMethod.hitLines());
		assertEquals(expectedTiaMethods, tiaMethod.hitMethods());

		// All straight-line @Generated methods retain every bytecode line
		final Set<Integer> expectedNonTryFinallyLines = unionLines(methodLines,
				Set.of(init, regular, runtimeGen, classRetentionGen,
						nestedGen));
		assertTrue(
				tiaMethod.hitLines().containsAll(expectedNonTryFinallyLines));
		// generatedWithTryFinally retains its executable lines while
		// FinallyFilter still suppresses the duplicate exception-handler
		// finally exit line
		final Set<Integer> tryFinallyRawLines = methodLines.get(genTryFinally);
		assertTrue(tryFinallyRawLines.size() > 1);
		assertTrue(tiaMethod.hitLines().stream()
				.anyMatch(tryFinallyRawLines::contains));
		assertTrue(unionLines(methodLines, expectedTiaMethods)
				.containsAll(tiaMethod.hitLines()));
		assertEquals(0L, cache.stats().stockFallbacks());
	}

	@Test
	void tia_safe_retains_annotation_generated_evidence_independently_and_keeps_kotlin_annotations_active()
			throws IOException {
		// Deterministic ASM fixture with class-level invisible @Generated,
		// @kotlin.Metadata, a normal method, a method-level visible @Generated,
		// and a @JvmStatic companion delegation method (filtered by
		// KotlinJvmStaticFilter)
		final String className = "org/jacoco/tia/test/AsmGeneratedKotlinFixture";
		final byte[] classBytes = generateAsmGeneratedAndKotlinClass(className);
		final int probeCount = standardProbeCount(classBytes);
		assertEquals(4, probeCount);

		final MethodId regular = new MethodId("regular", "()I");
		final MethodId annotated = new MethodId("annotated", "()I");

		// Probe 0: regular() (line 10) -> suppressed by class-level @Generated
		// in STANDARD, retained in TIA_SAFE
		// Probe 1: annotated() (line 20) -> suppressed by class + method
		// @Generated in STANDARD, retained in TIA_SAFE
		// Probes 2..3: staticBridge() (line 30) -> @JvmStatic + @Generated ->
		// STILL filtered by KotlinJvmStaticFilter under TIA_SAFE
		final ProbeMappingCache cache = new ProbeMappingCache();

		for (int p = 0; p < probeCount; p++) {
			final boolean[] singleHit = new boolean[probeCount];
			singleHit[p] = true;
			final ProbeMappingResult.Resolved std = resolve(cache, classBytes,
					FilterPolicy.STANDARD, EntryProbePolicy.NONE, singleHit);
			final ProbeMappingResult.Resolved tia = resolve(cache, classBytes,
					FilterPolicy.TIA_SAFE, EntryProbePolicy.NONE, singleHit);
			final ProbeMappingCacheTest.StockCoverage stock = ProbeMappingCacheTest
					.stockCoverage(classBytes, singleHit);
			assertEquals(stock.methods(), std.hitMethods());
			assertEquals(stock.lines(), std.hitLines());
			assertTrue(std.hitMethods().isEmpty());
			assertTrue(std.hitLines().isEmpty());

			if (p == 0) {
				assertEquals(Set.of(regular), tia.hitMethods());
				assertEquals(Set.of(10), tia.hitLines());
			} else if (p == 1) {
				assertEquals(Set.of(annotated), tia.hitMethods());
				assertEquals(Set.of(20), tia.hitLines());
			} else {
				assertTrue(tia.hitMethods().isEmpty(),
						"KotlinJvmStaticFilter must remain active under TIA_SAFE");
				assertTrue(tia.hitLines().isEmpty());
			}
		}
	}

	@Test
	void filter_policy_isolates_cache_entries_in_both_directions_with_shared_evidence()
			throws IOException {
		final List<byte[]> fixtures = List.of(
				generateAsmRecordFixture(
						"org/jacoco/tia/test/IsolationRecordFixture"),
				generateAsmEnumFixture(
						"org/jacoco/tia/test/IsolationEnumFixture", false),
				generateAsmGeneratedAndKotlinClass(
						"org/jacoco/tia/test/IsolationGeneratedFixture"));

		for (final byte[] classBytes : fixtures) {
			final boolean[] allHits = allTrueProbes(classBytes);
			final long classId = CRC64.classId(classBytes);
			final String className = InstrSupport.classReaderFor(classBytes)
					.getClassName();
			final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
					.compute(classBytes, EntryProbePolicy.NONE);
			final ProbeEvidence sharedEvidence = ProbeEvidence.from(
					new ExecutionData(classId, className, allHits),
					EntryProbePolicy.NONE, fp);

			// Direction 1: warm with STANDARD first, then query TIA_SAFE
			final ProbeMappingCache stdFirstCache = new ProbeMappingCache();
			final ProbeMappingResult.Resolved std1 = assertInstanceOf(
					ProbeMappingResult.Resolved.class, stdFirstCache.resolve(
							classBytes, FilterPolicy.STANDARD, sharedEvidence));
			assertEquals(FilterPolicy.STANDARD, std1.identity().filterPolicy());
			assertEquals(1L, stdFirstCache.stats().builds());
			assertEquals(0L, stdFirstCache.stats().hits());

			final ProbeMappingResult.Resolved tia1 = assertInstanceOf(
					ProbeMappingResult.Resolved.class, stdFirstCache.resolve(
							classBytes, FilterPolicy.TIA_SAFE, sharedEvidence));
			assertEquals(FilterPolicy.TIA_SAFE, tia1.identity().filterPolicy());
			assertEquals(2L, stdFirstCache.stats().builds());
			assertEquals(0L, stdFirstCache.stats().hits());
			assertNotEquals(std1.hitMethods(), tia1.hitMethods(), className);
			assertNotEquals(std1.hitLines(), tia1.hitLines(), className);
			assertTrue(tia1.hitMethods().containsAll(std1.hitMethods()));
			assertTrue(tia1.hitLines().containsAll(std1.hitLines()));

			// Re-query both policies and confirm separate cache hits
			final ProbeMappingResult.Resolved std1Again = assertInstanceOf(
					ProbeMappingResult.Resolved.class, stdFirstCache.resolve(
							classBytes, FilterPolicy.STANDARD, sharedEvidence));
			final ProbeMappingResult.Resolved tia1Again = assertInstanceOf(
					ProbeMappingResult.Resolved.class, stdFirstCache.resolve(
							classBytes, FilterPolicy.TIA_SAFE, sharedEvidence));
			assertEquals(std1, std1Again);
			assertEquals(tia1, tia1Again);
			assertEquals(2L, stdFirstCache.stats().builds());
			assertEquals(2L, stdFirstCache.stats().hits());

			// Direction 2: warm with TIA_SAFE first, then query STANDARD
			final ProbeMappingCache tiaFirstCache = new ProbeMappingCache();
			final ProbeMappingResult.Resolved tia2 = assertInstanceOf(
					ProbeMappingResult.Resolved.class, tiaFirstCache.resolve(
							classBytes, FilterPolicy.TIA_SAFE, sharedEvidence));
			assertEquals(FilterPolicy.TIA_SAFE, tia2.identity().filterPolicy());
			assertEquals(1L, tiaFirstCache.stats().builds());
			assertEquals(0L, tiaFirstCache.stats().hits());

			final ProbeMappingResult.Resolved std2 = assertInstanceOf(
					ProbeMappingResult.Resolved.class, tiaFirstCache.resolve(
							classBytes, FilterPolicy.STANDARD, sharedEvidence));
			assertEquals(FilterPolicy.STANDARD, std2.identity().filterPolicy());
			assertEquals(2L, tiaFirstCache.stats().builds());
			assertEquals(0L, tiaFirstCache.stats().hits());

			// Both directions yield identical results per policy
			assertEquals(std1, std2);
			assertEquals(tia1, tia2);
		}
	}

	@Test
	void tia_safe_enforces_probe_layout_fingerprint_and_identity_checks()
			throws IOException {
		final String className = "org/jacoco/tia/test/TiaSafeCollidingRecord";
		final byte[] layoutA = ProbeMappingCacheTest.generateTwoMethodClass(
				Opcodes.V21, className, true, new byte[8]);
		final byte[] layoutB = ProbeMappingCacheTest
				.forgeMatchingClassId(
						ProbeMappingCacheTest.generateTwoMethodClass(
								Opcodes.V21, className, false, new byte[8]),
						CRC64.classId(layoutA));

		final long sharedClassId = CRC64.classId(layoutA);
		final ProbeLayoutFingerprint fpA = ProbeLayoutFingerprint
				.compute(layoutA, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpB = ProbeLayoutFingerprint
				.compute(layoutB, EntryProbePolicy.NONE);
		assertNotEquals(fpA, fpB);

		final boolean[] hit1 = new boolean[] { false, true, false };
		final ProbeEvidence evA = ProbeEvidence.from(
				new ExecutionData(sharedClassId, className, hit1),
				EntryProbePolicy.NONE, fpA);
		final ProbeEvidence evB = ProbeEvidence.from(
				new ExecutionData(sharedClassId, className, hit1),
				EntryProbePolicy.NONE, fpB);

		final ProbeMappingCache cache = new ProbeMappingCache();

		// Warm with TIA_SAFE on layoutA
		final ProbeMappingResult.Resolved resA = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(layoutA, FilterPolicy.TIA_SAFE, evA));
		assertEquals(Set.of(new MethodId("alpha", "()I")), resA.hitMethods());

		// Cross-layout attempt under TIA_SAFE is rejected
		final ProbeMappingResult.Unavailable cross = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(layoutB, FilterPolicy.TIA_SAFE, evA));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				cross.reason());

		// Missing fingerprint under TIA_SAFE is rejected
		final ProbeMappingResult.Unavailable missing = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(layoutA, FilterPolicy.TIA_SAFE,
						ProbeEvidence.from(new ExecutionData(sharedClassId,
								className, hit1), EntryProbePolicy.NONE,
								null)));
		assertEquals(UnavailableReason.MISSING_LAYOUT_FINGERPRINT,
				missing.reason());

		// Matching layoutB fingerprint resolves beta() without reusing layoutA
		final ProbeMappingResult.Resolved resB = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(layoutB, FilterPolicy.TIA_SAFE, evB));
		assertEquals(Set.of(new MethodId("beta", "()I")), resB.hitMethods());
		assertEquals(2L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());

		// Java 8 / Java 9 header alias (same CRC64 Class ID) is also rejected
		// under TIA_SAFE when evidence fingerprint does not match
		final byte[] bytesV8 = ProbeMappingCacheTest.generateTwoMethodClass(
				Opcodes.V1_8, "org/jacoco/tia/test/TiaSafeHeaderAlias", true,
				null);
		final byte[] bytesV9 = bytesV8.clone();
		InstrSupport.setMajorVersion(Opcodes.V9, bytesV9);
		assertEquals(CRC64.classId(bytesV8), CRC64.classId(bytesV9));
		final ProbeLayoutFingerprint fpV8 = ProbeLayoutFingerprint
				.compute(bytesV8, EntryProbePolicy.NONE);
		final ProbeEvidence evV8 = ProbeEvidence.from(
				new ExecutionData(CRC64.classId(bytesV8),
						"org/jacoco/tia/test/TiaSafeHeaderAlias", hit1),
				EntryProbePolicy.NONE, fpV8);
		assertInstanceOf(ProbeMappingResult.Resolved.class,
				cache.resolve(bytesV8, FilterPolicy.TIA_SAFE, evV8));
		final ProbeMappingResult.Unavailable aliasMismatch = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(bytesV9, FilterPolicy.TIA_SAFE, evV8));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				aliasMismatch.reason());
	}

	@Test
	void tia_safe_preserves_tail_entry_probe_separation_for_generated_methods()
			throws IOException {
		final byte[] classBytes = ProbeMappingCacheTest
				.classBytesOf(TiaRecordFixture.class);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final ProbeCounter counter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = counter.getStandardCount();
		final int totalCount = counter.getCount();
		assertTrue(totalCount > stdCount);

		final ProbeMappingCache cache = new ProbeMappingCache();

		// Hit only tail probes -> enteredMethods populated, standard
		// hitMethods/hitLines remain empty even under TIA_SAFE
		final boolean[] tailOnly = new boolean[totalCount];
		Arrays.fill(tailOnly, stdCount, totalCount, true);
		final ProbeMappingResult.Resolved tailRes = resolve(cache, classBytes,
				FilterPolicy.TIA_SAFE, EntryProbePolicy.SELECTIVE, tailOnly);
		assertTrue(tailRes.entryEvidenceAvailable());
		assertTrue(tailRes.hitMethods().isEmpty());
		assertTrue(tailRes.hitLines().isEmpty());
		assertFalse(tailRes.enteredMethods().isEmpty());

		// Hit all standard probes and no tail probes -> TIA_SAFE retains record
		// generated methods while enteredMethods stays empty
		final boolean[] stdOnly = new boolean[totalCount];
		Arrays.fill(stdOnly, 0, stdCount, true);
		final ProbeMappingResult.Resolved stdRes = resolve(cache, classBytes,
				FilterPolicy.TIA_SAFE, EntryProbePolicy.SELECTIVE, stdOnly);
		assertTrue(stdRes.entryEvidenceAvailable());
		assertTrue(stdRes.enteredMethods().isEmpty());
		assertTrue(stdRes.hitMethods()
				.contains(new MethodId("toString", "()Ljava/lang/String;")));
		assertTrue(stdRes.hitMethods().contains(new MethodId("id", "()I")));
		assertEquals(1L, cache.stats().builds());
		assertEquals(1L, cache.stats().hits());
	}

	@Test
	void concurrent_mixed_standard_and_tia_safe_lookups_never_cross_contaminate()
			throws Exception {
		final byte[] recordBytes = generateAsmRecordFixture(
				"org/jacoco/tia/test/ConcurrentPolicyRecord");
		final boolean[] allHits = allTrueProbes(recordBytes);
		final long classId = CRC64.classId(recordBytes);
		final String className = "org/jacoco/tia/test/ConcurrentPolicyRecord";
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(recordBytes, EntryProbePolicy.NONE);
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(classId, className, allHits),
				EntryProbePolicy.NONE, fp);

		final Set<MethodId> expectedStdMethods = Set.of(
				new MethodId("<init>", "(ILjava/lang/String;)V"),
				new MethodId("custom", "()I"));
		final Set<Integer> expectedStdLines = Set.of(10, 20);
		final Set<MethodId> expectedTiaMethods = Set.of(
				new MethodId("<init>", "(ILjava/lang/String;)V"),
				new MethodId("id", "()I"),
				new MethodId("name", "()Ljava/lang/String;"),
				new MethodId("equals", "(Ljava/lang/Object;)Z"),
				new MethodId("hashCode", "()I"),
				new MethodId("toString", "()Ljava/lang/String;"),
				new MethodId("custom", "()I"));
		final Set<Integer> expectedTiaLines = Set.of(10, 11, 12, 13, 14, 15,
				20);

		final int threadCount = 16;
		final ExecutorService pool = Executors.newFixedThreadPool(threadCount);
		try {
			for (int round = 0; round < 10; round++) {
				final ProbeMappingCache cache = new ProbeMappingCache();
				final CyclicBarrier barrier = new CyclicBarrier(threadCount);
				final List<Future<Void>> futures = new ArrayList<>(threadCount);
				for (int t = 0; t < threadCount; t++) {
					final FilterPolicy policy = (t % 2 == 0)
							? FilterPolicy.STANDARD
							: FilterPolicy.TIA_SAFE;
					futures.add(pool.submit((Callable<Void>) () -> {
						barrier.await(10, TimeUnit.SECONDS);
						for (int rep = 0; rep < 5; rep++) {
							final ProbeMappingResult.Resolved res = assertInstanceOf(
									ProbeMappingResult.Resolved.class,
									cache.resolve(recordBytes, policy,
											evidence));
							assertEquals(policy, res.identity().filterPolicy());
							if (policy == FilterPolicy.STANDARD) {
								assertEquals(expectedStdMethods,
										res.hitMethods());
								assertEquals(expectedStdLines, res.hitLines());
							} else {
								assertEquals(expectedTiaMethods,
										res.hitMethods());
								assertEquals(expectedTiaLines, res.hitLines());
							}
						}
						return null;
					}));
				}
				for (final Future<Void> f : futures) {
					f.get(15, TimeUnit.SECONDS);
				}
				assertEquals(2L, cache.stats().builds());
				assertEquals(threadCount * 5L - 2L, cache.stats().hits());
			}
		} finally {
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
	}

	private static ProbeMappingResult.Resolved resolve(
			final ProbeMappingCache cache, final byte[] classBytes,
			final FilterPolicy filterPolicy,
			final EntryProbePolicy entryProbePolicy, final boolean[] probes) {
		final long classId = CRC64.classId(classBytes);
		final String className = InstrSupport.classReaderFor(classBytes)
				.getClassName();
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, entryProbePolicy);
		final ProbeEvidence evidence = ProbeEvidence.from(
				new ExecutionData(classId, className, probes), entryProbePolicy,
				fp);
		final ProbeMappingResult result = cache.resolve(classBytes,
				filterPolicy, evidence);
		final ProbeMappingResult.Resolved resolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class, result);
		assertEquals(filterPolicy, resolved.identity().filterPolicy());
		return resolved;
	}

	private static int standardProbeCount(final byte[] classBytes) {
		return ProbeCounter
				.count(InstrSupport.classReaderFor(classBytes),
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
	}

	private static boolean[] allTrueProbes(final byte[] classBytes) {
		final boolean[] probes = new boolean[standardProbeCount(classBytes)];
		Arrays.fill(probes, true);
		return probes;
	}

	/**
	 * Independently extracts the source line numbers present in each method's
	 * {@code LineNumberTable} directly via ASM, without using any cache code.
	 */
	private static Map<MethodId, Set<Integer>> extractMethodLinesFromBytecode(
			final byte[] classBytes) {
		final Map<MethodId, Set<Integer>> linesByMethod = new HashMap<>();
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		reader.accept(new ClassVisitor(InstrSupport.ASM_API_VERSION) {
			@Override
			public MethodVisitor visitMethod(final int access,
					final String name, final String descriptor,
					final String signature, final String[] exceptions) {
				final Set<Integer> lines = new HashSet<>();
				linesByMethod.put(new MethodId(name, descriptor), lines);
				return new MethodVisitor(InstrSupport.ASM_API_VERSION) {
					@Override
					public void visitLineNumber(final int line,
							final Label start) {
						lines.add(Integer.valueOf(line));
					}
				};
			}
		}, 0);
		return linesByMethod;
	}

	private static Set<Integer> unionLines(
			final Map<MethodId, Set<Integer>> linesByMethod,
			final Set<MethodId> methods) {
		final Set<Integer> result = new HashSet<>();
		for (final MethodId method : methods) {
			final Set<Integer> lines = linesByMethod.get(method);
			if (lines != null) {
				result.addAll(lines);
			}
		}
		return result;
	}

	static byte[] generateAsmRecordFixture(final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21,
				Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER,
				internalName, null, "java/lang/Record", null);
		cw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "id", "I", null,
				null).visitEnd();
		cw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "name",
				"Ljava/lang/String;", null, null).visitEnd();

		// <init>(ILjava/lang/String;)V at line 10
		final MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
				"(ILjava/lang/String;)V", null, null);
		init.visitCode();
		final Label lInit = new Label();
		init.visitLabel(lInit);
		init.visitLineNumber(10, lInit);
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Record",
				"<init>", "()V", false);
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitVarInsn(Opcodes.ILOAD, 1);
		init.visitFieldInsn(Opcodes.PUTFIELD, internalName, "id", "I");
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitVarInsn(Opcodes.ALOAD, 2);
		init.visitFieldInsn(Opcodes.PUTFIELD, internalName, "name",
				"Ljava/lang/String;");
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(2, 3);
		init.visitEnd();

		// id()I field accessor at line 11
		final MethodVisitor idAcc = cw.visitMethod(Opcodes.ACC_PUBLIC, "id",
				"()I", null, null);
		idAcc.visitCode();
		final Label lId = new Label();
		idAcc.visitLabel(lId);
		idAcc.visitLineNumber(11, lId);
		idAcc.visitVarInsn(Opcodes.ALOAD, 0);
		idAcc.visitFieldInsn(Opcodes.GETFIELD, internalName, "id", "I");
		idAcc.visitInsn(Opcodes.IRETURN);
		idAcc.visitMaxs(1, 1);
		idAcc.visitEnd();

		// name()Ljava/lang/String; field accessor at line 12
		final MethodVisitor nameAcc = cw.visitMethod(Opcodes.ACC_PUBLIC, "name",
				"()Ljava/lang/String;", null, null);
		nameAcc.visitCode();
		final Label lName = new Label();
		nameAcc.visitLabel(lName);
		nameAcc.visitLineNumber(12, lName);
		nameAcc.visitVarInsn(Opcodes.ALOAD, 0);
		nameAcc.visitFieldInsn(Opcodes.GETFIELD, internalName, "name",
				"Ljava/lang/String;");
		nameAcc.visitInsn(Opcodes.ARETURN);
		nameAcc.visitMaxs(1, 1);
		nameAcc.visitEnd();

		final Handle bootstrap = new Handle(Opcodes.H_INVOKESTATIC,
				"java/lang/runtime/ObjectMethods", "bootstrap",
				"(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;"
						+ "Ljava/lang/invoke/TypeDescriptor;Ljava/lang/Class;"
						+ "Ljava/lang/String;[Ljava/lang/invoke/MethodHandle;)"
						+ "Ljava/lang/Object;",
				false);
		final Type selfType = Type.getObjectType(internalName);

		// equals(Object)Z at line 13
		final MethodVisitor eq = cw.visitMethod(Opcodes.ACC_PUBLIC, "equals",
				"(Ljava/lang/Object;)Z", null, null);
		eq.visitCode();
		final Label lEq = new Label();
		eq.visitLabel(lEq);
		eq.visitLineNumber(13, lEq);
		eq.visitVarInsn(Opcodes.ALOAD, 0);
		eq.visitVarInsn(Opcodes.ALOAD, 1);
		eq.visitInvokeDynamicInsn("equals",
				"(L" + internalName + ";Ljava/lang/Object;)Z", bootstrap,
				selfType, "id;name");
		eq.visitInsn(Opcodes.IRETURN);
		eq.visitMaxs(2, 2);
		eq.visitEnd();

		// hashCode()I at line 14
		final MethodVisitor hc = cw.visitMethod(Opcodes.ACC_PUBLIC, "hashCode",
				"()I", null, null);
		hc.visitCode();
		final Label lHc = new Label();
		hc.visitLabel(lHc);
		hc.visitLineNumber(14, lHc);
		hc.visitVarInsn(Opcodes.ALOAD, 0);
		hc.visitInvokeDynamicInsn("hashCode", "(L" + internalName + ";)I",
				bootstrap, selfType, "id;name");
		hc.visitInsn(Opcodes.IRETURN);
		hc.visitMaxs(1, 1);
		hc.visitEnd();

		// toString()Ljava/lang/String; at line 15
		final MethodVisitor ts = cw.visitMethod(Opcodes.ACC_PUBLIC, "toString",
				"()Ljava/lang/String;", null, null);
		ts.visitCode();
		final Label lTs = new Label();
		ts.visitLabel(lTs);
		ts.visitLineNumber(15, lTs);
		ts.visitVarInsn(Opcodes.ALOAD, 0);
		ts.visitInvokeDynamicInsn("toString",
				"(L" + internalName + ";)Ljava/lang/String;", bootstrap,
				selfType, "id;name");
		ts.visitInsn(Opcodes.ARETURN);
		ts.visitMaxs(1, 1);
		ts.visitEnd();

		// custom()I at line 20
		final MethodVisitor custom = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"custom", "()I", null, null);
		custom.visitCode();
		final Label lCustom = new Label();
		custom.visitLabel(lCustom);
		custom.visitLineNumber(20, lCustom);
		custom.visitIntInsn(Opcodes.BIPUSH, 42);
		custom.visitInsn(Opcodes.IRETURN);
		custom.visitMaxs(1, 1);
		custom.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	static byte[] generateAsmEnumFixture(final String internalName,
			final boolean includeKotlinGetEntries) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21,
				Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_ENUM,
				internalName, null, "java/lang/Enum", null);
		if (includeKotlinGetEntries) {
			cw.visitSource("AsmKotlinEnumFixture.kt", null);
			cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();
		}

		// values()[L<self>; at line 11 -> filtered by EnumFilter
		final MethodVisitor values = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "values",
				"()[L" + internalName + ";", null, null);
		values.visitCode();
		final Label lValues = new Label();
		values.visitLabel(lValues);
		values.visitLineNumber(11, lValues);
		values.visitInsn(Opcodes.ICONST_0);
		values.visitTypeInsn(Opcodes.ANEWARRAY, internalName);
		values.visitInsn(Opcodes.ARETURN);
		values.visitMaxs(1, 0);
		values.visitEnd();

		// valueOf(String)L<self>; at line 12 -> filtered by EnumFilter
		final MethodVisitor valueOf = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "valueOf",
				"(Ljava/lang/String;)L" + internalName + ";", null, null);
		valueOf.visitCode();
		final Label lValueOf = new Label();
		valueOf.visitLabel(lValueOf);
		valueOf.visitLineNumber(12, lValueOf);
		valueOf.visitInsn(Opcodes.ACONST_NULL);
		valueOf.visitInsn(Opcodes.ARETURN);
		valueOf.visitMaxs(1, 1);
		valueOf.visitEnd();

		// <init>(String, int) at line 13 -> filtered by
		// EnumEmptyConstructorFilter
		final MethodVisitor init = cw.visitMethod(Opcodes.ACC_PRIVATE, "<init>",
				"(Ljava/lang/String;I)V", null, null);
		init.visitCode();
		final Label lInit = new Label();
		init.visitLabel(lInit);
		init.visitLineNumber(13, lInit);
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitVarInsn(Opcodes.ALOAD, 1);
		init.visitVarInsn(Opcodes.ILOAD, 2);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Enum", "<init>",
				"(Ljava/lang/String;I)V", false);
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(3, 3);
		init.visitEnd();

		// $values() is filtered by SyntheticFilter on Java enums and by
		// KotlinGeneratedFilter (missing line numbers) on Kotlin enums
		final MethodVisitor synthValues = cw.visitMethod(
				Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC
						| Opcodes.ACC_SYNTHETIC,
				"$values", "()[L" + internalName + ";", null, null);
		synthValues.visitCode();
		final Label lSynth = new Label();
		synthValues.visitLabel(lSynth);
		if (!includeKotlinGetEntries) {
			synthValues.visitLineNumber(14, lSynth);
		}
		synthValues.visitInsn(Opcodes.ICONST_0);
		synthValues.visitTypeInsn(Opcodes.ANEWARRAY, internalName);
		synthValues.visitInsn(Opcodes.ARETURN);
		synthValues.visitMaxs(1, 0);
		synthValues.visitEnd();

		if (includeKotlinGetEntries) {
			// getEntries()Lkotlin/enums/EnumEntries; at line 15 -> filtered by
			// KotlinEnumFilter
			final MethodVisitor getEntries = cw.visitMethod(
					Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "getEntries",
					"()Lkotlin/enums/EnumEntries;", null, null);
			getEntries.visitCode();
			final Label lEntries = new Label();
			getEntries.visitLabel(lEntries);
			getEntries.visitLineNumber(15, lEntries);
			getEntries.visitInsn(Opcodes.ACONST_NULL);
			getEntries.visitInsn(Opcodes.ARETURN);
			getEntries.visitMaxs(1, 0);
			getEntries.visitEnd();
		}

		// label()I at line 20 -> normal user method
		final MethodVisitor label = cw.visitMethod(Opcodes.ACC_PUBLIC, "label",
				"()I", null, null);
		label.visitCode();
		final Label lLabel = new Label();
		label.visitLabel(lLabel);
		label.visitLineNumber(20, lLabel);
		label.visitInsn(Opcodes.ICONST_1);
		label.visitInsn(Opcodes.IRETURN);
		label.visitMaxs(1, 1);
		label.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	static byte[] generateAsmGeneratedAndKotlinClass(
			final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("AsmGeneratedKotlinFixture.kt", null);
		cw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true).visitEnd();
		// Invisible class-level @Generated annotation
		cw.visitAnnotation("Ljavax/annotation/processing/Generated;", false)
				.visitEnd();

		// regular()I at line 10
		final MethodVisitor regular = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "regular", "()I", null,
				null);
		regular.visitCode();
		final Label lReg = new Label();
		regular.visitLabel(lReg);
		regular.visitLineNumber(10, lReg);
		regular.visitInsn(Opcodes.ICONST_1);
		regular.visitInsn(Opcodes.IRETURN);
		regular.visitMaxs(1, 0);
		regular.visitEnd();

		// annotated()I at line 20 with visible method-level @CustomGenerated
		final MethodVisitor annotated = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "annotated", "()I",
				null, null);
		annotated.visitAnnotation("Lorg/example/Outer$CustomGenerated;", true)
				.visitEnd();
		annotated.visitCode();
		final Label lAnn = new Label();
		annotated.visitLabel(lAnn);
		annotated.visitLineNumber(20, lAnn);
		annotated.visitInsn(Opcodes.ICONST_2);
		annotated.visitInsn(Opcodes.IRETURN);
		annotated.visitMaxs(1, 0);
		annotated.visitEnd();

		// staticBridge()I with BOTH @JvmStatic and @Generated -> must remain
		// filtered by KotlinJvmStaticFilter under TIA_SAFE. Note that kotlinc
		// emits GETSTATIC as the very first instruction of a @JvmStatic bridge
		// (matching KotlinJvmStaticFilter.isGetStaticCompanion), while placing
		// line 30 after GETSTATIC ensures KotlinGeneratedFilter does not filter
		// it for missing line numbers.
		final MethodVisitor bridge = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "staticBridge", "()I",
				null, null);
		bridge.visitAnnotation("Lkotlin/jvm/JvmStatic;", true).visitEnd();
		bridge.visitAnnotation("Llombok/Generated;", false).visitEnd();
		bridge.visitCode();
		bridge.visitFieldInsn(Opcodes.GETSTATIC, internalName, "Companion",
				"L" + internalName + "$Companion;");
		final Label lBridge = new Label();
		bridge.visitLabel(lBridge);
		bridge.visitLineNumber(30, lBridge);
		bridge.visitMethodInsn(Opcodes.INVOKEVIRTUAL,
				internalName + "$Companion", "staticBridge", "()I", false);
		bridge.visitInsn(Opcodes.IRETURN);
		bridge.visitMaxs(1, 0);
		bridge.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

}
