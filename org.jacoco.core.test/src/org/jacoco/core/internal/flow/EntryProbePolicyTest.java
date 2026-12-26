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
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.MethodNode;

/**
 * Unit tests for {@link EntryProbePolicy}.
 */
public class EntryProbePolicyTest {

	private static final int CLASS_ACC = Opcodes.ACC_PUBLIC;
	private static final int INTERFACE_ACC = Opcodes.ACC_PUBLIC
			| Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT;

	@Test
	public void none_policy_should_exclude_all_classes_interfaces_and_methods() {
		final MethodNode nonTrivial = nonTrivialMethod(Opcodes.ACC_PUBLIC);
		assertFalse(EntryProbePolicy.NONE.isClassEligible(CLASS_ACC));
		assertFalse(EntryProbePolicy.NONE.isClassEligible(INTERFACE_ACC));
		assertFalse(
				EntryProbePolicy.NONE.isMethodEligible(CLASS_ACC, nonTrivial));
		assertFalse(EntryProbePolicy.NONE.isMethodEligible(INTERFACE_ACC,
				nonTrivial));
	}

	@Test
	public void selective_policy_should_include_classes_and_interfaces_but_not_modules() {
		assertTrue(EntryProbePolicy.SELECTIVE.isClassEligible(CLASS_ACC));
		assertTrue(EntryProbePolicy.SELECTIVE
				.isClassEligible(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT));
		assertTrue(EntryProbePolicy.SELECTIVE.isClassEligible(INTERFACE_ACC));
		assertTrue(EntryProbePolicy.SELECTIVE
				.isClassEligible(INTERFACE_ACC | Opcodes.ACC_ANNOTATION));
		assertFalse(
				EntryProbePolicy.SELECTIVE.isClassEligible(Opcodes.ACC_MODULE));
	}

	@Test
	public void selective_policy_should_skip_methods_without_executable_code() {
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
		labelsOnlyMethod.visitFrame(Opcodes.F_SAME, 0, null, 0, null);

		assertFalse(EntryProbePolicy.SELECTIVE.isMethodEligible(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, abstractMethod));
		assertFalse(EntryProbePolicy.SELECTIVE.isMethodEligible(INTERFACE_ACC,
				abstractMethod));
		assertFalse(EntryProbePolicy.SELECTIVE.isMethodEligible(CLASS_ACC,
				nativeMethod));
		assertFalse(EntryProbePolicy.SELECTIVE.isMethodEligible(CLASS_ACC,
				emptyMethod));
		assertFalse(EntryProbePolicy.SELECTIVE.isMethodEligible(CLASS_ACC,
				labelsOnlyMethod));
		assertFalse(EntryProbePolicy.SELECTIVE
				.isMethodEligible(Opcodes.ACC_MODULE, nonTrivialMethod(0)));
	}

