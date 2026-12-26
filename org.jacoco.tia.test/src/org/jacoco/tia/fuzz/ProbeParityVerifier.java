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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.ICounter;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.ClassProbesAdapter;
import org.jacoco.core.internal.flow.ClassProbesVisitor;
import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.jacoco.core.internal.flow.IFrame;
import org.jacoco.core.internal.flow.LabelInfo;
import org.jacoco.core.internal.flow.MethodProbesVisitor;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.jacoco.core.runtime.IExecutionDataAccessorGenerator;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Verifies Probe ID parity across instrumentation ({@link Instrumenter}),
 * counting ({@link ProbeCounter} and {@link ClassProbesAdapter}), and coverage
 * analysis ({@link Analyzer}), plus equality of the standard Probe prefix with
 * method-entry probes off and on.
 */
public final class ProbeParityVerifier {

	private ProbeParityVerifier() {
	}

	/**
	 * Summary of verified instrumentation outputs and entry Probe IDs.
	 */
	public static final class ParityResult {
		private final int standardCount;
		private final int entryCount;
		private final byte[] standardInstrumentedBytes;
		private final byte[] entryInstrumentedBytes;
		private final Map<String, Integer> entryProbeIdsByMethod;
		private final Map<String, List<Integer>> standardProbeIdsByMethod;

		ParityResult(final int standardCount, final int entryCount,
				final byte[] standardInstrumentedBytes,
				final byte[] entryInstrumentedBytes,
				final Map<String, Integer> entryProbeIdsByMethod,
				final Map<String, List<Integer>> standardProbeIdsByMethod) {
			this.standardCount = standardCount;
			this.entryCount = entryCount;
			this.standardInstrumentedBytes = standardInstrumentedBytes;
			this.entryInstrumentedBytes = entryInstrumentedBytes;
			this.entryProbeIdsByMethod = Collections
					.unmodifiableMap(entryProbeIdsByMethod);
			this.standardProbeIdsByMethod = Collections
					.unmodifiableMap(standardProbeIdsByMethod);
		}

		public int getStandardCount() {
			return standardCount;
		}

		public int getEntryCount() {
			return entryCount;
		}

		public int getTotalCount() {
			return standardCount + entryCount;
		}

		public byte[] getStandardInstrumentedBytes() {
			return standardInstrumentedBytes;
		}

		public byte[] getEntryInstrumentedBytes() {
			return entryInstrumentedBytes;
		}

		public Map<String, Integer> getEntryProbeIdsByMethod() {
			return entryProbeIdsByMethod;
		}

		public Map<String, List<Integer>> getStandardProbeIdsByMethod() {
			return standardProbeIdsByMethod;
		}
	}

