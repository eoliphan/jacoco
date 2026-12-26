/*******************************************************************************
 * Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Marc R. Hoffmann - initial API and implementation
 *
 *******************************************************************************/
package org.jacoco.core.internal.flow;

import org.jacoco.core.internal.instr.InstrSupport;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.commons.AnalyzerAdapter;
import org.objectweb.asm.tree.MethodNode;

/**
 * A {@link org.objectweb.asm.ClassVisitor} that calculates probes for every
 * method.
 */
public class ClassProbesAdapter extends ClassVisitor
		implements IProbeIdGenerator {

	private static final MethodProbesVisitor EMPTY_METHOD_PROBES_VISITOR = new MethodProbesVisitor() {
	};

	private final ClassProbesVisitor cv;

	private final boolean trackFrames;

	private final EntryProbePolicy entryProbePolicy;

	private final int entryProbeStart;

	private int counter = 0;

	private int entryCounter = 0;

	private int classAccess = 0;

	private String name;

	/**
	 * Creates a new adapter that delegates to the given visitor.
	 *
	 * @param cv
	 *            instance to delegate to
	 * @param trackFrames
	 *            if <code>true</code> stackmap frames are tracked and provided
	 */
	public ClassProbesAdapter(final ClassProbesVisitor cv,
			final boolean trackFrames) {
		this(cv, trackFrames, EntryProbePolicy.NONE, -1);
	}

	/**
	 * Creates a new adapter that counts standard and optional tail-appended
	 * method-entry probes according to the given policy without emitting entry
	 * probe events.
	 *
	 * @param cv
	 *            instance to delegate to
	 * @param trackFrames
	 *            if <code>true</code> stackmap frames are tracked and provided
	 * @param entryProbePolicy
	 *            policy controlling method-entry probe eligibility
	 */
	public ClassProbesAdapter(final ClassProbesVisitor cv,
			final boolean trackFrames,
			final EntryProbePolicy entryProbePolicy) {
		this(cv, trackFrames, entryProbePolicy, -1);
	}

	/**
	 * Creates a new adapter that delegates to the given visitor and optionally
	 * assigns tail-appended method-entry probes starting at
	 * <code>entryProbeStart</code>.
	 *
	 * @param cv
	 *            instance to delegate to
	 * @param trackFrames
	 *            if <code>true</code> stackmap frames are tracked and provided
	 * @param entryProbePolicy
	 *            policy controlling method-entry probe eligibility
	 * @param entryProbeStart
	 *            pre-counted standard probe count where the entry probe tail
	 *            starts, or <code>-1</code> when counting only
	 */
	public ClassProbesAdapter(final ClassProbesVisitor cv,
			final boolean trackFrames, final EntryProbePolicy entryProbePolicy,
			final int entryProbeStart) {
		super(InstrSupport.ASM_API_VERSION, cv);
		this.cv = cv;
		this.trackFrames = trackFrames;
		this.entryProbePolicy = entryProbePolicy;
		this.entryProbeStart = entryProbeStart;
	}

	@Override
	public void visit(final int version, final int access, final String name,
			final String signature, final String superName,
			final String[] interfaces) {
		this.classAccess = access;
		this.name = name;
		super.visit(version, access, name, signature, superName, interfaces);
	}

	@Override
	public final MethodVisitor visitMethod(final int access, final String name,
			final String desc, final String signature,
			final String[] exceptions) {
		final MethodProbesVisitor methodProbes;
		final MethodProbesVisitor mv = cv.visitMethod(access, name, desc,
				signature, exceptions);
		if (mv == null) {
			// We need to visit the method in any case, otherwise probe ids
			// are not reproducible
			methodProbes = EMPTY_METHOD_PROBES_VISITOR;
		} else {
			methodProbes = mv;
		}
		return new MethodSanitizer(null, access, name, desc, signature,
				exceptions) {

			@Override
			public void visitEnd() {
				super.visitEnd();
				LabelFlowAnalyzer.markLabels(this);
				final int entryProbeId = allocateEntryProbeId(this);
				final MethodProbesAdapter probesAdapter = new MethodProbesAdapter(
						methodProbes, ClassProbesAdapter.this, entryProbeId);
				if (trackFrames) {
					final AnalyzerAdapter analyzer = new AnalyzerAdapter(
							ClassProbesAdapter.this.name, access, name, desc,
							probesAdapter);
					probesAdapter.setAnalyzer(analyzer);
					methodProbes.accept(this, analyzer);
				} else {
					methodProbes.accept(this, probesAdapter);
				}
			}
		};
	}

	private int allocateEntryProbeId(final MethodNode method) {
		if (!entryProbePolicy.isMethodEligible(classAccess, method)) {
			return MethodProbesAdapter.NO_ENTRY_PROBE;
		}
		final int index = entryCounter++;
		if (entryProbeStart < 0) {
			return MethodProbesAdapter.NO_ENTRY_PROBE;
		}
		return entryProbeStart + index;
	}

	@Override
	public void visitEnd() {
		if (entryProbeStart >= 0 && counter != entryProbeStart) {
			throw new IllegalStateException(String.format(
					"Standard probe count mismatch for %s: expected %d, actual %d.",
					name, Integer.valueOf(entryProbeStart),
					Integer.valueOf(counter)));
		}
		cv.visitTotalProbeCount(counter + entryCounter);
		super.visitEnd();
	}

	/**
	 * Returns the number of standard probes assigned to the class.
	 *
	 * @return standard probe count
	 */
	public int getStandardProbeCount() {
		return counter;
	}

	/**
	 * Returns the number of tail-appended method-entry probes assigned to the
	 * class.
	 *
	 * @return method-entry probe count
	 */
	public int getEntryProbeCount() {
		return entryCounter;
	}

	// === IProbeIdGenerator ===

	public int nextId() {
		return counter++;
	}

}
