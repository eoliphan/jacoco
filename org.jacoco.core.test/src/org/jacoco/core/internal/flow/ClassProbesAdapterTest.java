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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.MethodNode;

/**
 * Unit tests for {@link ClassProbesAdapter}.
 */
public class ClassProbesAdapterTest {

	private static class MockMethodVisitor extends MethodProbesVisitor {

		boolean frame = false;

		@Override
		public void visitJumpInsnWithProbe(int opcode, Label label, int probeId,
				IFrame frame) {
			frame.accept(this);
		}

		@Override
		public void visitTableSwitchInsnWithProbes(int min, int max, Label dflt,
				Label[] labels, IFrame frame) {
			frame.accept(this);
		}

		@Override
		public void visitLookupSwitchInsnWithProbes(Label dflt, int[] keys,
				Label[] labels, IFrame frame) {
			frame.accept(this);
		}

		@Override
		public void visitFrame(int type, int nLocal, Object[] local, int nStack,
				Object[] stack) {
			frame = true;
		}
	}

	private static class MockClassVisitor extends ClassProbesVisitor {

		int count;

		@Override
		public MethodProbesVisitor visitMethod(int access, String name,
				String desc, String signature, String[] exceptions) {
			return null;
		}

		@Override
		public void visitTotalProbeCount(int count) {
			this.count = count;
		}
	}

	@Test
	public void testProbeCounter() {
		final MockClassVisitor cv = new MockClassVisitor();
		final ClassProbesAdapter adapter = new ClassProbesAdapter(cv, false);
		assertEquals(0, adapter.nextId());
		assertEquals(1, adapter.nextId());
		assertEquals(2, adapter.nextId());
		adapter.visitEnd();
		assertEquals(3, cv.count);
	}

	@Test
	public void testVisitClassMethods() {
		final MockClassVisitor cv = new MockClassVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(int access, String name,
					String desc, String signature, String[] exceptions) {
				return new MockMethodVisitor();
			}
		};
		final ClassProbesAdapter adapter = new ClassProbesAdapter(cv, false);
		adapter.visit(Opcodes.V1_5, 0, "Foo", null, "java/lang/Object", null);
		writeMethod(adapter);
		writeMethod(adapter);
		writeMethod(adapter);