	@Test
	public void selective_policy_should_skip_proven_safe_empty_and_constant_returns() {
		final MethodNode[] safeMethods = new MethodNode[] {
				voidReturnMethod(Opcodes.ACC_PUBLIC, "()V"),
				voidReturnMethod(Opcodes.ACC_PUBLIC, "(Ljava/lang/String;)V"),
				constInsnMethod(Opcodes.ACONST_NULL, Opcodes.ARETURN,
						"()Ljava/lang/Object;"),
				constInsnMethod(Opcodes.ICONST_M1, Opcodes.IRETURN, "()I"),
				constInsnMethod(Opcodes.ICONST_0, Opcodes.IRETURN, "()I"),
				constInsnMethod(Opcodes.ICONST_1, Opcodes.IRETURN, "()Z"),
				constInsnMethod(Opcodes.ICONST_2, Opcodes.IRETURN, "()I"),
				constInsnMethod(Opcodes.ICONST_3, Opcodes.IRETURN, "()I"),
				constInsnMethod(Opcodes.ICONST_4, Opcodes.IRETURN, "()I"),
				constInsnMethod(Opcodes.ICONST_5, Opcodes.IRETURN, "()I"),
				intInsnMethod(Opcodes.BIPUSH, 42, Opcodes.IRETURN),
				intInsnMethod(Opcodes.SIPUSH, 1000, Opcodes.IRETURN),
				constInsnMethod(Opcodes.LCONST_0, Opcodes.LRETURN, "()J"),
				constInsnMethod(Opcodes.LCONST_1, Opcodes.LRETURN, "()J"),
				constInsnMethod(Opcodes.FCONST_0, Opcodes.FRETURN, "()F"),
				constInsnMethod(Opcodes.FCONST_1, Opcodes.FRETURN, "()F"),
				constInsnMethod(Opcodes.FCONST_2, Opcodes.FRETURN, "()F"),
				constInsnMethod(Opcodes.DCONST_0, Opcodes.DRETURN, "()D"),
				constInsnMethod(Opcodes.DCONST_1, Opcodes.DRETURN, "()D"),
				ldcMethod(Integer.valueOf(100000), Opcodes.IRETURN, "()I"),
				ldcMethod(Long.valueOf(42L), Opcodes.LRETURN, "()J"),
				ldcMethod(Float.valueOf(3.5f), Opcodes.FRETURN, "()F"),
				ldcMethod(Double.valueOf(3.14d), Opcodes.DRETURN, "()D"),
				ldcMethod("hello", Opcodes.ARETURN, "()Ljava/lang/String;") };

		for (final MethodNode m : safeMethods) {
			assertFalse(
					"Expected safe method to be skipped in class: " + m.name,
					EntryProbePolicy.SELECTIVE.isMethodEligible(CLASS_ACC, m));
			assertFalse(
					"Expected safe method to be skipped in interface: "
							+ m.name,
					EntryProbePolicy.SELECTIVE.isMethodEligible(INTERFACE_ACC,
							m));
		}
	}

	@Test
	public void selective_policy_should_keep_getters_setters_and_parameter_returns() {
		// Instance getter: ALOAD 0; GETFIELD; IRETURN
		final MethodNode instanceGetter = new MethodNode(Opcodes.ACC_PUBLIC,
				"getX", "()I", null, null);
		instanceGetter.visitVarInsn(Opcodes.ALOAD, 0);
		instanceGetter.visitFieldInsn(Opcodes.GETFIELD, "Foo", "x", "I");
		instanceGetter.visitInsn(Opcodes.IRETURN);

		// Static getter: GETSTATIC; IRETURN (2 insns, must still keep probe!)
		final MethodNode staticGetter = new MethodNode(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "getStatic", "()I",
				null, null);
		staticGetter.visitFieldInsn(Opcodes.GETSTATIC, "Foo", "X", "I");
		staticGetter.visitInsn(Opcodes.IRETURN);

		// Instance setter: ALOAD 0; ILOAD 1; PUTFIELD; RETURN
		final MethodNode instanceSetter = new MethodNode(Opcodes.ACC_PUBLIC,
				"setX", "(I)V", null, null);
		instanceSetter.visitVarInsn(Opcodes.ALOAD, 0);
		instanceSetter.visitVarInsn(Opcodes.ILOAD, 1);
		instanceSetter.visitFieldInsn(Opcodes.PUTFIELD, "Foo", "x", "I");
		instanceSetter.visitInsn(Opcodes.RETURN);

		// Static setter: ILOAD 0; PUTSTATIC; RETURN
		final MethodNode staticSetter = new MethodNode(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "setStatic", "(I)V",
				null, null);
		staticSetter.visitVarInsn(Opcodes.ILOAD, 0);
		staticSetter.visitFieldInsn(Opcodes.PUTSTATIC, "Foo", "X", "I");
		staticSetter.visitInsn(Opcodes.RETURN);

		// Parameter / this returns (2 insns, not constants)
		final MethodNode paramReturn = new MethodNode(Opcodes.ACC_PUBLIC,
				"identity", "(I)I", null, null);
		paramReturn.visitVarInsn(Opcodes.ILOAD, 1);
		paramReturn.visitInsn(Opcodes.IRETURN);

		final MethodNode thisReturn = new MethodNode(Opcodes.ACC_PUBLIC, "self",
				"()LFoo;", null, null);
		thisReturn.visitVarInsn(Opcodes.ALOAD, 0);
		thisReturn.visitInsn(Opcodes.ARETURN);

		assertTrue(EntryProbePolicy.SELECTIVE.isMethodEligible(CLASS_ACC,
				instanceGetter));
		assertTrue(EntryProbePolicy.SELECTIVE.isMethodEligible(CLASS_ACC,
				staticGetter));
		assertTrue(EntryProbePolicy.SELECTIVE.isMethodEligible(INTERFACE_ACC,
				staticGetter));
		assertTrue(EntryProbePolicy.SELECTIVE.isMethodEligible(CLASS_ACC,
				instanceSetter));
		assertTrue(EntryProbePolicy.SELECTIVE.isMethodEligible(CLASS_ACC,
				staticSetter));
		assertTrue(EntryProbePolicy.SELECTIVE.isMethodEligible(CLASS_ACC,
				paramReturn));
		assertTrue(EntryProbePolicy.SELECTIVE.isMethodEligible(CLASS_ACC,
				thisReturn));
	}

