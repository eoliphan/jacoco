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
package org.jacoco.core.internal.flow;

import java.util.ArrayList;
import java.util.List;

import org.jacoco.core.internal.flow.ProbeLayoutFingerprintBuilder.ProbeMeaning;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.MethodNode;

/**
 * {@link ClassProbesVisitor} decorator that records ordered probe meanings in a
 * single pass alongside class instrumentation and builds the versioned
 * {@link ProbeLayoutInfo}.
 */
public final class ProbeLayoutFingerprintVisitor extends ClassProbesVisitor {

	private static final int UNKNOWN_LINE = -1;

	private final ClassProbesVisitor delegate;

	private final long classId;

	private final EntryProbePolicy entryProbePolicy;

	private final List<ProbeMeaningEntry> standardEntries = new ArrayList<ProbeMeaningEntry>();

	private final List<ProbeMeaningEntry> tailEntries = new ArrayList<ProbeMeaningEntry>();

	private int classVersion;

	private String className;

	private boolean skippedByAnalyzer;

	/**
	 * Creates a new fingerprint-recording visitor wrapping the given delegate.
	 *
	 * @param delegate
	 *            downstream class probes visitor
	 * @param classId
	 *            CRC64 class identifier of the original class bytes
	 * @param entryProbePolicy
	 *            method-entry probe policy used for instrumentation
	 */
	public ProbeLayoutFingerprintVisitor(final ClassProbesVisitor delegate,
			final long classId, final EntryProbePolicy entryProbePolicy) {
		super(delegate);
		this.delegate = delegate;
		this.classId = classId;
		this.entryProbePolicy = entryProbePolicy;
	}

	@Override
	public void visit(final int version, final int access, final String name,
			final String signature, final String superName,
			final String[] interfaces) {
		this.classVersion = version;
		this.className = name;
		this.skippedByAnalyzer = (access & Opcodes.ACC_MODULE) != 0
				|| name.endsWith("/package-info");
		super.visit(version, access, name, signature, superName, interfaces);
	}

	@Override
	public MethodProbesVisitor visitMethod(final int access, final String name,
			final String desc, final String signature,
			final String[] exceptions) {
		final MethodProbesVisitor delegateMethod = delegate == null ? null
				: delegate.visitMethod(access, name, desc, signature,
						exceptions);
		if (skippedByAnalyzer) {
			return delegateMethod;
		}
		return new MethodRecorder(delegateMethod, name, desc);
	}

	@Override
	public void visitTotalProbeCount(final int count) {
		if (delegate != null) {
			delegate.visitTotalProbeCount(count);
		}
	}

	/**
	 * Builds the immutable {@link ProbeLayoutInfo} after the class visit has
	 * completed.
	 *
	 * @param standardProbeCount
	 *            number of standard probes emitted
	 * @param entryProbeCount
	 *            number of tail-appended method-entry probes emitted
	 * @return computed probe layout info
	 */
	public ProbeLayoutInfo buildLayout(final int standardProbeCount,
			final int entryProbeCount) {
		final int effectiveStandard = skippedByAnalyzer ? 0
				: standardProbeCount;
		final int effectiveEntry = skippedByAnalyzer ? 0 : entryProbeCount;
		final ProbeMeaning[] standardMeanings = new ProbeMeaning[effectiveStandard];
		for (final ProbeMeaningEntry entry : standardEntries) {
			standardMeanings[entry.probeId] = entry.meaning;
		}
		final ProbeMeaning[] tailMeanings = new ProbeMeaning[effectiveEntry];
		for (final ProbeMeaningEntry entry : tailEntries) {
			tailMeanings[entry.probeId - effectiveStandard] = entry.meaning;
		}
		final String digest = ProbeLayoutFingerprintBuilder.computeDigest(
				entryProbePolicy, classId, className, classVersion,
				effectiveStandard, effectiveEntry, standardMeanings,
				tailMeanings);
		return new ProbeLayoutInfo(classId, className, effectiveStandard,
				effectiveEntry, entryProbePolicy,
				ProbeLayoutInfo.CURRENT_FINGERPRINT_VERSION, digest);
	}

