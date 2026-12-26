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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.InputStreams;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.ProbeLayoutFingerprintBuilder.ProbeMeaning;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.runtime.LoggerRuntime;
import org.jacoco.core.runtime.RuntimeData;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Unit tests for {@link ProbeLayoutInfo},
 * {@link ProbeLayoutFingerprintBuilder}, {@link ProbeLayoutFingerprintVisitor},
 * {@link Instrumenter#setProbeLayoutObserver(IProbeLayoutObserver)}, and
 * {@link RuntimeData#recordProbeLayout(ProbeLayoutInfo)}.
 */
public class ProbeLayoutFingerprintTest {

	static class ComplexFixture {
		private int field;

		ComplexFixture(final int seed) {
			this.field = seed;
		}

		int branchAndLoop(final int n) {
			int sum = 0;
			for (int i = 0; i < n; i++) {
				if (i % 2 == 0) {
					sum += i;
				} else {
					sum -= i;
				}
			}
			return sum + field;
		}

		int tableSwitch(final int v) {
			int r = 0;
			switch (v) {
			case 0:
				r = 10;
				break;
			case 1:
				r = 20;
				break;
			case 2:
				r = 30;
				break;
			default:
				r = -1;
				break;
			}
			return r;
		}

		int lookupSwitch(final int v) {
			int r = 0;
			switch (v) {
			case 10:
				r = 1;
				break;
			case 100:
				r = 2;
				break;
			case 1000:
				r = 3;
				break;
			default:
				r = 0;
				break;
			}
			return r;
		}

		int switchWithSharedTarget(final int v, final boolean flag) {
			int r = 0;
			switch (v) {
			case 0:
			case 1:
				r = 10;
				break;
			case 2:
				r = flag ? 20 : 21;
				// intentional fall-through to create a multi-target default
				// label
			default:
				r += 1;
				break;
			}
			switch (v * 100) {
			case 100:
			case 200:
				r += 5;
				break;
			case 300:
				r += flag ? 6 : 7;
				// intentional fall-through to create a multi-target default
				// label
			default:
				r += 2;
				break;
			}
			return r;
		}

		int[][] multiArrayAndLdc() {
			final String tag = "constant-tag";
			final int[][] arr = new int[2][3];
			arr[0][0] = tag.length();
			return arr;
		}

		int tryFinallyThrow(final boolean fail) {
			int r = 1;
			try {
				if (fail) {
					throw new IllegalStateException("boom");
				}
				r = 2;
			} finally {
				field += r;
			}
			return r;
		}

		String invokeDynamicTarget(final String s) {
			final Runnable r = new Runnable() {
				public void run() {
					field++;
				}
			};
			r.run();
			return "prefix-" + s;
		}
	}

	interface InterfaceFixture {
		void abstractMethod();

		int CONST = 7;
	}

	@Test
	public void probeLayoutInfo_should_validate_arguments_and_implement_value_semantics() {
		final ProbeLayoutInfo a = new ProbeLayoutInfo(42L, "com/example/A", 5,
				2, EntryProbePolicy.SELECTIVE, 1, "abcdef");
		final ProbeLayoutInfo b = new ProbeLayoutInfo(42L, "com/example/A", 5,
				2, EntryProbePolicy.SELECTIVE, 1, "abcdef");

		assertEquals(42L, a.getClassId());
		assertEquals("com/example/A", a.getClassName());
		assertEquals(5, a.getStandardProbeCount());
		assertEquals(2, a.getEntryProbeCount());
		assertEquals(7, a.getTotalProbeCount());
		assertEquals(EntryProbePolicy.SELECTIVE, a.getEntryProbePolicy());
		assertEquals(1, a.getFingerprintVersion());
		assertEquals("abcdef", a.getFingerprint());

		assertEquals(a, a);
		assertEquals(a, b);
		assertEquals(a.hashCode(), b.hashCode());
		assertFalse(a.equals("not-a-layout"));
		assertFalse(a.equals(new ProbeLayoutInfo(43L, "com/example/A", 5, 2,
				EntryProbePolicy.SELECTIVE, 1, "abcdef")));
		assertFalse(a.equals(new ProbeLayoutInfo(42L, "com/example/B", 5, 2,
				EntryProbePolicy.SELECTIVE, 1, "abcdef")));
		assertFalse(a.equals(new ProbeLayoutInfo(42L, "com/example/A", 6, 2,
				EntryProbePolicy.SELECTIVE, 1, "abcdef")));
		assertFalse(a.equals(new ProbeLayoutInfo(42L, "com/example/A", 5, 3,
				EntryProbePolicy.SELECTIVE, 1, "abcdef")));
		assertFalse(a.equals(new ProbeLayoutInfo(42L, "com/example/A", 5, 2,
				EntryProbePolicy.NONE, 1, "abcdef")));
		assertFalse(a.equals(new ProbeLayoutInfo(42L, "com/example/A", 5, 2,
				EntryProbePolicy.SELECTIVE, 2, "abcdef")));
		assertFalse(a.equals(new ProbeLayoutInfo(42L, "com/example/A", 5, 2,
				EntryProbePolicy.SELECTIVE, 1, "123456")));
		assertTrue(a.toString().contains("com/example/A"));
		assertTrue(a.toString().contains("v1:abcdef"));

		try {
			new ProbeLayoutInfo(1L, null, 0, 0, EntryProbePolicy.NONE, 1, "x");
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
		}
		try {
			new ProbeLayoutInfo(1L, "A", 0, 0, null, 1, "x");
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
		}
		try {
			new ProbeLayoutInfo(1L, "A", 0, 0, EntryProbePolicy.NONE, 1, null);
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
		}
		try {
			new ProbeLayoutInfo(1L, "A", -1, 0, EntryProbePolicy.NONE, 1, "x");
			fail("IllegalArgumentException expected");
		} catch (final IllegalArgumentException expected) {
		}
		try {
			new ProbeLayoutInfo(1L, "A", 0, -1, EntryProbePolicy.NONE, 1, "x");
			fail("IllegalArgumentException expected");
		} catch (final IllegalArgumentException expected) {
		}
		try {
			new ProbeLayoutInfo(1L, "A", 0, 0, EntryProbePolicy.NONE, 0, "x");
			fail("IllegalArgumentException expected");
		} catch (final IllegalArgumentException expected) {
		}
	}

	@Test
	public void computeDigest_should_reject_missing_meanings_and_be_deterministic() {
		final ProbeMeaning[] std = new ProbeMeaning[] {
				ProbeMeaning.standard(ProbeLayoutFingerprintBuilder.KIND_INSN,
						"m", "()V", 0, Opcodes.RETURN, 0, 10) };
		final ProbeMeaning[] tail = new ProbeMeaning[] {
				ProbeMeaning.entry("m", "()V") };

		final String d1 = ProbeLayoutFingerprintBuilder.computeDigest(
				EntryProbePolicy.SELECTIVE, 99L, "pkg/C", Opcodes.V1_8, 1, 1,
				std, tail);
		final String d2 = ProbeLayoutFingerprintBuilder.computeDigest(
				EntryProbePolicy.SELECTIVE, 99L, "pkg/C", Opcodes.V1_8, 1, 1,
				std, tail);
		assertEquals(d1, d2);
		assertEquals(64, d1.length());

		final String dNone = ProbeLayoutFingerprintBuilder.computeDigest(
				EntryProbePolicy.NONE, 99L, "pkg/C", Opcodes.V1_8, 1, 0, std,
				new ProbeMeaning[0]);
		assertNotEquals(d1, dNone);

		try {
			ProbeLayoutFingerprintBuilder.computeDigest(EntryProbePolicy.NONE,
					99L, "pkg/C", Opcodes.V1_8, 1, 0, new ProbeMeaning[1],
					new ProbeMeaning[0]);
			fail("IllegalStateException expected");
		} catch (final IllegalStateException expected) {
		}

		try {
			ProbeLayoutFingerprintBuilder.computeDigest(
					EntryProbePolicy.SELECTIVE, 99L, "pkg/C", Opcodes.V1_8, 1,
					1, std, new ProbeMeaning[1]);
			fail("IllegalStateException expected");
		} catch (final IllegalStateException expected) {
		}
	}

	@Test
	public void instrumenter_with_observer_should_emit_versioned_layout_for_none_and_selective()
			throws IOException {
		final byte[] bytes = classBytesOf(ComplexFixture.class);
		final long classId = CRC64.classId(bytes);

		final ProbeLayoutInfo noneLayout = instrumentAndCapture(bytes, false);
		final ProbeLayoutInfo selectiveLayout = instrumentAndCapture(bytes,
				true);

		assertEquals(classId, noneLayout.getClassId());
		assertEquals(ComplexFixture.class.getName().replace('.', '/'),
				noneLayout.getClassName());
		assertEquals(EntryProbePolicy.NONE, noneLayout.getEntryProbePolicy());
		assertEquals(0, noneLayout.getEntryProbeCount());
		assertTrue(noneLayout.getStandardProbeCount() > 0);
		assertEquals(1, noneLayout.getFingerprintVersion());
		assertEquals(64, noneLayout.getFingerprint().length());

		assertEquals(classId, selectiveLayout.getClassId());
		assertEquals(EntryProbePolicy.SELECTIVE,
				selectiveLayout.getEntryProbePolicy());
		assertEquals(noneLayout.getStandardProbeCount(),
				selectiveLayout.getStandardProbeCount());
		assertTrue(selectiveLayout.getEntryProbeCount() > 0);
		assertNotEquals(noneLayout.getFingerprint(),
				selectiveLayout.getFingerprint());

		// Also verify interfaces and null-delegate
		// ProbeLayoutFingerprintVisitor
		final byte[] ifaceBytes = classBytesOf(InterfaceFixture.class);
		final ProbeLayoutInfo ifaceLayout = instrumentAndCapture(ifaceBytes,
				true);
		assertEquals(InterfaceFixture.class.getName().replace('.', '/'),
				ifaceLayout.getClassName());
		assertEquals(0, ifaceLayout.getTotalProbeCount());

		final ClassReader reader = InstrSupport.classReaderFor(bytes);
		final ProbeLayoutFingerprintVisitor standalone = new ProbeLayoutFingerprintVisitor(
				null, classId, EntryProbePolicy.NONE);
		final ClassProbesAdapter adapter = new ClassProbesAdapter(standalone,
				false);
		reader.accept(adapter, 0);
		final ProbeLayoutInfo standaloneLayout = standalone.buildLayout(
				adapter.getStandardProbeCount(), adapter.getEntryProbeCount());
		assertEquals(noneLayout, standaloneLayout);
	}

	@Test
	public void fingerprintVisitor_should_handle_module_info_and_package_info()
			throws IOException {
		final byte[] pkgInfo = createSyntheticInterface(
				"com/example/package-info", Opcodes.ACC_INTERFACE
						| Opcodes.ACC_ABSTRACT | Opcodes.ACC_SYNTHETIC);
		final ProbeLayoutInfo pkgLayout = instrumentAndCapture(pkgInfo, true);
		assertEquals("com/example/package-info", pkgLayout.getClassName());
		assertEquals(0, pkgLayout.getTotalProbeCount());
		assertEquals(64, pkgLayout.getFingerprint().length());

		final byte[] moduleInfo = createSyntheticModuleInfo();
		final ProbeLayoutInfo modLayout = instrumentAndCapture(moduleInfo,
				true);
		assertEquals("module-info", modLayout.getClassName());
		assertEquals(0, modLayout.getTotalProbeCount());
		assertEquals(64, modLayout.getFingerprint().length());

		// Also verify invokedynamic instruction recording and skipped
		// package-info with a synthetic method
		final byte[] indyBytes = createSyntheticInvokeDynamicClass();
		final ProbeLayoutInfo indyNone = instrumentAndCapture(indyBytes, false);
		final ProbeLayoutInfo indySelective = instrumentAndCapture(indyBytes,
				true);
		assertTrue(indyNone.getStandardProbeCount() > 0);
		assertTrue(indySelective.getEntryProbeCount() > 0);
		assertNotEquals(indyNone.getFingerprint(),
				indySelective.getFingerprint());

		final byte[] pkgWithMethod = createSyntheticPackageInfoWithMethod();
		final ProbeLayoutInfo pkgWithMethodLayout = instrumentAndCapture(
				pkgWithMethod, false);
		assertEquals(0, pkgWithMethodLayout.getTotalProbeCount());
	}

	@Test
	public void runtimeData_should_record_and_fail_closed_on_conflicting_probe_layouts() {
		final RuntimeData data = new RuntimeData();
		assertNull(data.getProbeLayout(123L));

		try {
			data.recordProbeLayout(null);
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
		}

		final ProbeLayoutInfo first = new ProbeLayoutInfo(123L, "pkg/Foo", 4, 0,
				EntryProbePolicy.NONE, 1, "aaa");
		data.recordProbeLayout(first);
		assertEquals(first, data.getProbeLayout(123L));

		// Identical duplicate layout stays valid
		data.recordProbeLayout(new ProbeLayoutInfo(123L, "pkg/Foo", 4, 0,
				EntryProbePolicy.NONE, 1, "aaa"));
		assertEquals(first, data.getProbeLayout(123L));

		// Conflicting layout marks classId ambiguous and returns null
		data.recordProbeLayout(new ProbeLayoutInfo(123L, "pkg/Foo", 4, 1,
				EntryProbePolicy.SELECTIVE, 1, "bbb"));
		assertNull(data.getProbeLayout(123L));

		// Subsequent recording cannot clear ambiguity
		data.recordProbeLayout(first);
		assertNull(data.getProbeLayout(123L));
	}

	private static ProbeLayoutInfo instrumentAndCapture(final byte[] bytes,
			final boolean entryProbes) throws IOException {
		final Instrumenter instrumenter = new Instrumenter(new LoggerRuntime());
		instrumenter.setEntryProbes(entryProbes);
		final List<ProbeLayoutInfo> observed = new ArrayList<ProbeLayoutInfo>();
		instrumenter.setProbeLayoutObserver(new IProbeLayoutObserver() {
			public void onProbeLayout(final ProbeLayoutInfo layout) {
				observed.add(layout);
			}
		});
		assertNotNull(instrumenter.instrument(bytes, "fixture"));
		assertEquals(1, observed.size());
		return observed.get(0);
	}

	private static byte[] classBytesOf(final Class<?> type) throws IOException {
		final String resource = "/" + type.getName().replace('.', '/')
				+ ".class";
		final InputStream in = type.getResourceAsStream(resource);
		try {
			return InputStreams.readFully(in);
		} finally {
			in.close();
		}
	}

	private static byte[] createSyntheticInterface(final String name,
			final int access) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V1_8, access, name, null, "java/lang/Object", null);
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] createSyntheticModuleInfo() {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V9, Opcodes.ACC_MODULE, "module-info", null, null,
				null);
		cw.visitModule("com.example.mod", 0, null).visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] createSyntheticInvokeDynamicClass() {
		final ClassWriter cw = new ClassWriter(
				ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "com/example/IndyTarget",
				null, "java/lang/Object", null);
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "call",
				"(Ljava/lang/String;)Ljava/lang/String;", null, null);
		mv.visitCode();
		final Label l0 = new Label();
		mv.visitLabel(l0);
		mv.visitLineNumber(12, l0);
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitInvokeDynamicInsn("concat",
				"(Ljava/lang/String;)Ljava/lang/String;",
				new Handle(Opcodes.H_INVOKESTATIC, "com/example/Bsm", "bsm",
						"(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",
						false));
		mv.visitInsn(Opcodes.ARETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] createSyntheticPackageInfoWithMethod() {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V1_8,
				Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT
						| Opcodes.ACC_SYNTHETIC,
				"com/example/sub/package-info", null, "java/lang/Object", null);
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "noop", "()V", null,
				null);
		mv.visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

}
