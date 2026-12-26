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
package org.jacoco.tia.fuzz;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.runtime.IRuntime;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.SystemPropertiesRuntime;
import org.jacoco.tia.fuzz.FuzzClassSpec.ClinitSpec;
import org.jacoco.tia.fuzz.FuzzClassSpec.ConstructorSpec;
import org.jacoco.tia.fuzz.FuzzClassSpec.ExtraParamKind;
import org.jacoco.tia.fuzz.FuzzClassSpec.ImplicitTriggerKind;
import org.jacoco.tia.fuzz.FuzzClassSpec.MethodSpec;

/**
 * Executes every eligible method (including {@code <clinit>}, constructors,
 * concrete/synchronized methods, and Java 8 / Java 11 interface methods) in a
 * generated, entry-probe-instrumented class under implicit-exception inputs and
 * verifies that its exact tail-appended entry Probe ID is recorded.
 */
public final class EntryHitExecutionVerifier {

	private EntryHitExecutionVerifier() {
	}

	/**
	 * Instruments {@code originalBytes} with {@code entryProbes=true}, loads
	 * the class under strict JVM verification, and verifies that every eligible
	 * method records its exact entry Probe ID when throwing an implicit
	 * exception.
	 *
	 * @param spec
	 *            specification of the generated class
	 * @param internalName
	 *            JVM internal class name
	 * @param originalBytes
	 *            verified uninstrumented class bytes
	 * @param parity
	 *            pre-verified Probe ID parity result
	 * @throws Exception
	 *             on unexpected runtime or reflection failure
	 */
	public static void verifyAllEligibleMethodsRecordEntryHit(
			final FuzzClassSpec spec, final String internalName,
			final byte[] originalBytes,
			final ProbeParityVerifier.ParityResult parity) throws Exception {
		final long classId = CRC64.classId(originalBytes);
		final int stdCount = parity.getStandardCount();
		final int totalCount = parity.getTotalCount();
		final Map<String, Integer> entryIds = parity.getEntryProbeIdsByMethod();

		int testedEligibleMethods = 0;

		// 1. If <clinit> is present, test it first in a dedicated ClassLoader
		// with FuzzRuntimeControl.setFailClinit(true).
		if (spec.clinit().isPresent()) {
			verifyClinitEntryHit(spec, internalName, originalBytes, classId,
					stdCount, totalCount, entryIds);
			testedEligibleMethods++;
		}

		// 2. Test all constructors and methods in a fresh runtime where
		// <clinit> succeeds normally.
		final RuntimeData data = new RuntimeData();
		final IRuntime runtime = new SystemPropertiesRuntime();
		runtime.startup(data);
		try {
			FuzzRuntimeControl.setFailClinit(false);
			final Instrumenter instrumenter = new Instrumenter(runtime);
			instrumenter.setEntryProbes(true);
			final byte[] instrumented = instrumenter.instrument(originalBytes,
					internalName + ".class");

			final BytecodeVerificationSupport.DefiningClassLoader loader = new BytecodeVerificationSupport.DefiningClassLoader(
					EntryHitExecutionVerifier.class.getClassLoader());
			loader.register(internalName, instrumented);

			final Class<?> targetClass = loader.defineAndLink(internalName);
			final Class<?> instantiableClass;
			if (spec.classKind().isAbstractClass()
					|| spec.classKind().isInterface()) {
				final String implName = internalName + "$Impl";
				final byte[] implBytes = FuzzClassGenerator
						.generateCompanionImpl(spec, internalName, implName);
				loader.register(implName, implBytes);
				instantiableClass = loader.defineAndLink(implName);
			} else {
				instantiableClass = targetClass;
			}

			// 2a. Verify every eligible constructor on implicit-exception input
			// AND create a reusable instance via normal input.
			Object instance = null;
			if (!spec.classKind().isInterface()) {
				for (final ConstructorSpec ctor : spec.constructors()) {
					final String key = "<init>" + ctor.descriptor();
					final Integer expectedEntryId = entryIds.get(key);
					assertNotNull(expectedEntryId,
							"Expected entry Probe ID for constructor " + key
									+ " in " + internalName);

					// Trigger implicit exception before super(...).
					final Constructor<?> reflected = instantiableClass
							.getDeclaredConstructor(
									parameterTypes(ctor.extraParam()));
					reflected.setAccessible(true);

					// Ensure <clinit> has already run before resetting so we
					// isolate the constructor's hits cleanly.
					Class.forName(targetClass.getName(), true, loader);
					resetRuntime(data);

					final Object[] failingArgs = failingArgsFor(
							ctor.entryTrigger(), ctor.extraParam());
					try {
						reflected.newInstance(failingArgs);
						fail("Expected implicit exception "
								+ ctor.entryTrigger().expectedException()
										.getName()
								+ " from constructor " + key + " in "
								+ internalName);
					} catch (final InvocationTargetException e) {
						assertTrue(
								ctor.entryTrigger().expectedException()
										.isInstance(e.getCause()),
								"Unexpected cause from constructor " + key
										+ ": " + e.getCause());
					}

					final boolean[] hits = collectAndReset(data, classId,
							totalCount);
					assertTrue(hits[expectedEntryId.intValue()],
							"Constructor " + key + " in " + internalName
									+ " did not record entry Probe ID "
									+ expectedEntryId);
					// Constructor pre-super flows never catch our implicit
					// triggers, so zero standard probes should be hit!
					assertNoStandardProbeHits(internalName, key, hits,
							stdCount);

					// Also exercise normal constructor execution (runs
					// pre-super control flow, super(), and post-super CFG).
					final Object constructed = reflected
							.newInstance(normalArgsFor(ctor.extraParam()));
					assertNotNull(constructed);
					if (instance == null) {
						instance = constructed;
					}
					resetRuntime(data);
					testedEligibleMethods++;
				}
			} else {
				instance = instantiableClass.getDeclaredConstructor()
						.newInstance();
				Class.forName(targetClass.getName(), true, loader);
				resetRuntime(data);
			}

			// 2b. Verify every eligible method on implicit-exception input and
			// normal input.
			for (final MethodSpec method : spec.methods()) {
				if (!method.isExpectedEntryEligible()) {
					continue;
				}
				final String key = method.name() + method.descriptor();
				final Integer expectedEntryId = entryIds.get(key);
				assertNotNull(expectedEntryId,
						"Expected entry Probe ID for method " + key + " in "
								+ internalName);

				final Method reflected = targetClass.getDeclaredMethod(
						method.name(), parameterTypes(method.extraParam()));
				reflected.setAccessible(true);
				final Object receiver = method.kind().isStatic() ? null
						: instance;

				resetRuntime(data);
				final Object[] failingArgs = failingArgsFor(
						method.entryTrigger(), method.extraParam());
				if (method.handlerAtStart().catchesImplicitTrigger()) {
					// Handler at offset 0 catches RuntimeException and returns.
					reflected.invoke(receiver, failingArgs);
				} else {
					try {
						reflected.invoke(receiver, failingArgs);
						fail("Expected implicit exception "
								+ method.entryTrigger().expectedException()
										.getName()
								+ " from method " + key + " in "
								+ internalName);
					} catch (final InvocationTargetException e) {
						assertTrue(
								method.entryTrigger().expectedException()
										.isInstance(e.getCause()),
								"Unexpected cause from method " + key + ": "
										+ e.getCause());
					}
				}

				final boolean[] hits = collectAndReset(data, classId,
						totalCount);
				assertTrue(hits[expectedEntryId.intValue()],
						"Method " + key + " in " + internalName
								+ " did not record entry Probe ID "
								+ expectedEntryId);
				if (!method.handlerAtStart()
						.interceptsWithStandardProbeOnThrow()) {
					assertNoStandardProbeHits(internalName, key, hits,
							stdCount);
				}

				// Exercise normal path as well (runs loops to offset 0,
				// switches, inner handlers, synchronized monitor blocks).
				reflected.invoke(receiver, normalArgsFor(method.extraParam()));
				final boolean[] normalHits = collectAndReset(data, classId,
						totalCount);
				assertTrue(normalHits[expectedEntryId.intValue()], "Method "
						+ key + " did not record entry probe on normal call");
				assertTrue(hasAnyStandardHit(normalHits, stdCount), "Method "
						+ key + " recorded no standard probes on normal call");
				testedEligibleMethods++;
			}

			assertEquals(entryIds.size(), testedEligibleMethods,
					"Every eligible method in " + internalName
							+ " must be exercised for entry-hit verification");
		} finally {
			FuzzRuntimeControl.reset();
			runtime.shutdown();
		}
	}

