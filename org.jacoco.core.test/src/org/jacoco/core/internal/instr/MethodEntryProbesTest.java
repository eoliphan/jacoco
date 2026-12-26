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
package org.jacoco.core.internal.instr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.ICounter;
import org.jacoco.core.analysis.ILine;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataReader;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.ExecutionDataWriter;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.ClassProbesAdapter;
import org.jacoco.core.internal.flow.ClassProbesVisitor;
import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.jacoco.core.internal.flow.MethodProbesVisitor;
import org.jacoco.core.runtime.IExecutionDataAccessorGenerator;
import org.jacoco.core.runtime.IRuntime;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.SystemPropertiesRuntime;
import org.jacoco.core.test.TargetLoader;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.util.CheckClassAdapter;
import org.objectweb.asm.util.TraceClassVisitor;

/**
 * End-to-end and structural tests for tail-appended method-entry probes
 * (<code>entryprobes=true</code>) in classes and interfaces.
 */
public class MethodEntryProbesTest {

	private static final String PKG = "org/jacoco/core/internal/instr/entry/";

	// === Fixtures compiled by javac ===

	/**
	 * Fixture exercising all five implicit exception categories and normal
	 * execution paths.
	 */
	public static class ImplicitExceptionsTarget {

		public static int nullAccess(final String value) {
			return value.length();
		}

		public static int arrayBounds(final int[] array) {
			return array[5];
		}

		public static int divisionByZero(final int divisor) {
			return 42 / divisor;
		}

		public static String failedCast(final Object value) {
			return (String) value;
		}

		public static void firstLineCalleeFailure() {
			throwImmediately();
		}

		private static void throwImmediately() {
			throw new IllegalStateException("boom");
		}

		public static int branching(final int x) {
			if (x > 0) {
				return x + 1;
			}
			return x - 1;
		}

	}

	/**
	 * Superclass whose constructor accepts an int so subclass constructors can
	 * evaluate expressions or control flow before invoking <code>super</code>.
	 */
	public static class BaseWithArg {
		final int value;

		public BaseWithArg(final int value) {
			this.value = value;
		}
	}

	/**
	 * Fixture exercising constructors, control flow before <code>super</code>,
	 * backward loop edges to the first instruction, try-catch handlers at
	 * method start, and structured locking.
	 */
	public static class MethodShapesTarget extends BaseWithArg {

		public static Runnable onLoopBody;

		public MethodShapesTarget(final String value) {
			super(value.length());
		}

		public MethodShapesTarget(final boolean flag, final int a,
				final int b) {
			super(flag ? a : b);
		}

		public static int loopFromFirstInsn(int n) {
			do {
				if (onLoopBody != null) {
					onLoopBody.run();
				}
				n--;
			} while (n > 0);
			return n;
		}

		public static int handlerAtMethodStart(final String value) {
			try {
				return value.length();
			} catch (final NullPointerException e) {
				return -1;
			}
		}

		public static int structuredLock(final Object lock, final int x) {
			synchronized (lock) {
				return 10 / x;
			}
		}

	}

	/**
	 * Fixture whose static initializer throws an implicit exception.
	 */
	public static class FailingClinitTarget {

		public static final int VALUE;

		static {
			final int zero = Integer.parseInt("0");
			VALUE = 1 / zero;
		}

	}

	/**
	 * Fixture compiled by javac covering proven-safe straight-line constant and
	 * void returns alongside getters, setters, parameter returns, class
	 * literals, synchronized methods, branching methods, and throwing methods.
	 */
	public static class SelectiveEligibilityTarget {

		private int value;
		private static int staticValue;

		// Proven-safe straight-line returns (skipped)

		public static void emptyVoid() {
		}

		public static void ignoreArg(final String s) {
		}

		public static Object returnNull() {
			return null;
		}

		public static boolean returnTrue() {
			return true;
		}

		public static int returnSmallInt() {
			return 42;
		}

		public static int returnLargeInt() {
			return 100000;
		}

		public static long returnLong() {
			return 99L;
		}

		public static float returnFloat() {
			return 3.5f;
		}

		public static double returnDouble() {
			return 2.5d;
		}

		public static String returnString() {
			return "constant";
		}

		// Getters, setters, and uncertain methods (keep entry probe)

		public int getValue() {
			return value;
		}

		public void setValue(final int value) {
			this.value = value;
		}

		public static int getStaticValue() {
			return staticValue;
		}

		public static void setStaticValue(final int value) {
			staticValue = value;
		}

		public static int returnParam(final int x) {
			return x;
		}

		public Object returnThis() {
			return this;
		}

		public static Class<?> returnClassLiteral() {
			return String.class;
		}

		public static synchronized void syncEmpty() {
		}

		public static synchronized int syncConst() {
			return 1;
		}

		public static int branchConst(final boolean flag) {
			return flag ? 1 : 2;
		}

		public static void throwNull() {
			throw null;
		}

		public static int implicitNpe(final String s) {
			return s.length();
		}

	}

	// === Acceptance criteria tests ===

	@Test
	public void disabled_output_should_equal_default_output_byte_for_byte()
			throws Exception {
		final byte[][] fixtures = new byte[][] {
				buildMixedClass(Opcodes.V1_8, PKG + "DisabledV8"),
				buildMixedClass(Opcodes.V11, PKG + "DisabledV11"),
				buildInterface(Opcodes.V1_8, PKG + "DisabledItfV8", true, true),
				buildInterface(Opcodes.V11, PKG + "DisabledItfV11", true,
						true) };

		final IRuntime rt = new SystemPropertiesRuntime();
		for (final byte[] original : fixtures) {
			final Instrumenter defaultInstr = new Instrumenter(rt);
			final byte[] defaultBytes = defaultInstr.instrument(original,
					"Fixture");

			final Instrumenter disabledInstr = new Instrumenter(rt);
			disabledInstr.setEntryProbes(false);
			final byte[] disabledBytes = disabledInstr.instrument(original,
					"Fixture");

			assertArrayEquals(defaultBytes, disabledBytes);
		}
	}

	@Test
	public void enabled_classes_should_preserve_standard_ids_and_append_tail_without_shifting_across_abstract_and_native()
			throws Exception {
		verifyTailLayoutAndPreCount(
				buildMixedClass(Opcodes.V1_8, PKG + "MixedV8"));
		verifyTailLayoutAndPreCount(
				buildMixedClass(Opcodes.V11, PKG + "MixedV11"));
	}

	private void verifyTailLayoutAndPreCount(final byte[] original)
			throws Exception {
		final RecordingAccessorGenerator stdGen = new RecordingAccessorGenerator();
		final Instrumenter stdInstr = new Instrumenter(stdGen);
		final byte[] stdBytes = stdInstr.instrument(original, "Mixed");

		final RecordingAccessorGenerator extGen = new RecordingAccessorGenerator();
		final Instrumenter extInstr = new Instrumenter(extGen);
		extInstr.setEntryProbes(true);
		final byte[] extBytes = extInstr.instrument(original, "Mixed");

		verifyBytecode(extBytes);

		// Pre-count with the same policy must match instrumentation counts.
		final ProbeCounter counter = ProbeCounter.count(
				InstrSupport.classReaderFor(original),
				EntryProbePolicy.SELECTIVE);
		assertEquals(stdGen.probeCount, counter.getStandardCount());
		// Eligible non-trivial methods: <init>, concreteA, concreteC (3 total;
		// abstractM, nativeM, and proven-safe constant concreteB are skipped).
		assertEquals(3, counter.getEntryCount());
		assertEquals(stdGen.probeCount + 3, counter.getCount());
		assertEquals(counter.getCount(), extGen.probeCount);

		final Map<String, List<Integer>> stdWrites = extractProbeWrites(
				stdBytes);
		final Map<String, List<Integer>> extWrites = extractProbeWrites(
				extBytes);
		assertEquals(stdWrites.keySet(), extWrites.keySet());

		// Also verify ClassProbesAdapter with a MethodAnalyzer-style accept()
		// that unconditionally calls visitCode() on abstract and native
		// methods produces identical entry IDs without shifting.
		final Map<String, Integer> analysisEntryIds = collectEntryIdsWithUnconditionalVisitCode(
				original, counter.getStandardCount());

		int expectedEntryIndex = 0;
		for (final Map.Entry<String, List<Integer>> entry : stdWrites
				.entrySet()) {
			final String methodKey = entry.getKey();
			final List<Integer> stdIds = entry.getValue();
			final List<Integer> extIds = extWrites.get(methodKey);
			if (methodKey.startsWith("abstractM")
					|| methodKey.startsWith("nativeM")) {
				assertTrue("No probes expected for " + methodKey,
						stdIds.isEmpty());
				assertTrue("No entry probe expected for " + methodKey,
						extIds.isEmpty());
				assertFalse(analysisEntryIds.containsKey(methodKey));
			} else if (methodKey.startsWith("concreteB")) {
				// Proven-safe constant return keeps standard ID, no entry probe
				assertEquals(stdIds, extIds);
				assertFalse(analysisEntryIds.containsKey(methodKey));
			} else {
				final int expectedEntryId = counter.getStandardCount()
						+ expectedEntryIndex++;
				assertEquals(stdIds.size() + 1, extIds.size());
				assertEquals(Integer.valueOf(expectedEntryId), extIds.get(0));
				assertEquals(stdIds, extIds.subList(1, extIds.size()));
				assertEquals(Integer.valueOf(expectedEntryId),
						analysisEntryIds.get(methodKey));
			}
		}
		assertEquals(3, expectedEntryIndex);
	}