	private static final class ProbeMeaningEntry {

		final int probeId;
		final ProbeMeaning meaning;

		ProbeMeaningEntry(final int probeId, final ProbeMeaning meaning) {
			this.probeId = probeId;
			this.meaning = meaning;
		}

	}

	private final class MethodRecorder extends MethodProbesVisitor {

		private final MethodProbesVisitor delegateMethod;
		private final String methodName;
		private final String methodDesc;
		private int currentLine = UNKNOWN_LINE;
		private int currentInsnIndex = -1;
		private int currentOpcode = -1;

		MethodRecorder(final MethodProbesVisitor delegateMethod,
				final String methodName, final String methodDesc) {
			super(delegateMethod);
			this.delegateMethod = delegateMethod;
			this.methodName = methodName;
			this.methodDesc = methodDesc;
		}

		@Override
		public void accept(final MethodNode methodNode,
				final MethodVisitor methodVisitor) {
			if (delegateMethod != null) {
				delegateMethod.accept(methodNode, methodVisitor);
			} else {
				super.accept(methodNode, methodVisitor);
			}
		}

		@Override
		public void visitLineNumber(final int line, final Label start) {
			currentLine = line;
			super.visitLineNumber(line, start);
		}

		@Override
		public void visitInsn(final int opcode) {
			recordInsn(opcode);
			super.visitInsn(opcode);
		}

		@Override
		public void visitIntInsn(final int opcode, final int operand) {
			recordInsn(opcode);
			super.visitIntInsn(opcode, operand);
		}

		@Override
		public void visitVarInsn(final int opcode, final int var) {
			recordInsn(opcode);
			super.visitVarInsn(opcode, var);
		}

		@Override
		public void visitTypeInsn(final int opcode, final String type) {
			recordInsn(opcode);
			super.visitTypeInsn(opcode, type);
		}

		@Override
		public void visitFieldInsn(final int opcode, final String owner,
				final String name, final String desc) {
			recordInsn(opcode);
			super.visitFieldInsn(opcode, owner, name, desc);
		}

		@Override
		public void visitMethodInsn(final int opcode, final String owner,
				final String name, final String desc, final boolean itf) {
			recordInsn(opcode);
			super.visitMethodInsn(opcode, owner, name, desc, itf);
		}

		@Override
		public void visitInvokeDynamicInsn(final String name, final String desc,
				final Handle bsm, final Object... bsmArgs) {
			recordInsn(Opcodes.INVOKEDYNAMIC);
			super.visitInvokeDynamicInsn(name, desc, bsm, bsmArgs);
		}

		@Override
		public void visitJumpInsn(final int opcode, final Label label) {
			recordInsn(opcode);
			super.visitJumpInsn(opcode, label);
		}

		@Override
		public void visitLdcInsn(final Object cst) {
			recordInsn(Opcodes.LDC);
			super.visitLdcInsn(cst);
		}

		@Override
		public void visitIincInsn(final int var, final int increment) {
			recordInsn(Opcodes.IINC);
			super.visitIincInsn(var, increment);
		}

		@Override
		public void visitTableSwitchInsn(final int min, final int max,
				final Label dflt, final Label... labels) {
			recordInsn(Opcodes.TABLESWITCH);
			super.visitTableSwitchInsn(min, max, dflt, labels);
		}

		@Override
		public void visitLookupSwitchInsn(final Label dflt, final int[] keys,
				final Label[] labels) {
			recordInsn(Opcodes.LOOKUPSWITCH);
			super.visitLookupSwitchInsn(dflt, keys, labels);
		}

		@Override
		public void visitMultiANewArrayInsn(final String desc, final int dims) {
			recordInsn(Opcodes.MULTIANEWARRAY);
			super.visitMultiANewArrayInsn(desc, dims);
		}