	private static void verifyClinitEntryHit(final FuzzClassSpec spec,
			final String internalName, final byte[] originalBytes,
			final long classId, final int stdCount, final int totalCount,
			final Map<String, Integer> entryIds) throws Exception {
		final ClinitSpec clinit = spec.clinit().orElseThrow();
		final Integer expectedEntryId = entryIds.get("<clinit>()V");
		assertNotNull(expectedEntryId,
				"Expected entry Probe ID for <clinit>()V in " + internalName);

		final RuntimeData data = new RuntimeData();
		final IRuntime runtime = new SystemPropertiesRuntime();
		runtime.startup(data);
		try {
			final Instrumenter instrumenter = new Instrumenter(runtime);
			instrumenter.setEntryProbes(true);
			final byte[] instrumented = instrumenter.instrument(originalBytes,
					internalName + ".class");

			final BytecodeVerificationSupport.DefiningClassLoader loader = new BytecodeVerificationSupport.DefiningClassLoader(
					EntryHitExecutionVerifier.class.getClassLoader());
			loader.register(internalName, instrumented);
			final Class<?> loaded = loader.defineAndLink(internalName);

			FuzzRuntimeControl.setFailClinit(true);
			if (clinit.handlerAtStart().catchesImplicitTrigger()) {
				// Access static field to trigger <clinit>; handler catches NPE.
				loaded.getField(FuzzClassGenerator.CLINIT_FIELD_NAME).get(null);
			} else {
				try {
					loaded.getField(FuzzClassGenerator.CLINIT_FIELD_NAME)
							.get(null);
					fail("Expected ExceptionInInitializerError from <clinit> of "
							+ internalName);
				} catch (final ExceptionInInitializerError e) {
					assertTrue(e.getCause() instanceof NullPointerException,
							"Expected NullPointerException cause from <clinit>, got "
									+ e.getCause());
				}
			}

			final boolean[] hits = collectAndReset(data, classId, totalCount);
			assertTrue(hits[expectedEntryId.intValue()],
					"<clinit>()V in " + internalName
							+ " did not record entry Probe ID "
							+ expectedEntryId);
			if (!clinit.handlerAtStart().interceptsWithStandardProbeOnThrow()) {
				assertNoStandardProbeHits(internalName, "<clinit>()V", hits,
						stdCount);
			}
		} finally {
			FuzzRuntimeControl.reset();
			runtime.shutdown();
		}
	}