	@Test
	public void entry_probe_should_be_emitted_after_array_init_and_before_first_original_label_without_jump_or_frame()
			throws Exception {
		verifyEntryProbePlacement(
				buildMixedClass(Opcodes.V1_8, PKG + "PlacementV8"), false);
		verifyEntryProbePlacement(
				buildMixedClass(Opcodes.V11, PKG + "PlacementV11"), true);
	}

	private void verifyEntryProbePlacement(final byte[] original,
			final boolean condy) throws Exception {
		final IRuntime runtime = new SystemPropertiesRuntime();
		final Instrumenter stdInstr = new Instrumenter(runtime);
		final byte[] stdBytes = stdInstr.instrument(original, "Placement");

		final Instrumenter extInstr = new Instrumenter(runtime);
		extInstr.setEntryProbes(true);
		final byte[] extBytes = extInstr.instrument(original, "Placement");

		verifyBytecode(extBytes);
		assertFramesMatchComputed(extBytes);

		final ClassNode stdClass = readClassNode(stdBytes);
		final ClassNode extClass = readClassNode(extBytes);

		final ProbeCounter counter = ProbeCounter.count(
				InstrSupport.classReaderFor(original),
				EntryProbePolicy.SELECTIVE);

		int entryOffset = 0;
		for (int i = 0; i < stdClass.methods.size(); i++) {
			final MethodNode stdMethod = stdClass.methods.get(i);
			final MethodNode extMethod = extClass.methods.get(i);
			if (InstrSupport.INITMETHOD_NAME.equals(extMethod.name)
					|| (extMethod.access
							& (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0
					|| "concreteB".equals(extMethod.name)) {
				continue;
			}
			// No new jump or frame instructions added by the entry probe.
			assertEquals(countNodes(stdMethod, JumpInsnNode.class),
					countNodes(extMethod, JumpInsnNode.class));
			assertEquals(countNodes(stdMethod, FrameNode.class),
					countNodes(extMethod, FrameNode.class));

			final int probeVar = probeVariableSlot(extMethod.access,
					extMethod.desc);
			final int expectedEntryId = counter.getStandardCount()
					+ entryOffset++;

			// Inspect exact prefix before the first original label:
			// optional offset-0 label -> array store -> ALOAD probeVar, push
			// id, ICONST_1, BASTORE -> first original label.
			AbstractInsnNode cursor = extMethod.instructions.getFirst();
			if (cursor instanceof LabelNode) {
				cursor = cursor.getNext();
			}

			if (condy) {
				assertTrue(cursor instanceof LdcInsnNode);
				cursor = cursor.getNext();
				assertTrue(cursor instanceof TypeInsnNode);
				assertEquals(Opcodes.CHECKCAST, cursor.getOpcode());
				cursor = cursor.getNext();
			} else {
				assertTrue(cursor instanceof MethodInsnNode);
				assertEquals(InstrSupport.INITMETHOD_NAME,
						((MethodInsnNode) cursor).name);
				cursor = cursor.getNext();
			}

			assertTrue(cursor instanceof VarInsnNode);
			assertEquals(Opcodes.ASTORE, cursor.getOpcode());
			assertEquals(probeVar, ((VarInsnNode) cursor).var);
			cursor = cursor.getNext();

			// Entry probe sequence right after probe array ASTORE:
			assertTrue(cursor instanceof VarInsnNode);
			assertEquals(Opcodes.ALOAD, cursor.getOpcode());
			assertEquals(probeVar, ((VarInsnNode) cursor).var);
			cursor = cursor.getNext();

			assertEquals(expectedEntryId, readIntPush(cursor));
			cursor = cursor.getNext();

			assertEquals(Opcodes.ICONST_1, cursor.getOpcode());
			cursor = cursor.getNext();

			assertEquals(Opcodes.BASTORE, cursor.getOpcode());
			cursor = cursor.getNext();

			// First original label follows the entry probe (before any
			// original instructions).
			assertTrue("Expected original label right after entry probe in "
					+ extMethod.name, cursor instanceof LabelNode);
		}
		assertEquals(3, entryOffset);
	}

	@Test
	public void implicit_exceptions_should_record_entry_hit_with_line_tables()
			throws Exception {
		verifyImplicitExceptions(TargetLoader
				.getClassDataAsBytes(ImplicitExceptionsTarget.class), true);
	}

	@Test
	public void implicit_exceptions_should_record_entry_hit_without_line_tables()
			throws Exception {
		final byte[] original = stripDebugInfo(TargetLoader
				.getClassDataAsBytes(ImplicitExceptionsTarget.class));
		verifyImplicitExceptions(original, false);
	}

	private void verifyImplicitExceptions(final byte[] original,
			final boolean expectLines) throws Exception {
		final String className = ImplicitExceptionsTarget.class.getName();
		final long classId = CRC64.classId(original);
		final ProbeCounter counter = ProbeCounter.count(
				InstrSupport.classReaderFor(original),
				EntryProbePolicy.SELECTIVE);
		final Map<String, Integer> entryIds = collectEntryIdsWithUnconditionalVisitCode(
				original, counter.getStandardCount());

		// Execute each implicit-exception method in its own fresh runtime so
		// we verify each one records ONLY its entry probe and zero standard
		// coverage.
		verifySingleImplicitException(original, className, classId, counter,
				entryIds, "nullAccess(Ljava/lang/String;)I", expectLines,
				new MethodInvoker() {
					public void invoke(final Class<?> clazz) throws Exception {
						clazz.getMethod("nullAccess", String.class).invoke(null,
								new Object[] { null });
					}
				}, NullPointerException.class);

		verifySingleImplicitException(original, className, classId, counter,
				entryIds, "arrayBounds([I)I", expectLines, new MethodInvoker() {
					public void invoke(final Class<?> clazz) throws Exception {
						clazz.getMethod("arrayBounds", int[].class).invoke(null,
								new Object[] { new int[0] });
					}
				}, ArrayIndexOutOfBoundsException.class);

		verifySingleImplicitException(original, className, classId, counter,
				entryIds, "divisionByZero(I)I", expectLines,
				new MethodInvoker() {
					public void invoke(final Class<?> clazz) throws Exception {
						clazz.getMethod("divisionByZero", Integer.TYPE)
								.invoke(null, Integer.valueOf(0));
					}
				}, ArithmeticException.class);

		verifySingleImplicitException(original, className, classId, counter,
				entryIds, "failedCast(Ljava/lang/Object;)Ljava/lang/String;",
				expectLines, new MethodInvoker() {
					public void invoke(final Class<?> clazz) throws Exception {
						clazz.getMethod("failedCast", Object.class).invoke(null,
								Integer.valueOf(7));
					}
				}, ClassCastException.class);

		verifySingleImplicitException(original, className, classId, counter,
				entryIds, "firstLineCalleeFailure()V", expectLines,
				new MethodInvoker() {
					public void invoke(final Class<?> clazz) throws Exception {
						clazz.getMethod("firstLineCalleeFailure").invoke(null);
					}
				}, IllegalStateException.class);
	}

	private void verifySingleImplicitException(final byte[] original,
			final String className, final long classId,
			final ProbeCounter counter, final Map<String, Integer> entryIds,
			final String methodKey, final boolean expectLines,
			final MethodInvoker invoker,
			final Class<? extends Throwable> expectedException)
			throws Exception {
		final RuntimeData data = new RuntimeData();
		final IRuntime runtime = new SystemPropertiesRuntime();
		runtime.startup(data);
		try {
			final Instrumenter instrumenter = new Instrumenter(runtime);
			instrumenter.setEntryProbes(true);
			final byte[] instrumented = instrumenter.instrument(original,
					className);
			verifyBytecode(instrumented);

			final TargetLoader loader = new TargetLoader();
			final Class<?> loaded = loader.add(className, instrumented);
			try {
				invoker.invoke(loaded);
				fail("Expected " + expectedException.getName());
			} catch (final InvocationTargetException e) {
				assertTrue("Unexpected cause: " + e.getCause(),
						expectedException.isInstance(e.getCause()));
			}

			final ExecutionDataStore store = collectViaExecRoundTrip(data);
			final ExecutionData execData = store.get(classId);
			assertNotNull("Entry hit should record execution data", execData);
			final boolean[] probes = execData.getProbes();
			assertEquals(counter.getCount(), probes.length);

			final int entryId = entryIds.get(methodKey).intValue();
			assertTrue("Expected entry probe hit for " + methodKey,
					probes[entryId]);

			// Independently verify all standard probes belonging to the
			// failing method remain unhit.
			final List<Integer> methodWrites = extractProbeWrites(instrumented)
					.get(methodKey);
			assertNotNull(methodWrites);
			assertEquals(Integer.valueOf(entryId), methodWrites.get(0));
			for (int i = 1; i < methodWrites.size(); i++) {
				final int stdId = methodWrites.get(i).intValue();
				assertTrue(stdId < counter.getStandardCount());
				assertFalse("Standard probe " + stdId
						+ " should remain unhit for " + methodKey,
						probes[stdId]);
			}

			// Standard coverage from stock Analyzer must NOT treat the entry
			// hit as covered instructions/lines/methods.
			final IClassCoverage coverage = analyzeSingle(original, store);
			final IMethodCoverage methodCoverage = findMethod(coverage,
					methodKey);
			assertEquals(0,
					methodCoverage.getInstructionCounter().getCoveredCount());
			assertEquals(0,
					methodCoverage.getMethodCounter().getCoveredCount());
			if (expectLines) {
				assertTrue(methodCoverage.getFirstLine() > 0);
				assertEquals(0,
						methodCoverage.getLineCounter().getCoveredCount());
			} else {
				assertEquals(-1, methodCoverage.getFirstLine());
			}
		} finally {
			runtime.shutdown();
		}
	}

	@Test
	public void constructors_clinit_backward_edges_and_handlers_should_verify_and_execute()
			throws Exception {
		final byte[] shapesOriginal = TargetLoader
				.getClassDataAsBytes(MethodShapesTarget.class);
		final byte[] clinitOriginal = TargetLoader
				.getClassDataAsBytes(FailingClinitTarget.class);

		verifyShapesAndClinit(withClassVersion(shapesOriginal, Opcodes.V1_8),
				withClassVersion(clinitOriginal, Opcodes.V1_8));
		verifyShapesAndClinit(withClassVersion(shapesOriginal, Opcodes.V11),
				withClassVersion(clinitOriginal, Opcodes.V11));
	}

	private void verifyShapesAndClinit(final byte[] shapesOriginal,
			final byte[] clinitOriginal) throws Exception {
		final String shapesName = MethodShapesTarget.class.getName();
		final long shapesId = CRC64.classId(shapesOriginal);
		final ProbeCounter shapesCounter = ProbeCounter.count(
				InstrSupport.classReaderFor(shapesOriginal),
				EntryProbePolicy.SELECTIVE);
		final Map<String, Integer> shapesEntryIds = collectEntryIdsWithUnconditionalVisitCode(
				shapesOriginal, shapesCounter.getStandardCount());

		final RuntimeData data = new RuntimeData();
		final IRuntime runtime = new SystemPropertiesRuntime();
		runtime.startup(data);
		try {
			final Instrumenter instrumenter = new Instrumenter(runtime);
			instrumenter.setEntryProbes(true);

			final byte[] shapesInstrumented = instrumenter
					.instrument(shapesOriginal, shapesName);
			verifyBytecode(shapesInstrumented);
			assertFramesMatchComputed(shapesInstrumented);

			// Verify try-catch handler range at method start excludes the
			// entry probe.
			final ClassNode shapesNode = readClassNode(shapesInstrumented);
			final MethodNode handlerMethod = findMethodNode(shapesNode,
					"handlerAtMethodStart", "(Ljava/lang/String;)I");
			assertEquals(1, handlerMethod.tryCatchBlocks.size());
			final TryCatchBlockNode tcb = handlerMethod.tryCatchBlocks.get(0);
			final int entryBastoreIdx = findFirstBastoreIndex(handlerMethod);
			final int tcbStartIdx = handlerMethod.instructions
					.indexOf(tcb.start);
			assertTrue("Entry probe must precede try-catch start label",
					entryBastoreIdx >= 0 && entryBastoreIdx < tcbStartIdx);

			// Verify loopFromFirstInsn actually contains a backward jump to a
			// label after the entry probe (confirming the fixture exercises
			// a backward edge to the first original instruction).
			final MethodNode loopMethod = findMethodNode(shapesNode,
					"loopFromFirstInsn", "(I)I");
			final int loopEntryBastoreIdx = findFirstBastoreIndex(loopMethod);
			boolean foundBackwardEdgeAfterEntry = false;
			for (int i = loopEntryBastoreIdx + 1; i < loopMethod.instructions
					.size(); i++) {
				final AbstractInsnNode insn = loopMethod.instructions.get(i);
				if (insn instanceof JumpInsnNode) {
					final int targetIdx = loopMethod.instructions
							.indexOf(((JumpInsnNode) insn).label);
					if (targetIdx > loopEntryBastoreIdx && targetIdx < i) {
						foundBackwardEdgeAfterEntry = true;
						break;
					}
				}
			}
			assertTrue(
					"Expected backward jump targeting a label after entry probe",
					foundBackwardEdgeAfterEntry);

			final TargetLoader loader = new TargetLoader();
			final Class<?> shapesClass = loader.add(shapesName,
					shapesInstrumented);

			// 1. Constructor failing before super() still records entry hit.
			try {
				shapesClass.getConstructor(String.class)
						.newInstance(new Object[] { null });
				fail("Expected NullPointerException");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof NullPointerException);
			}
			final boolean[] liveProbes = data.getExecutionData(
					Long.valueOf(shapesId), shapesName.replace('.', '/'),
					shapesCounter.getCount()).getProbes();
			assertTrue(liveProbes[shapesEntryIds
					.get("<init>(Ljava/lang/String;)V").intValue()]);

			// 2. Constructor with control structure before super().
			final Object instance = shapesClass
					.getConstructor(Boolean.TYPE, Integer.TYPE, Integer.TYPE)
					.newInstance(Boolean.TRUE, Integer.valueOf(10),
							Integer.valueOf(20));
			assertNotNull(instance);
			assertTrue(
					liveProbes[shapesEntryIds.get("<init>(ZII)V").intValue()]);

			// 3. Backward edge to first instruction: entry probe must run once
			// on entry and NOT re-fire on subsequent loop iterations.
			final int loopEntryId = shapesEntryIds.get("loopFromFirstInsn(I)I")
					.intValue();
			final boolean[] observedAfterReset = new boolean[1];
			final int[] iteration = new int[1];
			shapesClass.getField("onLoopBody").set(null, new Runnable() {
				public void run() {
					iteration[0]++;
					if (iteration[0] == 1) {
						assertTrue("Entry probe must be set on iteration 1",
								liveProbes[loopEntryId]);
						liveProbes[loopEntryId] = false;
					} else if (iteration[0] == 2) {
						observedAfterReset[0] = liveProbes[loopEntryId];
					}
				}
			});
			final Object loopResult = shapesClass
					.getMethod("loopFromFirstInsn", Integer.TYPE)
					.invoke(null, Integer.valueOf(3));
			assertEquals(Integer.valueOf(0), loopResult);
			assertEquals(3, iteration[0]);
			assertFalse(
					"Backward edge must jump after entry probe, not re-execute it",
					observedAfterReset[0]);

			// 4. Handler at method start catches NPE normally and records
			// entry hit.
			final Object handled = shapesClass
					.getMethod("handlerAtMethodStart", String.class)
					.invoke(null, new Object[] { null });
			assertEquals(Integer.valueOf(-1), handled);
			assertTrue(liveProbes[shapesEntryIds
					.get("handlerAtMethodStart(Ljava/lang/String;)I")
					.intValue()]);

			// 5. Structured locking method throwing inside synchronized block
			// releases lock cleanly and records entry hit.
			try {
				shapesClass
						.getMethod("structuredLock", Object.class, Integer.TYPE)
						.invoke(null, new Object(), Integer.valueOf(0));
				fail("Expected ArithmeticException");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof ArithmeticException);
			}
			assertTrue(liveProbes[shapesEntryIds
					.get("structuredLock(Ljava/lang/Object;I)I").intValue()]);

			// 6. Class initializer (<clinit>) throwing still records entry hit.
			final String clinitName = FailingClinitTarget.class.getName();
			final long clinitId = CRC64.classId(clinitOriginal);
			final ProbeCounter clinitCounter = ProbeCounter.count(
					InstrSupport.classReaderFor(clinitOriginal),
					EntryProbePolicy.SELECTIVE);
			final Map<String, Integer> clinitEntryIds = collectEntryIdsWithUnconditionalVisitCode(
					clinitOriginal, clinitCounter.getStandardCount());

			final byte[] clinitInstrumented = instrumenter
					.instrument(clinitOriginal, clinitName);
			verifyBytecode(clinitInstrumented);
			assertFramesMatchComputed(clinitInstrumented);

			final Class<?> clinitClass = loader.add(clinitName,
					clinitInstrumented);
			try {
				clinitClass.getField("VALUE").get(null);
				fail("Expected ExceptionInInitializerError");
			} catch (final ExceptionInInitializerError e) {
				assertTrue(e.getCause() instanceof ArithmeticException);
			}

			final ExecutionDataStore store = collectViaExecRoundTrip(data);
			final ExecutionData clinitExec = store.get(clinitId);
			assertNotNull(clinitExec);
			final int clinitEntryId = clinitEntryIds.get("<clinit>()V")
					.intValue();
			assertTrue(clinitExec.getProbes()[clinitEntryId]);
		} finally {
			runtime.shutdown();
		}
	}