	@Test
	public void selective_policy_should_keep_uncertain_ldc_sync_trycatch_throw_and_mismatched_methods() {
		// LDC of Type (class literal / method type), Handle, ConstantDynamic
		// can trigger class loading, linkage errors, or bootstrap execution.
		final MethodNode classLiteral = ldcMethod(
				Type.getObjectType("java/lang/String"), Opcodes.ARETURN,
				"()Ljava/lang/Class;");
		final MethodNode methodTypeLiteral = ldcMethod(
				Type.getMethodType("()V"), Opcodes.ARETURN,
				"()Ljava/lang/invoke/MethodType;");
		final Handle handle = new Handle(Opcodes.H_INVOKESTATIC, "Foo", "bar",
				"()V", false);
		final MethodNode handleLiteral = ldcMethod(handle, Opcodes.ARETURN,
				"()Ljava/lang/invoke/MethodHandle;");
		final MethodNode condyLiteral = ldcMethod(
				new ConstantDynamic("c", "I", handle), Opcodes.IRETURN, "()I");

		// Synchronized empty and constant methods
		final MethodNode syncVoid = voidReturnMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNCHRONIZED, "()V");
		final MethodNode syncConst = constInsnMethod(Opcodes.ICONST_1,
				Opcodes.IRETURN, "()I");
		syncConst.access |= Opcodes.ACC_SYNCHRONIZED;

		// Method with try-catch block wrapping a return
		final MethodNode withTryCatch = new MethodNode(Opcodes.ACC_PUBLIC, "tc",
				"()V", null, null);
		final Label s = new Label();
		final Label e = new Label();
		final Label h = new Label();
		withTryCatch.visitTryCatchBlock(s, e, h, "java/lang/Exception");
		withTryCatch.visitLabel(s);
		withTryCatch.visitInsn(Opcodes.RETURN);
		withTryCatch.visitLabel(e);
		withTryCatch.visitLabel(h);

		// Throwing methods and non-RETURN single instruction
		final MethodNode throwNull = constInsnMethod(Opcodes.ACONST_NULL,
				Opcodes.ATHROW, "()V");
		final MethodNode singleAthrow = new MethodNode(Opcodes.ACC_PUBLIC,
				"singleThrow", "()V", null, null);
		singleAthrow.visitInsn(Opcodes.ATHROW);