	private static Class<?>[] parameterTypes(final ExtraParamKind extraParam) {
		return switch (extraParam) {
		case NONE -> new Class<?>[] { String.class, int.class, int[].class,
				Object.class };
		case LONG -> new Class<?>[] { String.class, int.class, int[].class,
				Object.class, long.class };
		case DOUBLE -> new Class<?>[] { String.class, int.class, int[].class,
				Object.class, double.class };
		};
	}

	private static Object[] failingArgsFor(final ImplicitTriggerKind trigger,
			final ExtraParamKind extraParam) {
		final String str = trigger == ImplicitTriggerKind.NULL_DEREF ? null
				: "ok";
		final int val = (trigger == ImplicitTriggerKind.DIV_BY_ZERO
				|| trigger == ImplicitTriggerKind.CALLEE_THROW) ? 0 : 2;
		final int[] arr = trigger == ImplicitTriggerKind.ARRAY_BOUNDS
				? new int[0]
				: new int[] { 3, 5 };
		final Object obj = trigger == ImplicitTriggerKind.CLASS_CAST
				? Integer.valueOf(7)
				: "castable";
		return buildArgs(str, val, arr, obj, extraParam);
	}

	private static Object[] normalArgsFor(final ExtraParamKind extraParam) {
		return buildArgs("normal", 2, new int[] { 4, 9 }, "castable",
				extraParam);
	}

	private static Object[] buildArgs(final String str, final int val,
			final int[] arr, final Object obj,
			final ExtraParamKind extraParam) {
		return switch (extraParam) {
		case NONE -> new Object[] { str, Integer.valueOf(val), arr, obj };
		case LONG -> new Object[] { str, Integer.valueOf(val), arr, obj,
				Long.valueOf(11L) };
		case DOUBLE -> new Object[] { str, Integer.valueOf(val), arr, obj,
				Double.valueOf(2.5d) };
		};
	}

	private static void resetRuntime(final RuntimeData data) {
		data.reset();
	}

	private static boolean[] collectAndReset(final RuntimeData data,
			final long classId, final int expectedLength) {
		final ExecutionDataStore store = new ExecutionDataStore();
		data.collectHitsAndReset(store, new SessionInfoStore());
		final ExecutionData exec = store.get(classId);
		assertNotNull(exec, "Expected execution data for classId " + classId);
		assertEquals(expectedLength, exec.getProbes().length,
				"Collected probe array length mismatch");
		return exec.getProbes().clone();
	}

	private static void assertNoStandardProbeHits(final String internalName,
			final String methodKey, final boolean[] hits, final int stdCount) {
		for (int i = 0; i < stdCount; i++) {
			assertFalse(hits[i],
					"Standard probe " + i + " should not be hit when "
							+ methodKey + " in " + internalName
							+ " throws an uncaught implicit exception");
		}
	}

	private static boolean hasAnyStandardHit(final boolean[] hits,
			final int stdCount) {
		for (int i = 0; i < stdCount; i++) {
			if (hits[i]) {
				return true;
			}
		}
		return false;
	}

}
