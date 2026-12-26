/*******************************************************************************
 * Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Eric Oliphant - initial API and implementation
 *
 *******************************************************************************/
package org.jacoco.core.internal.instr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.ILine;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.ClassProbesAdapter;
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
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.util.CheckClassAdapter;

/**
 * Verifies Probe ID parity across instrumentation ({@link Instrumenter}),
 * counting ({@link ProbeCounter}), and analysis ({@link Analyzer}).
 *
 * <p>
 * Each check compares both the total Probe count and the meaning (method and
 * observation point) of every Probe ID so that a shifted or swapped ID with an
 * unchanged total cannot go undetected (ADR-0010).
 */
public class ProbeIdParityTest {

	private static final int MAX_PROBES_PER_FIXTURE = 1024;

	private static final String PKG = "org/jacoco/core/internal/instr/parity/";

	private static final String MIXED_CLASS_V8 = PKG + "MixedClassV8";
	private static final String MIXED_CLASS_V11 = PKG + "MixedClassV11";
	private static final String INTERFACE_V8_WITH_CLINIT = PKG
			+ "Java8InterfaceWithDefaults";
	private static final String INTERFACE_V8_NO_CLINIT = PKG
			+ "Java8InterfaceDefaultsNoClinit";
	private static final String INTERFACE_V8_CLINIT_ONLY = PKG
			+ "Java8InterfaceClinitOnly";
	private static final String INTERFACE_V8_ABSTRACT_ONLY = PKG
			+ "Java8InterfaceAbstractOnly";
	private static final String INTERFACE_V11_WITH_CLINIT = PKG
			+ "Java11InterfaceWithDefaults";
	private static final String INTERFACE_V11_NO_CLINIT = PKG
			+ "Java11InterfaceDefaultsNoClinit";
	private static final String INTERFACE_V11_CLINIT_ONLY = PKG
			+ "Java11InterfaceClinitOnly";
	private static final String INTERFACE_V11_ABSTRACT_ONLY = PKG
			+ "Java11InterfaceAbstractOnly";

	private enum ObservationKind {
		EXIT(false), JUMP_BRANCH(true), FALLTHROUGH_BRANCH(true), SWITCH_BRANCH(
				true), GOTO(false), LABEL(false);

		final boolean branchEdge;

		ObservationKind(final boolean branchEdge) {
			this.branchEdge = branchEdge;
		}
	}

	private static final class ProbeMeaning {
		final String method;
		final int line;
		final boolean branchEdge;

		ProbeMeaning(final String method, final int line,
				final boolean branchEdge) {
			this.method = method;
			this.line = line;
			this.branchEdge = branchEdge;
		}

		@Override
		public boolean equals(final Object obj) {
			if (this == obj) {
				return true;
			}
			if (!(obj instanceof ProbeMeaning)) {
				return false;
			}
			final ProbeMeaning other = (ProbeMeaning) obj;
			return line == other.line && branchEdge == other.branchEdge
					&& method.equals(other.method);
		}

		@Override
		public int hashCode() {
			int result = method.hashCode();
			result = 31 * result + line;
			result = 31 * result + (branchEdge ? 1 : 0);
			return result;
		}

		@Override
		public String toString() {
			return method + "@line:" + line
					+ (branchEdge ? "[branch-edge]" : "[block]");
		}
	}

	private static final class ProbeLayout {
		final String className;
		final List<ProbeMeaning> meanings;

		ProbeLayout(final String className, final List<ProbeMeaning> meanings) {
			this.className = className;
			this.meanings = Collections
					.unmodifiableList(new ArrayList<ProbeMeaning>(meanings));
		}

		int getProbeCount() {
			return meanings.size();
		}

		ProbeMeaning getMeaning(final int probeId) {
			return meanings.get(probeId);
		}

		static void assertParity(final String context,
				final ProbeLayout expected, final ProbeLayout actual) {
			assertEquals(context + ": Probe count mismatch",
					expected.getProbeCount(), actual.getProbeCount());
			for (int id = 0; id < expected.getProbeCount(); id++) {
				assertEquals(context + ": Probe ID " + id + " meaning mismatch",
						expected.getMeaning(id), actual.getMeaning(id));
			}
		}
	}

	private static final class InstrumentationResult {
		final byte[] instrumentedBytes;
		final int accessorCallCount;
		final int accessorProbeCount;
		final ProbeLayout layout;
		final Map<Integer, ObservationKind> kinds;

		InstrumentationResult(final byte[] instrumentedBytes,
				final int accessorCallCount, final int accessorProbeCount,
				final ProbeLayout layout,
				final Map<Integer, ObservationKind> kinds) {
			this.instrumentedBytes = instrumentedBytes;
			this.accessorCallCount = accessorCallCount;
			this.accessorProbeCount = accessorProbeCount;
			this.layout = layout;
			this.kinds = kinds;
		}
	}

