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
package org.jacoco.core.internal.instr;

import org.jacoco.core.internal.flow.ClassProbesAdapter;
import org.jacoco.core.internal.flow.ClassProbesVisitor;
import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.jacoco.core.internal.flow.MethodProbesVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;

/**
 * Internal class to remember the total number of probes required for a class.
 */
public class ProbeCounter extends ClassProbesVisitor {

	private int count;
	private int standardCount;
	private int entryCount;
	private boolean methods;

	ProbeCounter() {
		count = 0;
		standardCount = 0;
		entryCount = 0;
		methods = false;
	}

	/**
	 * Counts standard and tail-appended method-entry probes for the given class
	 * reader under the supplied entry probe policy.
	 *
	 * @param reader
	 *            reader for the class to inspect
	 * @param entryProbePolicy
	 *            policy controlling method-entry probe eligibility
	 * @return populated probe counter
	 */
	public static ProbeCounter count(final ClassReader reader,
			final EntryProbePolicy entryProbePolicy) {
		final ProbeCounter counter = new ProbeCounter();
		final ClassProbesAdapter adapter = new ClassProbesAdapter(counter,
				false, entryProbePolicy);
		reader.accept(adapter, 0);
		counter.standardCount = adapter.getStandardProbeCount();
		counter.entryCount = adapter.getEntryProbeCount();
		return counter;
	}

	@Override
	public MethodProbesVisitor visitMethod(final int access, final String name,
			final String desc, final String signature,
			final String[] exceptions) {
		if (!InstrSupport.CLINIT_NAME.equals(name)
				&& (access & Opcodes.ACC_ABSTRACT) == 0) {
			methods = true;
		}
		return null;
	}

	@Override
	public void visitTotalProbeCount(final int count) {
		this.count = count;
	}

	/**
	 * Returns the total number of probes required for the class.
	 *
	 * @return total probe count
	 */
	public int getCount() {
		return count;
	}

	/**
	 * Returns the number of standard probes required for the class.
	 *
	 * @return standard probe count
	 */
	public int getStandardCount() {
		return standardCount;
	}

	/**
	 * Returns the number of tail-appended method-entry probes required for the
	 * class.
	 *
	 * @return method-entry probe count
	 */
	public int getEntryCount() {
		return entryCount;
	}

	/**
	 * @return <code>true</code> if the class has non-abstract methods other
	 *         than a static initializer
	 */
	boolean hasMethods() {
		return methods;
	}

}
