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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.junit.Before;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Unit tests for {@link ProbeCounter}.
 */
public class ProbeCounterTest {

	private ProbeCounter counter;

	@Before
	public void setup() {
		counter = new ProbeCounter();
	}

	@Test
	public void testInitial() {
		assertFalse(counter.hasMethods());
		assertEquals(0, counter.getCount());
	}

	@Test
	public void testVisitTotalProbeCount() {
		counter.visitTotalProbeCount(42);
		assertEquals(42, counter.getCount());
	}

	@Test
	public void testVisitClinitMethod() {
		assertNull(counter.visitMethod(0, "<clinit>", null, null, null));
		assertFalse(counter.hasMethods());
	}

	@Test
	public void testVisitAbstractMethod() {
		counter.visitMethod(Opcodes.ACC_ABSTRACT, "foo", null, null, null);
		assertFalse(counter.hasMethods());
	}

	@Test
	public void testVisitMethod() {
		assertNull(counter.visitMethod(0, "foo", null, null, null));
		assertTrue(counter.hasMethods());
	}

	@Test
	public void testCountWithEntryProbePolicy() {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
				"Sample", null, "java/lang/Object", null);
		// m1: non-trivial method (getter) -> 1 std, 1 entry
		final MethodVisitor m1 = cw.visitMethod(Opcodes.ACC_PUBLIC, "m1", "()I",
				null, null);
		m1.visitCode();
		m1.visitVarInsn(Opcodes.ALOAD, 0);
		m1.visitFieldInsn(Opcodes.GETFIELD, "Sample", "x", "I");
		m1.visitInsn(Opcodes.IRETURN);
		m1.visitMaxs(1, 1);
		m1.visitEnd();
		// abstract and native -> 0 std, 0 entry
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "abs", "()V",
				null, null).visitEnd();
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, "nat", "()V",
				null, null).visitEnd();
		// safeVoid: proven-safe empty return -> 1 std, 0 entry
		final MethodVisitor safeVoid = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"safeVoid", "()V", null, null);
		safeVoid.visitCode();
		safeVoid.visitInsn(Opcodes.RETURN);
		safeVoid.visitMaxs(0, 1);
		safeVoid.visitEnd();
		// safeConst: proven-safe constant return -> 1 std, 0 entry
		final MethodVisitor safeConst = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"safeConst", "()I", null, null);
		safeConst.visitCode();
		safeConst.visitIntInsn(Opcodes.BIPUSH, 7);
		safeConst.visitInsn(Opcodes.IRETURN);
		safeConst.visitMaxs(1, 1);
		safeConst.visitEnd();
		// m2: non-trivial method -> 1 std, 1 entry
		final MethodVisitor m2 = cw.visitMethod(Opcodes.ACC_PUBLIC, "m2",
				"(Ljava/lang/String;)I", null, null);
		m2.visitCode();
		m2.visitVarInsn(Opcodes.ALOAD, 1);
		m2.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length",
				"()I", false);
		m2.visitInsn(Opcodes.IRETURN);
		m2.visitMaxs(1, 2);
		m2.visitEnd();
		cw.visitEnd();

		final ClassReader reader = new ClassReader(cw.toByteArray());
		final ProbeCounter std = ProbeCounter.count(reader,
				EntryProbePolicy.NONE);
		assertEquals(4, std.getCount());
		assertEquals(4, std.getStandardCount());
		assertEquals(0, std.getEntryCount());

		final ProbeCounter ext = ProbeCounter.count(reader,
				EntryProbePolicy.SELECTIVE);
		assertEquals(6, ext.getCount());
		assertEquals(4, ext.getStandardCount());
		assertEquals(2, ext.getEntryCount());
	}

	@Test
	public void testCountWithEntryProbePolicyOnInterfaces() {
		// Interface with <clinit>, abstract, non-trivial default, safe default
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V1_8,
				Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE
						| Opcodes.ACC_ABSTRACT,
				"SampleItf", null, "java/lang/Object", null);
		final MethodVisitor clinit = cw.visitMethod(Opcodes.ACC_STATIC,
				"<clinit>", "()V", null, null);
		clinit.visitCode();
		clinit.visitInsn(Opcodes.ICONST_1);
		clinit.visitFieldInsn(Opcodes.PUTSTATIC, "SampleItf", "F", "I");
		clinit.visitInsn(Opcodes.RETURN);
		clinit.visitMaxs(1, 0);
		clinit.visitEnd();
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "abs", "()V",
				null, null).visitEnd();
		final MethodVisitor def = cw.visitMethod(Opcodes.ACC_PUBLIC, "def",
				"(Ljava/lang/String;)I", null, null);
		def.visitCode();
		def.visitVarInsn(Opcodes.ALOAD, 1);
		def.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length",
				"()I", false);
		def.visitInsn(Opcodes.IRETURN);
		def.visitMaxs(1, 2);
		def.visitEnd();
		final MethodVisitor safeDef = cw.visitMethod(Opcodes.ACC_PUBLIC,
				"safeDef", "()I", null, null);
		safeDef.visitCode();
		safeDef.visitInsn(Opcodes.ICONST_1);
		safeDef.visitInsn(Opcodes.IRETURN);
		safeDef.visitMaxs(1, 1);
		safeDef.visitEnd();
		cw.visitEnd();

		final ClassReader reader = new ClassReader(cw.toByteArray());
		final ProbeCounter ext = ProbeCounter.count(reader,
				EntryProbePolicy.SELECTIVE);
		assertEquals(3, ext.getStandardCount());
		assertEquals(2, ext.getEntryCount());
		assertEquals(5, ext.getCount());
		assertTrue(ext.hasMethods());

		// Abstract-only interface gets zero probes
		final ClassWriter absCw = new ClassWriter(0);
		absCw.visit(Opcodes.V1_8,
				Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE
						| Opcodes.ACC_ABSTRACT,
				"AbstractOnlyItf", null, "java/lang/Object", null);
		absCw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "a", "()V",
				null, null).visitEnd();
		absCw.visitEnd();
		final ProbeCounter absCounter = ProbeCounter.count(
				new ClassReader(absCw.toByteArray()),
				EntryProbePolicy.SELECTIVE);
		assertEquals(0, absCounter.getStandardCount());
		assertEquals(0, absCounter.getEntryCount());
		assertEquals(0, absCounter.getCount());
		assertFalse(absCounter.hasMethods());
	}

}
