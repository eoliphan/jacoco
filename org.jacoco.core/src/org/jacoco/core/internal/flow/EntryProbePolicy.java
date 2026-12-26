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

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Policy that determines whether a class and its methods receive tail-appended
 * method-entry probes.
 */
public enum EntryProbePolicy {

	/**
	 * Method-entry probes are disabled.
	 */
	NONE,

	/**
	 * Method-entry probes are appended for executable methods in non-interface,
	 * non-module classes.
	 */
	CLASSES;

	/**
	 * Determines whether classes with the given access flags are eligible for
	 * method-entry probes under this policy.
	 *
	 * @param classAccess
	 *            class access flags
	 * @return <code>true</code> if classes with these flags may receive
	 *         method-entry probes
	 */
	public boolean isClassEligible(final int classAccess) {
		return this == CLASSES && (classAccess
				& (Opcodes.ACC_INTERFACE | Opcodes.ACC_MODULE)) == 0;
	}

	/**
	 * Determines whether the given method receives a tail-appended method-entry
	 * probe under this policy.
	 *
	 * @param classAccess
	 *            enclosing class access flags
	 * @param method
	 *            method node to inspect
	 * @return <code>true</code> if the method should receive an entry probe
	 */
	public boolean isMethodEligible(final int classAccess,
			final MethodNode method) {
		return isClassEligible(classAccess) && hasExecutableCode(method);
	}

	private static boolean hasExecutableCode(final MethodNode method) {
		if ((method.access
				& (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
			return false;
		}
		for (AbstractInsnNode insn = method.instructions
				.getFirst(); insn != null; insn = insn.getNext()) {
			if (insn.getOpcode() >= 0) {
				return true;
			}
		}
		return false;
	}

}
