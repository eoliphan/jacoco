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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jacoco.core.internal.instr.InstrSupport;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Unit tests for {@link BytecodeVerificationSupport} and
 * {@link ProbeParityVerifier}, proving that pre-instrumentation defects are
 * reported separately from instrumentation defects and that strict JVM
 * verification and recomputed-frame checks reject broken bytecode.
 */
class BytecodeVerificationSupportTest {

	private static final String PKG = "org/jacoco/tia/fuzz/verifytest/";

	@Test
	void surefire_jvm_runs_with_strict_bytecode_verification() {
		assertTrue(BytecodeVerificationSupport.isStrictJvmVerificationActive(),
				"Expected -Xverify:all or -XX:+BytecodeVerificationLocal on test JVM");
	}

	@Test
	void valid_class_passes_pre_and_post_verification_and_probe_parity()
			throws Exception {
		final String name = PKG + "ValidBranchClass";
		final byte[] bytes = buildValidBranchClass(name);

		BytecodeVerificationSupport.verifyPreInstrumentation(name, bytes);

		final ProbeParityVerifier.ParityResult parity = ProbeParityVerifier
				.verify(name, bytes);
		assertTrue(parity.getStandardCount() > 0);
		assertTrue(parity.getEntryCount() > 0);

		BytecodeVerificationSupport.verifyPostInstrumentation(name,
				parity.getStandardInstrumentedBytes(), "java/lang/Object");
		BytecodeVerificationSupport.verifyPostInstrumentation(name,
				parity.getEntryInstrumentedBytes(), "java/lang/Object");
	}

	@Test
	void malformed_generated_class_fails_pre_instrumentation_with_dedicated_error() {
		final String name = PKG + "MalformedGeneratedClass";
		final byte[] invalidBytes = buildTypeErrorClass(name);

		final GeneratedClassVerificationError error = assertThrows(
				GeneratedClassVerificationError.class,
				() -> BytecodeVerificationSupport.verifyPreInstrumentation(name,
						invalidBytes));
		assertTrue(error.getMessage().contains(name));
	}

	@Test
	void invalid_bytecode_is_rejected_by_strict_jvm_linker() {
		final String name = PKG + "JvmVerifyErrorClass";
		final byte[] invalidBytes = buildTypeErrorClass(name);

		assertThrows(VerifyError.class,
				() -> BytecodeVerificationSupport.verifyWithJvmLinker(name,
						invalidBytes, java.util.Collections.emptyMap()));
	}

	@Test
	void corrupted_stack_map_frame_is_rejected_by_recomputed_frame_comparison() {
		final String name = PKG + "CorruptedFrameClass";
		final byte[] validBytes = buildValidBranchClass(name);

		// Replace a real frame with a corrupted one (same valid instructions,
		// wrong stack map frame locals).
		final ClassWriter cw = new ClassWriter(0);
		InstrSupport.classReaderFor(validBytes)
				.accept(new ClassVisitor(InstrSupport.ASM_API_VERSION, cw) {
					@Override
					public MethodVisitor visitMethod(final int access,
							final String mName, final String desc,
							final String signature, final String[] exceptions) {
						final MethodVisitor mv = super.visitMethod(access,
								mName, desc, signature, exceptions);
						return new MethodVisitor(InstrSupport.ASM_API_VERSION,
								mv) {
							@Override
							public void visitFrame(final int type,
									final int numLocal, final Object[] local,
									final int numStack, final Object[] stack) {
								super.visitFrame(Opcodes.F_FULL, 1,
										new Object[] { Opcodes.INTEGER }, 0,
										new Object[0]);
							}
						};
					}
				}, 0);
		final byte[] corrupted = cw.toByteArray();

		assertThrows(AssertionError.class,
				() -> BytecodeVerificationSupport.assertFramesMatchRecomputed(
						name, corrupted, "java/lang/Object"));
		assertThrows(VerifyError.class,
				() -> BytecodeVerificationSupport.verifyWithJvmLinker(name,
						corrupted, java.util.Collections.emptyMap()));
	}

	@Test
	void missing_debug_info_class_passes_probe_parity() throws Exception {
		final String name = PKG + "NoDebugClass";
		final byte[] withDebug = buildValidBranchClass(name);
		final ClassWriter cw = new ClassWriter(0);
		InstrSupport.classReaderFor(withDebug).accept(cw,
				org.objectweb.asm.ClassReader.SKIP_DEBUG);
		final byte[] noDebug = cw.toByteArray();

		BytecodeVerificationSupport.verifyPreInstrumentation(name, noDebug);
		final ProbeParityVerifier.ParityResult parity = ProbeParityVerifier
				.verify(name, noDebug);
		assertEquals(2, parity.getEntryCount());
		BytecodeVerificationSupport.verifyPostInstrumentation(name,
				parity.getEntryInstrumentedBytes(), "java/lang/Object");
	}

	private static byte[] buildValidBranchClass(final String internalName) {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, internalName, null,
				"java/lang/Object", null);
		cw.visitSource("ValidBranchClass.java", null);

		final MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
				"()V", null, null);
		init.visitCode();
		final Label initLabel = new Label();
		init.visitLabel(initLabel);
		init.visitLineNumber(10, initLabel);
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object",
				"<init>", "()V", false);
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(0, 0);
		init.visitEnd();

		final MethodVisitor branch = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "branch", "(I)I", null,
				null);
		branch.visitCode();
		final Label l0 = new Label();
		final Label l1 = new Label();
		final Label lJoin = new Label();
		branch.visitLabel(l0);
		branch.visitLineNumber(20, l0);
		branch.visitVarInsn(Opcodes.ILOAD, 0);
		branch.visitJumpInsn(Opcodes.IFEQ, l1);
		branch.visitInsn(Opcodes.ICONST_1);
		branch.visitVarInsn(Opcodes.ISTORE, 1);
		branch.visitJumpInsn(Opcodes.GOTO, lJoin);
		branch.visitLabel(l1);
		branch.visitLineNumber(21, l1);
		branch.visitInsn(Opcodes.ICONST_2);
		branch.visitVarInsn(Opcodes.ISTORE, 1);
		branch.visitLabel(lJoin);
		branch.visitLineNumber(22, lJoin);
		branch.visitVarInsn(Opcodes.ILOAD, 1);
		branch.visitInsn(Opcodes.IRETURN);
		branch.visitMaxs(0, 0);
		branch.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] buildTypeErrorClass(final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, internalName, null,
				"java/lang/Object", null);
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "bad", "()I", null,
				null);
		mv.visitCode();
		// Push a String and return it via IRETURN — invalid bytecode.
		mv.visitLdcInsn("not-an-int");
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(1, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

}
