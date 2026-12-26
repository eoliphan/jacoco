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
		final MethodVisitor m1 = cw.visitMethod(Opcodes.ACC_PUBLIC, "m1", "()V",
				null, null);
		m1.visitCode();
		m1.visitInsn(Opcodes.RETURN);
		m1.visitMaxs(0, 1);
		m1.visitEnd();
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "abs", "()V",
				null, null).visitEnd();
		cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, "nat", "()V",
				null, null).visitEnd();
		final MethodVisitor m2 = cw.visitMethod(Opcodes.ACC_PUBLIC, "m2", "()V",
				null, null);
		m2.visitCode();
		m2.visitInsn(Opcodes.RETURN);
		m2.visitMaxs(0, 1);
		m2.visitEnd();
		cw.visitEnd();

		final ClassReader reader = new ClassReader(cw.toByteArray());
		final ProbeCounter std = ProbeCounter.count(reader,
				EntryProbePolicy.NONE);
		assertEquals(2, std.getCount());
		assertEquals(2, std.getStandardCount());
		assertEquals(0, std.getEntryCount());

		final ProbeCounter ext = ProbeCounter.count(reader,
				EntryProbePolicy.CLASSES);
		assertEquals(4, ext.getCount());
		assertEquals(2, ext.getStandardCount());
		assertEquals(2, ext.getEntryCount());
	}

}