		assertEquals(0, cv.count);
		adapter.visitEnd();
		assertEquals(3, cv.count);
	}

	@Test
	public void testVisitMethodNullMethodVisitor() {
		final MockClassVisitor cv = new MockClassVisitor();
		final ClassProbesAdapter adapter = new ClassProbesAdapter(cv, false);
		writeMethod(adapter); // 1 probe
		writeMethodWithBranch(adapter); // 3 probes
		writeMethodWithTableSwitch(adapter); // 3 probes
		writeMethodWithLookupSwitch(adapter); // 3 probes
		adapter.visitEnd();
		assertEquals(10, cv.count);
	}

	@Test
	public void testVisitWithFrames() {
		final MockMethodVisitor mv = new MockMethodVisitor();
		final MockClassVisitor cv = new MockClassVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(int access, String name,
					String desc, String signature, String[] exceptions) {
				return mv;
			}
		};
		final ClassProbesAdapter adapter = new ClassProbesAdapter(cv, true);
		writeMethodWithBranch(adapter);
		adapter.visitEnd();
		assertTrue(mv.frame);
	}

	@Test
	public void testVisitWithoutFrames() {
		final MockMethodVisitor mv = new MockMethodVisitor();
		final MockClassVisitor cv = new MockClassVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(int access, String name,
					String desc, String signature, String[] exceptions) {
				return mv;
			}
		};
		final ClassProbesAdapter adapter = new ClassProbesAdapter(cv, false);
		writeMethodWithBranch(adapter);
		adapter.visitEnd();
		assertFalse(mv.frame);
	}

	@Test
	public void testEntryProbeCountingAndTailAssignmentSkipsAbstractNativeAndSafe() {
		final MockClassVisitor countVisitor = new MockClassVisitor();
		final ClassProbesAdapter countAdapter = new ClassProbesAdapter(
				countVisitor, false, EntryProbePolicy.SELECTIVE);
		emitMixedClass(countAdapter, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT);

		assertEquals(5, countAdapter.getStandardProbeCount());
		assertEquals(2, countAdapter.getEntryProbeCount());
		assertEquals(7, countVisitor.count);

		final List<String> events = new ArrayList<String>();
		final MockClassVisitor emitVisitor = new MockClassVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(int access,
					final String name, String desc, String signature,
					String[] exceptions) {
				return new MethodProbesVisitor() {
					@Override
					public void accept(MethodNode methodNode,
							MethodVisitor methodVisitor) {
						// Mirror MethodAnalyzer.accept(), which always calls
						// visitCode() even for abstract and native methods.
						methodVisitor.visitCode();
						methodNode.instructions.accept(methodVisitor);
						methodVisitor.visitEnd();
					}

					@Override
					public void visitEntryProbe(int probeId) {
						events.add(name + ":entry:" + probeId);
					}

					@Override
					public void visitProbe(int probeId) {
						events.add(name + ":std:" + probeId);
					}

					@Override
					public void visitInsnWithProbe(int opcode, int probeId) {
						events.add(name + ":std:" + probeId);
					}

					@Override
					public void visitJumpInsnWithProbe(int opcode, Label label,
							int probeId, IFrame frame) {
						events.add(name + ":std:" + probeId);
					}
				};
			}
		};
		final ClassProbesAdapter emitAdapter = new ClassProbesAdapter(
				emitVisitor, false, EntryProbePolicy.SELECTIVE,
				countAdapter.getStandardProbeCount());
		emitMixedClass(emitAdapter, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT);

		assertEquals(7, emitVisitor.count);
		assertEquals(
				Arrays.asList("m1:entry:5", "m1:std:0", "safeConst:std:1",
						"m2:entry:6", "m2:std:2", "m2:std:3", "m2:std:4"),
				events);
	}

	@Test
	public void testEntryProbeSelectivePolicyIncludesInterfacesAndSkipsAbstractOnly() {
		final List<Integer> entryIds = new ArrayList<Integer>();
		final MockClassVisitor cv = new MockClassVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(int access, String name,
					String desc, String signature, String[] exceptions) {
				return new MethodProbesVisitor() {
					@Override
					public void visitEntryProbe(int probeId) {
						entryIds.add(Integer.valueOf(probeId));
					}
				};
			}
		};
		final ClassProbesAdapter adapter = new ClassProbesAdapter(cv, false,
				EntryProbePolicy.SELECTIVE, 5);
		emitMixedClass(adapter, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE
				| Opcodes.ACC_ABSTRACT);

		assertEquals(5, adapter.getStandardProbeCount());
		assertEquals(2, adapter.getEntryProbeCount());
		assertEquals(7, cv.count);
		assertEquals(Arrays.asList(Integer.valueOf(5), Integer.valueOf(6)),
				entryIds);

		final List<Integer> absEntryIds = new ArrayList<Integer>();
		final MockClassVisitor absCv = new MockClassVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(int access, String name,
					String desc, String signature, String[] exceptions) {
				return new MethodProbesVisitor() {
					@Override
					public void visitEntryProbe(int probeId) {
						absEntryIds.add(Integer.valueOf(probeId));
					}
				};
			}
		};
		final ClassProbesAdapter absAdapter = new ClassProbesAdapter(absCv,
				false, EntryProbePolicy.SELECTIVE, 0);
		absAdapter.visit(Opcodes.V1_8,
				Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE
						| Opcodes.ACC_ABSTRACT,
				"AbstractOnly", null, "java/lang/Object", null);
		absAdapter.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "a",
				"()V", null, null).visitEnd();
		absAdapter.visitEnd();

		assertEquals(0, absAdapter.getStandardProbeCount());
		assertEquals(0, absAdapter.getEntryProbeCount());
		assertEquals(0, absCv.count);
		assertTrue(absEntryIds.isEmpty());
	}

	@Test
	public void testEntryProbeStartMismatchThrowsIllegalStateException() {
		final MockClassVisitor cv = new MockClassVisitor();
		final ClassProbesAdapter adapter = new ClassProbesAdapter(cv, false,
				EntryProbePolicy.SELECTIVE, 99);
		adapter.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "Foo", null,
				"java/lang/Object", null);
		writeMethod(adapter);
		try {
			adapter.visitEnd();
			fail("IllegalStateException expected");
		} catch (final IllegalStateException e) {
			assertTrue(e.getMessage().contains("Foo"));
		}
	}

	private void emitMixedClass(final ClassVisitor cv, final int classAccess) {
		cv.visit(Opcodes.V1_8, classAccess, "Mixed", null, "java/lang/Object",
				null);
		// m1: non-trivial method (1 standard probe, 1 entry probe)
		MethodVisitor mv1 = cv.visitMethod(Opcodes.ACC_PUBLIC, "m1",
				"(Ljava/lang/String;)I", null, null);
		mv1.visitCode();
		mv1.visitVarInsn(Opcodes.ALOAD, 1);
		mv1.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length",
				"()I", false);
		mv1.visitInsn(Opcodes.IRETURN);
		mv1.visitMaxs(1, 2);
		mv1.visitEnd();
		// abstract method between concrete methods
		cv.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "abs", "()V",
				null, null).visitEnd();
		// native method between concrete methods
		cv.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, "nat", "()V",
				null, null).visitEnd();
		// safeConst: proven-safe constant return (1 standard probe, 0 entry)
		MethodVisitor safe = cv.visitMethod(Opcodes.ACC_PUBLIC, "safeConst",
				"()I", null, null);
		safe.visitCode();
		safe.visitIntInsn(Opcodes.BIPUSH, 7);
		safe.visitInsn(Opcodes.IRETURN);
		safe.visitMaxs(1, 1);
		safe.visitEnd();
		// m2: 3 standard probes, 1 entry probe
		MethodVisitor mv2 = cv.visitMethod(Opcodes.ACC_PUBLIC, "m2", "()V",
				null, null);
		mv2.visitCode();
		mv2.visitInsn(Opcodes.ICONST_0);
		Label l = new Label();
		mv2.visitJumpInsn(Opcodes.IFEQ, l);
		mv2.visitInsn(Opcodes.NOP);
		mv2.visitLabel(l);
		mv2.visitInsn(Opcodes.RETURN);
		mv2.visitMaxs(1, 1);
		mv2.visitEnd();
		cv.visitEnd();
	}

	private void writeMethod(final ClassVisitor cv) {
		MethodVisitor mv = cv.visitMethod(0, "foo", "()V", null, null);
		mv.visitCode();
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 1);
		mv.visitEnd();
	}

	private void writeMethodWithBranch(final ClassVisitor cv) {
		MethodVisitor mv = cv.visitMethod(0, "foo", "()V", null, null);
		mv.visitCode();
		mv.visitInsn(Opcodes.ICONST_0);
		Label l = new Label();
		mv.visitJumpInsn(Opcodes.IFEQ, l);
		mv.visitInsn(Opcodes.NOP);
		mv.visitLabel(l);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(1, 1);
		mv.visitEnd();
	}

	private void writeMethodWithTableSwitch(final ClassVisitor cv) {
		MethodVisitor mv = cv.visitMethod(0, "foo", "()V", null, null);
		mv.visitCode();
		mv.visitInsn(Opcodes.ICONST_0);
		Label l1 = new Label();
		Label l2 = new Label();
		mv.visitTableSwitchInsn(0, 0, l1, new Label[] { l2 });
		mv.visitLabel(l1);
		mv.visitInsn(Opcodes.NOP);
		mv.visitLabel(l2);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(1, 1);
		mv.visitEnd();
	}

	private void writeMethodWithLookupSwitch(final ClassVisitor cv) {
		MethodVisitor mv = cv.visitMethod(0, "foo", "()V", null, null);
		mv.visitCode();
		mv.visitInsn(Opcodes.ICONST_0);
		Label l1 = new Label();
		Label l2 = new Label();
		mv.visitLookupSwitchInsn(l1, new int[] { 0 }, new Label[] { l2 });
		mv.visitLabel(l1);
		mv.visitInsn(Opcodes.NOP);
		mv.visitLabel(l2);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(1, 1);
		mv.visitEnd();
	}

}
