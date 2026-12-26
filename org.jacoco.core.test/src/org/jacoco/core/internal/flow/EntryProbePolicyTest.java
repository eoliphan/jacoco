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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.MethodNode;

/**
 * Unit tests for {@link EntryProbePolicy}.
 */
public class EntryProbePolicyTest {

	@Test
	public void none_policy_should_exclude_all_classes_and_methods() {
		final MethodNode concrete = concreteMethod(Opcodes.ACC_PUBLIC);
		assertFalse(EntryProbePolicy.NONE.isClassEligible(Opcodes.ACC_PUBLIC));
		assertFalse(EntryProbePolicy.NONE.isMethodEligible(Opcodes.ACC_PUBLIC,
				concrete));
	}

	@Test
	public void classes_policy_should_include_concrete_and_abstract_classes_only() {
		assertTrue(
				EntryProbePolicy.CLASSES.isClassEligible(Opcodes.ACC_PUBLIC));
		assertTrue(EntryProbePolicy.CLASSES
				.isClassEligible(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT));
		assertFalse(EntryProbePolicy.CLASSES
				.isClassEligible(Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE));
		assertFalse(
				EntryProbePolicy.CLASSES.isClassEligible(Opcodes.ACC_MODULE));
	}

	@Test
	public void classes_policy_should_include_only_methods_with_real_instructions() {
		final MethodNode concrete = concreteMethod(Opcodes.ACC_PUBLIC);
		final MethodNode abstractMethod = new MethodNode(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "a", "()V", null,
				null);
		final MethodNode nativeMethod = new MethodNode(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, "n", "()V", null,
				null);
		final MethodNode emptyMethod = new MethodNode(Opcodes.ACC_PUBLIC, "e",
				"()V", null, null);
		final MethodNode labelsOnlyMethod = new MethodNode(Opcodes.ACC_PUBLIC,
				"l", "()V", null, null);
		final Label label = new Label();
		labelsOnlyMethod.visitLabel(label);
		labelsOnlyMethod.visitLineNumber(10, label);

		assertTrue(EntryProbePolicy.CLASSES.isMethodEligible(Opcodes.ACC_PUBLIC,
				concrete));
		assertFalse(EntryProbePolicy.CLASSES
				.isMethodEligible(Opcodes.ACC_INTERFACE, concrete));
		assertFalse(EntryProbePolicy.CLASSES.isMethodEligible(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, abstractMethod));
		assertFalse(EntryProbePolicy.CLASSES
				.isMethodEligible(Opcodes.ACC_PUBLIC, nativeMethod));
		assertFalse(EntryProbePolicy.CLASSES
				.isMethodEligible(Opcodes.ACC_PUBLIC, emptyMethod));
		assertFalse(EntryProbePolicy.CLASSES
				.isMethodEligible(Opcodes.ACC_PUBLIC, labelsOnlyMethod));
	}

	private static MethodNode concreteMethod(final int access) {
		final MethodNode method = new MethodNode(access, "m", "()V", null,
				null);
		final Label l = new Label();
		method.visitLabel(l);
		method.visitInsn(Opcodes.RETURN);
		return method;
	}

}