	/**
	 * Runs full Probe ID parity checks across instrumentation, counting, and
	 * analysis for the given class bytes.
	 *
	 * @param internalName
	 *            JVM internal class name
	 * @param originalBytes
	 *            verified uninstrumented class bytes
	 * @return verified parity summary and instrumented outputs
	 * @throws IOException
	 *             if instrumentation or analysis throws unexpectedly
	 */
	public static ParityResult verify(final String internalName,
			final byte[] originalBytes) throws IOException {
		final RecordingAccessorGenerator defaultGen = new RecordingAccessorGenerator();
		final Instrumenter defaultInstr = new Instrumenter(defaultGen);
		final byte[] defaultBytes = defaultInstr.instrument(originalBytes,
				internalName + ".class");

		final RecordingAccessorGenerator stdGen = new RecordingAccessorGenerator();
		final Instrumenter stdInstr = new Instrumenter(stdGen);
		stdInstr.setEntryProbes(false);
		final byte[] stdBytes = stdInstr.instrument(originalBytes,
				internalName + ".class");

		// Explicit entryProbes=false must match default output byte-for-byte.
		assertArrayEquals(defaultBytes, stdBytes,
				"setEntryProbes(false) differed from default Instrumenter for "
						+ internalName);

		final RecordingAccessorGenerator extGen = new RecordingAccessorGenerator();
		final Instrumenter extInstr = new Instrumenter(extGen);
		extInstr.setEntryProbes(true);
		final byte[] extBytes = extInstr.instrument(originalBytes,
				internalName + ".class");

		// 1. Counting via ProbeCounter (NONE and SELECTIVE).
		final ClassReader reader = InstrSupport.classReaderFor(originalBytes);
		final ProbeCounter noneCounter = ProbeCounter.count(reader,
				EntryProbePolicy.NONE);
		final ProbeCounter selectiveCounter = ProbeCounter.count(reader,
				EntryProbePolicy.SELECTIVE);

		final int stdCount = noneCounter.getCount();
		assertEquals(stdCount, noneCounter.getStandardCount(),
				"NONE standard count mismatch for " + internalName);
		assertEquals(0, noneCounter.getEntryCount(),
				"NONE entry count must be zero for " + internalName);
		assertEquals(stdCount, selectiveCounter.getStandardCount(),
				"SELECTIVE standard count must equal NONE count for "
						+ internalName);
		final int entryCount = selectiveCounter.getEntryCount();
		final int totalCount = selectiveCounter.getCount();
		assertEquals(stdCount + entryCount, totalCount,
				"SELECTIVE total count must equal standard + entry for "
						+ internalName);

		// Verify accessor generator counts match ProbeCounter counts.
		if (stdCount > 0) {
			assertTrue(stdGen.callCount > 0,
					"Standard instrumentation must request probe array for "
							+ internalName);
			assertEquals(stdCount, stdGen.lastProbeCount,
					"Standard accessor probe count mismatch for "
							+ internalName);
		} else if (stdGen.callCount > 0) {
			assertEquals(0, stdGen.lastProbeCount,
					"Standard accessor probe count must be 0 for "
							+ internalName);
		}

		if (totalCount > 0) {
			assertTrue(extGen.callCount > 0,
					"Entry-probe instrumentation must request probe array for "
							+ internalName);
			assertEquals(totalCount, extGen.lastProbeCount,
					"Entry-probe accessor probe count mismatch for "
							+ internalName);
		} else if (extGen.callCount > 0) {
			assertEquals(0, extGen.lastProbeCount,
					"Entry-probe accessor probe count must be 0 for "
							+ internalName);
		}

		// 2. Extract emitted Probe IDs from instrumented bytecode.
		final EmittedClassProbes stdEmitted = extractEmittedProbes(internalName,
				stdBytes, stdCount);
		final EmittedClassProbes extEmitted = extractEmittedProbes(internalName,
				extBytes, totalCount);

		assertEquals(stdEmitted.probesByMethod.keySet(),
				extEmitted.probesByMethod.keySet(),
				"Method sets differed between entryProbes=false and true for "
						+ internalName);

		// 3. Verify standard prefix equality and sequential tail allocation.
		final ClassNode originalNode = readClassNode(originalBytes);
		final Map<String, Integer> entryProbeIdsByMethod = new LinkedHashMap<>();
		final Map<String, List<Integer>> standardProbeIdsByMethod = new LinkedHashMap<>();
		int expectedEntryIndex = 0;

		for (final MethodNode method : originalNode.methods) {
			final String key = method.name + method.desc;
			final List<Integer> stdIds = probeIdsOf(
					stdEmitted.probesByMethod.get(key));
			final List<Integer> extIds = probeIdsOf(
					extEmitted.probesByMethod.get(key));
			standardProbeIdsByMethod.put(key, stdIds);

			final boolean eligible = EntryProbePolicy.SELECTIVE
					.isMethodEligible(originalNode.access, method);
			if (!eligible) {
				assertEquals(stdIds, extIds, "Ineligible method " + key + " in "
						+ internalName
						+ " must have identical probe IDs with entry probes off and on");
			} else {
				final int expectedEntryId = stdCount + expectedEntryIndex++;
				assertEquals(stdIds.size() + 1, extIds.size(),
						"Eligible method " + key + " in " + internalName
								+ " must gain exactly one entry probe");
				assertEquals(Integer.valueOf(expectedEntryId), extIds.get(0),
						"Entry probe ID must be first write in " + key + " of "
								+ internalName);
				assertEquals(stdIds, extIds.subList(1, extIds.size()),
						"Standard probe prefix shifted in " + key + " of "
								+ internalName);
				entryProbeIdsByMethod.put(key,
						Integer.valueOf(expectedEntryId));
			}
		}
		assertEquals(entryCount, expectedEntryIndex,
				"Eligible method count mismatch against ProbeCounter for "
						+ internalName);

		// 4. Verify ClassProbesAdapter (with ClassAnalyzer-style unconditional
		// visitCode() on abstract/native methods) produces identical standard
		// and entry Probe IDs per method.
		final AdapterCapture noneCapture = captureAdapterProbes(originalBytes,
				EntryProbePolicy.NONE, -1);
		final AdapterCapture selectiveCapture = captureAdapterProbes(
				originalBytes, EntryProbePolicy.SELECTIVE, stdCount);

		assertEquals(stdCount, noneCapture.totalProbeCount,
				"ClassProbesAdapter(NONE) total probe count mismatch for "
						+ internalName);
		assertEquals(totalCount, selectiveCapture.totalProbeCount,
				"ClassProbesAdapter(SELECTIVE) total probe count mismatch for "
						+ internalName);
		assertEquals(standardProbeIdsByMethod,
				noneCapture.standardProbeIdsByMethod,
				"ClassProbesAdapter(NONE) standard IDs differed from Instrumenter for "
						+ internalName);
		assertEquals(standardProbeIdsByMethod,
				selectiveCapture.standardProbeIdsByMethod,
				"ClassProbesAdapter(SELECTIVE) standard IDs differed from Instrumenter for "
						+ internalName);
		assertEquals(entryProbeIdsByMethod,
				selectiveCapture.entryProbeIdsByMethod,
				"ClassProbesAdapter(SELECTIVE) entry IDs differed from Instrumenter for "
						+ internalName);

		// 5. Verify Analyzer agrees on Probe IDs and ignores the entry tail.
		verifyAnalyzerParity(internalName, originalBytes, stdCount, totalCount,
				stdEmitted);

		return new ParityResult(stdCount, entryCount, stdBytes, extBytes,
				entryProbeIdsByMethod, standardProbeIdsByMethod);
	}

