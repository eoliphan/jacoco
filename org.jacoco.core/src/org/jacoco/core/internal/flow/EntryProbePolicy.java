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
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Policy that determines whether a class or interface and its methods receive
 * tail-appended method-entry probes.
 */
public enum EntryProbePolicy {

	/**
	 * Method-entry probes are disabled.
	 */
	NONE,

	/**
	 * Method-entry probes are appended for eligible executable methods in
	 * non-module classes and interfaces, skipping proven-safe straight-line
	 * methods that return a constant or return nothing.
	 */
	SELECTIVE;

	/**
	 * Determines whether classes or interfaces with the given access flags are
	 * eligible for method-entry probes under this policy.
	 *
	 * @param classAccess
	 *            class access flags
	 * @return <code>true</code> if classes or interfaces with these flags may
	 *         receive method-entry probes
	 */
	public boolean isClassEligible(final int classAccess) {
		return this == SELECTIVE && (classAccess & Opcodes.ACC_MODULE) == 0;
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
		if (!isClassEligible(classAccess)) {
			return false;
		}
		if ((method.access
				& (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
			return false;
		}
		AbstractInsnNode first = null;
		AbstractInsnNode second = null;
		int realInsnCount = 0;
		for (AbstractInsnNode insn = method.instructions
				.getFirst(); insn != null; insn = insn.getNext()) {
			if (insn.getOpcode() < 0) {
				continue;
			}
			realInsnCount++;
			if (realInsnCount == 1) {
				first = insn;
			} else if (realInsnCount == 2) {
				second = insn;
			} else {
				return true;
			}
		}
		if (realInsnCount == 0) {
			return false;
		}
		if ((method.access & Opcodes.ACC_SYNCHRONIZED) != 0) {
			return true;
		}
		if (!method.tryCatchBlocks.isEmpty()) {
			return true;
		}
		if (realInsnCount == 1) {
			return first.getOpcode() != Opcodes.RETURN;
		}
		return !isSafeConstantAndMatchingReturn(first, second.getOpcode());
	}

	private static boolean isSafeConstantAndMatchingReturn(
			final AbstractInsnNode first, final int returnOpcode) {
		switch (first.getOpcode()) {
		case Opcodes.ACONST_NULL:
			return returnOpcode == Opcodes.ARETURN;
		case Opcodes.ICONST_M1:
		case Opcodes.ICONST_0:
		case Opcodes.ICONST_1:
		case Opcodes.ICONST_2:
		case Opcodes.ICONST_3:
		case Opcodes.ICONST_4:
		case Opcodes.ICONST_5:
		case Opcodes.BIPUSH:
		case Opcodes.SIPUSH:
			return returnOpcode == Opcodes.IRETURN;
		case Opcodes.LCONST_0:
		case Opcodes.LCONST_1:
			return returnOpcode == Opcodes.LRETURN;
		case Opcodes.FCONST_0:
		case Opcodes.FCONST_1:
		case Opcodes.FCONST_2:
			return returnOpcode == Opcodes.FRETURN;
		case Opcodes.DCONST_0:
		case Opcodes.DCONST_1:
			return returnOpcode == Opcodes.DRETURN;
		case Opcodes.LDC:
			return isSafeLdcAndMatchingReturn(((LdcInsnNode) first).cst,
					returnOpcode);
		default:
			return false;
		}
	}

	private static boolean isSafeLdcAndMatchingReturn(final Object cst,
			final int returnOpcode) {
		if (cst instanceof Integer) {
			return returnOpcode == Opcodes.IRETURN;
		}
		if (cst instanceof Long) {
			return returnOpcode == Opcodes.LRETURN;
		}
		if (cst instanceof Float) {
			return returnOpcode == Opcodes.FRETURN;
		}
		if (cst instanceof Double) {
			return returnOpcode == Opcodes.DRETURN;
		}
		if (cst instanceof String) {
			return returnOpcode == Opcodes.ARETURN;
		}
		return false;
	}

}
