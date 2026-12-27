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
import java.util.List;
import java.util.Set;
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
import org.jacoco.core.runtime.LoggerRuntime;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.SystemPropertiesRuntime;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

/**
 * End-to-end integration tests exercising {@link ProbeMappingCache} together
 * with in-process {@link Instrumenter#instrument(byte[], String)} bytecode
 * instrumentation.
 * <p>
 * Kept separate from {@link ProbeMappingCacheTest} and
 * {@link EntryProbeMappingTest} because PIT's built-in
 * {@code DisableJacocoTransformer} stubs {@code Instrumenter.instrument} to a
 * no-op inside PIT minions, allowing all unit and property tests in those
 * classes to run under PIT mutation testing.
 */
class ProbeMappingInstrumenterIntegrationTest {

	@Test
	void instrumenter_output_bytes_are_rejected_as_already_instrumented()
			throws IOException {
		final byte[] classBytes = ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class);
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

		final ProbeEvidence validZeroHits = ProbeEvidence.from(
				new ExecutionData(classId, className, new boolean[probeCount]),
				EntryProbePolicy.NONE, fp);
		final ProbeMappingResult.Resolved zeroResult = assertInstanceOf(
				ProbeMappingResult.Resolved.class, cache.resolve(classBytes,
						FilterPolicy.STANDARD, validZeroHits));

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
		final ProbeMappingResult.Unavailable unavail = assertInstanceOf(
				ProbeMappingResult.Unavailable.class, instrumentedResult);
		assertFalse(unavail.isAvailable());
		assertEquals(UnavailableReason.INSTRUMENTED_CLASS_BYTES,
				unavail.reason());
		assertNotEquals(zeroResult, unavail);

		// Existing valid cache entry was not poisoned or evicted
		assertEquals(zeroResult, cache.resolve(classBytes,
				FilterPolicy.STANDARD, validZeroHits));
		assertEquals(1L, cache.stats().builds());
		assertEquals(1L, cache.stats().hits());
	}

	@Test
	void end_to_end_implicit_exceptions_resolve_directly_to_entered_methods_without_line_or_method_hits()
			throws Exception {
		final byte[] withLines = ProbeMappingCacheTest.classBytesOf(
				EntryProbeMappingTest.ImplicitExceptionTargets.class);
		final byte[] withoutLines = stripLineNumbers(withLines);

		verifyImplicitExceptionsForBytes(withLines, true);
		verifyImplicitExceptionsForBytes(withoutLines, false);
	}

	@Test
	void end_to_end_clinit_and_constructor_implicit_exceptions_resolve_tail_ids_directly()
			throws Exception {
		// 1. <clinit> throwing before any standard probe
		{
			final byte[] clinitBytes = ProbeMappingCacheTest.classBytesOf(
					EntryProbeMappingTest.ClinitFailureTarget.class);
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
						ProbeMappingInstrumenterIntegrationTest.class
								.getClassLoader());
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
			final byte[] ctorBytes = ProbeMappingCacheTest.classBytesOf(
					EntryProbeMappingTest.ConstructorFailureTarget.class);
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
						ProbeMappingInstrumenterIntegrationTest.class
								.getClassLoader());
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
					ProbeMappingInstrumenterIntegrationTest.class
							.getClassLoader());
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

}