	private static void verifyAnalyzerParity(final String internalName,
			final byte[] originalBytes, final int stdCount,
			final int totalCount, final EmittedClassProbes stdEmitted)
			throws IOException {
		final long classId = CRC64.classId(originalBytes);

		// Analyzer must accept both standard-sized and extended-sized arrays.
		final IClassCoverage zeroStd = analyzeSingle(originalBytes, classId,
				internalName, new boolean[stdCount]);
		final IClassCoverage zeroExt = analyzeSingle(originalBytes, classId,
				internalName, new boolean[totalCount]);
		assertEquals(0, zeroStd.getInstructionCounter().getCoveredCount());
		assertEquals(0, zeroExt.getInstructionCounter().getCoveredCount());

		// Exact standard probe count check: stdCount - 1 must fail with
		// ArrayIndexOutOfBoundsException inside Analyzer.
		if (stdCount > 0) {
			final IOException ex = assertThrows(IOException.class,
					() -> analyzeSingle(originalBytes, classId, internalName,
							new boolean[stdCount - 1]),
					"Analyzer should reject probe array shorter than standardCount="
							+ stdCount + " for " + internalName);
			assertTrue(ex.getCause() instanceof ArrayIndexOutOfBoundsException,
					"Expected ArrayIndexOutOfBoundsException cause, got "
							+ ex.getCause());
		}

		// Tail-only hits must produce zero standard coverage.
		if (totalCount > stdCount) {
			final boolean[] tailOnly = new boolean[totalCount];
			for (int i = stdCount; i < totalCount; i++) {
				tailOnly[i] = true;
			}
			final IClassCoverage tailCov = analyzeSingle(originalBytes, classId,
					internalName, tailOnly);
			assertEquals(0, tailCov.getInstructionCounter().getCoveredCount(),
					"Tail entry probes must not affect instruction coverage in "
							+ internalName);
			assertEquals(0, tailCov.getBranchCounter().getCoveredCount(),
					"Tail entry probes must not affect branch coverage in "
							+ internalName);
			assertEquals(0, tailCov.getMethodCounter().getCoveredCount(),
					"Tail entry probes must not affect method coverage in "
							+ internalName);
			assertEquals(0, tailCov.getLineCounter().getCoveredCount(),
					"Tail entry probes must not affect line coverage in "
							+ internalName);
		}

		// Singleton standard probe ID parity between Instrumenter and Analyzer.
		for (int id = 0; id < stdCount; id++) {
			final EmittedProbe emitted = stdEmitted.byId
					.get(Integer.valueOf(id));
			assertNotNull(emitted,
					"Missing emitted probe " + id + " in " + internalName);

			final boolean[] stdProbes = new boolean[stdCount];
			stdProbes[id] = true;
			final IClassCoverage stdCov = analyzeSingle(originalBytes, classId,
					internalName, stdProbes);

			final boolean[] extProbes = new boolean[totalCount];
			extProbes[id] = true;
			for (int t = stdCount; t < totalCount; t++) {
				extProbes[t] = true;
			}
			final IClassCoverage extCov = analyzeSingle(originalBytes, classId,
					internalName, extProbes);

			assertCoverageCountersEqual(internalName + " probe " + id, stdCov,
					extCov);

			final List<IMethodCoverage> coveredMethods = new ArrayList<>();
			for (final IMethodCoverage m : stdCov.getMethods()) {
				if (m.getInstructionCounter().getCoveredCount() > 0) {
					coveredMethods.add(m);
				}
			}
			assertEquals(1, coveredMethods.size(),
					"Singleton standard probe " + id + " in " + internalName
							+ " must cover exactly one method (expected "
							+ emitted.methodKey + ")");
			final IMethodCoverage covered = coveredMethods.get(0);
			assertEquals(emitted.methodKey,
					covered.getName() + covered.getDesc(),
					"Analyzer mapped probe " + id
							+ " to different method than Instrumenter in "
							+ internalName);

			if (emitted.line != ISourceNode.UNKNOWN_LINE) {
				assertTrue(
						covered.getLine(emitted.line).getInstructionCounter()
								.getCoveredCount() > 0,
						"Analyzer did not cover emitted line " + emitted.line
								+ " for probe " + id + " in "
								+ emitted.methodKey + " of " + internalName);
			}
		}
	}