	@Test
	public void stock_analyzer_should_produce_identical_per_element_counters_and_unchanged_exec_format()
			throws Exception {
		final byte[] original = TargetLoader
				.getClassDataAsBytes(ImplicitExceptionsTarget.class);
		final String className = ImplicitExceptionsTarget.class.getName();

		final ExecutionDataStore stdStore = runWorkloadAndRoundTripExec(
				original, className, false);
		final ExecutionDataStore extStore = runWorkloadAndRoundTripExec(
				original, className, true);

		assertEquals(0x1007, ExecutionDataWriter.FORMAT_VERSION);

		final IClassCoverage stdCoverage = analyzeSingle(original, stdStore);
		final IClassCoverage extCoverage = analyzeSingle(original, extStore);

		assertClassCoverageEqual(stdCoverage, extCoverage);
	}

	/**
	 * Documents the stock Class ID mismatch behavior when an entry-only hit
	 * exists for version 2 of a class while version 1 of the same class name
	 * also ran:
	 * <ul>
	 * <li>With <code>entryprobes=false</code>, version 2 throws before any
	 * standard probe, so <code>ExecutionData.hasHits()</code> is
	 * <code>false</code> and <code>ExecutionDataWriter</code> omits version 2
	 * from the <code>.exec</code> stream; stock {@link Analyzer} therefore
	 * reports <code>isNoMatch() == true</code>.</li>
	 * <li>With <code>entryprobes=true</code>, version 2 records a tail
	 * entry-probe hit, so <code>ExecutionData.hasHits()</code> is
	 * <code>true</code> and version 2 is written to <code>.exec</code>; stock
	 * {@link Analyzer} therefore reports <code>isNoMatch() == false</code>
	 * while all coverage counters remain identical (zero covered).</li>
	 * </ul>
	 */
	@Test
	public void entry_only_hit_changes_class_id_mismatch_flag_without_changing_coverage_counters()
			throws Exception {
		final String vmName = PKG + "VersionedMismatchTarget";
		final String binaryName = vmName.replace('/', '.');
		final byte[] v1Bytes = buildVersionedTarget(vmName, 1);
		final byte[] v2Bytes = buildVersionedTarget(vmName, 2);
		assertNotEquals(CRC64.classId(v1Bytes), CRC64.classId(v2Bytes));

		final IClassCoverage v2Disabled = runVersionedMismatchScenario(v1Bytes,
				v2Bytes, binaryName, false);
		final IClassCoverage v2Enabled = runVersionedMismatchScenario(v1Bytes,
				v2Bytes, binaryName, true);

		assertTrue(
				"Without entry probes, V2 has no hits in .exec while V1 has the same class name",
				v2Disabled.isNoMatch());
		assertFalse(
				"With entry probes, V2's entry-only hit writes V2's Class ID into .exec",
				v2Enabled.isNoMatch());

		// Per-element coverage counters remain completely identical (zero
		// covered).
		assertEquals(0, v2Disabled.getInstructionCounter().getCoveredCount());
		assertEquals(0, v2Disabled.getMethodCounter().getCoveredCount());
		assertClassCoverageEqual(v2Disabled, v2Enabled);
	}