	private static final class RecordingAccessorGenerator
			implements IExecutionDataAccessorGenerator {

		int callCount;
		long lastClassId;
		String lastClassName;
		int lastProbeCount;

		public int generateDataAccessor(final long classId,
				final String classname, final int probeCount,
				final MethodVisitor mv) {
			if (callCount > 0) {
				assertEquals("Class ID differed across accessor calls",
						lastClassId, classId);
				assertEquals("Class name differed across accessor calls",
						lastClassName, classname);
				assertEquals("Probe count differed across accessor calls",
						lastProbeCount, probeCount);
			}
			callCount++;
			lastClassId = classId;
			lastClassName = classname;
			lastProbeCount = probeCount;
			InstrSupport.push(mv, probeCount);
			mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_BOOLEAN);
			return 1;
		}
	}

	// === Compiled Java fixtures (mixed class and interface) ===

	public abstract static class CompiledMixedAbstractClass {

		static int staticFlag = computeStaticFlag(1);

		final int value;

		protected CompiledMixedAbstractClass() {
			this.value = 1;
		}

		protected CompiledMixedAbstractClass(final int input) {
			int initial = 0;
			if (input > 0) {
				initial = input;
			}
			this.value = initial;
		}

		private static int computeStaticFlag(final int x) {
			if (x > 0) {
				return 1;
			}
			return -1;
		}

		public abstract int abstractBefore(int x);

		public native int nativeBetween(int x);

		public int concreteBranch(final boolean flag) {
			if (flag) {
				return 10;
			}
			return 20;
		}

		public abstract void abstractMiddle();

		public static int concreteJoin(final boolean flag) {
			int result = 1;
			if (flag) {
				result = 2;
			}
			return result;
		}

		public native void nativeAfter();
	}

	public interface CompiledInterfaceWithDefaults {

		int SEED = computeSeed(true);

		static int computeSeed(final boolean positive) {
			if (positive) {
				return 7;
			}
			return -7;
		}

		int abstractFirst(int x);

		default int defaultBranch(final boolean flag) {
			if (flag) {
				return 100;
			}
			return 200;
		}

		void abstractMiddle();

		default int defaultJoin(final boolean flag) {
			int result = 3;
			if (flag) {
				result = 4;
			}
			return result;
		}

		String abstractLast();
	}

	// === Parity tests for ASM fixtures ===

	@Test
	public void should_preserve_probe_id_parity_for_java8_mixed_abstract_native_concrete_class()
			throws IOException {
		final byte[] bytes = createMixedClassBytes(Opcodes.V1_8,
				MIXED_CLASS_V8);
		final List<ProbeMeaning> expected = expectedMixedClassMeanings();
		final InstrumentationResult instr = assertThreeWayParity(MIXED_CLASS_V8,
				bytes, true, 1, expected);
		assertEquals(ObservationKind.JUMP_BRANCH, instr.kinds.get(0));
		assertEquals(ObservationKind.LABEL, instr.kinds.get(1));
		assertEquals(ObservationKind.EXIT, instr.kinds.get(2));
		assertEquals(ObservationKind.SWITCH_BRANCH, instr.kinds.get(12));
		assertEquals(ObservationKind.GOTO, instr.kinds.get(13));
		assertEquals(ObservationKind.LABEL, instr.kinds.get(14));
		assertEquals(ObservationKind.EXIT, instr.kinds.get(15));
		assertEquals(ObservationKind.FALLTHROUGH_BRANCH, instr.kinds.get(19));
		assertEquals(ObservationKind.EXIT, instr.kinds.get(20));
		assertEquals(ObservationKind.EXIT, instr.kinds.get(21));
	}

	@Test
	public void should_preserve_probe_id_parity_for_java11_mixed_abstract_native_concrete_class()
			throws IOException {
		final byte[] bytes = createMixedClassBytes(Opcodes.V11,
				MIXED_CLASS_V11);
		final List<ProbeMeaning> expected = expectedMixedClassMeanings();
		assertThreeWayParity(MIXED_CLASS_V11, bytes, true, 1, expected);
	}

	@Test
	public void should_preserve_probe_id_parity_for_java8_interface_with_clinit_and_defaults()
			throws IOException {
		final byte[] bytes = createInterfaceBytes(Opcodes.V1_8,
				INTERFACE_V8_WITH_CLINIT, true, true, false);
		final List<ProbeMeaning> expected = expectedInterfaceMeanings(true,
				false);
		// InterfaceFieldProbeArrayStrategy calls generateDataAccessor in both
		// <clinit> and $jacocoInit.
		assertThreeWayParity(INTERFACE_V8_WITH_CLINIT, bytes, true, 2,
				expected);
	}

	@Test
	public void should_preserve_probe_id_parity_for_java8_interface_defaults_without_clinit()
			throws IOException {
		final byte[] bytes = createInterfaceBytes(Opcodes.V1_8,
				INTERFACE_V8_NO_CLINIT, false, true, false);
		final List<ProbeMeaning> expected = expectedInterfaceMeanings(false,
				false);
		// InterfaceFieldProbeArrayStrategy synthesizes <clinit> and $jacocoInit
		// without adding probes to the synthesized <clinit>.
		final InstrumentationResult instr = assertThreeWayParity(
				INTERFACE_V8_NO_CLINIT, bytes, true, 2, expected);
		assertHasMethod(instr.instrumentedBytes, InstrSupport.CLINIT_NAME,
				InstrSupport.CLINIT_DESC);
		for (int id = 0; id < instr.layout.getProbeCount(); id++) {
			assertFalse("Synthesized <clinit> must not own any Probe ID",
					"<clinit>()V".equals(instr.layout.getMeaning(id).method));
		}
	}

	@Test
	public void should_preserve_probe_id_parity_for_java8_interface_clinit_only_and_abstract_only()
			throws IOException {
		final byte[] clinitOnly = createInterfaceBytes(Opcodes.V1_8,
				INTERFACE_V8_CLINIT_ONLY, true, false, false);
		assertThreeWayParity(INTERFACE_V8_CLINIT_ONLY, clinitOnly, false, 1,
				expectedInterfaceClinitOnlyMeanings());

		final byte[] abstractOnly = createInterfaceBytes(Opcodes.V1_8,
				INTERFACE_V8_ABSTRACT_ONLY, false, false, false);
		assertThreeWayParity(INTERFACE_V8_ABSTRACT_ONLY, abstractOnly, false, 0,
				Collections.<ProbeMeaning> emptyList());
	}

	@Test
	public void should_preserve_probe_id_parity_for_java11_interface_with_clinit_defaults_and_private_method()
			throws IOException {
		final byte[] bytes = createInterfaceBytes(Opcodes.V11,
				INTERFACE_V11_WITH_CLINIT, true, true, true);
		final List<ProbeMeaning> expected = expectedInterfaceMeanings(true,
				true);
		assertThreeWayParity(INTERFACE_V11_WITH_CLINIT, bytes, true, 1,
				expected);
	}

	@Test
	public void should_preserve_probe_id_parity_for_java11_interface_defaults_without_clinit()
			throws IOException {
		final byte[] bytes = createInterfaceBytes(Opcodes.V11,
				INTERFACE_V11_NO_CLINIT, false, true, true);
		final List<ProbeMeaning> expected = expectedInterfaceMeanings(false,
				true);
		assertThreeWayParity(INTERFACE_V11_NO_CLINIT, bytes, true, 1, expected);
	}

	@Test
	public void should_preserve_probe_id_parity_for_java11_interface_clinit_only_and_abstract_only()
			throws IOException {
		final byte[] clinitOnly = createInterfaceBytes(Opcodes.V11,
				INTERFACE_V11_CLINIT_ONLY, true, false, false);
		assertThreeWayParity(INTERFACE_V11_CLINIT_ONLY, clinitOnly, false, 1,
				expectedInterfaceClinitOnlyMeanings());

		final byte[] abstractOnly = createInterfaceBytes(Opcodes.V11,
				INTERFACE_V11_ABSTRACT_ONLY, false, false, false);
		assertThreeWayParity(INTERFACE_V11_ABSTRACT_ONLY, abstractOnly, false,
				0, Collections.<ProbeMeaning> emptyList());
	}

	// === Parity tests for javac-compiled fixtures ===

	@Test
	public void should_preserve_probe_id_parity_for_compiled_mixed_class_and_interface()
			throws IOException {
		final byte[] mixedBytes = TargetLoader
				.getClassDataAsBytes(CompiledMixedAbstractClass.class);
		final String mixedName = Type
				.getInternalName(CompiledMixedAbstractClass.class);
		final InstrumentationResult mixedInstr = assertThreeWayParityWithoutHardcodedExpected(
				mixedName, mixedBytes, true);
		assertTrue(mixedInstr.layout.getProbeCount() >= 10);

		final byte[] intfBytes = TargetLoader
				.getClassDataAsBytes(CompiledInterfaceWithDefaults.class);
		final String intfName = Type
				.getInternalName(CompiledInterfaceWithDefaults.class);
		final InstrumentationResult intfInstr = assertThreeWayParityWithoutHardcodedExpected(
				intfName, intfBytes, true);
		assertTrue(intfInstr.layout.getProbeCount() >= 7);
	}

	// === End-to-end runtime execution parity (instrument -> execute ->
	// analyze) ===

	@Test
	public void should_match_runtime_probe_hits_with_analysis_for_mixed_class_and_interfaces()
			throws Exception {
		verifyMixedClassRuntimeExecution(Opcodes.V1_8, MIXED_CLASS_V8);
		verifyMixedClassRuntimeExecution(Opcodes.V11, MIXED_CLASS_V11);
		verifyInterfaceRuntimeExecution(Opcodes.V1_8, INTERFACE_V8_WITH_CLINIT,
				false);
		verifyInterfaceRuntimeExecution(Opcodes.V11, INTERFACE_V11_WITH_CLINIT,
				true);
	}

	// === Negative / sensitivity tests (Acceptance Criterion 4) ===

	@Test
	public void should_detect_equal_total_layouts_with_swapped_methods()
			throws IOException {
		final byte[] bytes = createMixedClassBytes(Opcodes.V1_8,
				MIXED_CLASS_V8);
		final ProbeLayout analysisLayout = analyzeAndExtractLayout(bytes,
				MIXED_CLASS_V8);

		// Swap Probe ID 3 (<init>()V) and Probe ID 7 (concreteBranch(Z)I),
		// crossing the abstractBefore and nativeBetween boundary while keeping
		// the exact same total Probe count.
		final ProbeLayout swapped = swapMeanings(analysisLayout, 3, 7);
		assertEquals(analysisLayout.getProbeCount(), swapped.getProbeCount());

		assertParityDetectsMismatch("swapped-across-methods", analysisLayout,
				swapped, "Probe ID 3");
	}

	@Test
	public void should_detect_equal_total_layouts_with_swapped_observation_points_in_same_method()
			throws IOException {
		final byte[] bytes = createMixedClassBytes(Opcodes.V1_8,
				MIXED_CLASS_V8);
		final ProbeLayout analysisLayout = analyzeAndExtractLayout(bytes,
				MIXED_CLASS_V8);

		// Probe ID 9 (JUMP_BRANCH at line 81) and Probe ID 10 (LABEL at line
		// 82) both belong to concreteJoin(Z)I. Total count and per-method ID
		// ranges are identical, but the observation points are swapped.
		assertEquals(analysisLayout.getMeaning(9).method,
				analysisLayout.getMeaning(10).method);
		final ProbeLayout swapped = swapMeanings(analysisLayout, 9, 10);
		assertEquals(analysisLayout.getProbeCount(), swapped.getProbeCount());

		assertParityDetectsMismatch("swapped-within-method", analysisLayout,
				swapped, "Probe ID 9");
	}

	@Test
	public void should_detect_equal_total_shifted_prefix_layout()
			throws IOException {
		final byte[] bytes = createInterfaceBytes(Opcodes.V11,
				INTERFACE_V11_WITH_CLINIT, true, true, true);
		final ProbeLayout analysisLayout = analyzeAndExtractLayout(bytes,
				INTERFACE_V11_WITH_CLINIT);

		// Simulate a shifted layout with equal total (e.g., prepended entry
		// probe at ID 0 and dropped last probe): total count matches, but every
		// ID's meaning is shifted by one position.
		final List<ProbeMeaning> shiftedMeanings = new ArrayList<ProbeMeaning>(
				analysisLayout.getProbeCount());
		shiftedMeanings.add(new ProbeMeaning("syntheticEntry()V", 1, false));
		for (int i = 0; i < analysisLayout.getProbeCount() - 1; i++) {
			shiftedMeanings.add(analysisLayout.getMeaning(i));
		}
		final ProbeLayout shifted = new ProbeLayout(INTERFACE_V11_WITH_CLINIT,
				shiftedMeanings);
		assertEquals(analysisLayout.getProbeCount(), shifted.getProbeCount());

		assertParityDetectsMismatch("shifted-prefix", analysisLayout, shifted,
				"Probe ID 0");
	}

	@Test
	public void should_detect_swapped_probe_ids_in_instrumented_bytecode_with_equal_totals()
			throws IOException {
		final byte[] originalBytes = createMixedClassBytes(Opcodes.V1_8,
				MIXED_CLASS_V8);
		final InstrumentationResult instr = instrumentAndExtractLayout(
				originalBytes, MIXED_CLASS_V8);
		final ProbeCounter counter = countProbes(originalBytes);
		final ProbeLayout analysisLayout = analyzeAndExtractLayout(
				originalBytes, MIXED_CLASS_V8);

		// Case 1: Swap two Probe IDs in different methods in instrumented
		// bytecode (ID 3 in <init>()V <-> ID 7 in concreteBranch(Z)I).
		final byte[] swappedCrossMethodBytes = swapProbeIdsInInstrumentedBytecode(
				instr.instrumentedBytes, 3, 7);
		verifyBytecode(MIXED_CLASS_V8 + " (swapped cross-method)",
				swappedCrossMethodBytes);
		final ProbeLayout swappedCrossMethodLayout = extractInstrumentationLayout(
				swappedCrossMethodBytes, MIXED_CLASS_V8,
				instr.accessorProbeCount);
		assertEquals(counter.getCount(),
				swappedCrossMethodLayout.getProbeCount());
		assertEquals(analysisLayout.getProbeCount(),
				swappedCrossMethodLayout.getProbeCount());
		assertParityDetectsMismatch("bytecode-swapped-cross-method",
				swappedCrossMethodLayout, analysisLayout, "Probe ID 3");

		// Case 2: Swap two Probe IDs in the same method in instrumented
		// bytecode (ID 9 <-> ID 10 in concreteJoin(Z)I).
		final byte[] swappedSameMethodBytes = swapProbeIdsInInstrumentedBytecode(
				instr.instrumentedBytes, 9, 10);
		verifyBytecode(MIXED_CLASS_V8 + " (swapped same-method)",
				swappedSameMethodBytes);
		final ProbeLayout swappedSameMethodLayout = extractInstrumentationLayout(
				swappedSameMethodBytes, MIXED_CLASS_V8,
				instr.accessorProbeCount);
		assertEquals(counter.getCount(),
				swappedSameMethodLayout.getProbeCount());
		assertEquals(analysisLayout.getProbeCount(),
				swappedSameMethodLayout.getProbeCount());
		assertParityDetectsMismatch("bytecode-swapped-same-method",
				swappedSameMethodLayout, analysisLayout, "Probe ID 9");

		// Case 3: Swap two Probe IDs in a Java 11 Condy interface (ID 3 in
		// defaultBranch(Z)I <-> ID 5 in defaultJoin(Z)I).
		final byte[] intfOriginalBytes = createInterfaceBytes(Opcodes.V11,
				INTERFACE_V11_WITH_CLINIT, true, true, true);
		final InstrumentationResult intfInstr = instrumentAndExtractLayout(
				intfOriginalBytes, INTERFACE_V11_WITH_CLINIT);
		final ProbeCounter intfCounter = countProbes(intfOriginalBytes);
		final ProbeLayout intfAnalysisLayout = analyzeAndExtractLayout(
				intfOriginalBytes, INTERFACE_V11_WITH_CLINIT);
		final byte[] swappedIntfBytes = swapProbeIdsInInstrumentedBytecode(
				intfInstr.instrumentedBytes, 3, 5);
		verifyBytecode(INTERFACE_V11_WITH_CLINIT + " (swapped)",
				swappedIntfBytes);
		final ProbeLayout swappedIntfLayout = extractInstrumentationLayout(
				swappedIntfBytes, INTERFACE_V11_WITH_CLINIT,
				intfInstr.accessorProbeCount);
		assertEquals(intfCounter.getCount(), swappedIntfLayout.getProbeCount());
		assertEquals(intfAnalysisLayout.getProbeCount(),
				swappedIntfLayout.getProbeCount());
		assertParityDetectsMismatch("bytecode-swapped-java11-interface",
				swappedIntfLayout, intfAnalysisLayout, "Probe ID 3");
	}

	// === Core parity verification helpers ===

	private InstrumentationResult assertThreeWayParity(final String className,
			final byte[] originalBytes, final boolean expectedHasMethods,
			final int expectedAccessorCalls,
			final List<ProbeMeaning> expectedMeanings) throws IOException {
		final ProbeLayout expectedLayout = new ProbeLayout(className,
				expectedMeanings);
		final InstrumentationResult instr = assertThreeWayParityWithoutHardcodedExpected(
				className, originalBytes, expectedHasMethods);
		assertEquals(className + ": unexpected accessor call count",
				expectedAccessorCalls, instr.accessorCallCount);
		ProbeLayout.assertParity(className + " (expected vs instrumentation)",
				expectedLayout, instr.layout);
		return instr;
	}

	private InstrumentationResult assertThreeWayParityWithoutHardcodedExpected(
			final String className, final byte[] originalBytes,
			final boolean expectedHasMethods) throws IOException {
		final InstrumentationResult instr = instrumentAndExtractLayout(
				originalBytes, className);
		final ProbeCounter counter = countProbes(originalBytes);
		final ProbeLayout analysisLayout = analyzeAndExtractLayout(
				originalBytes, className);

		assertEquals(className + ": ProbeCounter.hasMethods() mismatch",
				expectedHasMethods, counter.hasMethods());
		assertEquals(
				className + ": instrumentation vs ProbeCounter count mismatch",
				instr.accessorProbeCount, counter.getCount());
		assertEquals(className + ": ProbeCounter vs Analyzer count mismatch",
				counter.getCount(), analysisLayout.getProbeCount());
		assertEquals(className + ": instrumentation vs Analyzer count mismatch",
				instr.layout.getProbeCount(), analysisLayout.getProbeCount());

		ProbeLayout.assertParity(className + " (instrumentation vs analysis)",
				instr.layout, analysisLayout);
		final Set<ProbeMeaning> distinctMeanings = new HashSet<ProbeMeaning>(
				instr.layout.meanings);
		assertEquals(className
				+ ": each Probe ID in fixture must map to a distinct observation point",
				instr.layout.getProbeCount(), distinctMeanings.size());
		return instr;
	}

	private static void assertHasMethod(final byte[] classBytes,
			final String name, final String desc) {
		final ClassNode node = new ClassNode();
		new ClassReader(classBytes).accept(node, 0);
		for (final MethodNode method : node.methods) {
			if (name.equals(method.name) && desc.equals(method.desc)) {
				return;
			}
		}
		fail("Expected method " + name + desc + " in " + node.name);
	}

	private void assertParityDetectsMismatch(final String label,
			final ProbeLayout expected, final ProbeLayout actual,
			final String expectedMessageFragment) {
		try {
			ProbeLayout.assertParity(label, expected, actual);
			fail(label + ": expected ProbeLayout.assertParity to fail");
		} catch (final AssertionError e) {
			assertNotNull(e.getMessage());
			assertTrue("Expected failure message to contain '"
					+ expectedMessageFragment + "', got: " + e.getMessage(),
					e.getMessage().contains(expectedMessageFragment));
		}
	}

	private ProbeLayout swapMeanings(final ProbeLayout layout, final int idA,
			final int idB) {
		final List<ProbeMeaning> copy = new ArrayList<ProbeMeaning>(
				layout.meanings);
		final ProbeMeaning tmp = copy.get(idA);
		copy.set(idA, copy.get(idB));
		copy.set(idB, tmp);
		return new ProbeLayout(layout.className, copy);
	}

	// === Stage 1: Instrumentation ===

	private InstrumentationResult instrumentAndExtractLayout(
			final byte[] originalBytes, final String className)
			throws IOException {
		final RecordingAccessorGenerator generator = new RecordingAccessorGenerator();
		final Instrumenter instrumenter = new Instrumenter(generator);
		final byte[] instrumented = instrumenter.instrument(originalBytes,
				className + ".class");

		verifyBytecode(className, instrumented);

		final int accessorProbeCount = generator.callCount == 0 ? 0
				: generator.lastProbeCount;
		if (generator.callCount > 0) {
			assertEquals(CRC64.classId(originalBytes), generator.lastClassId);
			assertEquals(className, generator.lastClassName);
		}

		final Map<Integer, ObservationKind> kinds = new TreeMap<Integer, ObservationKind>();
		final ProbeLayout layout = extractInstrumentationLayout(instrumented,
				className, accessorProbeCount, kinds);
		return new InstrumentationResult(instrumented, generator.callCount,
				accessorProbeCount, layout, kinds);
	}

	private void verifyBytecode(final String className,
			final byte[] instrumented) {
		final StringWriter errors = new StringWriter();
		CheckClassAdapter.verify(new ClassReader(instrumented), false,
				new PrintWriter(errors));
		assertEquals("Bytecode verification failed for " + className, "",
				errors.toString());
	}

	private ProbeLayout extractInstrumentationLayout(final byte[] instrumented,
			final String className, final int expectedProbeCount) {
		return extractInstrumentationLayout(instrumented, className,
				expectedProbeCount, new TreeMap<Integer, ObservationKind>());
	}

	private ProbeLayout extractInstrumentationLayout(final byte[] instrumented,
			final String className, final int expectedProbeCount,
			final Map<Integer, ObservationKind> kindsOut) {
		final ClassNode classNode = new ClassNode();
		new ClassReader(instrumented).accept(classNode, 0);

		final Map<Integer, ProbeMeaning> meaningsById = new TreeMap<Integer, ProbeMeaning>();

		for (final MethodNode method : classNode.methods) {
			if (InstrSupport.INITMETHOD_NAME.equals(method.name)) {
				continue;
			}
			if ((method.access
					& (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
				assertEquals(
						"Abstract or native method must not contain instructions: "
								+ method.name + method.desc,
						0, method.instructions.size());
				continue;
			}

			final int probeVar = computeProbeVariableSlot(method.access,
					method.desc);
			final Set<LabelNode> switchTargets = collectSwitchTargets(method);
			boolean sawProbeArrayStore = false;
			int currentLine = ISourceNode.UNKNOWN_LINE;

			for (AbstractInsnNode insn = method.instructions
					.getFirst(); insn != null; insn = insn.getNext()) {
				if (insn instanceof LineNumberNode) {
					currentLine = ((LineNumberNode) insn).line;
					continue;
				}
				if (insn instanceof VarInsnNode
						&& insn.getOpcode() == Opcodes.ASTORE
						&& ((VarInsnNode) insn).var == probeVar) {
					sawProbeArrayStore = true;
					continue;
				}

				if (isProbeWriteStart(insn, probeVar)) {
					assertTrue(
							"Saw probe write before probe array store in "
									+ method.name + method.desc,
							sawProbeArrayStore);
					final AbstractInsnNode pushInsn = insn.getNext();
					final AbstractInsnNode constOneInsn = pushInsn.getNext();
					final AbstractInsnNode bastoreInsn = constOneInsn.getNext();
					final int probeId = decodeIntPush(pushInsn);
					final ObservationKind kind = classifyObservationKind(insn,
							bastoreInsn, switchTargets);
					final ProbeMeaning meaning = new ProbeMeaning(
							method.name + method.desc, currentLine,
							kind.branchEdge);
					assertFalse(
							"Duplicate Probe ID " + probeId + " in "
									+ className,
							meaningsById.containsKey(probeId));
					meaningsById.put(probeId, meaning);
					kindsOut.put(probeId, kind);
					insn = bastoreInsn;
				}
			}
		}

		assertEquals(
				className + ": emitted probe count vs accessor probe count",
				expectedProbeCount, meaningsById.size());
		final List<ProbeMeaning> ordered = new ArrayList<ProbeMeaning>(
				expectedProbeCount);
		for (int id = 0; id < expectedProbeCount; id++) {
			final ProbeMeaning meaning = meaningsById.get(id);
			assertNotNull(
					className + ": missing emitted Probe ID " + id
							+ " (found IDs: " + meaningsById.keySet() + ")",
					meaning);
			ordered.add(meaning);
		}
		return new ProbeLayout(className, ordered);
	}

	private static int computeProbeVariableSlot(final int access,
			final String desc) {
		int pos = (access & Opcodes.ACC_STATIC) == 0 ? 1 : 0;
		for (final Type t : Type.getArgumentTypes(desc)) {
			pos += t.getSize();
		}
		return pos + 1;
	}

	private static Set<LabelNode> collectSwitchTargets(
			final MethodNode method) {
		final Set<LabelNode> targets = new HashSet<LabelNode>();
		for (AbstractInsnNode insn = method.instructions
				.getFirst(); insn != null; insn = insn.getNext()) {
			if (insn instanceof TableSwitchInsnNode) {
				final TableSwitchInsnNode ts = (TableSwitchInsnNode) insn;
				targets.add(ts.dflt);
				targets.addAll(ts.labels);
			} else if (insn instanceof LookupSwitchInsnNode) {
				final LookupSwitchInsnNode ls = (LookupSwitchInsnNode) insn;
				targets.add(ls.dflt);
				targets.addAll(ls.labels);
			}
		}
		return targets;
	}

	private static boolean isProbeWriteStart(final AbstractInsnNode insn,
			final int probeVar) {
		if (!(insn instanceof VarInsnNode) || insn.getOpcode() != Opcodes.ALOAD
				|| ((VarInsnNode) insn).var != probeVar) {
			return false;
		}
		final AbstractInsnNode pushInsn = insn.getNext();
		if (pushInsn == null || decodeIntPushOrNull(pushInsn) == null) {
			return false;
		}
		final AbstractInsnNode constOne = pushInsn.getNext();
		if (!(constOne instanceof InsnNode)
				|| constOne.getOpcode() != Opcodes.ICONST_1) {
			return false;
		}
		final AbstractInsnNode bastore = constOne.getNext();
		return bastore instanceof InsnNode
				&& bastore.getOpcode() == Opcodes.BASTORE;
	}

	private static int decodeIntPush(final AbstractInsnNode insn) {
		final Integer value = decodeIntPushOrNull(insn);
		if (value == null) {
			throw new IllegalArgumentException(
					"Not an integer push instruction: " + insn);
		}
		return value.intValue();
	}

	private static Integer decodeIntPushOrNull(final AbstractInsnNode insn) {
		final int op = insn.getOpcode();
		if (op >= Opcodes.ICONST_M1 && op <= Opcodes.ICONST_5) {
			return Integer.valueOf(op - Opcodes.ICONST_0);
		}
		if (insn instanceof IntInsnNode
				&& (op == Opcodes.BIPUSH || op == Opcodes.SIPUSH)) {
			return Integer.valueOf(((IntInsnNode) insn).operand);
		}
		if (insn instanceof LdcInsnNode
				&& ((LdcInsnNode) insn).cst instanceof Integer) {
			return (Integer) ((LdcInsnNode) insn).cst;
		}
		return null;
	}

	private static ObservationKind classifyObservationKind(
			final AbstractInsnNode probeStart,
			final AbstractInsnNode bastoreInsn,
			final Set<LabelNode> switchTargets) {
		final AbstractInsnNode nextReal = nextRealInsn(bastoreInsn.getNext());
		if (nextReal != null && isReturnOrThrow(nextReal.getOpcode())) {
			return ObservationKind.EXIT;
		}
		if (nextReal instanceof JumpInsnNode
				&& nextReal.getOpcode() == Opcodes.GOTO) {
			// Check for conditional jump trampoline:
			// IFxx L_inter; <probe>; GOTO L_target; L_inter:
			final AbstractInsnNode prevReal = previousRealInsn(
					probeStart.getPrevious());
			if (prevReal instanceof JumpInsnNode
					&& prevReal.getOpcode() != Opcodes.GOTO) {
				final LabelNode skipTarget = ((JumpInsnNode) prevReal).label;
				if (isLabelImmediatelyAfter(nextReal, skipTarget)) {
					return ObservationKind.JUMP_BRANCH;
				}
			}
			// Check for switch trampoline:
			// L_switch_inter: [FRAME]; <probe>; GOTO L_target;
			if (precededBySwitchTargetLabel(probeStart, switchTargets)) {
				return ObservationKind.SWITCH_BRANCH;
			}
			return ObservationKind.GOTO;
		}
		// Check for fallthrough branch probe before a label (e.g., before a
		// method-invocation line immediately following a conditional jump):
		// IFxx L_other; <probe>; L_next:
		final AbstractInsnNode prevReal = previousRealInsn(
				probeStart.getPrevious());
		if (prevReal instanceof JumpInsnNode
				&& prevReal.getOpcode() != Opcodes.GOTO) {
			return ObservationKind.FALLTHROUGH_BRANCH;
		}
		return ObservationKind.LABEL;
	}

	private static AbstractInsnNode nextRealInsn(AbstractInsnNode insn) {
		while (insn != null
				&& (insn instanceof LabelNode || insn instanceof LineNumberNode
						|| insn instanceof FrameNode)) {
			insn = insn.getNext();
		}
		return insn;
	}

	private static AbstractInsnNode previousRealInsn(AbstractInsnNode insn) {
		while (insn != null
				&& (insn instanceof LabelNode || insn instanceof LineNumberNode
						|| insn instanceof FrameNode)) {
			insn = insn.getPrevious();
		}
		return insn;
	}

	private static boolean isLabelImmediatelyAfter(final AbstractInsnNode insn,
			final LabelNode expectedLabel) {
		for (AbstractInsnNode cur = insn.getNext(); cur != null; cur = cur
				.getNext()) {
			if (cur == expectedLabel) {
				return true;
			}
			if (!(cur instanceof LabelNode || cur instanceof FrameNode
					|| cur instanceof LineNumberNode)) {
				return false;
			}
		}
		return false;
	}

	private static boolean precededBySwitchTargetLabel(
			final AbstractInsnNode probeStart,
			final Set<LabelNode> switchTargets) {
		for (AbstractInsnNode cur = probeStart
				.getPrevious(); cur != null; cur = cur.getPrevious()) {
			if (cur instanceof LabelNode && switchTargets.contains(cur)) {
				return true;
			}
			if (!(cur instanceof LabelNode || cur instanceof FrameNode
					|| cur instanceof LineNumberNode)) {
				return false;
			}
		}
		return false;
	}

	private static boolean isReturnOrThrow(final int opcode) {
		switch (opcode) {
		case Opcodes.IRETURN:
		case Opcodes.LRETURN:
		case Opcodes.FRETURN:
		case Opcodes.DRETURN:
		case Opcodes.ARETURN:
		case Opcodes.RETURN:
		case Opcodes.ATHROW:
			return true;
		default:
			return false;
		}
	}

	// === Stage 2: Counting ===

	private static ProbeCounter countProbes(final byte[] originalBytes) {
		final ProbeCounter counter = new ProbeCounter();
		InstrSupport.classReaderFor(originalBytes)
				.accept(new ClassProbesAdapter(counter, false), 0);
		return counter;
	}

	// === Stage 3: Analysis ===

	private ProbeLayout analyzeAndExtractLayout(final byte[] originalBytes,
			final String className) throws IOException {
		final long classId = CRC64.classId(originalBytes);
		final int analysisProbeCount = measureAnalyzerProbeCount(originalBytes,
				classId, className);

		final List<ProbeMeaning> meanings = new ArrayList<ProbeMeaning>(
				analysisProbeCount);
		for (int id = 0; id < analysisProbeCount; id++) {
			final boolean[] probes = new boolean[analysisProbeCount];
			probes[id] = true;
			final IClassCoverage coverage = analyzeSingle(originalBytes,
					classId, className, probes);

			final List<IMethodCoverage> coveredMethods = new ArrayList<IMethodCoverage>();
			for (final IMethodCoverage method : coverage.getMethods()) {
				if (method.getInstructionCounter().getCoveredCount() > 0) {
					coveredMethods.add(method);
				}
			}
			assertEquals(
					className + ": singleton Probe ID " + id
							+ " must cover exactly one method",
					1, coveredMethods.size());
			final IMethodCoverage method = coveredMethods.get(0);
			assertFalse(className + ": method " + method.getName()
					+ method.getDesc() + " must carry line number information",
					method.getFirstLine() == ISourceNode.UNKNOWN_LINE);

			final List<Integer> coveredLines = new ArrayList<Integer>();
			for (int lineNr = method.getFirstLine(); lineNr <= method
					.getLastLine(); lineNr++) {
				if (method.getLine(lineNr).getInstructionCounter()
						.getCoveredCount() > 0) {
					coveredLines.add(Integer.valueOf(lineNr));
				}
			}
			assertFalse(
					className + ": singleton Probe ID " + id
							+ " must cover at least one source line",
					coveredLines.isEmpty());
			final int terminalLine = coveredLines.get(coveredLines.size() - 1)
					.intValue();
			final ILine line = method.getLine(terminalLine);
			final boolean branchEdge = line.getBranchCounter()
					.getCoveredCount() > 0;
			meanings.add(new ProbeMeaning(method.getName() + method.getDesc(),
					terminalLine, branchEdge));
		}
		return new ProbeLayout(className, meanings);
	}

	private int measureAnalyzerProbeCount(final byte[] originalBytes,
			final long classId, final String className) throws IOException {
		int length = 0;
		while (length <= MAX_PROBES_PER_FIXTURE) {
			try {
				analyzeSingle(originalBytes, classId, className,
						new boolean[length]);
				break;
			} catch (final IOException e) {
				if (!(e.getCause() instanceof ArrayIndexOutOfBoundsException)) {
					throw e;
				}
				length++;
			}
		}
		if (length > MAX_PROBES_PER_FIXTURE) {
			fail(className + ": Analyzer probe count exceeded bound "
					+ MAX_PROBES_PER_FIXTURE);
		}

		// Confirm a trailing probe slot beyond the discovered count has no
		// effect on coverage.
		final boolean[] extra = new boolean[length + 1];
		extra[length] = true;
		final IClassCoverage trailingCoverage = analyzeSingle(originalBytes,
				classId, className, extra);
		assertEquals(
				className + ": trailing probe index " + length
						+ " should not cover any instruction",
				0, trailingCoverage.getInstructionCounter().getCoveredCount());
		return length;
	}

	private IClassCoverage analyzeSingle(final byte[] originalBytes,
			final long classId, final String className, final boolean[] probes)
			throws IOException {
		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(classId, className, probes));
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(originalBytes, className + ".class");
		assertEquals(1, builder.getClasses().size());
		final IClassCoverage coverage = builder.getClasses().iterator().next();
		assertEquals(className, coverage.getName());
		assertEquals(classId, coverage.getId());
		assertFalse(coverage.isNoMatch());
		return coverage;
	}

	// === End-to-end runtime execution verification ===

	private void verifyMixedClassRuntimeExecution(final int version,
			final String className) throws Exception {
		final byte[] originalBytes = createMixedClassBytes(version, className);
		final long classId = CRC64.classId(originalBytes);
		final ProbeLayout layout = analyzeAndExtractLayout(originalBytes,
				className);

		final IRuntime runtime = new SystemPropertiesRuntime();
		final RuntimeData data = new RuntimeData();
		runtime.startup(data);
		try {
			final Instrumenter instrumenter = new Instrumenter(runtime);
			final byte[] instrumented = instrumenter.instrument(originalBytes,
					className + ".class");
			final String subclassName = className + "Impl";
			final byte[] subclassBytes = createMixedSubclassBytes(version,
					subclassName, className);

			final TargetLoader loader = new TargetLoader();
			loader.add(className.replace('/', '.'), instrumented);
			final Class<?> subClass = loader.add(subclassName.replace('/', '.'),
					subclassBytes);

			// 1. Trigger <clinit> and <init>()
			final Object instance = subClass.getDeclaredConstructor()
					.newInstance();
			final boolean[] initHits = collectAndReset(data, classId,
					layout.getProbeCount());
			// <clinit>: jump branch (0) not taken, fallthrough (1) + return (2)
			// hit; <init>(): return (3) hit.
			assertArrayEquals(probes(layout.getProbeCount(), 1, 2, 3),
					initHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId, className,
					initHits, "<clinit>()V", "<init>()V");

			// 2. <init>(int) with positive arg -> Probe ID 5 (label) + 6
			// (return)
			subClass.getDeclaredConstructor(int.class)
					.newInstance(Integer.valueOf(5));
			final boolean[] initArgHits = collectAndReset(data, classId,
					layout.getProbeCount());
			assertArrayEquals(probes(layout.getProbeCount(), 5, 6),
					initArgHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId, className,
					initArgHits, "<init>(I)V");

			// 3. concreteBranch(true) -> Probe ID 7
			final Method concreteBranch = subClass.getMethod("concreteBranch",
					boolean.class);
			assertEquals(Integer.valueOf(10),
					concreteBranch.invoke(instance, Boolean.TRUE));
			final boolean[] branchTrueHits = collectAndReset(data, classId,
					layout.getProbeCount());
			assertArrayEquals(probes(layout.getProbeCount(), 7),
					branchTrueHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId, className,
					branchTrueHits, "concreteBranch(Z)I");

			// 4. concreteBranch(false) -> Probe ID 8
			assertEquals(Integer.valueOf(20),
					concreteBranch.invoke(instance, Boolean.FALSE));
			final boolean[] branchFalseHits = collectAndReset(data, classId,
					layout.getProbeCount());
			assertArrayEquals(probes(layout.getProbeCount(), 8),
					branchFalseHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId, className,
					branchFalseHits, "concreteBranch(Z)I");

			// 5. concreteJoin(false) -> Probe ID 9 (jump branch) + 11 (return)
			final Method concreteJoin = subClass.getMethod("concreteJoin",
					boolean.class);
			assertEquals(Integer.valueOf(1),
					concreteJoin.invoke(null, Boolean.FALSE));
			final boolean[] joinFalseHits = collectAndReset(data, classId,
					layout.getProbeCount());
			assertArrayEquals(probes(layout.getProbeCount(), 9, 11),
					joinFalseHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId, className,
					joinFalseHits, "concreteJoin(Z)I");

			// 6. concreteSwitch(99) -> default switch branch (12) + return (15)
			final Method concreteSwitch = subClass.getMethod("concreteSwitch",
					int.class);
			assertEquals(Integer.valueOf(0),
					concreteSwitch.invoke(instance, Integer.valueOf(99)));
			final boolean[] switchDefaultHits = collectAndReset(data, classId,
					layout.getProbeCount());
			assertArrayEquals(probes(layout.getProbeCount(), 12, 15),
					switchDefaultHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId, className,
					switchDefaultHits, "concreteSwitch(I)I");

			// 7. concreteLoop(2) -> init label (16) + back-edge goto (17) +
			// return (18)
			final Method concreteLoop = subClass.getMethod("concreteLoop",
					int.class);
			assertEquals(Integer.valueOf(3),
					concreteLoop.invoke(instance, Integer.valueOf(2)));
			final boolean[] loopHits = collectAndReset(data, classId,
					layout.getProbeCount());
			assertArrayEquals(probes(layout.getProbeCount(), 16, 17, 18),
					loopHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId, className,
					loopHits, "concreteLoop(I)I");

			// 8. concreteThrow(true) -> fallthrough branch (19) + athrow (20)
			final Method concreteThrow = subClass.getMethod("concreteThrow",
					boolean.class);
			try {
				concreteThrow.invoke(instance, Boolean.TRUE);
				fail("Expected InvocationTargetException");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof IllegalStateException);
			}
			final boolean[] throwHits = collectAndReset(data, classId,
					layout.getProbeCount());
			assertArrayEquals(probes(layout.getProbeCount(), 19, 20),
					throwHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId, className,
					throwHits, "concreteThrow(Z)I");
		} finally {
			runtime.shutdown();
		}
	}

	private void verifyInterfaceRuntimeExecution(final int version,
			final String interfaceName, final boolean includePrivateMethod)
			throws Exception {
		final byte[] originalBytes = createInterfaceBytes(version,
				interfaceName, true, true, includePrivateMethod);
		final long classId = CRC64.classId(originalBytes);
		final ProbeLayout layout = analyzeAndExtractLayout(originalBytes,
				interfaceName);

		final IRuntime runtime = new SystemPropertiesRuntime();
		final RuntimeData data = new RuntimeData();
		runtime.startup(data);
		try {
			final Instrumenter instrumenter = new Instrumenter(runtime);
			final byte[] instrumented = instrumenter.instrument(originalBytes,
					interfaceName + ".class");
			final String implName = interfaceName + "Impl";
			final byte[] implBytes = createInterfaceImplBytes(version, implName,
					interfaceName);

			final TargetLoader loader = new TargetLoader();
			final Class<?> intfClass = loader
					.add(interfaceName.replace('/', '.'), instrumented);
			final Class<?> implClass = loader.add(implName.replace('/', '.'),
					implBytes);
			final Object instance = implClass.getDeclaredConstructor()
					.newInstance();

			// 1. Touch static field to trigger <clinit>
			assertNotNull(intfClass.getField("INIT_MARKER").get(null));
			final boolean[] clinitHits = collectAndReset(data, classId,
					layout.getProbeCount());
			assertArrayEquals(probes(layout.getProbeCount(), 1, 2), clinitHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId,
					interfaceName, clinitHits, "<clinit>()V");

			// 2. defaultBranch(true) -> Probe ID 3
			final Method defaultBranch = intfClass.getMethod("defaultBranch",
					boolean.class);
			assertEquals(Integer.valueOf(100),
					defaultBranch.invoke(instance, Boolean.TRUE));
			final boolean[] defaultBranchHits = collectAndReset(data, classId,
					layout.getProbeCount());
			assertArrayEquals(probes(layout.getProbeCount(), 3),
					defaultBranchHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId,
					interfaceName, defaultBranchHits, "defaultBranch(Z)I");

			// 3. defaultJoin(false) -> Probe ID 5 (jump branch) + 7 (return)
			final Method defaultJoin = intfClass.getMethod("defaultJoin",
					boolean.class);
			assertEquals(Integer.valueOf(3),
					defaultJoin.invoke(instance, Boolean.FALSE));
			final boolean[] defaultJoinHits = collectAndReset(data, classId,
					layout.getProbeCount());
			assertArrayEquals(probes(layout.getProbeCount(), 5, 7),
					defaultJoinHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId,
					interfaceName, defaultJoinHits, "defaultJoin(Z)I");

			// 4. staticSwitch(0) -> case 0 goto probe + return probe
			final int switchBase = includePrivateMethod ? 11 : 8;
			final Method staticSwitch = intfClass.getMethod("staticSwitch",
					int.class);
			assertEquals(Integer.valueOf(10),
					staticSwitch.invoke(null, Integer.valueOf(0)));
			final boolean[] switchHits = collectAndReset(data, classId,
					layout.getProbeCount());
			assertArrayEquals(probes(layout.getProbeCount(), switchBase + 1,
					switchBase + 3), switchHits);
			assertRuntimeHitsMatchAnalysis(originalBytes, classId,
					interfaceName, switchHits, "staticSwitch(I)I");
		} finally {
			runtime.shutdown();
		}
	}

	private boolean[] collectAndReset(final RuntimeData data,
			final long classId, final int probeCount) {
		final boolean[][] snapshot = new boolean[1][];
		data.collect(new IExecutionDataVisitor() {
			public void visitClassExecution(final ExecutionData execData) {
				if (execData.getId() == classId) {
					snapshot[0] = Arrays.copyOf(execData.getProbes(),
							execData.getProbes().length);
				}
			}
		}, new SessionInfoStore(), true);
		assertNotNull("Expected runtime ExecutionData for classId " + classId,
				snapshot[0]);
		assertEquals(probeCount, snapshot[0].length);
		return snapshot[0];
	}

	private void assertRuntimeHitsMatchAnalysis(final byte[] originalBytes,
			final long classId, final String className, final boolean[] hits,
			final String... expectedCoveredMethods) throws IOException {
		final IClassCoverage coverage = analyzeSingle(originalBytes, classId,
				className, hits);
		final Set<String> actualCovered = new HashSet<String>();
		for (final IMethodCoverage method : coverage.getMethods()) {
			if (method.getInstructionCounter().getCoveredCount() > 0) {
				actualCovered.add(method.getName() + method.getDesc());
			}
		}
		assertEquals(new HashSet<String>(Arrays.asList(expectedCoveredMethods)),
				actualCovered);
	}

	private static boolean[] probes(final int total, final int... hitIds) {
		final boolean[] result = new boolean[total];
		for (final int id : hitIds) {
			result[id] = true;
		}
		return result;
	}

	// === Bytecode perturbation helper for negative test ===

	private static byte[] swapProbeIdsInInstrumentedBytecode(
			final byte[] instrumentedBytes, final int idA, final int idB) {
		final ClassReader reader = new ClassReader(instrumentedBytes);
		final ClassWriter writer = new ClassWriter(reader, 0);
		final ClassNode node = new ClassNode();
		reader.accept(node, 0);

		int swappedCountA = 0;
		int swappedCountB = 0;
		for (final MethodNode method : node.methods) {
			if (InstrSupport.INITMETHOD_NAME.equals(method.name)
					|| (method.access & (Opcodes.ACC_ABSTRACT
							| Opcodes.ACC_NATIVE)) != 0) {
				continue;
			}
			final int probeVar = computeProbeVariableSlot(method.access,
					method.desc);
			for (AbstractInsnNode insn = method.instructions
					.getFirst(); insn != null; insn = insn.getNext()) {
				if (isProbeWriteStart(insn, probeVar)) {
					final AbstractInsnNode pushInsn = insn.getNext();
					final AbstractInsnNode bastoreInsn = pushInsn.getNext()
							.getNext();
					final int id = decodeIntPush(pushInsn);
					if (id == idA) {
						method.instructions.set(pushInsn, createIntPush(idB));
						swappedCountA++;
					} else if (id == idB) {
						method.instructions.set(pushInsn, createIntPush(idA));
						swappedCountB++;
					}
					insn = bastoreInsn;
				}
			}
		}
		assertEquals("Expected to swap Probe ID " + idA + " once", 1,
				swappedCountA);
		assertEquals("Expected to swap Probe ID " + idB + " once", 1,
				swappedCountB);
		node.accept((ClassVisitor) writer);
		return writer.toByteArray();
	}

	private static AbstractInsnNode createIntPush(final int value) {
		if (value >= -1 && value <= 5) {
			return new InsnNode(Opcodes.ICONST_0 + value);
		}
		if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
			return new IntInsnNode(Opcodes.BIPUSH, value);
		}
		if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) {
			return new IntInsnNode(Opcodes.SIPUSH, value);
		}
		return new LdcInsnNode(Integer.valueOf(value));
	}

	// === Expected ground-truth layouts ===

	private static List<ProbeMeaning> expectedMixedClassMeanings() {
		return Arrays.asList(
				// <clinit>()V (lines 10..13)
				new ProbeMeaning("<clinit>()V", 11, true),
				new ProbeMeaning("<clinit>()V", 12, false),
				new ProbeMeaning("<clinit>()V", 13, false),
				// <init>()V (line 20)
				new ProbeMeaning("<init>()V", 20, false),
				// <init>(I)V (lines 30..33)
				new ProbeMeaning("<init>(I)V", 31, true),
				new ProbeMeaning("<init>(I)V", 32, false),
				new ProbeMeaning("<init>(I)V", 33, false),
				// abstractBefore(I)I -> 0 probes
				// nativeBetween(I)I -> 0 probes
				// concreteBranch(Z)I (lines 60..62)
				new ProbeMeaning("concreteBranch(Z)I", 61, false),
				new ProbeMeaning("concreteBranch(Z)I", 62, false),
				// abstractMiddle()V -> 0 probes
				// concreteJoin(Z)I (lines 80..83)
				new ProbeMeaning("concreteJoin(Z)I", 81, true),
				new ProbeMeaning("concreteJoin(Z)I", 82, false),
				new ProbeMeaning("concreteJoin(Z)I", 83, false),
				// nativeMiddle()V -> 0 probes
				// concreteSwitch(I)I (lines 100..103)
				new ProbeMeaning("concreteSwitch(I)I", 100, true),
				new ProbeMeaning("concreteSwitch(I)I", 101, false),
				new ProbeMeaning("concreteSwitch(I)I", 102, false),
				new ProbeMeaning("concreteSwitch(I)I", 103, false),
				// concreteLoop(I)I (lines 120..123)
				new ProbeMeaning("concreteLoop(I)I", 120, false),
				new ProbeMeaning("concreteLoop(I)I", 122, false),
				new ProbeMeaning("concreteLoop(I)I", 123, false),
				// concreteThrow(Z)I (lines 140..142; line 141 invokes
				// IllegalStateException.<init>, placing a fallthrough probe
				// after IFEQ on line 140)
				new ProbeMeaning("concreteThrow(Z)I", 140, true),
				new ProbeMeaning("concreteThrow(Z)I", 141, false),
				new ProbeMeaning("concreteThrow(Z)I", 142, false));
		// abstractAfter()Ljava/lang/String; -> 0 probes
		// nativeAfter()J -> 0 probes
	}

	private static List<ProbeMeaning> expectedInterfaceMeanings(
			final boolean withClinit, final boolean withPrivateMethod) {
		final List<ProbeMeaning> result = new ArrayList<ProbeMeaning>();
		if (withClinit) {
			result.add(new ProbeMeaning("<clinit>()V", 211, true));
			result.add(new ProbeMeaning("<clinit>()V", 212, false));
			result.add(new ProbeMeaning("<clinit>()V", 213, false));
		}
		// abstractFirst(I)I -> 0 probes
		// defaultBranch(Z)I (lines 220..222)
		result.add(new ProbeMeaning("defaultBranch(Z)I", 221, false));
		result.add(new ProbeMeaning("defaultBranch(Z)I", 222, false));
		// abstractBetween()V -> 0 probes
		// defaultJoin(Z)I (lines 230..233)
		result.add(new ProbeMeaning("defaultJoin(Z)I", 231, true));
		result.add(new ProbeMeaning("defaultJoin(Z)I", 232, false));
		result.add(new ProbeMeaning("defaultJoin(Z)I", 233, false));
		if (withPrivateMethod) {
			// privateHelper(Z)I (lines 240..242; line 241 invokes
			// IllegalStateException.<init>, placing a fallthrough probe after
			// IFEQ on line 240)
			result.add(new ProbeMeaning("privateHelper(Z)I", 240, true));
			result.add(new ProbeMeaning("privateHelper(Z)I", 241, false));
			result.add(new ProbeMeaning("privateHelper(Z)I", 242, false));
		}
		// staticSwitch(I)I (lines 250..253)
		result.add(new ProbeMeaning("staticSwitch(I)I", 250, true));
		result.add(new ProbeMeaning("staticSwitch(I)I", 251, false));
		result.add(new ProbeMeaning("staticSwitch(I)I", 252, false));
		result.add(new ProbeMeaning("staticSwitch(I)I", 253, false));
		// abstractLast()Ljava/lang/String; -> 0 probes
		return result;
	}

	private static List<ProbeMeaning> expectedInterfaceClinitOnlyMeanings() {
		return Arrays.asList(new ProbeMeaning("<clinit>()V", 211, true),
				new ProbeMeaning("<clinit>()V", 212, false),
				new ProbeMeaning("<clinit>()V", 213, false));
	}

	// === ASM Fixture Builders ===

	private static byte[] createMixedClassBytes(final int version,
			final String internalName) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(version, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("MixedClass.java", null);

		cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "STATIC_VALUE",
				"I", null, null).visitEnd();
		cw.visitField(Opcodes.ACC_PROTECTED, "fieldValue", "I", null, null)
				.visitEnd();

		// <clinit>()V: int x = 1; if (x != 0) { x = 2; } STATIC_VALUE = x;
		emitClinitWithJoin(cw, internalName, "STATIC_VALUE", "I", false, 10);

		// <init>()V
		{
			final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PROTECTED,
					"<init>", "()V", null, null);
			mv.visitCode();
			final Label l20 = new Label();
			mv.visitLabel(l20);
			mv.visitLineNumber(20, l20);
			mv.visitVarInsn(Opcodes.ALOAD, 0);
			mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object",
					"<init>", "()V", false);
			mv.visitVarInsn(Opcodes.ALOAD, 0);
			mv.visitInsn(Opcodes.ICONST_1);
			mv.visitFieldInsn(Opcodes.PUTFIELD, internalName, "fieldValue",
					"I");
			mv.visitInsn(Opcodes.RETURN);
			mv.visitMaxs(0, 0);
			mv.visitEnd();
		}

		// <init>(I)V: super(); int v = 1; if (arg > 0) { v = arg; }
		// this.fieldValue = v;
		{
			final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PROTECTED,
					"<init>", "(I)V", null, null);
			mv.visitCode();
			final Label l30 = new Label();
			final Label l31 = new Label();
			final Label l32 = new Label();
			final Label l33 = new Label();

			mv.visitLabel(l30);
			mv.visitLineNumber(30, l30);
			mv.visitVarInsn(Opcodes.ALOAD, 0);
			mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object",
					"<init>", "()V", false);
			mv.visitInsn(Opcodes.ICONST_1);
			mv.visitVarInsn(Opcodes.ISTORE, 2);

			mv.visitLabel(l31);
			mv.visitLineNumber(31, l31);
			mv.visitVarInsn(Opcodes.ILOAD, 1);
			mv.visitJumpInsn(Opcodes.IFLE, l33);

			mv.visitLabel(l32);
			mv.visitLineNumber(32, l32);
			mv.visitVarInsn(Opcodes.ILOAD, 1);
			mv.visitVarInsn(Opcodes.ISTORE, 2);

			mv.visitLabel(l33);
			mv.visitLineNumber(33, l33);
			mv.visitVarInsn(Opcodes.ALOAD, 0);
			mv.visitVarInsn(Opcodes.ILOAD, 2);
			mv.visitFieldInsn(Opcodes.PUTFIELD, internalName, "fieldValue",
					"I");
			mv.visitInsn(Opcodes.RETURN);
			mv.visitMaxs(0, 0);
			mv.visitEnd();
		}

		// abstractBefore(I)I
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
				"abstractBefore", "(I)I", null, null).visitEnd();

		// nativeBetween(I)I
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, "nativeBetween",
				"(I)I", null, null).visitEnd();

		// concreteBranch(Z)I
		emitBranchReturnMethod(cw, Opcodes.ACC_PUBLIC, "concreteBranch", false,
				60, 10, 20);

		// abstractMiddle()V
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
				"abstractMiddle", "()V", null, null).visitEnd();

		// concreteJoin(Z)I (static)
		emitJoinMethod(cw, Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
				"concreteJoin", true, 80, 1, 2);

		// nativeMiddle()V
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, "nativeMiddle",
				"()V", null, null).visitEnd();

		// concreteSwitch(I)I (tableswitch to multi-target join)
		emitTableSwitchJoinMethod(cw, Opcodes.ACC_PUBLIC, "concreteSwitch",
				false, 100);

		// concreteLoop(I)I (backward loop)
		emitWhileLoopMethod(cw, Opcodes.ACC_PUBLIC, "concreteLoop", 120);

		// concreteThrow(Z)I (ATHROW vs IRETURN)
		emitThrowOrReturnMethod(cw, Opcodes.ACC_PUBLIC, "concreteThrow", false,
				140);

		// abstractAfter()Ljava/lang/String;
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
				"abstractAfter", "()Ljava/lang/String;", null, null).visitEnd();

		// nativeAfter()J
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, "nativeAfter",
				"()J", null, null).visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] createInterfaceBytes(final int version,
			final String internalName, final boolean withClinit,
			final boolean withDefaultAndStaticMethods,
			final boolean withPrivateMethod) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(version,
				Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE
						| Opcodes.ACC_ABSTRACT,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("InterfaceFixture.java", null);

		if (withClinit) {
			cw.visitField(
					Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
					"INIT_MARKER", "Ljava/lang/Object;", null, null).visitEnd();
			emitClinitWithJoin(cw, internalName, "INIT_MARKER",
					"Ljava/lang/Object;", true, 210);
		}

		// abstractFirst(I)I
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
				"abstractFirst", "(I)I", null, null).visitEnd();

		if (withDefaultAndStaticMethods) {
			// defaultBranch(Z)I
			emitBranchReturnMethod(cw, Opcodes.ACC_PUBLIC, "defaultBranch",
					false, 220, 100, 200);

			// abstractBetween()V
			cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
					"abstractBetween", "()V", null, null).visitEnd();

			// defaultJoin(Z)I
			emitJoinMethod(cw, Opcodes.ACC_PUBLIC, "defaultJoin", false, 230, 3,
					4);

			if (withPrivateMethod) {
				// Java 9+ private interface method
				emitThrowOrReturnMethod(cw, Opcodes.ACC_PRIVATE,
						"privateHelper", false, 240);
			}

			// staticSwitch(I)I (lookupswitch to multi-target join)
			emitLookupSwitchJoinMethod(cw,
					Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "staticSwitch",
					true, 250);
		}

		// abstractLast()Ljava/lang/String;
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
				"abstractLast", "()Ljava/lang/String;", null, null).visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static void emitClinitWithJoin(final ClassWriter cw,
			final String owner, final String fieldName, final String fieldDesc,
			final boolean objectField, final int baseLine) {
		final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>",
				"()V", null, null);
		mv.visitCode();
		final Label l0 = new Label();
		final Label l1 = new Label();
		final Label l2 = new Label();
		final Label l3 = new Label();

		mv.visitLabel(l0);
		mv.visitLineNumber(baseLine, l0);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitVarInsn(Opcodes.ISTORE, 0);

		mv.visitLabel(l1);
		mv.visitLineNumber(baseLine + 1, l1);
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitJumpInsn(Opcodes.IFEQ, l3);

		mv.visitLabel(l2);
		mv.visitLineNumber(baseLine + 2, l2);
		mv.visitInsn(Opcodes.ICONST_2);
		mv.visitVarInsn(Opcodes.ISTORE, 0);

		mv.visitLabel(l3);
		mv.visitLineNumber(baseLine + 3, l3);
		if (objectField) {
			mv.visitVarInsn(Opcodes.ILOAD, 0);
			mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Integer",
					"valueOf", "(I)Ljava/lang/Integer;", false);
		} else {
			mv.visitVarInsn(Opcodes.ILOAD, 0);
		}
		mv.visitFieldInsn(Opcodes.PUTSTATIC, owner, fieldName, fieldDesc);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();
	}

	private static void emitBranchReturnMethod(final ClassWriter cw,
			final int access, final String name, final boolean isStatic,
			final int baseLine, final int trueVal, final int falseVal) {
		final int argSlot = isStatic ? 0 : 1;
		final MethodVisitor mv = cw.visitMethod(access, name, "(Z)I", null,
				null);
		mv.visitCode();
		final Label lCond = new Label();
		final Label lTrue = new Label();
		final Label lFalse = new Label();

		mv.visitLabel(lCond);
		mv.visitLineNumber(baseLine, lCond);
		mv.visitVarInsn(Opcodes.ILOAD, argSlot);
		mv.visitJumpInsn(Opcodes.IFEQ, lFalse);

		mv.visitLabel(lTrue);
		mv.visitLineNumber(baseLine + 1, lTrue);
		InstrSupport.push(mv, trueVal);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitLabel(lFalse);
		mv.visitLineNumber(baseLine + 2, lFalse);
		InstrSupport.push(mv, falseVal);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
	}

	private static void emitJoinMethod(final ClassWriter cw, final int access,
			final String name, final boolean isStatic, final int baseLine,
			final int initVal, final int bodyVal) {
		final int argSlot = isStatic ? 0 : 1;
		final int resSlot = argSlot + 1;
		final MethodVisitor mv = cw.visitMethod(access, name, "(Z)I", null,
				null);
		mv.visitCode();
		final Label l0 = new Label();
		final Label l1 = new Label();
		final Label l2 = new Label();
		final Label lJoin = new Label();

		mv.visitLabel(l0);
		mv.visitLineNumber(baseLine, l0);
		InstrSupport.push(mv, initVal);
		mv.visitVarInsn(Opcodes.ISTORE, resSlot);

		mv.visitLabel(l1);
		mv.visitLineNumber(baseLine + 1, l1);
		mv.visitVarInsn(Opcodes.ILOAD, argSlot);
		mv.visitJumpInsn(Opcodes.IFEQ, lJoin);

		mv.visitLabel(l2);
		mv.visitLineNumber(baseLine + 2, l2);
		InstrSupport.push(mv, bodyVal);
		mv.visitVarInsn(Opcodes.ISTORE, resSlot);

		mv.visitLabel(lJoin);
		mv.visitLineNumber(baseLine + 3, lJoin);
		mv.visitVarInsn(Opcodes.ILOAD, resSlot);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
	}

	private static void emitTableSwitchJoinMethod(final ClassWriter cw,
			final int access, final String name, final boolean isStatic,
			final int baseLine) {
		final int argSlot = isStatic ? 0 : 1;
		final int resSlot = argSlot + 1;
		final MethodVisitor mv = cw.visitMethod(access, name, "(I)I", null,
				null);
		mv.visitCode();
		final Label lSwitch = new Label();
		final Label lCase0 = new Label();
		final Label lCase1 = new Label();
		final Label lJoin = new Label();

		mv.visitLabel(lSwitch);
		mv.visitLineNumber(baseLine, lSwitch);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitVarInsn(Opcodes.ISTORE, resSlot);
		mv.visitVarInsn(Opcodes.ILOAD, argSlot);
		mv.visitTableSwitchInsn(0, 1, lJoin, lCase0, lCase1);

		mv.visitLabel(lCase0);
		mv.visitLineNumber(baseLine + 1, lCase0);
		InstrSupport.push(mv, 10);
		mv.visitVarInsn(Opcodes.ISTORE, resSlot);
		mv.visitJumpInsn(Opcodes.GOTO, lJoin);

		mv.visitLabel(lCase1);
		mv.visitLineNumber(baseLine + 2, lCase1);
		InstrSupport.push(mv, 20);
		mv.visitVarInsn(Opcodes.ISTORE, resSlot);

		mv.visitLabel(lJoin);
		mv.visitLineNumber(baseLine + 3, lJoin);
		mv.visitVarInsn(Opcodes.ILOAD, resSlot);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
	}

	private static void emitLookupSwitchJoinMethod(final ClassWriter cw,
			final int access, final String name, final boolean isStatic,
			final int baseLine) {
		final int argSlot = isStatic ? 0 : 1;
		final int resSlot = argSlot + 1;
		final MethodVisitor mv = cw.visitMethod(access, name, "(I)I", null,
				null);
		mv.visitCode();
		final Label lSwitch = new Label();
		final Label lCase0 = new Label();
		final Label lCase5 = new Label();
		final Label lJoin = new Label();

		mv.visitLabel(lSwitch);
		mv.visitLineNumber(baseLine, lSwitch);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitVarInsn(Opcodes.ISTORE, resSlot);
		mv.visitVarInsn(Opcodes.ILOAD, argSlot);
		mv.visitLookupSwitchInsn(lJoin, new int[] { 0, 5 },
				new Label[] { lCase0, lCase5 });

		mv.visitLabel(lCase0);
		mv.visitLineNumber(baseLine + 1, lCase0);
		InstrSupport.push(mv, 10);
		mv.visitVarInsn(Opcodes.ISTORE, resSlot);
		mv.visitJumpInsn(Opcodes.GOTO, lJoin);

		mv.visitLabel(lCase5);
		mv.visitLineNumber(baseLine + 2, lCase5);
		InstrSupport.push(mv, 50);
		mv.visitVarInsn(Opcodes.ISTORE, resSlot);

		mv.visitLabel(lJoin);
		mv.visitLineNumber(baseLine + 3, lJoin);
		mv.visitVarInsn(Opcodes.ILOAD, resSlot);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
	}

	private static void emitWhileLoopMethod(final ClassWriter cw,
			final int access, final String name, final int baseLine) {
		final MethodVisitor mv = cw.visitMethod(access, name, "(I)I", null,
				null);
		mv.visitCode();
		final Label lInit = new Label();
		final Label lHeader = new Label();
		final Label lBody = new Label();
		final Label lExit = new Label();

		mv.visitLabel(lInit);
		mv.visitLineNumber(baseLine, lInit);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitVarInsn(Opcodes.ISTORE, 2);

		mv.visitLabel(lHeader);
		mv.visitLineNumber(baseLine + 1, lHeader);
		mv.visitVarInsn(Opcodes.ILOAD, 1);
		mv.visitJumpInsn(Opcodes.IFLE, lExit);

		mv.visitLabel(lBody);
		mv.visitLineNumber(baseLine + 2, lBody);
		mv.visitVarInsn(Opcodes.ILOAD, 2);
		mv.visitVarInsn(Opcodes.ILOAD, 1);
		mv.visitInsn(Opcodes.IADD);
		mv.visitVarInsn(Opcodes.ISTORE, 2);
		mv.visitIincInsn(1, -1);
		mv.visitJumpInsn(Opcodes.GOTO, lHeader);

		mv.visitLabel(lExit);
		mv.visitLineNumber(baseLine + 3, lExit);
		mv.visitVarInsn(Opcodes.ILOAD, 2);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
	}

	private static void emitThrowOrReturnMethod(final ClassWriter cw,
			final int access, final String name, final boolean isStatic,
			final int baseLine) {
		final int argSlot = isStatic ? 0 : 1;
		final MethodVisitor mv = cw.visitMethod(access, name, "(Z)I", null,
				null);
		mv.visitCode();
		final Label lCond = new Label();
		final Label lThrow = new Label();
		final Label lRet = new Label();

		mv.visitLabel(lCond);
		mv.visitLineNumber(baseLine, lCond);
		mv.visitVarInsn(Opcodes.ILOAD, argSlot);
		mv.visitJumpInsn(Opcodes.IFEQ, lRet);

		mv.visitLabel(lThrow);
		mv.visitLineNumber(baseLine + 1, lThrow);
		mv.visitTypeInsn(Opcodes.NEW, "java/lang/IllegalStateException");
		mv.visitInsn(Opcodes.DUP);
		mv.visitMethodInsn(Opcodes.INVOKESPECIAL,
				"java/lang/IllegalStateException", "<init>", "()V", false);
		mv.visitInsn(Opcodes.ATHROW);

		mv.visitLabel(lRet);
		mv.visitLineNumber(baseLine + 2, lRet);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);

		mv.visitMaxs(0, 0);
		mv.visitEnd();
	}

	private static byte[] createMixedSubclassBytes(final int version,
			final String subclassName, final String superName) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(version, Opcodes.ACC_PUBLIC, subclassName, null, superName,
				null);

		final MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
				"()V", null, null);
		init.visitCode();
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "<init>", "()V",
				false);
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(0, 0);
		init.visitEnd();

		final MethodVisitor initArg = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"<init>", "(I)V", null, null);
		initArg.visitCode();
		initArg.visitVarInsn(Opcodes.ALOAD, 0);
		initArg.visitVarInsn(Opcodes.ILOAD, 1);
		initArg.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "<init>",
				"(I)V", false);
		initArg.visitInsn(Opcodes.RETURN);
		initArg.visitMaxs(0, 0);
		initArg.visitEnd();

		final MethodVisitor m1 = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"abstractBefore", "(I)I", null, null);
		m1.visitCode();
		m1.visitVarInsn(Opcodes.ILOAD, 1);
		m1.visitInsn(Opcodes.IRETURN);
		m1.visitMaxs(0, 0);
		m1.visitEnd();

		final MethodVisitor m2 = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"abstractMiddle", "()V", null, null);
		m2.visitCode();
		m2.visitInsn(Opcodes.RETURN);
		m2.visitMaxs(0, 0);
		m2.visitEnd();

		final MethodVisitor m3 = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"abstractAfter", "()Ljava/lang/String;", null, null);
		m3.visitCode();
		m3.visitLdcInsn("ok");
		m3.visitInsn(Opcodes.ARETURN);
		m3.visitMaxs(0, 0);
		m3.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] createInterfaceImplBytes(final int version,
			final String implName, final String interfaceName) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(version, Opcodes.ACC_PUBLIC, implName, null,
				"java/lang/Object", new String[] { interfaceName });

		final MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
				"()V", null, null);
		init.visitCode();
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object",
				"<init>", "()V", false);
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(0, 0);
		init.visitEnd();

		final MethodVisitor m1 = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"abstractFirst", "(I)I", null, null);
		m1.visitCode();
		m1.visitVarInsn(Opcodes.ILOAD, 1);
		m1.visitInsn(Opcodes.IRETURN);
		m1.visitMaxs(0, 0);
		m1.visitEnd();

		final MethodVisitor m2 = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"abstractBetween", "()V", null, null);
		m2.visitCode();
		m2.visitInsn(Opcodes.RETURN);
		m2.visitMaxs(0, 0);
		m2.visitEnd();

		final MethodVisitor m3 = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"abstractLast", "()Ljava/lang/String;", null, null);
		m3.visitCode();
		m3.visitLdcInsn("ok");
		m3.visitInsn(Opcodes.ARETURN);
		m3.visitMaxs(0, 0);
		m3.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

}