	private static void assertCoverageCountersEqual(final String context,
			final IClassCoverage expected, final IClassCoverage actual) {
		assertCounterEqual(context + " class instructions",
				expected.getInstructionCounter(),
				actual.getInstructionCounter());
		assertCounterEqual(context + " class branches",
				expected.getBranchCounter(), actual.getBranchCounter());
		assertCounterEqual(context + " class lines", expected.getLineCounter(),
				actual.getLineCounter());
		assertCounterEqual(context + " class methods",
				expected.getMethodCounter(), actual.getMethodCounter());

		final Map<String, IMethodCoverage> actualByKey = new HashMap<>();
		for (final IMethodCoverage m : actual.getMethods()) {
			actualByKey.put(m.getName() + m.getDesc(), m);
		}
		assertEquals(expected.getMethods().size(), actualByKey.size(),
				context + " method count mismatch");
		for (final IMethodCoverage expM : expected.getMethods()) {
			final String key = expM.getName() + expM.getDesc();
			final IMethodCoverage actM = actualByKey.get(key);
			assertNotNull(actM, context + " missing method " + key);
			assertCounterEqual(context + " " + key + " instructions",
					expM.getInstructionCounter(), actM.getInstructionCounter());
			assertCounterEqual(context + " " + key + " branches",
					expM.getBranchCounter(), actM.getBranchCounter());
			assertCounterEqual(context + " " + key + " lines",
					expM.getLineCounter(), actM.getLineCounter());
		}
	}

	private static void assertCounterEqual(final String label,
			final ICounter expected, final ICounter actual) {
		assertEquals(expected.getCoveredCount(), actual.getCoveredCount(),
				label + " covered count mismatch");
		assertEquals(expected.getMissedCount(), actual.getMissedCount(),
				label + " missed count mismatch");
	}