	private IClassCoverage runVersionedMismatchScenario(final byte[] v1Bytes,
			final byte[] v2Bytes, final String binaryName,
			final boolean entryProbes) throws Exception {
		final RuntimeData data = new RuntimeData();
		final IRuntime runtime = new SystemPropertiesRuntime();
		runtime.startup(data);
		try {
			final Instrumenter instrumenter = new Instrumenter(runtime);
			instrumenter.setEntryProbes(entryProbes);

			final byte[] v1Instr = instrumenter.instrument(v1Bytes,
					binaryName + "@v1");
			final byte[] v2Instr = instrumenter.instrument(v2Bytes,
					binaryName + "@v2");

			// Version 1 executes a normal method -> records standard hit.
			final Class<?> v1Class = new TargetLoader().add(binaryName,
					v1Instr);
			assertEquals(Integer.valueOf(1),
					v1Class.getMethod("normal").invoke(null));

			// Version 2 executes only a method that throws immediately ->
			// zero standard hits (entry-only hit when entryProbes == true).
			final Class<?> v2Class = new TargetLoader().add(binaryName,
					v2Instr);
			try {
				v2Class.getMethod("failImmediately", String.class).invoke(null,
						new Object[] { null });
				fail("Expected NullPointerException");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof NullPointerException);
			}

			final ExecutionDataStore store = collectViaExecRoundTrip(data);
			return analyzeSingle(v2Bytes, store);
		} finally {
			runtime.shutdown();
		}
	}

	@Test
	public void java8_and_java11_interfaces_with_code_should_record_entry_hits_and_use_final_probe_count()
			throws Exception {
		verifyFullInterfaceEntryProbes(Opcodes.V1_8, PKG + "FullItfV8");
		verifyFullInterfaceEntryProbes(Opcodes.V11, PKG + "FullItfV11");
	}

	private void verifyFullInterfaceEntryProbes(final int version,
			final String vmName) throws Exception {
		final byte[] original = buildRichInterface(version, vmName, true, true,
				false);
		final byte[] implBytes = buildInterfaceImpl(version, vmName + "Impl",
				vmName);

		// Verify counting matches instrumentation and every generated accessor
		// uses the final probe count (N_std + M_entry).
		final RecordingAccessorGenerator stdGen = new RecordingAccessorGenerator();
		final Instrumenter stdInstrGen = new Instrumenter(stdGen);
		final byte[] stdBytes = stdInstrGen.instrument(original, vmName);

		final RecordingAccessorGenerator extGen = new RecordingAccessorGenerator();
		final Instrumenter extInstrGen = new Instrumenter(extGen);
		extInstrGen.setEntryProbes(true);
		final byte[] extBytes = extInstrGen.instrument(original, vmName);

		verifyBytecode(extBytes);
		assertFramesMatchComputed(extBytes);

		final ProbeCounter counter = ProbeCounter.count(
				InstrSupport.classReaderFor(original),
				EntryProbePolicy.SELECTIVE);
		// Standard methods with code: <clinit>, defaultFail, staticFail,
		// safeDefault, safeStatic (5 standard probes).
		// Eligible for entry probes: <clinit>, defaultFail, staticFail (3).
		// Skipped: abs (abstract), safeDefault (constant), safeStatic (void).
		assertEquals(5, counter.getStandardCount());
		assertEquals(3, counter.getEntryCount());
		assertEquals(8, counter.getCount());
		assertEquals(stdGen.probeCount, counter.getStandardCount());
		assertEquals(version == Opcodes.V1_8 ? 2 : 1,
				extGen.allProbeCounts.size());
		for (final Integer count : extGen.allProbeCounts) {
			assertEquals(Integer.valueOf(counter.getCount()), count);
		}

		// Verify standard Probe IDs are preserved and tail IDs are appended.
		final Map<String, List<Integer>> stdWrites = extractProbeWrites(
				stdBytes);
		final Map<String, List<Integer>> extWrites = extractProbeWrites(
				extBytes);
		assertEquals(stdWrites.keySet(), extWrites.keySet());
		assertTrue(extWrites.get("abs()V").isEmpty());
		assertEquals(stdWrites.get("safeDefault()I"),
				extWrites.get("safeDefault()I"));
		assertEquals(stdWrites.get("safeStatic()V"),
				extWrites.get("safeStatic()V"));

		final List<Integer> clinitWrites = extWrites.get("<clinit>()V");
		assertEquals(2, clinitWrites.size());
		assertEquals(Integer.valueOf(5), clinitWrites.get(0));
		assertEquals(stdWrites.get("<clinit>()V"), clinitWrites.subList(1, 2));

		final List<Integer> defaultWrites = extWrites
				.get("defaultFail(Ljava/lang/String;)I");
		assertEquals(2, defaultWrites.size());
		assertEquals(Integer.valueOf(6), defaultWrites.get(0));
		assertEquals(stdWrites.get("defaultFail(Ljava/lang/String;)I"),
				defaultWrites.subList(1, 2));

		final List<Integer> staticWrites = extWrites.get("staticFail(I)I");
		assertEquals(2, staticWrites.size());
		assertEquals(Integer.valueOf(7), staticWrites.get(0));
		assertEquals(stdWrites.get("staticFail(I)I"),
				staticWrites.subList(1, 2));

		// End-to-end execution: disabled vs enabled stock Analyzer parity and
		// entry hits recorded on failing default/static methods.
		final ExecutionDataStore disabledStore = runInterfaceWorkload(original,
				implBytes, vmName, false);
		final ExecutionDataStore enabledStore = runInterfaceWorkload(original,
				implBytes, vmName, true);

		final ExecutionData execData = enabledStore
				.get(CRC64.classId(original));
		assertNotNull(execData);
		final boolean[] probes = execData.getProbes();
		assertEquals(8, probes.length);
		// <clinit> ran normally -> both std and entry hit
		assertTrue(probes[stdWrites.get("<clinit>()V").get(0).intValue()]);
		assertTrue(probes[5]);
		// defaultFail threw NPE -> std unhit, entry hit
		assertFalse(probes[stdWrites.get("defaultFail(Ljava/lang/String;)I")
				.get(0).intValue()]);
		assertTrue(probes[6]);
		// staticFail threw ArithmeticException -> std unhit, entry hit
		assertFalse(probes[stdWrites.get("staticFail(I)I").get(0).intValue()]);
		assertTrue(probes[7]);
		// safeDefault and safeStatic ran -> standard probes hit (no entry
		// probe needed)
		assertTrue(probes[stdWrites.get("safeDefault()I").get(0).intValue()]);
		assertTrue(probes[stdWrites.get("safeStatic()V").get(0).intValue()]);

		// Stock per-element coverage must be identical.
		final IClassCoverage disabledCov = analyzeSingle(original,
				disabledStore);
		final IClassCoverage enabledCov = analyzeSingle(original, enabledStore);
		assertClassCoverageEqual(disabledCov, enabledCov);
	}

	private ExecutionDataStore runInterfaceWorkload(final byte[] itfOriginal,
			final byte[] implBytes, final String itfVmName,
			final boolean entryProbes) throws Exception {
		final RuntimeData data = new RuntimeData();
		final IRuntime runtime = new SystemPropertiesRuntime();
		runtime.startup(data);
		try {
			final Instrumenter instr = new Instrumenter(runtime);
			instr.setEntryProbes(entryProbes);
			final byte[] itfInstr = instr.instrument(itfOriginal, itfVmName);
			verifyBytecode(itfInstr);

			final TargetLoader loader = new TargetLoader();
			final Class<?> itfClass = loader.add(itfVmName.replace('/', '.'),
					itfInstr);
			final Class<?> implClass = loader
					.add((itfVmName + "Impl").replace('/', '.'), implBytes);
			final Object impl = implClass.getDeclaredConstructor()
					.newInstance();

			// Invoke failing default method
			try {
				itfClass.getMethod("defaultFail", String.class).invoke(impl,
						new Object[] { null });
				fail("Expected NullPointerException");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof NullPointerException);
			}
			// Invoke failing static method
			try {
				itfClass.getMethod("staticFail", Integer.TYPE).invoke(null,
						Integer.valueOf(0));
				fail("Expected ArithmeticException");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof ArithmeticException);
			}
			// Invoke proven-safe default and static methods
			assertEquals(Integer.valueOf(42),
					itfClass.getMethod("safeDefault").invoke(impl));
			itfClass.getMethod("safeStatic").invoke(null);

			return collectViaExecRoundTrip(data);
		} finally {
			runtime.shutdown();
		}
	}

	@Test
	public void java8_and_java11_interfaces_without_clinit_and_clinit_only_interfaces_should_record_entry_hits()
			throws Exception {
		for (final int version : new int[] { Opcodes.V1_8, Opcodes.V11 }) {
			final String suffix = version == Opcodes.V1_8 ? "V8" : "V11";

			// 1. Interface with default/static methods and NO original <clinit>
			final String noClinitName = PKG + "NoClinitItf" + suffix;
			final byte[] noClinitBytes = buildRichInterface(version,
					noClinitName, false, true, false);
			final byte[] implBytes = buildInterfaceImpl(version,
					noClinitName + "Impl", noClinitName);

			final RecordingAccessorGenerator gen = new RecordingAccessorGenerator();
			final Instrumenter checkInstr = new Instrumenter(gen);
			checkInstr.setEntryProbes(true);
			final byte[] instrumented = checkInstr.instrument(noClinitBytes,
					noClinitName);
			verifyBytecode(instrumented);
			// 4 std (defaultFail, staticFail, safeDefault, safeStatic) + 2
			// entry (defaultFail, staticFail) = 6
			assertEquals(version == Opcodes.V1_8 ? 2 : 1,
					gen.allProbeCounts.size());
			for (final Integer c : gen.allProbeCounts) {
				assertEquals(Integer.valueOf(6), c);
			}

			final ExecutionDataStore disabledStore = runInterfaceWorkload(
					noClinitBytes, implBytes, noClinitName, false);
			final ExecutionDataStore enabledStore = runInterfaceWorkload(
					noClinitBytes, implBytes, noClinitName, true);
			final ExecutionData execData = enabledStore
					.get(CRC64.classId(noClinitBytes));
			assertNotNull(execData);
			assertEquals(6, execData.getProbes().length);
			assertFalse(execData.getProbes()[0]);
			assertFalse(execData.getProbes()[1]);
			assertTrue(execData.getProbes()[2]);
			assertTrue(execData.getProbes()[3]);
			assertTrue(execData.getProbes()[4]);
			assertTrue(execData.getProbes()[5]);
			assertClassCoverageEqual(
					analyzeSingle(noClinitBytes, disabledStore),
					analyzeSingle(noClinitBytes, enabledStore));

			// 2. Interface with ONLY failing <clinit> and abstract method
			// (uses LocalProbeArrayStrategy with final count = 2)
			final String clinitOnlyName = PKG + "ClinitOnlyItf" + suffix;
			final byte[] clinitOnlyBytes = buildRichInterface(version,
					clinitOnlyName, true, false, true);
			final RecordingAccessorGenerator clinitGen = new RecordingAccessorGenerator();
			final Instrumenter clinitCheckInstr = new Instrumenter(clinitGen);
			clinitCheckInstr.setEntryProbes(true);
			final byte[] clinitOnlyInstr = clinitCheckInstr
					.instrument(clinitOnlyBytes, clinitOnlyName);
			verifyBytecode(clinitOnlyInstr);
			assertEquals(Arrays.asList(Integer.valueOf(2)),
					clinitGen.allProbeCounts);

			final RuntimeData data = new RuntimeData();
			final IRuntime runtime = new SystemPropertiesRuntime();
			runtime.startup(data);
			try {
				final Instrumenter rtInstr = new Instrumenter(runtime);
				rtInstr.setEntryProbes(true);
				final byte[] rtBytes = rtInstr.instrument(clinitOnlyBytes,
						clinitOnlyName);
				final Class<?> itfClass = new TargetLoader()
						.add(clinitOnlyName.replace('/', '.'), rtBytes);
				try {
					itfClass.getField("FLAG").get(null);
					fail("Expected ExceptionInInitializerError");
				} catch (final ExceptionInInitializerError e) {
					assertTrue(e.getCause() instanceof ArithmeticException);
				}
				final ExecutionDataStore store = collectViaExecRoundTrip(data);
				final ExecutionData clinitExec = store
						.get(CRC64.classId(clinitOnlyBytes));
				assertNotNull(clinitExec);
				assertEquals(2, clinitExec.getProbes().length);
				assertFalse(clinitExec.getProbes()[0]);
				assertTrue(clinitExec.getProbes()[1]);
				final IClassCoverage cov = analyzeSingle(clinitOnlyBytes,
						store);
				assertEquals(0, cov.getMethodCounter().getCoveredCount());
			} finally {
				runtime.shutdown();
			}
		}
	}

	@Test
	public void abstract_only_interfaces_should_get_no_probes()
			throws Exception {
		final byte[][] abstractInterfaces = new byte[][] {
				buildInterface(Opcodes.V1_8, PKG + "ItfV8AbstractOnly", false,
						false),
				buildInterface(Opcodes.V11, PKG + "ItfV11AbstractOnly", false,
						false) };

		for (final byte[] original : abstractInterfaces) {
			final ProbeCounter stdCounter = ProbeCounter.count(
					InstrSupport.classReaderFor(original),
					EntryProbePolicy.NONE);
			final ProbeCounter extCounter = ProbeCounter.count(
					InstrSupport.classReaderFor(original),
					EntryProbePolicy.SELECTIVE);
			assertEquals(0, stdCounter.getCount());
			assertEquals(0, extCounter.getStandardCount());
			assertEquals(0, extCounter.getEntryCount());
			assertEquals(0, extCounter.getCount());

			final RecordingAccessorGenerator stdGen = new RecordingAccessorGenerator();
			final Instrumenter stdInstr = new Instrumenter(stdGen);
			final byte[] stdBytes = stdInstr.instrument(original, "AbsItf");

			final RecordingAccessorGenerator extGen = new RecordingAccessorGenerator();
			final Instrumenter extInstr = new Instrumenter(extGen);
			extInstr.setEntryProbes(true);
			final byte[] extBytes = extInstr.instrument(original, "AbsItf");

			assertArrayEquals(stdBytes, extBytes);
			assertTrue(stdGen.allProbeCounts.isEmpty());
			assertTrue(extGen.allProbeCounts.isEmpty());
		}
	}

	@Test
	public void selective_skipping_should_skip_only_proven_safe_returns_and_keep_getters_setters_and_uncertain_methods()
			throws Exception {
		final byte[] compiled = TargetLoader
				.getClassDataAsBytes(SelectiveEligibilityTarget.class);
		final byte[][] variants = new byte[][] {
				withClassVersion(compiled, Opcodes.V1_8),
				withClassVersion(compiled, Opcodes.V11),
				stripDebugInfo(compiled) };

		final List<String> expectedSkipped = Arrays.asList("emptyVoid()V",
				"ignoreArg(Ljava/lang/String;)V",
				"returnNull()Ljava/lang/Object;", "returnTrue()Z",
				"returnSmallInt()I", "returnLargeInt()I", "returnLong()J",
				"returnFloat()F", "returnDouble()D",
				"returnString()Ljava/lang/String;");
		final List<String> expectedKept = Arrays.asList("<init>()V",
				"getValue()I", "setValue(I)V", "getStaticValue()I",
				"setStaticValue(I)V", "returnParam(I)I",
				"returnThis()Ljava/lang/Object;",
				"returnClassLiteral()Ljava/lang/Class;", "syncEmpty()V",
				"syncConst()I", "branchConst(Z)I", "throwNull()V",
				"implicitNpe(Ljava/lang/String;)I");

		for (final byte[] variant : variants) {
			final RecordingAccessorGenerator stdGen = new RecordingAccessorGenerator();
			final Instrumenter stdInstr = new Instrumenter(stdGen);
			final byte[] stdBytes = stdInstr.instrument(variant,
					"SelectiveEligibilityTarget");

			final RecordingAccessorGenerator extGen = new RecordingAccessorGenerator();
			final Instrumenter extInstr = new Instrumenter(extGen);
			extInstr.setEntryProbes(true);
			final byte[] extBytes = extInstr.instrument(variant,
					"SelectiveEligibilityTarget");
			verifyBytecode(extBytes);

			final ProbeCounter counter = ProbeCounter.count(
					InstrSupport.classReaderFor(variant),
					EntryProbePolicy.SELECTIVE);
			assertEquals(stdGen.probeCount, counter.getStandardCount());
			assertEquals(expectedKept.size(), counter.getEntryCount());
			assertEquals(counter.getCount(), extGen.probeCount);

			final Map<String, List<Integer>> stdWrites = extractProbeWrites(
					stdBytes);
			final Map<String, List<Integer>> extWrites = extractProbeWrites(
					extBytes);
			assertEquals(stdWrites.keySet(), extWrites.keySet());

			int nextEntryId = counter.getStandardCount();
			for (final Map.Entry<String, List<Integer>> entry : stdWrites
					.entrySet()) {
				final String key = entry.getKey();
				final List<Integer> stdIds = entry.getValue();
				final List<Integer> extIds = extWrites.get(key);
				if (expectedSkipped.contains(key)) {
					assertEquals(
							"Proven-safe method should have no entry probe: "
									+ key,
							stdIds, extIds);
				} else if (expectedKept.contains(key)) {
					assertEquals(
							"Non-trivial/getter/setter/uncertain method must keep entry probe: "
									+ key,
							stdIds.size() + 1, extIds.size());
					assertEquals(Integer.valueOf(nextEntryId++), extIds.get(0));
					assertEquals(stdIds, extIds.subList(1, extIds.size()));
				} else {
					fail("Unexpected method in SelectiveEligibilityTarget: "
							+ key);
				}
			}
			assertEquals(counter.getCount(), nextEntryId);
		}

		// End-to-end execution: proven-safe methods still hit their standard
		// probes, throwing method records entry-only hit, and stock Analyzer
		// coverage matches disabled mode.
		final ExecutionDataStore disabledStore = runSelectiveTargetWorkload(
				compiled, false);
		final ExecutionDataStore enabledStore = runSelectiveTargetWorkload(
				compiled, true);

		final Map<String, List<Integer>> extWrites;
		{
			final Instrumenter instr = new Instrumenter(
					new SystemPropertiesRuntime());
			instr.setEntryProbes(true);
			extWrites = extractProbeWrites(
					instr.instrument(compiled, "SelectiveEligibilityTarget"));
		}
		final ExecutionData execData = enabledStore
				.get(CRC64.classId(compiled));
		assertNotNull(execData);
		final boolean[] probes = execData.getProbes();
		// throwNull() keeps its entry probe and hits it before ATHROW
		final List<Integer> throwNullIds = extWrites.get("throwNull()V");
		assertEquals(2, throwNullIds.size());
		assertTrue(probes[throwNullIds.get(0).intValue()]);
		assertTrue(probes[throwNullIds.get(1).intValue()]);
		// implicitNpe(null) throws before standard probe -> entry hit, std
		// unhit
		final List<Integer> npeIds = extWrites
				.get("implicitNpe(Ljava/lang/String;)I");
		assertEquals(2, npeIds.size());
		assertTrue(probes[npeIds.get(0).intValue()]);
		assertFalse(probes[npeIds.get(1).intValue()]);
		// Proven-safe methods hit their standard probe
		for (final String safeKey : expectedSkipped) {
			final List<Integer> ids = extWrites.get(safeKey);
			assertEquals(1, ids.size());
			assertTrue("Standard probe should be hit for " + safeKey,
					probes[ids.get(0).intValue()]);
		}
		assertClassCoverageEqual(analyzeSingle(compiled, disabledStore),
				analyzeSingle(compiled, enabledStore));
	}

	private ExecutionDataStore runSelectiveTargetWorkload(final byte[] original,
			final boolean entryProbes) throws Exception {
		final RuntimeData data = new RuntimeData();
		final IRuntime runtime = new SystemPropertiesRuntime();
		runtime.startup(data);
		try {
			final Instrumenter instr = new Instrumenter(runtime);
			instr.setEntryProbes(entryProbes);
			final byte[] instrumented = instr.instrument(original,
					SelectiveEligibilityTarget.class.getName());
			verifyBytecode(instrumented);

			final Class<?> loaded = new TargetLoader().add(
					SelectiveEligibilityTarget.class.getName(), instrumented);
			final Object instance = loaded.getDeclaredConstructor()
					.newInstance();
			loaded.getMethod("emptyVoid").invoke(null);
			loaded.getMethod("ignoreArg", String.class).invoke(null,
					new Object[] { null });
			loaded.getMethod("returnNull").invoke(null);
			loaded.getMethod("returnTrue").invoke(null);
			loaded.getMethod("returnSmallInt").invoke(null);
			loaded.getMethod("returnLargeInt").invoke(null);
			loaded.getMethod("returnLong").invoke(null);
			loaded.getMethod("returnFloat").invoke(null);
			loaded.getMethod("returnDouble").invoke(null);
			loaded.getMethod("returnString").invoke(null);
			loaded.getMethod("setValue", Integer.TYPE).invoke(instance,
					Integer.valueOf(7));
			assertEquals(Integer.valueOf(7),
					loaded.getMethod("getValue").invoke(instance));
			loaded.getMethod("setStaticValue", Integer.TYPE).invoke(null,
					Integer.valueOf(9));
			assertEquals(Integer.valueOf(9),
					loaded.getMethod("getStaticValue").invoke(null));
			loaded.getMethod("returnParam", Integer.TYPE).invoke(null,
					Integer.valueOf(3));
			loaded.getMethod("returnThis").invoke(instance);
			assertEquals(String.class,
					loaded.getMethod("returnClassLiteral").invoke(null));
			loaded.getMethod("syncEmpty").invoke(null);
			loaded.getMethod("syncConst").invoke(null);
			loaded.getMethod("branchConst", Boolean.TYPE).invoke(null,
					Boolean.TRUE);
			try {
				loaded.getMethod("throwNull").invoke(null);
				fail("Expected NullPointerException");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof NullPointerException);
			}
			try {
				loaded.getMethod("implicitNpe", String.class).invoke(null,
						new Object[] { null });
				fail("Expected NullPointerException");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof NullPointerException);
			}
			return collectViaExecRoundTrip(data);
		} finally {
			runtime.shutdown();
		}
	}

	@Test
	public void empty_abstract_class_and_java5_class_should_instrument_cleanly()
			throws Exception {
		// Abstract-only class with no <init> and no concrete methods (N_std=0,
		// M_entry=0).
		final ClassWriter emptyCw = new ClassWriter(0);
		emptyCw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
				PKG + "AbstractOnlyClass", null, "java/lang/Object", null);
		emptyCw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "a",
				"()V", null, null).visitEnd();
		emptyCw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, "n", "()V",
				null, null).visitEnd();
		emptyCw.visitEnd();
		final byte[] emptyBytes = emptyCw.toByteArray();

		final ProbeCounter emptyCounter = ProbeCounter.count(
				InstrSupport.classReaderFor(emptyBytes),
				EntryProbePolicy.SELECTIVE);
		assertEquals(0, emptyCounter.getStandardCount());
		assertEquals(0, emptyCounter.getEntryCount());
		assertEquals(0, emptyCounter.getCount());

		final RecordingAccessorGenerator gen = new RecordingAccessorGenerator();
		final Instrumenter instr = new Instrumenter(gen);
		instr.setEntryProbes(true);
		final byte[] emptyInstr = instr.instrument(emptyBytes, "Empty");
		verifyBytecode(emptyInstr);
		assertEquals(0, gen.probeCount);

		// Java 1.5 class (needsFrames == false) with an implicit NPE method.
		final ClassWriter v5Cw = new ClassWriter(0);
		final String v5VmName = PKG + "Java5EntryTarget";
		v5Cw.visit(Opcodes.V1_5, Opcodes.ACC_PUBLIC, v5VmName, null,
				"java/lang/Object", null);
		final MethodVisitor mv = v5Cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "boom",
				"(Ljava/lang/String;)I", null, null);
		mv.visitCode();
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length",
				"()I", false);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(1, 1);
		mv.visitEnd();
		v5Cw.visitEnd();
		final byte[] v5Bytes = v5Cw.toByteArray();

		final RuntimeData data = new RuntimeData();
		final IRuntime runtime = new SystemPropertiesRuntime();
		runtime.startup(data);
		try {
			final Instrumenter v5Instr = new Instrumenter(runtime);
			v5Instr.setEntryProbes(true);
			final byte[] instrumented = v5Instr.instrument(v5Bytes, v5VmName);
			verifyBytecode(instrumented);
			final Class<?> loaded = new TargetLoader()
					.add(v5VmName.replace('/', '.'), instrumented);
			try {
				loaded.getMethod("boom", String.class).invoke(null,
						new Object[] { null });
				fail("Expected NullPointerException");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof NullPointerException);
			}
			final ExecutionData execData = collectViaExecRoundTrip(data)
					.get(CRC64.classId(v5Bytes));
			assertNotNull(execData);
			assertEquals(2, execData.getProbes().length);
			assertFalse(execData.getProbes()[0]);
			assertTrue(execData.getProbes()[1]);
		} finally {
			runtime.shutdown();
		}
	}

	// === Helpers ===

	private interface MethodInvoker {
		void invoke(Class<?> clazz) throws Exception;
	}

	private static final class RecordingAccessorGenerator
			implements IExecutionDataAccessorGenerator {

		int probeCount;
		final List<Integer> allProbeCounts = new ArrayList<Integer>();

		public int generateDataAccessor(final long classId,
				final String classname, final int probeCount,
				final MethodVisitor mv) {
			this.probeCount = probeCount;
			this.allProbeCounts.add(Integer.valueOf(probeCount));
			InstrSupport.push(mv, probeCount);
			mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_BOOLEAN);
			return 1;
		}

	}

	private static ExecutionDataStore runWorkloadAndRoundTripExec(
			final byte[] original, final String className,
			final boolean entryProbes) throws Exception {
		final RuntimeData data = new RuntimeData();
		final IRuntime runtime = new SystemPropertiesRuntime();
		runtime.startup(data);
		try {
			final Instrumenter instrumenter = new Instrumenter(runtime);
			instrumenter.setEntryProbes(entryProbes);
			final byte[] instrumented = instrumenter.instrument(original,
					className);
			verifyBytecode(instrumented);

			final Class<?> loaded = new TargetLoader().add(className,
					instrumented);
			// Normal paths
			assertEquals(Integer.valueOf(6),
					loaded.getMethod("branching", Integer.TYPE).invoke(null,
							Integer.valueOf(5)));
			// Implicit exception path (throws before standard probe)
			try {
				loaded.getMethod("nullAccess", String.class).invoke(null,
						new Object[] { null });
				fail("Expected NullPointerException");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof NullPointerException);
			}
			try {
				loaded.getMethod("divisionByZero", Integer.TYPE).invoke(null,
						Integer.valueOf(0));
				fail("Expected ArithmeticException");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof ArithmeticException);
			}

			return collectViaExecRoundTrip(data);
		} finally {
			runtime.shutdown();
		}
	}

	private static ExecutionDataStore collectViaExecRoundTrip(
			final RuntimeData data) throws IOException {
		final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		final ExecutionDataWriter writer = new ExecutionDataWriter(buffer);
		data.collect(writer, writer, false);
		writer.flush();

		final byte[] execBytes = buffer.toByteArray();
		final byte[] header = ExecutionDataWriter.getFileHeader();
		assertTrue(execBytes.length >= header.length);
		assertArrayEquals(header, Arrays.copyOf(execBytes, header.length));

		final ExecutionDataStore store = new ExecutionDataStore();
		final ExecutionDataReader reader = new ExecutionDataReader(
				new ByteArrayInputStream(execBytes));
		reader.setExecutionDataVisitor(store);
		reader.setSessionInfoVisitor(new SessionInfoStore());
		reader.read();
		return store;
	}

	private static IClassCoverage analyzeSingle(final byte[] original,
			final ExecutionDataStore store) throws IOException {
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(original, "Target");
		assertEquals(1, builder.getClasses().size());
		return builder.getClasses().iterator().next();
	}

	private static IMethodCoverage findMethod(final IClassCoverage coverage,
			final String methodKey) {
		for (final IMethodCoverage m : coverage.getMethods()) {
			if ((m.getName() + m.getDesc()).equals(methodKey)) {
				return m;
			}
		}
		fail("Method not found in coverage: " + methodKey);
		return null;
	}

	private static void assertClassCoverageEqual(final IClassCoverage expected,
			final IClassCoverage actual) {
		assertEquals(expected.getName(), actual.getName());
		assertCounterEqual("class.instruction",
				expected.getInstructionCounter(),
				actual.getInstructionCounter());
		assertCounterEqual("class.branch", expected.getBranchCounter(),
				actual.getBranchCounter());
		assertCounterEqual("class.line", expected.getLineCounter(),
				actual.getLineCounter());
		assertCounterEqual("class.method", expected.getMethodCounter(),
				actual.getMethodCounter());
		assertCounterEqual("class.complexity", expected.getComplexityCounter(),
				actual.getComplexityCounter());
		assertCounterEqual("class.class", expected.getClassCounter(),
				actual.getClassCounter());

		final Map<String, IMethodCoverage> expectedMethods = new HashMap<String, IMethodCoverage>();
		for (final IMethodCoverage m : expected.getMethods()) {
			expectedMethods.put(m.getName() + m.getDesc(), m);
		}
		final Map<String, IMethodCoverage> actualMethods = new HashMap<String, IMethodCoverage>();
		for (final IMethodCoverage m : actual.getMethods()) {
			actualMethods.put(m.getName() + m.getDesc(), m);
		}
		assertEquals(expectedMethods.keySet(), actualMethods.keySet());
		for (final Map.Entry<String, IMethodCoverage> e : expectedMethods
				.entrySet()) {
			final String key = e.getKey();
			final IMethodCoverage em = e.getValue();
			final IMethodCoverage am = actualMethods.get(key);
			assertCounterEqual(key + ".instruction", em.getInstructionCounter(),
					am.getInstructionCounter());
			assertCounterEqual(key + ".branch", em.getBranchCounter(),
					am.getBranchCounter());
			assertCounterEqual(key + ".line", em.getLineCounter(),
					am.getLineCounter());
			assertCounterEqual(key + ".method", em.getMethodCounter(),
					am.getMethodCounter());
			assertCounterEqual(key + ".complexity", em.getComplexityCounter(),
					am.getComplexityCounter());
		}

		assertEquals(expected.getFirstLine(), actual.getFirstLine());
		assertEquals(expected.getLastLine(), actual.getLastLine());
		if (expected.getFirstLine() > 0) {
			for (int line = expected.getFirstLine(); line <= expected
					.getLastLine(); line++) {
				final ILine el = expected.getLine(line);
				final ILine al = actual.getLine(line);
				assertCounterEqual("line " + line + ".instruction",
						el.getInstructionCounter(), al.getInstructionCounter());
				assertCounterEqual("line " + line + ".branch",
						el.getBranchCounter(), al.getBranchCounter());
			}
		}
	}

	private static void assertCounterEqual(final String label,
			final ICounter expected, final ICounter actual) {
		assertEquals(label + " missed", expected.getMissedCount(),
				actual.getMissedCount());
		assertEquals(label + " covered", expected.getCoveredCount(),
				actual.getCoveredCount());
	}

	private static Map<String, Integer> collectEntryIdsWithUnconditionalVisitCode(
			final byte[] classBytes, final int tailStart) {
		final Map<String, Integer> result = new LinkedHashMap<String, Integer>();
		final ClassProbesVisitor visitor = new ClassProbesVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(final int access,
					final String name, final String desc,
					final String signature, final String[] exceptions) {
				return new MethodProbesVisitor() {
					@Override
					public void accept(final MethodNode methodNode,
							final MethodVisitor methodVisitor) {
						methodVisitor.visitCode();
						methodNode.instructions.accept(methodVisitor);
						methodVisitor.visitEnd();
					}

					@Override
					public void visitEntryProbe(final int probeId) {
						final String key = name + desc;
						assertFalse("Duplicate entry probe for " + key,
								result.containsKey(key));
						result.put(key, Integer.valueOf(probeId));
					}
				};
			}

			@Override
			public void visitTotalProbeCount(final int count) {
			}
		};
		InstrSupport.classReaderFor(classBytes).accept(new ClassProbesAdapter(
				visitor, false, EntryProbePolicy.SELECTIVE, tailStart), 0);
		return result;
	}

	private static Map<String, List<Integer>> extractProbeWrites(
			final byte[] instrumentedBytes) {
		final ClassNode cn = readClassNode(instrumentedBytes);
		final Map<String, List<Integer>> result = new LinkedHashMap<String, List<Integer>>();
		for (final MethodNode mn : cn.methods) {
			if (InstrSupport.INITMETHOD_NAME.equals(mn.name)) {
				continue;
			}
			final int probeVar = probeVariableSlot(mn.access, mn.desc);
			final List<Integer> ids = new ArrayList<Integer>();
			for (AbstractInsnNode n = mn.instructions
					.getFirst(); n != null; n = n.getNext()) {
				if (n instanceof VarInsnNode && n.getOpcode() == Opcodes.ALOAD
						&& ((VarInsnNode) n).var == probeVar) {
					final AbstractInsnNode push = n.getNext();
					final AbstractInsnNode one = push != null ? push.getNext()
							: null;
					final AbstractInsnNode store = one != null ? one.getNext()
							: null;
					if (one != null && one.getOpcode() == Opcodes.ICONST_1
							&& store != null
							&& store.getOpcode() == Opcodes.BASTORE) {
						ids.add(Integer.valueOf(readIntPush(push)));
						n = store;
					}
				}
			}
			result.put(mn.name + mn.desc, ids);
		}
		return result;
	}

	private static int probeVariableSlot(final int access, final String desc) {
		int pos = (access & Opcodes.ACC_STATIC) == 0 ? 1 : 0;
		for (final Type t : Type.getArgumentTypes(desc)) {
			pos += t.getSize();
		}
		return pos + 1;
	}

	private static int readIntPush(final AbstractInsnNode node) {
		final int op = node.getOpcode();
		if (op >= Opcodes.ICONST_M1 && op <= Opcodes.ICONST_5) {
			return op - Opcodes.ICONST_0;
		}
		if (node instanceof IntInsnNode
				&& (op == Opcodes.BIPUSH || op == Opcodes.SIPUSH)) {
			return ((IntInsnNode) node).operand;
		}
		if (node instanceof LdcInsnNode
				&& ((LdcInsnNode) node).cst instanceof Integer) {
			return ((Integer) ((LdcInsnNode) node).cst).intValue();
		}
		throw new AssertionError("Expected int push instruction, got " + node);
	}

	private static int findFirstBastoreIndex(final MethodNode method) {
		for (int i = 0; i < method.instructions.size(); i++) {
			if (method.instructions.get(i).getOpcode() == Opcodes.BASTORE) {
				return i;
			}
		}
		return -1;
	}

	private static int countNodes(final MethodNode method,
			final Class<?> nodeType) {
		int count = 0;
		for (AbstractInsnNode n = method.instructions
				.getFirst(); n != null; n = n.getNext()) {
			if (nodeType.isInstance(n)) {
				count++;
			}
		}
		return count;
	}

	private static MethodNode findMethodNode(final ClassNode cn,
			final String name, final String desc) {
		for (final MethodNode mn : cn.methods) {
			if (mn.name.equals(name) && mn.desc.equals(desc)) {
				return mn;
			}
		}
		fail("MethodNode not found: " + name + desc);
		return null;
	}

	private static ClassNode readClassNode(final byte[] bytes) {
		final ClassNode cn = new ClassNode();
		InstrSupport.classReaderFor(bytes).accept(cn,
				ClassReader.EXPAND_FRAMES);
		return cn;
	}

	private static void verifyBytecode(final byte[] classBytes) {
		final StringWriter sw = new StringWriter();
		CheckClassAdapter.verify(InstrSupport.classReaderFor(classBytes),
				MethodEntryProbesTest.class.getClassLoader(), false,
				new PrintWriter(sw));
		assertEquals("Bytecode verification failed:\n" + sw.toString(), "",
				sw.toString());
	}

	private static void assertFramesMatchComputed(final byte[] instrumented) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
			@Override
			protected ClassLoader getClassLoader() {
				return MethodEntryProbesTest.class.getClassLoader();
			}
		};
		InstrSupport.classReaderFor(instrumented).accept(cw, 0);
		assertEquals(dumpWithoutMaxStack(cw.toByteArray()),
				dumpWithoutMaxStack(instrumented));
	}

	private static String dumpWithoutMaxStack(final byte[] bytes) {
		final StringWriter buffer = new StringWriter();
		final PrintWriter writer = new PrintWriter(buffer);
		InstrSupport.classReaderFor(bytes).accept(new ClassVisitor(
				InstrSupport.ASM_API_VERSION, new TraceClassVisitor(writer)) {
			@Override
			public MethodVisitor visitMethod(final int access,
					final String name, final String desc,
					final String signature, final String[] exceptions) {
				final MethodVisitor mv = super.visitMethod(access, name, desc,
						signature, exceptions);
				return new MethodVisitor(InstrSupport.ASM_API_VERSION, mv) {
					@Override
					public void visitMaxs(final int maxStack,
							final int maxLocals) {
						super.visitMaxs(-1, maxLocals);
					}
				};
			}
		}, ClassReader.EXPAND_FRAMES);
		return buffer.toString();
	}

	private static byte[] stripDebugInfo(final byte[] source) {
		final ClassWriter cw = new ClassWriter(0);
		InstrSupport.classReaderFor(source).accept(cw, ClassReader.SKIP_DEBUG);
		return cw.toByteArray();
	}

	private static byte[] withClassVersion(final byte[] source,
			final int targetVersion) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
			@Override
			protected ClassLoader getClassLoader() {
				return MethodEntryProbesTest.class.getClassLoader();
			}
		};
		InstrSupport.classReaderFor(source)
				.accept(new ClassVisitor(InstrSupport.ASM_API_VERSION, cw) {
					@Override
					public void visit(final int version, final int access,
							final String name, final String signature,
							final String superName, final String[] interfaces) {
						super.visit(targetVersion, access, name, signature,
								superName, interfaces);
					}
				}, 0);
		return cw.toByteArray();
	}

	private static byte[] buildMixedClass(final int version,
			final String internalName) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(version, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
				internalName, null, "java/lang/Object", null);

		// <init>
		MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V",
				null, null);
		mv.visitCode();
		Label l0 = new Label();
		mv.visitLabel(l0);
		mv.visitLineNumber(10, l0);
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>",
				"()V", false);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		// concreteA (branching)
		mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "concreteA", "(I)I", null,
				null);
		mv.visitCode();
		Label a0 = new Label();
		Label a1 = new Label();
		mv.visitLabel(a0);
		mv.visitLineNumber(20, a0);
		mv.visitVarInsn(Opcodes.ILOAD, 1);
		mv.visitJumpInsn(Opcodes.IFEQ, a1);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitLabel(a1);
		mv.visitLineNumber(22, a1);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		// abstractM between concrete methods
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "abstractM",
				"()V", null, null).visitEnd();

		// nativeM between concrete methods
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, "nativeM",
				"(I)I", null, null).visitEnd();

		// concreteB (simple return)
		mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "concreteB", "()I", null, null);
		mv.visitCode();
		Label b0 = new Label();
		mv.visitLabel(b0);
		mv.visitLineNumber(30, b0);
		mv.visitIntInsn(Opcodes.BIPUSH, 7);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		// concreteC (try-catch starting at first label)
		mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "concreteC",
				"(Ljava/lang/String;)I", null, null);
		mv.visitCode();
		Label tryStart = new Label();
		Label tryEnd = new Label();
		Label handler = new Label();
		mv.visitTryCatchBlock(tryStart, tryEnd, handler,
				"java/lang/NullPointerException");
		mv.visitLabel(tryStart);
		mv.visitLineNumber(40, tryStart);
		mv.visitVarInsn(Opcodes.ALOAD, 1);
		mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length",
				"()I", false);
		mv.visitLabel(tryEnd);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitLabel(handler);
		mv.visitLineNumber(42, handler);
		mv.visitInsn(Opcodes.POP);
		mv.visitInsn(Opcodes.ICONST_M1);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] buildVersionedTarget(final String internalName,
			final int versionConstant) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, internalName, null,
				"java/lang/Object", null);

		MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "normal", "()I", null,
				null);
		mv.visitCode();
		Label l0 = new Label();
		mv.visitLabel(l0);
		mv.visitLineNumber(10, l0);
		InstrSupport.push(mv, versionConstant);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
				"failImmediately", "(Ljava/lang/String;)I", null, null);
		mv.visitCode();
		Label l1 = new Label();
		mv.visitLabel(l1);
		mv.visitLineNumber(20, l1);
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length",
				"()I", false);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] buildInterface(final int version,
			final String internalName, final boolean withClinit,
			final boolean withDefaultMethod) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(version,
				Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE
						| Opcodes.ACC_ABSTRACT,
				internalName, null, "java/lang/Object", null);

		if (withClinit) {
			cw.visitField(
					Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
					"FLAG", "I", null, null).visitEnd();
			final MethodVisitor clinit = cw.visitMethod(Opcodes.ACC_STATIC,
					"<clinit>", "()V", null, null);
			clinit.visitCode();
			clinit.visitInsn(Opcodes.ICONST_1);
			clinit.visitFieldInsn(Opcodes.PUTSTATIC, internalName, "FLAG", "I");
			clinit.visitInsn(Opcodes.RETURN);
			clinit.visitMaxs(0, 0);
			clinit.visitEnd();
		}

		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "abs", "()V",
				null, null).visitEnd();

		if (withDefaultMethod) {
			final MethodVisitor def = cw.visitMethod(Opcodes.ACC_PUBLIC, "def",
					"(I)I", null, null);
			def.visitCode();
			def.visitVarInsn(Opcodes.ILOAD, 1);
			def.visitInsn(Opcodes.ICONST_1);
			def.visitInsn(Opcodes.IADD);
			def.visitInsn(Opcodes.IRETURN);
			def.visitMaxs(0, 0);
			def.visitEnd();
		}

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] buildRichInterface(final int version,
			final String internalName, final boolean withClinit,
			final boolean withMethods, final boolean failingClinit) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(version,
				Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE
						| Opcodes.ACC_ABSTRACT,
				internalName, null, "java/lang/Object", null);

		if (withClinit) {
			cw.visitField(
					Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
					"FLAG", "I", null, null).visitEnd();
			final MethodVisitor clinit = cw.visitMethod(Opcodes.ACC_STATIC,
					"<clinit>", "()V", null, null);
			clinit.visitCode();
			final Label l0 = new Label();
			clinit.visitLabel(l0);
			clinit.visitLineNumber(10, l0);
			if (failingClinit) {
				clinit.visitInsn(Opcodes.ICONST_1);
				clinit.visitLdcInsn("0");
				clinit.visitMethodInsn(Opcodes.INVOKESTATIC,
						"java/lang/Integer", "parseInt",
						"(Ljava/lang/String;)I", false);
				clinit.visitInsn(Opcodes.IDIV);
			} else {
				clinit.visitInsn(Opcodes.ICONST_1);
			}
			clinit.visitFieldInsn(Opcodes.PUTSTATIC, internalName, "FLAG", "I");
			clinit.visitInsn(Opcodes.RETURN);
			clinit.visitMaxs(0, 0);
			clinit.visitEnd();
		}

		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "abs", "()V",
				null, null).visitEnd();

		if (withMethods) {
			// defaultFail(String): NPE before standard probe
			final MethodVisitor defFail = cw.visitMethod(Opcodes.ACC_PUBLIC,
					"defaultFail", "(Ljava/lang/String;)I", null, null);
			defFail.visitCode();
			final Label l1 = new Label();
			defFail.visitLabel(l1);
			defFail.visitLineNumber(20, l1);
			defFail.visitVarInsn(Opcodes.ALOAD, 1);
			defFail.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String",
					"length", "()I", false);
			defFail.visitInsn(Opcodes.IRETURN);
			defFail.visitMaxs(0, 0);
			defFail.visitEnd();

			// staticFail(int): division by zero before standard probe
			final MethodVisitor staticFail = cw.visitMethod(
					Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "staticFail",
					"(I)I", null, null);
			staticFail.visitCode();
			final Label l2 = new Label();
			staticFail.visitLabel(l2);
			staticFail.visitLineNumber(30, l2);
			staticFail.visitIntInsn(Opcodes.BIPUSH, 42);
			staticFail.visitVarInsn(Opcodes.ILOAD, 0);
			staticFail.visitInsn(Opcodes.IDIV);
			staticFail.visitInsn(Opcodes.IRETURN);
			staticFail.visitMaxs(0, 0);
			staticFail.visitEnd();

			// safeDefault(): proven-safe constant return
			final MethodVisitor safeDef = cw.visitMethod(Opcodes.ACC_PUBLIC,
					"safeDefault", "()I", null, null);
			safeDef.visitCode();
			final Label l3 = new Label();
			safeDef.visitLabel(l3);
			safeDef.visitLineNumber(40, l3);
			safeDef.visitIntInsn(Opcodes.BIPUSH, 42);
			safeDef.visitInsn(Opcodes.IRETURN);
			safeDef.visitMaxs(0, 0);
			safeDef.visitEnd();

			// safeStatic(): proven-safe void return
			final MethodVisitor safeStatic = cw.visitMethod(
					Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "safeStatic",
					"()V", null, null);
			safeStatic.visitCode();
			final Label l4 = new Label();
			safeStatic.visitLabel(l4);
			safeStatic.visitLineNumber(50, l4);
			safeStatic.visitInsn(Opcodes.RETURN);
			safeStatic.visitMaxs(0, 0);
			safeStatic.visitEnd();
		}

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] buildInterfaceImpl(final int version,
			final String implName, final String itfName) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(version, Opcodes.ACC_PUBLIC, implName, null,
				"java/lang/Object", new String[] { itfName });
		final MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
				"()V", null, null);
		init.visitCode();
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object",
				"<init>", "()V", false);
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(0, 0);
		init.visitEnd();

		final MethodVisitor abs = cw.visitMethod(Opcodes.ACC_PUBLIC, "abs",
				"()V", null, null);
		abs.visitCode();
		abs.visitInsn(Opcodes.RETURN);
		abs.visitMaxs(0, 0);
		abs.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

}
