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
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.ProbeLayoutInfo;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.jacoco.core.runtime.IRuntime;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.SystemPropertiesRuntime;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Attribute;
import org.objectweb.asm.ByteVector;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Tests for resolving tail-appended method-entry probes in
 * {@link ProbeMappingCache} (issue #49): direct tail probe resolution,
 * separation from standard method/line/fragment coverage, standard-only
 * unavailability, layout isolation for equal Class IDs and Probe counts, and
 * independent standard-prefix verification before reuse.
 */
class EntryProbeMappingTest {

	static final class ImplicitExceptionTargets {

		int nullDeref(final String s) {
			return s.length();
		}

		int arrayBounds(final int[] arr) {
			return arr[5];
		}

		int divideByZero(final int a, final int b) {
			return a / b;
		}

		String failedCast(final Object obj) {
			return (String) obj;
		}

		int firstLineCalleeFail(final String s) {
			return throwingCallee(s);
		}

		private static int throwingCallee(final String s) {
			return s.length();
		}

		int normalBranch(final int x) {
			if (x > 0) {
				return x + 1;
			}
			return -x;
		}
	}

	static final class ClinitFailureTarget {
		static final int VALUE = trigger();

		private static int trigger() {
			throw new IllegalStateException("clinit-boom");
		}
	}

	public static class ConstructorFailureBase {
		final int len;

		public ConstructorFailureBase(final int len) {
			this.len = len;
		}
	}

	static final class ConstructorFailureTarget extends ConstructorFailureBase {
		ConstructorFailureTarget(final String s) {
			super(s.length());
		}
	}

	interface Java8InterfaceFixture {
		void abstractFirst();

		default int defaultMethod(final String s) {
			return s.length();
		}

		void abstractMiddle();

		static int staticConstant() {
			return 99;
		}

		static int staticMethod(final int[] arr) {
			return arr[0];
		}
	}

	interface Java11InterfaceFixture {
		void abstractMethod();

		default int callPrivate(final String s) {
			return privateHelper(s);
		}

		private int privateHelper(final String s) {
			return s.length();
		}
	}

	abstract static class InterleavedAbstractAndNativeFixture {
		abstract void abstractOne();

		native void nativeOne();

		int skippedConst() {
			return 1;
		}

		int concreteOne(final int x) {
			return x + 1;
		}

		abstract void abstractTwo();

		native int nativeTwo(int x);

		int concreteTwo(final int x) {
			return x * 2;
		}
	}

	@Test
	void end_to_end_implicit_exceptions_resolve_directly_to_entered_methods_without_line_or_method_hits()
			throws Exception {
		final byte[] withLines = ProbeMappingCacheTest
				.classBytesOf(ImplicitExceptionTargets.class);
		final byte[] withoutLines = stripLineNumbers(withLines);

		verifyImplicitExceptionsForBytes(withLines, true);
		verifyImplicitExceptionsForBytes(withoutLines, false);
	}

	private static void verifyImplicitExceptionsForBytes(
			final byte[] originalBytes, final boolean hasLineNumbers)
			throws Exception {
		final ClassReader reader = InstrSupport.classReaderFor(originalBytes);
		final String internalName = reader.getClassName();
		final long classId = CRC64.classId(originalBytes);

		final RuntimeData runtimeData = new RuntimeData();
		final IRuntime runtime = new SystemPropertiesRuntime();
		runtime.startup(runtimeData);
		try {
			final Instrumenter instrumenter = new Instrumenter(runtime);
			instrumenter.setEntryProbes(true);
			final AtomicReference<ProbeLayoutInfo> observedLayout = new AtomicReference<>();
			instrumenter.setProbeLayoutObserver(observedLayout::set);
			final byte[] instrumented = instrumenter.instrument(originalBytes,
					internalName + ".class");

			final ProbeLayoutInfo layoutInfo = observedLayout.get();
			assertNotNull(layoutInfo);
			final ProbeLayoutFingerprint expectedFp = ProbeLayoutFingerprint
					.compute(originalBytes, EntryProbePolicy.SELECTIVE);
			assertEquals(expectedFp.version(),
					layoutInfo.getFingerprintVersion());
			assertEquals(expectedFp.value(), layoutInfo.getFingerprint());

			final ProbeLayoutFingerprint runtimeFp = new ProbeLayoutFingerprint(
					layoutInfo.getFingerprintVersion(),
					layoutInfo.getFingerprint());

			final ChildFirstDefiningClassLoader loader = new ChildFirstDefiningClassLoader(
					EntryProbeMappingTest.class.getClassLoader());
			loader.register(internalName, instrumented);
			final Class<?> loaded = loader
					.loadClass(internalName.replace('/', '.'));
			final var ctor = loaded.getDeclaredConstructor();
			ctor.setAccessible(true);
			final Object instance = ctor.newInstance();
			runtimeData.reset();

			final ProbeMappingCache cache = new ProbeMappingCache();

			// 1. Null dereference
			assertImplicitExceptionEntry(runtimeData, cache, originalBytes,
					classId, runtimeFp, loaded, instance, "nullDeref",
					new Class<?>[] { String.class }, new Object[] { null },
					NullPointerException.class,
					new MethodId("nullDeref", "(Ljava/lang/String;)I"),
					hasLineNumbers);

			// 2. Array bounds
			assertImplicitExceptionEntry(runtimeData, cache, originalBytes,
					classId, runtimeFp, loaded, instance, "arrayBounds",
					new Class<?>[] { int[].class }, new Object[] { new int[0] },
					ArrayIndexOutOfBoundsException.class,
					new MethodId("arrayBounds", "([I)I"), hasLineNumbers);

			// 3. Division by zero
			assertImplicitExceptionEntry(runtimeData, cache, originalBytes,
					classId, runtimeFp, loaded, instance, "divideByZero",
					new Class<?>[] { int.class, int.class },
					new Object[] { 10, 0 }, ArithmeticException.class,
					new MethodId("divideByZero", "(II)I"), hasLineNumbers);

			// 4. Failed cast
			assertImplicitExceptionEntry(runtimeData, cache, originalBytes,
					classId, runtimeFp, loaded, instance, "failedCast",
					new Class<?>[] { Object.class },
					new Object[] { Integer.valueOf(5) },
					ClassCastException.class,
					new MethodId("failedCast",
							"(Ljava/lang/Object;)Ljava/lang/String;"),
					hasLineNumbers);

			// 5. First-line callee failure (both caller and callee throw
			// implicitly before any standard probe executes)
			final Method calleeCaller = loaded
					.getDeclaredMethod("firstLineCalleeFail", String.class);
			calleeCaller.setAccessible(true);
			try {
				calleeCaller.invoke(instance, new Object[] { null });
				fail("Expected NullPointerException");
			} catch (final InvocationTargetException e) {
				assertInstanceOf(NullPointerException.class, e.getCause());
			}
			final ExecutionData calleeData = collectSingleClass(runtimeData,
					classId);
			final ProbeMappingResult.Resolved calleeRes = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					cache.resolve(originalBytes, FilterPolicy.STANDARD,
							ProbeEvidence.from(calleeData,
									EntryProbePolicy.SELECTIVE, runtimeFp)));
			assertTrue(calleeRes.entryEvidenceAvailable());
			assertEquals(Set.of(
					new MethodId("firstLineCalleeFail",
							"(Ljava/lang/String;)I"),
					new MethodId("throwingCallee", "(Ljava/lang/String;)I")),
					calleeRes.enteredMethods());
			assertTrue(calleeRes.hitMethods().isEmpty());
			assertTrue(calleeRes.hitLines().isEmpty());
			assertTrue(calleeRes.hitFragments().isEmpty());

			// Normal call still records standard hits AND entry hit
			final Method normalBranch = loaded.getDeclaredMethod("normalBranch",
					int.class);
			normalBranch.setAccessible(true);
			assertEquals(6, normalBranch.invoke(instance, 5));
			final ExecutionData normalData = collectSingleClass(runtimeData,
					classId);
			final ProbeMappingResult.Resolved normalRes = assertInstanceOf(
					ProbeMappingResult.Resolved.class,
					cache.resolve(originalBytes, FilterPolicy.STANDARD,
							ProbeEvidence.from(normalData,
									EntryProbePolicy.SELECTIVE, runtimeFp)));
			final MethodId normalId = new MethodId("normalBranch", "(I)I");
			assertTrue(normalRes.entryEvidenceAvailable());
			assertEquals(Set.of(normalId), normalRes.hitMethods());
			assertEquals(Set.of(normalId), normalRes.enteredMethods());
			if (hasLineNumbers) {
				assertFalse(normalRes.hitLines().isEmpty());
			} else {
				assertTrue(normalRes.hitLines().isEmpty());
			}

			// Single build reused across all lookups
			assertEquals(1L, cache.stats().builds());
			assertEquals(5L, cache.stats().hits());
		} finally {
			runtime.shutdown();
		}
	}

	private static void assertImplicitExceptionEntry(
			final RuntimeData runtimeData, final ProbeMappingCache cache,
			final byte[] originalBytes, final long classId,
			final ProbeLayoutFingerprint runtimeFp, final Class<?> loaded,
			final Object instance, final String methodName,
			final Class<?>[] paramTypes, final Object[] args,
			final Class<? extends Throwable> expectedException,
			final MethodId expectedMethodId, final boolean hasLineNumbers)
			throws Exception {
		final Method m = loaded.getDeclaredMethod(methodName, paramTypes);
		m.setAccessible(true);
		try {
			m.invoke(instance, args);
			fail("Expected " + expectedException.getName() + " from "
					+ methodName);
		} catch (final InvocationTargetException e) {
			assertTrue(expectedException.isInstance(e.getCause()),
					"Unexpected cause for " + methodName + ": " + e.getCause());
		}

		final ExecutionData execData = collectSingleClass(runtimeData, classId);
		final ProbeMappingResult.Resolved resolved = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(originalBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(execData, EntryProbePolicy.SELECTIVE,
								runtimeFp)));
		assertTrue(resolved.entryEvidenceAvailable(),
				"Entry evidence must be available for " + methodName);
		assertEquals(Set.of(expectedMethodId), resolved.enteredMethods(),
				"Expected direct entry resolution for " + methodName);
		assertTrue(resolved.hitMethods().isEmpty(),
				"Entry-only hit must not appear in hitMethods for "
						+ methodName);
		assertTrue(resolved.hitLines().isEmpty(),
				"Entry-only hit must never imply a covered line (hasLines="
						+ hasLineNumbers + ") for " + methodName);
		assertTrue(resolved.hitFragments().isEmpty(),
				"Entry-only hit must never imply a Kotlin fragment for "
						+ methodName);
	}

	@Test
	void constructors_clinit_interfaces_and_interleaved_abstract_native_methods_resolve_tail_ids_directly()
			throws Exception {
		// 1. <clinit> throwing before any standard probe
		{
			final byte[] clinitBytes = ProbeMappingCacheTest
					.classBytesOf(ClinitFailureTarget.class);
			final String internalName = InstrSupport.classReaderFor(clinitBytes)
					.getClassName();
			final long classId = CRC64.classId(clinitBytes);
			final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
					.compute(clinitBytes, EntryProbePolicy.SELECTIVE);

			final RuntimeData data = new RuntimeData();
			final IRuntime runtime = new SystemPropertiesRuntime();
			runtime.startup(data);
			try {
				final Instrumenter instrumenter = new Instrumenter(runtime);
				instrumenter.setEntryProbes(true);
				final byte[] instrumented = instrumenter.instrument(clinitBytes,
						internalName + ".class");
				final ChildFirstDefiningClassLoader loader = new ChildFirstDefiningClassLoader(
						EntryProbeMappingTest.class.getClassLoader());
				loader.register(internalName, instrumented);
				final Class<?> loaded = loader
						.loadClass(internalName.replace('/', '.'));
				final var valueField = loaded.getDeclaredField("VALUE");
				valueField.setAccessible(true);
				assertThrows(ExceptionInInitializerError.class,
						() -> valueField.get(null));

				final ExecutionData exec = collectSingleClass(data, classId);
				final ProbeMappingCache cache = new ProbeMappingCache();
				final ProbeMappingResult.Resolved resolved = assertInstanceOf(
						ProbeMappingResult.Resolved.class,
						cache.resolve(clinitBytes, FilterPolicy.STANDARD,
								ProbeEvidence.from(exec,
										EntryProbePolicy.SELECTIVE, fp)));
				assertTrue(resolved.entryEvidenceAvailable());
				assertTrue(resolved.enteredMethods()
						.contains(new MethodId("<clinit>", "()V")));
				assertFalse(resolved.hitMethods()
						.contains(new MethodId("<clinit>", "()V")));
			} finally {
				runtime.shutdown();
			}
		}

		// 2. Constructor throwing implicit NPE before standard probe
		{
			final byte[] ctorBytes = ProbeMappingCacheTest
					.classBytesOf(ConstructorFailureTarget.class);
			final String internalName = InstrSupport.classReaderFor(ctorBytes)
					.getClassName();
			final long classId = CRC64.classId(ctorBytes);
			final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
					.compute(ctorBytes, EntryProbePolicy.SELECTIVE);

			final RuntimeData data = new RuntimeData();
			final IRuntime runtime = new SystemPropertiesRuntime();
			runtime.startup(data);
			try {
				final Instrumenter instrumenter = new Instrumenter(runtime);
				instrumenter.setEntryProbes(true);
				final byte[] instrumented = instrumenter.instrument(ctorBytes,
						internalName + ".class");
				final ChildFirstDefiningClassLoader loader = new ChildFirstDefiningClassLoader(
						EntryProbeMappingTest.class.getClassLoader());
				loader.register(internalName, instrumented);
				final Class<?> loaded = loader
						.loadClass(internalName.replace('/', '.'));
				final var ctor = loaded.getDeclaredConstructor(String.class);
				ctor.setAccessible(true);
				final InvocationTargetException ex = assertThrows(
						InvocationTargetException.class,
						() -> ctor.newInstance(new Object[] { null }));
				assertInstanceOf(NullPointerException.class, ex.getCause());

				final ExecutionData exec = collectSingleClass(data, classId);
				final ProbeMappingCache cache = new ProbeMappingCache();
				final ProbeMappingResult.Resolved resolved = assertInstanceOf(
						ProbeMappingResult.Resolved.class,
						cache.resolve(ctorBytes, FilterPolicy.STANDARD,
								ProbeEvidence.from(exec,
										EntryProbePolicy.SELECTIVE, fp)));
				assertTrue(resolved.entryEvidenceAvailable());
				assertEquals(
						Set.of(new MethodId("<init>", "(Ljava/lang/String;)V")),
						resolved.enteredMethods());
				assertTrue(resolved.hitMethods().isEmpty());
				assertTrue(resolved.hitLines().isEmpty());
			} finally {
				runtime.shutdown();
			}
		}

		// 3. Java 8 and Java 11 interfaces + interleaved abstract/native/const
		assertExactTailOrder(
				ProbeMappingCacheTest.classBytesOf(Java8InterfaceFixture.class),
				List.of(new MethodId("defaultMethod", "(Ljava/lang/String;)I"),
						new MethodId("staticMethod", "([I)I")));
		assertExactTailOrder(
				ProbeMappingCacheTest
						.classBytesOf(Java11InterfaceFixture.class),
				List.of(new MethodId("callPrivate", "(Ljava/lang/String;)I"),
						new MethodId("privateHelper",
								"(Ljava/lang/String;)I")));
		assertExactTailOrder(
				ProbeMappingCacheTest.classBytesOf(
						InterleavedAbstractAndNativeFixture.class),
				List.of(new MethodId("<init>", "()V"),
						new MethodId("concreteOne", "(I)I"),
						new MethodId("concreteTwo", "(I)I")));
	}

	private static void assertExactTailOrder(final byte[] classBytes,
			final List<MethodId> expectedTailMethods) {
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final long classId = CRC64.classId(classBytes);
		final ProbeCounter counter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = counter.getStandardCount();
		final int entryCount = counter.getEntryCount();
		final int totalCount = counter.getCount();
		assertEquals(expectedTailMethods.size(), entryCount,
				"Unexpected tail count for " + className);

		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		for (int slot = 0; slot < entryCount; slot++) {
			final boolean[] probes = new boolean[totalCount];
			probes[stdCount + slot] = true;
			for (final FilterPolicy filterPolicy : FilterPolicy.values()) {
				final ProbeMappingResult.Resolved resolved = assertInstanceOf(
						ProbeMappingResult.Resolved.class,
						cache.resolve(classBytes, filterPolicy,
								ProbeEvidence.from(
										new ExecutionData(classId, className,
												probes),
										EntryProbePolicy.SELECTIVE, fp)));
				assertTrue(resolved.entryEvidenceAvailable());
				assertEquals(Set.of(expectedTailMethods.get(slot)),
						resolved.enteredMethods(),
						"Tail slot " + slot + " in " + className);
				assertTrue(resolved.hitMethods().isEmpty(),
						"Tail hit leaked into hitMethods for " + className);
				assertTrue(resolved.hitLines().isEmpty(),
						"Tail hit leaked into hitLines for " + className);
				assertTrue(resolved.hitFragments().isEmpty(),
						"Tail hit leaked into hitFragments for " + className);
			}
		}
	}

	@Test
	void standard_only_layout_reports_entry_evidence_unavailable_distinct_from_zero_entries()
			throws IOException {
		final byte[] classBytes = ProbeMappingCacheTest
				.classBytesOf(ImplicitExceptionTargets.class);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final long classId = CRC64.classId(classBytes);

		final int stdCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final int selectiveCount = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		assertTrue(selectiveCount > stdCount);

		final ProbeLayoutFingerprint fpNone = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpSelective = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		// Standard-only with zero hits: unavailable, not zero entries
		final ProbeMappingResult.Resolved noneZero = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className,
										new boolean[stdCount]),
								EntryProbePolicy.NONE, fpNone)));
		assertFalse(noneZero.entryEvidenceAvailable());
		assertTrue(noneZero.enteredMethods().isEmpty());

		// Standard-only with all standard probes hit: STILL unavailable
		final boolean[] allStd = new boolean[stdCount];
		Arrays.fill(allStd, true);
		final ProbeMappingResult.Resolved noneAllStd = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className, allStd),
								EntryProbePolicy.NONE, fpNone)));
		assertFalse(noneAllStd.entryEvidenceAvailable());
		assertTrue(noneAllStd.enteredMethods().isEmpty());
		assertFalse(noneAllStd.hitMethods().isEmpty());

		// SELECTIVE with zero hits: available == true and enteredMethods empty
		final ProbeMappingResult.Resolved selectiveZero = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className,
										new boolean[selectiveCount]),
								EntryProbePolicy.SELECTIVE, fpSelective)));
		assertTrue(selectiveZero.entryEvidenceAvailable());
		assertTrue(selectiveZero.enteredMethods().isEmpty());
		assertNotEquals(noneZero, selectiveZero);

		// SELECTIVE with all standard hits and zero tail hits: available ==
		// true
		final boolean[] selectiveStdOnly = new boolean[selectiveCount];
		Arrays.fill(selectiveStdOnly, 0, stdCount, true);
		final ProbeMappingResult.Resolved selectiveAllStdNoTail = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className,
										selectiveStdOnly),
								EntryProbePolicy.SELECTIVE, fpSelective)));
		assertTrue(selectiveAllStdNoTail.entryEvidenceAvailable());
		assertTrue(selectiveAllStdNoTail.enteredMethods().isEmpty());
		assertEquals(noneAllStd.hitMethods(),
				selectiveAllStdNoTail.hitMethods());
		assertEquals(noneAllStd.hitLines(), selectiveAllStdNoTail.hitLines());
		assertNotEquals(noneAllStd, selectiveAllStdNoTail);

		// Class where SELECTIVE skips all methods (M_entry == 0): no tail is
		// present, so entryEvidenceAvailable must be false
		final byte[] skippedOnlyBytes = generateAllSkippedClass(
				"org/jacoco/tia/test/AllSkippedStaticOnly");
		final long skippedId = CRC64.classId(skippedOnlyBytes);
		final ProbeCounter skippedCounter = ProbeCounter.count(
				InstrSupport.classReaderFor(skippedOnlyBytes),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		assertTrue(skippedCounter.getStandardCount() > 0);
		assertEquals(0, skippedCounter.getEntryCount());
		final ProbeLayoutFingerprint fpSkippedSelective = ProbeLayoutFingerprint
				.compute(skippedOnlyBytes, EntryProbePolicy.SELECTIVE);
		final ProbeMappingResult.Resolved skippedRes = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(skippedOnlyBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(new ExecutionData(skippedId,
								"org/jacoco/tia/test/AllSkippedStaticOnly",
								new boolean[skippedCounter.getCount()]),
								EntryProbePolicy.SELECTIVE,
								fpSkippedSelective)));
		assertFalse(skippedRes.entryEvidenceAvailable());
		assertTrue(skippedRes.enteredMethods().isEmpty());
	}

	@Test
	void entry_policy_and_fingerprint_prevent_reuse_for_equal_class_id_and_probe_count()
			throws IOException {
		// Case 1: Same class bytes, M_entry == 0 under SELECTIVE so NONE and
		// SELECTIVE have identical Class ID, class name, and Probe count
		final String skippedName = "org/jacoco/tia/test/EqualCountPolicySample";
		final byte[] skippedBytes = generateAllSkippedClass(skippedName);
		final long skippedId = CRC64.classId(skippedBytes);
		final int countNone = ProbeCounter
				.count(InstrSupport.classReaderFor(skippedBytes),
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final int countSelective = ProbeCounter.count(
				InstrSupport.classReaderFor(skippedBytes),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		assertEquals(countNone, countSelective);
		assertTrue(countNone > 0);

		final ProbeLayoutFingerprint fpNone = ProbeLayoutFingerprint
				.compute(skippedBytes, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpSelective = ProbeLayoutFingerprint
				.compute(skippedBytes, EntryProbePolicy.SELECTIVE);
		assertNotEquals(fpNone, fpSelective);

		final ProbeMappingCache policyCache = new ProbeMappingCache();
		final ProbeMappingResult.Resolved rNone = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				policyCache.resolve(skippedBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(skippedId, skippedName,
										new boolean[countNone]),
								EntryProbePolicy.NONE, fpNone)));
		assertEquals(EntryProbePolicy.NONE,
				rNone.identity().entryProbePolicy());
		assertEquals(1L, policyCache.stats().builds());
		assertEquals(0L, policyCache.stats().hits());

		// Cross-policy fingerprint mismatch must be rejected
		final ProbeMappingResult.Unavailable wrongPolicyFp = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				policyCache.resolve(skippedBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(skippedId, skippedName,
										new boolean[countSelective]),
								EntryProbePolicy.SELECTIVE, fpNone)));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				wrongPolicyFp.reason());
		assertEquals(0L, policyCache.stats().hits());

		// Valid SELECTIVE lookup must NOT reuse the full NONE entry (hits == 0,
		// builds == 2), though its verified standard prefix is reused
		final ProbeMappingResult.Resolved rSelective = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				policyCache.resolve(skippedBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(skippedId, skippedName,
										new boolean[countSelective]),
								EntryProbePolicy.SELECTIVE, fpSelective)));
		assertEquals(EntryProbePolicy.SELECTIVE,
				rSelective.identity().entryProbePolicy());
		assertEquals(2L, policyCache.stats().builds());
		assertEquals(0L, policyCache.stats().hits());
		assertEquals(1L, policyCache.stats().standardPrefixReuses());

		// Case 2: Swapped tail probe meanings with equal Class ID, class name,
		// EntryProbePolicy.SELECTIVE, N_std, M_entry, and total Probe count
		final String swappedName = "org/jacoco/tia/test/SwappedTailSameCount";
		final byte[] layoutA = generateSwappedEligibleClass(swappedName, true,
				new byte[8]);
		final byte[] layoutB = ProbeMappingCacheTest.forgeMatchingClassId(
				generateSwappedEligibleClass(swappedName, false, new byte[8]),
				CRC64.classId(layoutA));
		final long swappedClassId = CRC64.classId(layoutA);
		assertEquals(swappedClassId, CRC64.classId(layoutB));

		final ProbeCounter cntA = ProbeCounter.count(
				InstrSupport.classReaderFor(layoutA),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final ProbeCounter cntB = ProbeCounter.count(
				InstrSupport.classReaderFor(layoutB),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		assertEquals(cntA.getStandardCount(), cntB.getStandardCount());
		assertEquals(cntA.getEntryCount(), cntB.getEntryCount());
		assertEquals(2, cntA.getEntryCount());
		assertEquals(cntA.getCount(), cntB.getCount());

		final ProbeLayoutFingerprint fpA = ProbeLayoutFingerprint
				.compute(layoutA, EntryProbePolicy.SELECTIVE);
		final ProbeLayoutFingerprint fpB = ProbeLayoutFingerprint
				.compute(layoutB, EntryProbePolicy.SELECTIVE);
		assertNotEquals(fpA, fpB);

		final boolean[] firstTailHit = new boolean[cntA.getCount()];
		firstTailHit[cntA.getStandardCount()] = true;

		final ProbeMappingCache swappedCache = new ProbeMappingCache();
		final ProbeMappingResult.Resolved resA = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				swappedCache.resolve(layoutA, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(swappedClassId, swappedName,
										firstTailHit),
								EntryProbePolicy.SELECTIVE, fpA)));
		assertEquals(Set.of(new MethodId("alpha", "(I)I")),
				resA.enteredMethods());

		// Cross-layout attempt: layoutB bytes with layoutA fingerprint fails
		final ProbeMappingResult.Unavailable crossSwapped = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				swappedCache.resolve(layoutB, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(swappedClassId, swappedName,
										firstTailHit),
								EntryProbePolicy.SELECTIVE, fpA)));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				crossSwapped.reason());

		// Valid layoutB lookup resolves to beta, never reuses layoutA or its
		// standard prefix
		final ProbeMappingResult.Resolved resB = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				swappedCache.resolve(layoutB, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(swappedClassId, swappedName,
										firstTailHit),
								EntryProbePolicy.SELECTIVE, fpB)));
		assertEquals(Set.of(new MethodId("beta", "(I)I")),
				resB.enteredMethods());
		assertEquals(2L, swappedCache.stats().builds());
		assertEquals(0L, swappedCache.stats().hits());
		assertEquals(0L, swappedCache.stats().standardPrefixReuses());

		// Case 3: Shifted (N_std, M_entry) split with equal Class ID, class
		// name, EntryProbePolicy.SELECTIVE, and equal total Probe count
		// Layout 1: (N_std = 3, M_entry = 2) -> total 5
		// Layout 2: (N_std = 2, M_entry = 3) -> total 5
		final String splitName = "org/jacoco/tia/test/ShiftedSplitSameCount";
		final byte[] splitA = generateSplitLayoutClass(splitName, true,
				new byte[8]);
		final byte[] splitB = ProbeMappingCacheTest.forgeMatchingClassId(
				generateSplitLayoutClass(splitName, false, new byte[8]),
				CRC64.classId(splitA));
		final long splitClassId = CRC64.classId(splitA);
		assertEquals(splitClassId, CRC64.classId(splitB));

		final ProbeCounter splitCntA = ProbeCounter.count(
				InstrSupport.classReaderFor(splitA),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final ProbeCounter splitCntB = ProbeCounter.count(
				InstrSupport.classReaderFor(splitB),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		assertEquals(3, splitCntA.getStandardCount());
		assertEquals(2, splitCntA.getEntryCount());
		assertEquals(2, splitCntB.getStandardCount());
		assertEquals(3, splitCntB.getEntryCount());
		assertEquals(splitCntA.getCount(), splitCntB.getCount());

		final ProbeLayoutFingerprint fpSplitA = ProbeLayoutFingerprint
				.compute(splitA, EntryProbePolicy.SELECTIVE);
		final ProbeLayoutFingerprint fpSplitB = ProbeLayoutFingerprint
				.compute(splitB, EntryProbePolicy.SELECTIVE);
		assertNotEquals(fpSplitA, fpSplitB);

		// Probe ID 2 is a STANDARD probe in splitA and a TAIL probe in splitB!
		final boolean[] probe2Hit = new boolean[] { false, false, true, false,
				false };
		final ProbeMappingCache splitCache = new ProbeMappingCache();

		final ProbeMappingResult.Resolved splitResA = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				splitCache.resolve(splitA, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(splitClassId, splitName,
										probe2Hit),
								EntryProbePolicy.SELECTIVE, fpSplitA)));
		assertFalse(splitResA.hitMethods().isEmpty());
		assertTrue(splitResA.enteredMethods().isEmpty());

		final ProbeMappingResult.Unavailable crossSplit = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				splitCache.resolve(splitB, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(splitClassId, splitName,
										probe2Hit),
								EntryProbePolicy.SELECTIVE, fpSplitA)));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				crossSplit.reason());

		final ProbeMappingResult.Resolved splitResB = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				splitCache.resolve(splitB, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(splitClassId, splitName,
										probe2Hit),
								EntryProbePolicy.SELECTIVE, fpSplitB)));
		assertTrue(splitResB.hitMethods().isEmpty());
		assertEquals(1, splitResB.enteredMethods().size());
		assertEquals(2L, splitCache.stats().builds());
		assertEquals(0L, splitCache.stats().hits());
		assertEquals(0L, splitCache.stats().standardPrefixReuses());

		// Case 4: Java 8 vs Java 9 header alias under SELECTIVE
		final byte[] v8Bytes = generateSwappedEligibleClass(Opcodes.V1_8,
				"org/jacoco/tia/test/SelectiveHeaderAlias", true, null);
		final byte[] v9Bytes = v8Bytes.clone();
		InstrSupport.setMajorVersion(Opcodes.V9, v9Bytes);
		assertEquals(CRC64.classId(v8Bytes), CRC64.classId(v9Bytes));

		final ProbeLayoutFingerprint fpV8 = ProbeLayoutFingerprint
				.compute(v8Bytes, EntryProbePolicy.SELECTIVE);
		final ProbeLayoutFingerprint fpV9 = ProbeLayoutFingerprint
				.compute(v9Bytes, EntryProbePolicy.SELECTIVE);
		assertNotEquals(fpV8, fpV9);

		final int aliasTotal = ProbeCounter.count(
				InstrSupport.classReaderFor(v8Bytes),
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		final ProbeMappingCache aliasCache = new ProbeMappingCache();
		assertInstanceOf(ProbeMappingResult.Resolved.class, aliasCache.resolve(
				v8Bytes, FilterPolicy.STANDARD,
				ProbeEvidence.from(
						new ExecutionData(CRC64.classId(v8Bytes),
								"org/jacoco/tia/test/SelectiveHeaderAlias",
								new boolean[aliasTotal]),
						EntryProbePolicy.SELECTIVE, fpV8)));
		final ProbeMappingResult.Unavailable aliasCross = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				aliasCache.resolve(v9Bytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(new ExecutionData(
								CRC64.classId(v9Bytes),
								"org/jacoco/tia/test/SelectiveHeaderAlias",
								new boolean[aliasTotal]),
								EntryProbePolicy.SELECTIVE, fpV8)));
		assertEquals(UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
				aliasCross.reason());
		assertInstanceOf(ProbeMappingResult.Resolved.class, aliasCache.resolve(
				v9Bytes, FilterPolicy.STANDARD,
				ProbeEvidence.from(
						new ExecutionData(CRC64.classId(v9Bytes),
								"org/jacoco/tia/test/SelectiveHeaderAlias",
								new boolean[aliasTotal]),
						EntryProbePolicy.SELECTIVE, fpV9)));
		assertEquals(2L, aliasCache.stats().builds());
		assertEquals(0L, aliasCache.stats().hits());
		assertEquals(0L, aliasCache.stats().standardPrefixReuses());
	}

	@Test
	void shared_standard_prefix_is_verified_independently_before_reuse_in_both_directions()
			throws IOException {
		final byte[] classBytes = ProbeMappingCacheTest
				.classBytesOf(ImplicitExceptionTargets.class);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final long classId = CRC64.classId(classBytes);
		final ProbeCounter counter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = counter.getStandardCount();
		final int totalCount = counter.getCount();

		// Public independent verification confirms standard prefix parity
		assertTrue(ProbeLayoutFingerprint.hasCompatibleStandardPrefix(
				classBytes, EntryProbePolicy.NONE, classBytes,
				EntryProbePolicy.SELECTIVE));
		assertTrue(ProbeLayoutFingerprint.hasCompatibleStandardPrefix(
				classBytes, EntryProbePolicy.SELECTIVE, classBytes,
				EntryProbePolicy.NONE));

		final ProbeLayoutFingerprint fpNone = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpSelective = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);

		// Direction 1: NONE warmed first -> SELECTIVE verifies and reuses
		// standard prefix while building its own full ClassProbeMap entry
		final ProbeMappingCache forwardCache = new ProbeMappingCache();
		final boolean[] stdHit = new boolean[stdCount];
		stdHit[0] = true;
		final ProbeMappingResult.Resolved noneFirst = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				forwardCache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className, stdHit),
								EntryProbePolicy.NONE, fpNone)));
		assertFalse(noneFirst.entryEvidenceAvailable());
		assertEquals(1L, forwardCache.stats().builds());
		assertEquals(0L, forwardCache.stats().hits());
		assertEquals(0L, forwardCache.stats().standardPrefixReuses());

		final boolean[] selectiveHit = new boolean[totalCount];
		selectiveHit[0] = true;
		selectiveHit[stdCount] = true;
		final ProbeMappingResult.Resolved selectiveSecond = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				forwardCache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className,
										selectiveHit),
								EntryProbePolicy.SELECTIVE, fpSelective)));
		assertTrue(selectiveSecond.entryEvidenceAvailable());
		assertEquals(noneFirst.hitMethods(), selectiveSecond.hitMethods());
		assertEquals(noneFirst.hitLines(), selectiveSecond.hitLines());
		assertEquals(1, selectiveSecond.enteredMethods().size());
		assertEquals(2L, forwardCache.stats().builds());
		assertEquals(0L, forwardCache.stats().hits());
		assertEquals(1L, forwardCache.stats().standardPrefixReuses());

		// FilterPolicy isolation: TIA_SAFE must NOT reuse STANDARD prefix
		final ProbeMappingResult.Resolved tiaSafeNone = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				forwardCache.resolve(classBytes, FilterPolicy.TIA_SAFE,
						ProbeEvidence.from(
								new ExecutionData(classId, className, stdHit),
								EntryProbePolicy.NONE, fpNone)));
		assertEquals(FilterPolicy.TIA_SAFE,
				tiaSafeNone.identity().filterPolicy());
		assertEquals(3L, forwardCache.stats().builds());
		assertEquals(1L, forwardCache.stats().standardPrefixReuses());

		// TIA_SAFE + SELECTIVE verifies and reuses TIA_SAFE standard prefix
		final ProbeMappingResult.Resolved tiaSafeSelective = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				forwardCache.resolve(classBytes, FilterPolicy.TIA_SAFE,
						ProbeEvidence.from(
								new ExecutionData(classId, className,
										selectiveHit),
								EntryProbePolicy.SELECTIVE, fpSelective)));
		assertTrue(tiaSafeSelective.entryEvidenceAvailable());
		assertEquals(4L, forwardCache.stats().builds());
		assertEquals(2L, forwardCache.stats().standardPrefixReuses());

		// CacheRuntimeInfo isolation: another runtime identity must NOT reuse
		// standard prefix
		final CacheRuntimeInfo base = CacheRuntimeInfo.current();
		final ProbeMappingCache otherRuntimeView = forwardCache
				.withRuntimeInfo(new CacheRuntimeInfo(base.formatVersion() + 1,
						base.jacocoVersion(), base.jacocoCommit(),
						base.asmVersion()));
		assertInstanceOf(ProbeMappingResult.Resolved.class,
				otherRuntimeView.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className,
										selectiveHit),
								EntryProbePolicy.SELECTIVE, fpSelective)));
		assertEquals(1L, otherRuntimeView.stats().builds());
		assertEquals(0L, otherRuntimeView.stats().standardPrefixReuses());

		// Direction 2: SELECTIVE warmed first -> NONE verifies and reuses
		// standard prefix, and MUST report entryEvidenceAvailable == false
		final ProbeMappingCache reverseCache = new ProbeMappingCache();
		final ProbeMappingResult.Resolved selFirst = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				reverseCache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className,
										selectiveHit),
								EntryProbePolicy.SELECTIVE, fpSelective)));
		assertTrue(selFirst.entryEvidenceAvailable());
		assertEquals(1, selFirst.enteredMethods().size());
		assertEquals(1L, reverseCache.stats().builds());
		assertEquals(0L, reverseCache.stats().standardPrefixReuses());

		final ProbeMappingResult.Resolved noneSecond = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				reverseCache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className, stdHit),
								EntryProbePolicy.NONE, fpNone)));
		assertFalse(noneSecond.entryEvidenceAvailable());
		assertTrue(noneSecond.enteredMethods().isEmpty());
		assertEquals(selFirst.hitMethods(), noneSecond.hitMethods());
		assertEquals(selFirst.hitLines(), noneSecond.hitLines());
		assertEquals(2L, reverseCache.stats().builds());
		assertEquals(0L, reverseCache.stats().hits());
		assertEquals(1L, reverseCache.stats().standardPrefixReuses());
	}

	@Test
	void standard_prefix_verification_rejects_mismatched_prefixes_and_preserves_fragments_and_fallbacks()
			throws IOException {
		// 1. Negative checks on
		// ProbeLayoutFingerprint.hasCompatibleStandardPrefix
		final String swappedName = "org/jacoco/tia/test/PrefixSwap";
		final byte[] swapA = generateSwappedEligibleClass(swappedName, true,
				new byte[8]);
		final byte[] swapB = ProbeMappingCacheTest.forgeMatchingClassId(
				generateSwappedEligibleClass(swappedName, false, new byte[8]),
				CRC64.classId(swapA));
		assertFalse(ProbeLayoutFingerprint.hasCompatibleStandardPrefix(swapA,
				EntryProbePolicy.NONE, swapB, EntryProbePolicy.SELECTIVE));

		final String splitName = "org/jacoco/tia/test/PrefixSplit";
		final byte[] splitA = generateSplitLayoutClass(splitName, true,
				new byte[8]);
		final byte[] splitB = ProbeMappingCacheTest.forgeMatchingClassId(
				generateSplitLayoutClass(splitName, false, new byte[8]),
				CRC64.classId(splitA));
		assertFalse(ProbeLayoutFingerprint.hasCompatibleStandardPrefix(splitA,
				EntryProbePolicy.SELECTIVE, splitB,
				EntryProbePolicy.SELECTIVE));

		final byte[] v8 = generateSwappedEligibleClass(Opcodes.V1_8,
				"org/jacoco/tia/test/PrefixHeaderAlias", true, null);
		final byte[] v9 = v8.clone();
		InstrSupport.setMajorVersion(Opcodes.V9, v9);
		assertFalse(ProbeLayoutFingerprint.hasCompatibleStandardPrefix(v8,
				EntryProbePolicy.NONE, v9, EntryProbePolicy.SELECTIVE));

		// 2. Direct unit verification of
		// StandardProbeMapping.isCompatibleStandardPrefix
		final byte[] bytesSha = ClassProbeMapBuilder.sha256(swapA);
		final byte[] prefixSha = ClassProbeMapBuilder
				.sha256(new byte[] { 1, 2, 3, 4 });
		final MethodId[] methods = new MethodId[] {
				new MethodId("alpha", "(I)I") };
		final int[] offsets = new int[] { 0, 1 };
		final StandardProbeMapping mapping = new StandardProbeMapping(
				swappedName, bytesSha, prefixSha, false, 1, methods, offsets,
				new boolean[] { false }, new int[] { 0 }, new int[] { 0, 0 },
				ClassProbeMap.EMPTY_INTS, ClassProbeMap.EMPTY_STRINGS,
				ClassProbeMap.EMPTY_INTS, ClassProbeMap.EMPTY_INTS,
				ClassProbeMap.EMPTY_INTS, true);
		assertTrue(mapping.isCompatibleStandardPrefix(bytesSha.clone(), 1,
				prefixSha.clone(), methods.clone(), offsets.clone()));

		// Mutate bytesSha
		final byte[] badBytesSha = bytesSha.clone();
		badBytesSha[0] ^= 1;
		assertFalse(mapping.isCompatibleStandardPrefix(badBytesSha, 1,
				prefixSha, methods, offsets));
		// Mutate standardProbeCount
		assertFalse(mapping.isCompatibleStandardPrefix(bytesSha, 2, prefixSha,
				methods, offsets));
		// Mutate standardPrefixSha256 (same classBytesSha256 and count,
		// different ordered standard probe meanings)
		final byte[] badPrefixSha = prefixSha.clone();
		badPrefixSha[0] ^= 1;
		assertFalse(mapping.isCompatibleStandardPrefix(bytesSha, 1,
				badPrefixSha, methods, offsets));
		// Mutate methods
		assertFalse(mapping.isCompatibleStandardPrefix(bytesSha, 1, prefixSha,
				new MethodId[] { new MethodId("beta", "(I)I") }, offsets));
		// Mutate methodProbeOffsets
		assertFalse(mapping.isCompatibleStandardPrefix(bytesSha, 1, prefixSha,
				methods, new int[] { 0, 2 }));

		// 3. ClassProbeMap constructor guards against invalid tail indices
		final ProbeMappingKey noneKey = ProbeMappingKey.of(
				CacheRuntimeInfo.current(), FilterPolicy.STANDARD,
				EntryProbePolicy.NONE, 1L, swappedName, 2,
				new ProbeLayoutFingerprint(1, "aa"));
		assertThrows(IllegalArgumentException.class,
				() -> new ClassProbeMap(noneKey, mapping, new int[] { 0 }));

		final ProbeMappingKey selKeyWrongCount = ProbeMappingKey.of(
				CacheRuntimeInfo.current(), FilterPolicy.STANDARD,
				EntryProbePolicy.SELECTIVE, 1L, swappedName, 3,
				new ProbeLayoutFingerprint(1, "bb"));
		assertThrows(IllegalArgumentException.class,
				() -> new ClassProbeMap(selKeyWrongCount, mapping,
						new int[] { 0 }));

		final ProbeMappingKey selKeyValidCount = ProbeMappingKey.of(
				CacheRuntimeInfo.current(), FilterPolicy.STANDARD,
				EntryProbePolicy.SELECTIVE, 1L, swappedName, 2,
				new ProbeLayoutFingerprint(1, "cc"));
		assertThrows(IllegalArgumentException.class,
				() -> new ClassProbeMap(selKeyValidCount, mapping,
						new int[] { -1 }));
		assertThrows(IllegalArgumentException.class,
				() -> new ClassProbeMap(selKeyValidCount, mapping,
						new int[] { 1 }));

		// 4. Verified prefix reuse across Kotlin inline fragments and chaining
		// fallback fixtures
		final byte[] kotlinBytes = ProbeMappingCacheTest
				.generateKotlinCrossClassInlineCaller(
						"org/jacoco/tia/test/PrefixKotlinInline", "Caller.kt",
						80, 25);
		assertPrefixReusePreservesStandardAndIsolatesTail(kotlinBytes, 0L);

		final byte[] chainingBytes = ProbeMappingCacheTest
				.generateChainingKotlinWhenStringClass(
						"org/jacoco/tia/test/PrefixChainingFallback");
		assertPrefixReusePreservesStandardAndIsolatesTail(chainingBytes, 2L);
	}

	private static void assertPrefixReusePreservesStandardAndIsolatesTail(
			final byte[] classBytes, final long expectedStockFallbacks) {
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final long classId = CRC64.classId(classBytes);
		final ProbeCounter counter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = counter.getStandardCount();
		final int totalCount = counter.getCount();
		assertTrue(totalCount > stdCount);

		final ProbeLayoutFingerprint fpNone = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpSelective = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);
		final ProbeMappingCache cache = new ProbeMappingCache();

		final boolean[] allStd = new boolean[stdCount];
		Arrays.fill(allStd, true);
		final ProbeMappingResult.Resolved noneRes = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className, allStd),
								EntryProbePolicy.NONE, fpNone)));

		final boolean[] tailOnly = new boolean[totalCount];
		tailOnly[stdCount] = true;
		final ProbeMappingResult.Resolved selTailOnly = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(classBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(classId, className, tailOnly),
								EntryProbePolicy.SELECTIVE, fpSelective)));

		assertEquals(2L, cache.stats().builds());
		assertEquals(1L, cache.stats().standardPrefixReuses());
		assertEquals(expectedStockFallbacks, cache.stats().stockFallbacks());
		assertFalse(noneRes.entryEvidenceAvailable());
		assertTrue(selTailOnly.entryEvidenceAvailable());
		assertEquals(1, selTailOnly.enteredMethods().size());
		assertTrue(selTailOnly.hitMethods().isEmpty());
		assertTrue(selTailOnly.hitLines().isEmpty());
		assertTrue(selTailOnly.hitFragments().isEmpty());
	}

	@Test
	void concurrent_none_and_selective_lookups_keep_entry_evidence_isolated()
			throws Exception {
		final byte[] classBytes = ProbeMappingCacheTest
				.classBytesOf(ImplicitExceptionTargets.class);
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final String className = reader.getClassName();
		final long classId = CRC64.classId(classBytes);
		final ProbeCounter counter = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE);
		final int stdCount = counter.getStandardCount();
		final int totalCount = counter.getCount();

		final ProbeLayoutFingerprint fpNone = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpSelective = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.SELECTIVE);

		final boolean[] stdProbes = new boolean[stdCount];
		stdProbes[0] = true;
		final boolean[] tailOnlyProbes = new boolean[totalCount];
		tailOnlyProbes[stdCount] = true;

		final ProbeEvidence noneEv = ProbeEvidence.from(
				new ExecutionData(classId, className, stdProbes),
				EntryProbePolicy.NONE, fpNone);
		final ProbeEvidence selEv = ProbeEvidence.from(
				new ExecutionData(classId, className, tailOnlyProbes),
				EntryProbePolicy.SELECTIVE, fpSelective);

		final int threads = 12;
		final ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			for (int round = 0; round < 10; round++) {
				final ProbeMappingCache cache = new ProbeMappingCache();
				final CyclicBarrier barrier = new CyclicBarrier(threads);
				final List<Future<Void>> futures = new ArrayList<>(threads);
				for (int t = 0; t < threads; t++) {
					final boolean useSelective = (t % 2 == 0);
					futures.add(pool.submit((Callable<Void>) () -> {
						barrier.await(10, TimeUnit.SECONDS);
						for (int i = 0; i < 10; i++) {
							if (useSelective) {
								final ProbeMappingResult.Resolved r = assertInstanceOf(
										ProbeMappingResult.Resolved.class,
										cache.resolve(classBytes,
												FilterPolicy.STANDARD, selEv));
								assertTrue(r.entryEvidenceAvailable());
								assertEquals(1, r.enteredMethods().size());
								assertTrue(r.hitMethods().isEmpty());
								assertTrue(r.hitLines().isEmpty());
							} else {
								final ProbeMappingResult.Resolved r = assertInstanceOf(
										ProbeMappingResult.Resolved.class,
										cache.resolve(classBytes,
												FilterPolicy.STANDARD, noneEv));
								assertFalse(r.entryEvidenceAvailable());
								assertTrue(r.enteredMethods().isEmpty());
							}
						}
						return null;
					}));
				}
				for (final Future<Void> f : futures) {
					f.get(15, TimeUnit.SECONDS);
				}
				assertEquals(2L, cache.stats().builds());
				assertEquals(threads * 10L - 2L, cache.stats().hits());
			}
		} finally {
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
	}

	private static ExecutionData collectSingleClass(final RuntimeData data,
			final long classId) {
		final ExecutionDataStore store = new ExecutionDataStore();
		data.collectHitsAndReset(store, new SessionInfoStore());
		final ExecutionData exec = store.get(classId);
		assertNotNull(exec, "Expected execution data for classId " + classId);
		return exec;
	}

	private static byte[] stripLineNumbers(final byte[] classBytes) {
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		final ClassWriter writer = new ClassWriter(0);
		reader.accept(new ClassVisitor(InstrSupport.ASM_API_VERSION, writer) {
			@Override
			public MethodVisitor visitMethod(final int access,
					final String name, final String desc,
					final String signature, final String[] exceptions) {
				return new MethodVisitor(InstrSupport.ASM_API_VERSION,
						super.visitMethod(access, name, desc, signature,
								exceptions)) {
					@Override
					public void visitLineNumber(final int line,
							final Label start) {
						// Drop line numbers to simulate -g:none
					}
				};
			}
		}, 0);
		return writer.toByteArray();
	}

	static byte[] generateAllSkippedClass(final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);

		final MethodVisitor m1 = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "noop", "()V", null,
				null);
		m1.visitCode();
		final Label l1 = new Label();
		m1.visitLabel(l1);
		m1.visitLineNumber(10, l1);
		m1.visitInsn(Opcodes.RETURN);
		m1.visitMaxs(0, 0);
		m1.visitEnd();

		final MethodVisitor m2 = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "fortyTwo", "()I",
				null, null);
		m2.visitCode();
		final Label l2 = new Label();
		m2.visitLabel(l2);
		m2.visitLineNumber(20, l2);
		m2.visitIntInsn(Opcodes.BIPUSH, 42);
		m2.visitInsn(Opcodes.IRETURN);
		m2.visitMaxs(1, 0);
		m2.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	static byte[] generateSwappedEligibleClass(final String internalName,
			final boolean alphaFirst, final byte[] padBytes) {
		return generateSwappedEligibleClass(Opcodes.V21, internalName,
				alphaFirst, padBytes);
	}

	static byte[] generateSwappedEligibleClass(final int classVersion,
			final String internalName, final boolean alphaFirst,
			final byte[] padBytes) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(classVersion, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);

		if (alphaFirst) {
			emitEligibleUnaryMethod(cw, "alpha", 1, 10);
			emitEligibleUnaryMethod(cw, "beta", 2, 20);
		} else {
			emitEligibleUnaryMethod(cw, "beta", 2, 20);
			emitEligibleUnaryMethod(cw, "alpha", 1, 10);
		}

		if (padBytes != null) {
			cw.visitAttribute(new RawPaddingAttribute(padBytes));
		}
		cw.visitEnd();
		return cw.toByteArray();
	}

	/**
	 * Generates two layouts with equal total probe count (5) under
	 * {@link EntryProbePolicy#SELECTIVE} but different {@code (N_std, M_entry)}
	 * splits: {@code threeStdTwoEntry=true} gives {@code (3, 2)}, while
	 * {@code false} gives {@code (2, 3)}.
	 */
	static byte[] generateSplitLayoutClass(final String internalName,
			final boolean threeStdTwoEntry, final byte[] padBytes) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);

		if (threeStdTwoEntry) {
			// Two eligible methods (2 entry probes) + one skipped constant
			// method (1 std probe, 0 entry probes) => (N_std = 3, M_entry = 2)
			emitEligibleUnaryMethod(cw, "m1", 1, 10);
			emitEligibleUnaryMethod(cw, "m2", 2, 20);
			emitSkippedConstMethod(cw, "c1", 3, 30);
		} else {
			// Two eligible methods (2 std, 2 entry) + one executable
			// zero-standard-probe method (0 std, 1 entry) => (N_std = 2,
			// M_entry = 3)
			emitEligibleUnaryMethod(cw, "m1", 1, 10);
			emitEligibleUnaryMethod(cw, "m2", 2, 20);
			final MethodVisitor spin = cw.visitMethod(
					Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "spin", "()V",
					null, null);
			spin.visitCode();
			spin.visitInsn(Opcodes.NOP);
			spin.visitMaxs(0, 0);
			spin.visitEnd();
		}

		if (padBytes != null) {
			cw.visitAttribute(new RawPaddingAttribute(padBytes));
		}
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static void emitEligibleUnaryMethod(final ClassWriter cw,
			final String name, final int delta, final int line) {
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, name, "(I)I", null,
				null);
		mv.visitCode();
		final Label l = new Label();
		mv.visitLabel(l);
		mv.visitLineNumber(line, l);
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitIntInsn(Opcodes.BIPUSH, delta);
		mv.visitInsn(Opcodes.IADD);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(2, 1);
		mv.visitEnd();
	}

	private static void emitSkippedConstMethod(final ClassWriter cw,
			final String name, final int value, final int line) {
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, name, "()I", null,
				null);
		mv.visitCode();
		final Label l = new Label();
		mv.visitLabel(l);
		mv.visitLineNumber(line, l);
		mv.visitIntInsn(Opcodes.BIPUSH, value);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(1, 0);
		mv.visitEnd();
	}

	private static final class ChildFirstDefiningClassLoader
			extends ClassLoader {
		private final java.util.Map<String, byte[]> definitions = new java.util.HashMap<>();

		ChildFirstDefiningClassLoader(final ClassLoader parent) {
			super(parent);
		}

		void register(final String internalName, final byte[] bytes) {
			definitions.put(internalName.replace('/', '.'), bytes);
		}

		@Override
		protected Class<?> loadClass(final String name, final boolean resolve)
				throws ClassNotFoundException {
			final byte[] bytes = definitions.get(name);
			if (bytes != null) {
				Class<?> loaded = findLoadedClass(name);
				if (loaded == null) {
					loaded = defineClass(name, bytes, 0, bytes.length);
				}
				if (resolve) {
					resolveClass(loaded);
				}
				return loaded;
			}
			return super.loadClass(name, resolve);
		}
	}

	private static final class RawPaddingAttribute extends Attribute {
		private final byte[] payload;

		RawPaddingAttribute(final byte[] payload) {
			super("TiaEntryTestCrc64Pad");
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

}