	private static IClassCoverage analyzeSingle(final byte[] originalBytes,
			final long classId, final String internalName,
			final boolean[] probes) throws IOException {
		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(classId, internalName, probes));
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(originalBytes, internalName + ".class");
		assertEquals(1, builder.getClasses().size(),
				"Expected single analyzed class for " + internalName);
		final IClassCoverage coverage = builder.getClasses().iterator().next();
		assertEquals(internalName, coverage.getName());
		assertEquals(classId, coverage.getId());
		assertFalse(coverage.isNoMatch());
		return coverage;
	}

	// === Bytecode probe extraction ===

	private static final class EmittedProbe {
		final int id;
		final String methodKey;
		final int line;

		EmittedProbe(final int id, final String methodKey, final int line) {
			this.id = id;
			this.methodKey = methodKey;
			this.line = line;
		}
	}

	private static final class EmittedClassProbes {
		final Map<String, List<EmittedProbe>> probesByMethod;
		final Map<Integer, EmittedProbe> byId;

		EmittedClassProbes(final Map<String, List<EmittedProbe>> probesByMethod,
				final Map<Integer, EmittedProbe> byId) {
			this.probesByMethod = probesByMethod;
			this.byId = byId;
		}
	}

	private static EmittedClassProbes extractEmittedProbes(
			final String internalName, final byte[] instrumentedBytes,
			final int expectedCount) {
		final ClassNode cn = readClassNode(instrumentedBytes);
		final Map<String, List<EmittedProbe>> probesByMethod = new LinkedHashMap<>();
		final Map<Integer, EmittedProbe> byId = new HashMap<>();

		for (final MethodNode method : cn.methods) {
			if (InstrSupport.INITMETHOD_NAME.equals(method.name)) {
				continue;
			}
			final String key = method.name + method.desc;
			final List<EmittedProbe> methodProbes = new ArrayList<>();
			probesByMethod.put(key, methodProbes);

			if ((method.access
					& (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
				continue;
			}

			final int probeVar = computeProbeVariableSlot(method.access,
					method.desc);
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
					assertTrue(sawProbeArrayStore,
							"Saw probe write before probe array ASTORE in "
									+ key + " of " + internalName);
					final AbstractInsnNode pushInsn = insn.getNext();
					final AbstractInsnNode constOne = pushInsn.getNext();
					final AbstractInsnNode bastore = constOne.getNext();
					final int probeId = decodeIntPush(pushInsn);
					final EmittedProbe emitted = new EmittedProbe(probeId, key,
							currentLine);
					assertFalse(byId.containsKey(Integer.valueOf(probeId)),
							"Duplicate emitted probe ID " + probeId + " in "
									+ internalName);
					byId.put(Integer.valueOf(probeId), emitted);
					methodProbes.add(emitted);
					insn = bastore;
				}
			}
		}

		assertEquals(expectedCount, byId.size(),
				"Emitted probe count differed from expected count for "
						+ internalName);
		for (int id = 0; id < expectedCount; id++) {
			assertTrue(byId.containsKey(Integer.valueOf(id)),
					"Missing contiguous probe ID " + id + " in "
							+ internalName);
		}
		return new EmittedClassProbes(probesByMethod, byId);
	}

	private static List<Integer> probeIdsOf(final List<EmittedProbe> probes) {
		final List<Integer> ids = new ArrayList<>(probes.size());
		for (final EmittedProbe p : probes) {
			ids.add(Integer.valueOf(p.id));
		}
		return ids;
	}

	private static int computeProbeVariableSlot(final int access,
			final String desc) {
		int pos = (access & Opcodes.ACC_STATIC) == 0 ? 1 : 0;
		for (final Type t : Type.getArgumentTypes(desc)) {
			pos += t.getSize();
		}
		return pos + 1;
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
					"Expected int push instruction, got " + insn);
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

	private static ClassNode readClassNode(final byte[] bytes) {
		final ClassNode cn = new ClassNode();
		InstrSupport.classReaderFor(bytes).accept(cn,
				ClassReader.EXPAND_FRAMES);
		return cn;
	}

	// === ClassProbesAdapter capture ===

	private static final class AdapterCapture {
		final Map<String, List<Integer>> standardProbeIdsByMethod = new LinkedHashMap<>();
		final Map<String, Integer> entryProbeIdsByMethod = new LinkedHashMap<>();
		int totalProbeCount = -1;
	}

	private static AdapterCapture captureAdapterProbes(
			final byte[] originalBytes, final EntryProbePolicy policy,
			final int entryProbeStart) {
		final AdapterCapture capture = new AdapterCapture();
		final ClassProbesVisitor visitor = new ClassProbesVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(final int access,
					final String name, final String desc,
					final String signature, final String[] exceptions) {
				final String key = name + desc;
				final List<Integer> stdIds = new ArrayList<>();
				capture.standardProbeIdsByMethod.put(key, stdIds);
				return new MethodProbesVisitor() {
					@Override
					public void accept(final MethodNode methodNode,
							final MethodVisitor methodVisitor) {
						// Mirror MethodAnalyzer.accept() which calls
						// visitCode() unconditionally even on abstract/native
						// methods so any shifting bug across abstract/native
						// methods is detected immediately.
						methodVisitor.visitCode();
						methodNode.instructions.accept(methodVisitor);
						methodVisitor.visitEnd();
					}

					@Override
					public void visitEntryProbe(final int probeId) {
						assertFalse(
								capture.entryProbeIdsByMethod.containsKey(key),
								"Duplicate entry probe for " + key);
						capture.entryProbeIdsByMethod.put(key,
								Integer.valueOf(probeId));
					}

					@Override
					public void visitProbe(final int probeId) {
						stdIds.add(Integer.valueOf(probeId));
					}

					@Override
					public void visitInsnWithProbe(final int opcode,
							final int probeId) {
						stdIds.add(Integer.valueOf(probeId));
					}

					@Override
					public void visitJumpInsnWithProbe(final int opcode,
							final Label label, final int probeId,
							final IFrame frame) {
						stdIds.add(Integer.valueOf(probeId));
					}

					@Override
					public void visitTableSwitchInsnWithProbes(final int min,
							final int max, final Label dflt,
							final Label[] labels, final IFrame frame) {
						recordSwitchProbes(dflt, labels, stdIds);
					}

					@Override
					public void visitLookupSwitchInsnWithProbes(
							final Label dflt, final int[] keys,
							final Label[] labels, final IFrame frame) {
						recordSwitchProbes(dflt, labels, stdIds);
					}
				};
			}

			@Override
			public void visitTotalProbeCount(final int count) {
				capture.totalProbeCount = count;
			}
		};
		final ClassProbesAdapter adapter = entryProbeStart >= 0
				? new ClassProbesAdapter(visitor, false, policy,
						entryProbeStart)
				: new ClassProbesAdapter(visitor, false, policy);
		InstrSupport.classReaderFor(originalBytes).accept(adapter, 0);
		return capture;
	}

	private static void recordSwitchProbes(final Label dflt,
			final Label[] labels, final List<Integer> out) {
		LabelInfo.resetDone(dflt);
		LabelInfo.resetDone(labels);
		recordSwitchTarget(dflt, out);
		for (final Label l : labels) {
			recordSwitchTarget(l, out);
		}
	}

	private static void recordSwitchTarget(final Label label,
			final List<Integer> out) {
		final int id = LabelInfo.getProbeId(label);
		if (id != LabelInfo.NO_PROBE && !LabelInfo.isDone(label)) {
			out.add(Integer.valueOf(id));
			LabelInfo.setDone(label);
		}
	}

	private static final class RecordingAccessorGenerator
			implements IExecutionDataAccessorGenerator {

		int callCount;
		long lastClassId;
		String lastClassName;
		int lastProbeCount;

		@Override
		public int generateDataAccessor(final long classId,
				final String classname, final int probeCount,
				final MethodVisitor mv) {
			if (callCount > 0) {
				assertEquals(lastClassId, classId,
						"Class ID differed across accessor calls");
				assertEquals(lastClassName, classname,
						"Class name differed across accessor calls");
				assertEquals(lastProbeCount, probeCount,
						"Probe count differed across accessor calls");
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

}