		@Override
		public void visitEntryProbe(final int probeId) {
			tailEntries.add(new ProbeMeaningEntry(probeId,
					ProbeMeaning.entry(methodName, methodDesc)));
			if (delegateMethod != null) {
				delegateMethod.visitEntryProbe(probeId);
			}
		}

		@Override
		public void visitProbe(final int probeId) {
			standardEntries.add(new ProbeMeaningEntry(probeId,
					ProbeMeaning.standard(
							ProbeLayoutFingerprintBuilder.KIND_UNCONDITIONAL,
							methodName, methodDesc, currentInsnIndex,
							currentOpcode, 0, currentLine)));
			if (delegateMethod != null) {
				delegateMethod.visitProbe(probeId);
			}
		}

		@Override
		public void visitInsnWithProbe(final int opcode, final int probeId) {
			recordInsn(opcode);
			standardEntries.add(new ProbeMeaningEntry(probeId,
					ProbeMeaning.standard(
							ProbeLayoutFingerprintBuilder.KIND_INSN, methodName,
							methodDesc, currentInsnIndex, opcode, 0,
							currentLine)));
			if (delegateMethod != null) {
				delegateMethod.visitInsnWithProbe(opcode, probeId);
			}
		}

		@Override
		public void visitJumpInsnWithProbe(final int opcode, final Label label,
				final int probeId, final IFrame frame) {
			recordInsn(opcode);
			standardEntries.add(new ProbeMeaningEntry(probeId,
					ProbeMeaning.standard(
							ProbeLayoutFingerprintBuilder.KIND_JUMP, methodName,
							methodDesc, currentInsnIndex, opcode, 1,
							currentLine)));
			if (delegateMethod != null) {
				delegateMethod.visitJumpInsnWithProbe(opcode, label, probeId,
						frame);
			}
		}

		@Override
		public void visitTableSwitchInsnWithProbes(final int min, final int max,
				final Label dflt, final Label[] labels, final IFrame frame) {
			recordInsn(Opcodes.TABLESWITCH);
			recordSwitchProbes(Opcodes.TABLESWITCH, dflt, labels);
			if (delegateMethod != null) {
				delegateMethod.visitTableSwitchInsnWithProbes(min, max, dflt,
						labels, frame);
			}
		}

		@Override
		public void visitLookupSwitchInsnWithProbes(final Label dflt,
				final int[] keys, final Label[] labels, final IFrame frame) {
			recordInsn(Opcodes.LOOKUPSWITCH);
			recordSwitchProbes(Opcodes.LOOKUPSWITCH, dflt, labels);
			if (delegateMethod != null) {
				delegateMethod.visitLookupSwitchInsnWithProbes(dflt, keys,
						labels, frame);
			}
		}

		private void recordInsn(final int opcode) {
			currentInsnIndex++;
			currentOpcode = opcode;
		}

		private void recordSwitchProbes(final int opcode, final Label dflt,
				final Label[] labels) {
			LabelInfo.resetDone(dflt);
			LabelInfo.resetDone(labels);
			int branch = 0;
			recordSwitchTarget(opcode, dflt, branch);
			for (final Label l : labels) {
				branch++;
				recordSwitchTarget(opcode, l, branch);
			}
		}

		private void recordSwitchTarget(final int opcode, final Label label,
				final int branch) {
			if (!LabelInfo.isDone(label)) {
				final int id = LabelInfo.getProbeId(label);
				if (id != LabelInfo.NO_PROBE) {
					standardEntries.add(new ProbeMeaningEntry(id,
							ProbeMeaning.standard(
									ProbeLayoutFingerprintBuilder.KIND_SWITCH,
									methodName, methodDesc, currentInsnIndex,
									opcode, branch, currentLine)));
				}
				LabelInfo.setDone(label);
			}
		}

	}

}