		// Mismatched constant/return opcode pairs
		final MethodNode badIntRet = constInsnMethod(Opcodes.ICONST_0,
				Opcodes.ARETURN, "()Ljava/lang/Object;");
		final MethodNode badLongRet = constInsnMethod(Opcodes.LCONST_0,
				Opcodes.IRETURN, "()I");
		final MethodNode badFloatRet = constInsnMethod(Opcodes.FCONST_0,
				Opcodes.IRETURN, "()I");
		final MethodNode badDoubleRet = constInsnMethod(Opcodes.DCONST_0,
				Opcodes.IRETURN, "()I");
		final MethodNode badLdcInt = ldcMethod(Integer.valueOf(7),
				Opcodes.ARETURN, "()Ljava/lang/Object;");
		final MethodNode badLdcLong = ldcMethod(Long.valueOf(7L),
				Opcodes.IRETURN, "()I");
		final MethodNode badLdcFloat = ldcMethod(Float.valueOf(7f),
				Opcodes.IRETURN, "()I");
		final MethodNode badLdcDouble = ldcMethod(Double.valueOf(7d),
				Opcodes.IRETURN, "()I");
		final MethodNode badLdcString = ldcMethod("s", Opcodes.IRETURN, "()I");

		// Straight-line with extra instruction (NOP; ICONST_0; IRETURN)
		final MethodNode threeInsns = new MethodNode(Opcodes.ACC_PUBLIC,
				"three", "()I", null, null);
		threeInsns.visitInsn(Opcodes.NOP);
		threeInsns.visitInsn(Opcodes.ICONST_0);
		threeInsns.visitInsn(Opcodes.IRETURN);

		final MethodNode[] mustKeep = new MethodNode[] { classLiteral,
				methodTypeLiteral, handleLiteral, condyLiteral, syncVoid,
				syncConst, withTryCatch, throwNull, singleAthrow, badIntRet,
				badLongRet, badFloatRet, badDoubleRet, badLdcInt, badLdcLong,
				badLdcFloat, badLdcDouble, badLdcString, threeInsns,
				nonTrivialMethod(Opcodes.ACC_PUBLIC) };

		for (final MethodNode m : mustKeep) {
			assertTrue("Expected method to keep entry probe: " + m.name,
					EntryProbePolicy.SELECTIVE.isMethodEligible(CLASS_ACC, m));
		}
	}

	private static MethodNode voidReturnMethod(final int access,
			final String desc) {
		final MethodNode method = new MethodNode(access, "voidRet", desc, null,
				null);
		final Label l = new Label();
		method.visitLabel(l);
		method.visitLineNumber(10, l);
		method.visitInsn(Opcodes.RETURN);
		return method;
	}

	private static MethodNode constInsnMethod(final int constOpcode,
			final int returnOpcode, final String desc) {
		final MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC,
				"const_" + constOpcode + "_" + returnOpcode, desc, null, null);
		final Label l = new Label();
		method.visitLabel(l);
		method.visitLineNumber(20, l);
		method.visitInsn(constOpcode);
		method.visitInsn(returnOpcode);
		return method;
	}

	private static MethodNode intInsnMethod(final int intOpcode,
			final int operand, final int returnOpcode) {
		final MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC,
				"int_" + intOpcode, "()I", null, null);
		method.visitIntInsn(intOpcode, operand);
		method.visitInsn(returnOpcode);
		return method;
	}

	private static MethodNode ldcMethod(final Object cst,
			final int returnOpcode, final String desc) {
		final MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC,
				"ldc_" + cst.getClass().getSimpleName() + "_" + returnOpcode,
				desc, null, null);
		method.visitLdcInsn(cst);
		method.visitInsn(returnOpcode);
		return method;
	}

	private static MethodNode nonTrivialMethod(final int access) {
		final MethodNode method = new MethodNode(access, "nonTrivial",
				"(Ljava/lang/String;)I", null, null);
		final Label l = new Label();
		method.visitLabel(l);
		method.visitLineNumber(30, l);
		method.visitVarInsn(Opcodes.ALOAD, 1);
		method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String",
				"length", "()I", false);
		method.visitInsn(Opcodes.IRETURN);
		return method;
	}

}
