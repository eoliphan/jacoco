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
package org.jacoco.core.runtime;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataReader;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.ExecutionDataWriter;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.test.TargetLoader;
import org.jacoco.core.test.validation.JavaVersion;
import org.junit.After;
import org.junit.AssumptionViolatedException;
import org.junit.Before;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.GeneratorAdapter;
import org.objectweb.asm.commons.Method;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Abstract test base for {@link IRuntime} implementations.
 */
public abstract class RuntimeTestBase {

	private RuntimeData data;

	private IRuntime runtime;

	private TestStorage storage;

	abstract IRuntime createRuntime();

	@Before
	public void setup() throws Exception {
		data = new RuntimeData();
		runtime = createRuntime();
		runtime.startup(data);
		storage = new TestStorage();
	}

	@After
	public void shutdown() {
		runtime.shutdown();
	}

	@Test
	public void testDataAccessor()
			throws InstantiationException, IllegalAccessException {
		ITarget t = generateAndInstantiateClass(1234);
		data.collect(storage, storage, false);
		storage.assertData(1234, t.get());
	}

	@Test
	public void testNoLocalVariablesInDataAccessor()
			throws InstantiationException, IllegalAccessException {
		runtime.generateDataAccessor(1001, "Target", 5,
				new MethodVisitor(InstrSupport.ASM_API_VERSION) {
					@Override
					public void visitVarInsn(int opcode, int var) {
						fail("No usage of local variables allowed.");
					}
				});
	}

	@Test
	public void testExecutionRecording()
			throws InstantiationException, IllegalAccessException {
		generateAndInstantiateClass(1001).a();
		data.collect(storage, storage, false);
		storage.assertSize(1);
		final boolean[] data = storage.getData(1001).getProbes();
		assertTrue(data[0]);
		assertFalse(data[1]);
	}

	@Test
	public void testLoadSameClassTwice()
			throws InstantiationException, IllegalAccessException {
		generateAndInstantiateClass(1001).a();
		generateAndInstantiateClass(1001).b();
		data.collect(storage, storage, false);
		storage.assertSize(1);
		final boolean[] data = storage.getData(1001).getProbes();
		assertTrue(data[0]);
		assertTrue(data[1]);
	}

	@Test
	public void testRepeatedResetCycle() throws Exception {
		final ITarget target = generateAndInstantiateClass(1001);
		final String expectedName = "org/jacoco/test/targets/RuntimeTestTarget_1001";

		target.a();
		final ExecutionDataStore first = collectWithReset();
		assertEquals(1, first.getContents().size());
		final ExecutionData firstData = first.get(1001);
		assertNotNull(firstData);
		assertEquals(expectedName, firstData.getName());
		assertArrayEquals(new boolean[] { true, false }, firstData.getProbes());
		assertArrayEquals(new boolean[] { false, false }, target.get());

		final ExecutionDataStore second = collectWithReset();
		assertTrue(second.getContents().isEmpty());
		assertNull(second.get(1001));

		target.b();
		final ExecutionDataStore third = collectWithReset();
		assertEquals(1, third.getContents().size());
		final ExecutionData thirdData = third.get(1001);
		assertNotNull(thirdData);
		assertEquals(expectedName, thirdData.getName());
		assertArrayEquals(new boolean[] { false, true }, thirdData.getProbes());
		assertArrayEquals(new boolean[] { false, false }, target.get());
	}

	@Test
	public void testRepeatedResetCycleWithConstantDynamic() throws Exception {
		requireJava11();

		final String className = "org/jacoco/test/targets/CondyResetCycleTarget";
		final byte[] original = generateResetCycleTargetBytes(Opcodes.V11,
				className);
		final long classId = CRC64.classId(original);
		final byte[] instrumented = new Instrumenter(runtime)
				.instrument(original, className);
		assertUsesConstantDynamic(instrumented);

		final TargetLoader loader = new TargetLoader();
		final IResetCycleTarget target = (IResetCycleTarget) loader
				.add(className.replace('/', '.'), instrumented)
				.getDeclaredConstructor().newInstance();

		final ExecutionDataStore afterInit = collectWithReset();
		assertEquals(1, afterInit.getContents().size());
		final ExecutionData initData = afterInit.get(classId);
		assertNotNull(initData);
		assertEquals(className, initData.getName());
		assertArrayEquals(new boolean[] { true, false, false },
				initData.getProbes());

		target.a();
		final ExecutionDataStore first = collectWithReset();
		assertEquals(1, first.getContents().size());
		final ExecutionData firstData = first.get(classId);
		assertNotNull(firstData);
		assertEquals(className, firstData.getName());
		assertArrayEquals(new boolean[] { false, true, false },
				firstData.getProbes());

		final ExecutionDataStore second = collectWithReset();
		assertTrue(second.getContents().isEmpty());
		assertNull(second.get(classId));

		target.b();
		final ExecutionDataStore third = collectWithReset();
		assertEquals(1, third.getContents().size());
		final ExecutionData thirdData = third.get(classId);
		assertNotNull(thirdData);
		assertEquals(className, thirdData.getName());
		assertArrayEquals(new boolean[] { false, false, true },
				thirdData.getProbes());
	}

	@Test
	public void testActiveFrameRetainsCachedProbeArrayAcrossReset()
			throws Exception {
		assertActiveFrameRetainsCachedProbeArrayAcrossReset(Opcodes.V1_5,
				"org/jacoco/test/targets/ActiveFrameTargetV5", false);
	}

	@Test
	public void testActiveFrameRetainsCachedProbeArrayAcrossResetWithConstantDynamic()
			throws Exception {
		requireJava11();
		assertActiveFrameRetainsCachedProbeArrayAcrossReset(Opcodes.V11,
				"org/jacoco/test/targets/ActiveFrameTargetV11", true);
	}

	private void assertActiveFrameRetainsCachedProbeArrayAcrossReset(
			final int classFileVersion, final String className,
			final boolean expectConstantDynamic) throws Exception {
		final byte[] original = generateActiveFrameTargetBytes(classFileVersion,
				className);
		final long classId = CRC64.classId(original);
		final byte[] instrumented = new Instrumenter(runtime)
				.instrument(original, className);
		if (expectConstantDynamic) {
			assertUsesConstantDynamic(instrumented);
		}

		final TargetLoader loader = new TargetLoader();
		final IActiveFrameTarget target = (IActiveFrameTarget) loader
				.add(className.replace('/', '.'), instrumented)
				.getDeclaredConstructor().newInstance();

		final ExecutionDataStore afterInit = collectWithReset();
		assertEquals(1, afterInit.getContents().size());
		final ExecutionData initData = afterInit.get(classId);
		assertNotNull(initData);
		assertEquals(className, initData.getName());
		assertArrayEquals(new boolean[] { true, false, false, false },
				initData.getProbes());

		final ExecutionDataStore[] duringReset = new ExecutionDataStore[1];
		final IOException[] callbackError = new IOException[1];
		target.runAcrossReset(true, new Runnable() {
			public void run() {
				try {
					duringReset[0] = collectWithReset();
				} catch (final IOException e) {
					callbackError[0] = e;
				}
			}
		});

		if (callbackError[0] != null) {
			throw callbackError[0];
		}
		assertNotNull(duringReset[0]);
		assertEquals(1, duringReset[0].getContents().size());
		final ExecutionData duringResetData = duringReset[0].get(classId);
		assertNotNull(duringResetData);
		assertEquals(className, duringResetData.getName());
		assertArrayEquals(new boolean[] { false, false, true, false },
				duringResetData.getProbes());

		final ExecutionDataStore afterReturn = collectWithReset();
		assertEquals(1, afterReturn.getContents().size());
		final ExecutionData afterReturnData = afterReturn.get(classId);
		assertNotNull(afterReturnData);
		assertEquals(className, afterReturnData.getName());
		assertArrayEquals(new boolean[] { false, false, false, true },
				afterReturnData.getProbes());

		final ExecutionDataStore afterFinalReset = collectWithReset();
		assertTrue(afterFinalReset.getContents().isEmpty());
		assertNull(afterFinalReset.get(classId));
	}

	private ExecutionDataStore collectWithReset() throws IOException {
		final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		final ExecutionDataWriter writer = new ExecutionDataWriter(buffer);
		data.collect(writer, writer, true);
		writer.flush();

		final ExecutionDataStore store = new ExecutionDataStore();
		final SessionInfoStore sessions = new SessionInfoStore();
		final ExecutionDataReader reader = new ExecutionDataReader(
				new ByteArrayInputStream(buffer.toByteArray()));
		reader.setExecutionDataVisitor(store);
		reader.setSessionInfoVisitor(sessions);
		reader.read();
		assertEquals(1, sessions.getInfos().size());
		return store;
	}

	private static void requireJava11() {
		if (JavaVersion.current().isBefore("11")) {
			throw new AssumptionViolatedException(
					"this test requires at least Java 11");
		}
	}

	private static void assertUsesConstantDynamic(final byte[] classBytes) {
		final ClassNode node = new ClassNode();
		new ClassReader(classBytes).accept(node, 0);
		assertTrue("Expected no probe field on ConstantDynamic class",
				node.fields.isEmpty());
		boolean foundCondy = false;
		for (final MethodNode method : node.methods) {
			for (AbstractInsnNode insn = method.instructions
					.getFirst(); insn != null; insn = insn.getNext()) {
				if (insn instanceof LdcInsnNode
						&& ((LdcInsnNode) insn).cst instanceof ConstantDynamic) {
					foundCondy = true;
				}
			}
		}
		assertTrue("Expected ConstantDynamic LDC in instrumented bytecode",
				foundCondy);
	}

	private static byte[] generateResetCycleTargetBytes(
			final int classFileVersion, final String className) {
		final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		writer.visit(classFileVersion, Opcodes.ACC_PUBLIC, className, null,
				"java/lang/Object",
				new String[] { Type.getInternalName(IResetCycleTarget.class) });

		MethodVisitor mv = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
				"()V", null, null);
		mv.visitCode();
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>",
				"()V", false);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		mv = writer.visitMethod(Opcodes.ACC_PUBLIC, "a", "()V", null, null);
		mv.visitCode();
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		mv = writer.visitMethod(Opcodes.ACC_PUBLIC, "b", "()V", null, null);
		mv.visitCode();
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		writer.visitEnd();
		return writer.toByteArray();
	}

	private static byte[] generateActiveFrameTargetBytes(
			final int classFileVersion, final String className) {
		final int flags = classFileVersion >= Opcodes.V1_6
				? ClassWriter.COMPUTE_FRAMES
				: ClassWriter.COMPUTE_MAXS;
		final ClassWriter writer = new ClassWriter(flags);
		writer.visit(classFileVersion, Opcodes.ACC_PUBLIC, className, null,
				"java/lang/Object", new String[] {
						Type.getInternalName(IActiveFrameTarget.class) });

		MethodVisitor mv = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
				"()V", null, null);
		mv.visitCode();
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>",
				"()V", false);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		mv = writer.visitMethod(Opcodes.ACC_PUBLIC, "runAcrossReset",
				"(ZLjava/lang/Runnable;)V", null, null);
		mv.visitCode();
		final Label afterIf = new Label();
		mv.visitVarInsn(Opcodes.ILOAD, 1);
		mv.visitJumpInsn(Opcodes.IFEQ, afterIf);
		mv.visitInsn(Opcodes.NOP);
		mv.visitLabel(afterIf);
		mv.visitVarInsn(Opcodes.ALOAD, 2);
		mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/lang/Runnable", "run",
				"()V", true);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		writer.visitEnd();
		return writer.toByteArray();
	}

	/**
	 * Creates a new class with the given id, loads this class and instantiates
	 * it. The constructor of the generated class will request the probe array
	 * from the runtime under test.
	 */
	private ITarget generateAndInstantiateClass(int classid)
			throws InstantiationException, IllegalAccessException {

		final String className = "org/jacoco/test/targets/RuntimeTestTarget_"
				+ classid;
		Type classType = Type.getObjectType(className);

		final ClassWriter writer = new ClassWriter(0);
		writer.visit(Opcodes.V1_5, Opcodes.ACC_PUBLIC, className, null,
				"java/lang/Object",
				new String[] { Type.getInternalName(ITarget.class) });

		writer.visitField(InstrSupport.DATAFIELD_ACC,
				InstrSupport.DATAFIELD_NAME, InstrSupport.DATAFIELD_DESC, null,
				null);

		// Constructor
		GeneratorAdapter gen = new GeneratorAdapter(
				writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null,
						new String[0]),
				Opcodes.ACC_PUBLIC, "<init>", "()V");
		gen.visitCode();
		gen.loadThis();
		gen.invokeConstructor(Type.getType(Object.class),
				new Method("<init>", "()V"));
		gen.loadThis();
		final int size = runtime.generateDataAccessor(classid, className, 2,
				gen);
		gen.putStatic(classType, InstrSupport.DATAFIELD_NAME,
				Type.getObjectType(InstrSupport.DATAFIELD_DESC));
		gen.returnValue();
		gen.visitMaxs(size + 1, 0);
		gen.visitEnd();

		// get()
		gen = new GeneratorAdapter(writer.visitMethod(Opcodes.ACC_PUBLIC, "get",
				"()[Z", null, new String[0]), Opcodes.ACC_PUBLIC, "get",
				"()[Z");
		gen.visitCode();
		gen.getStatic(classType, InstrSupport.DATAFIELD_NAME,
				Type.getObjectType(InstrSupport.DATAFIELD_DESC));
		gen.returnValue();
		gen.visitMaxs(1, 0);
		gen.visitEnd();

		// a()
		gen = new GeneratorAdapter(writer.visitMethod(Opcodes.ACC_PUBLIC, "a",
				"()V", null, new String[0]), Opcodes.ACC_PUBLIC, "a", "()V");
		gen.visitCode();
		gen.getStatic(classType, InstrSupport.DATAFIELD_NAME,
				Type.getObjectType(InstrSupport.DATAFIELD_DESC));
		gen.push(0);
		gen.push(1);
		gen.arrayStore(Type.BOOLEAN_TYPE);
		gen.returnValue();
		gen.visitMaxs(3, 0);
		gen.visitEnd();

		// b()
		gen = new GeneratorAdapter(writer.visitMethod(Opcodes.ACC_PUBLIC, "b",
				"()V", null, new String[0]), Opcodes.ACC_PUBLIC, "b", "()V");
		gen.visitCode();
		gen.getStatic(classType, InstrSupport.DATAFIELD_NAME,
				Type.getObjectType(InstrSupport.DATAFIELD_DESC));
		gen.push(1);
		gen.push(1);
		gen.arrayStore(Type.BOOLEAN_TYPE);
		gen.returnValue();
		gen.visitMaxs(3, 0);
		gen.visitEnd();

		writer.visitEnd();

		final TargetLoader loader = new TargetLoader();
		return (ITarget) loader
				.add(className.replace('/', '.'), writer.toByteArray())
				.newInstance();
	}

	/**
	 * With this interface we modify and read coverage data of the generated
	 * class.
	 */
	public interface ITarget {

		/**
		 * Returns a reference to the probe array.
		 *
		 * @return the probe array
		 */
		boolean[] get();

		/**
		 * The implementation will mark probe 0 as executed
		 */
		void a();

		/**
		 * The implementation will mark probe 1 as executed
		 */
		void b();

	}

	/**
	 * Interface implemented by instrumented classes used to verify repeated
	 * reset cycles.
	 */
	public interface IResetCycleTarget {

		/**
		 * Executes path A.
		 */
		void a();

		/**
		 * Executes path B.
		 */
		void b();

	}

	/**
	 * Interface implemented by instrumented classes whose method stays active
	 * on the stack across a reset callback.
	 */
	public interface IActiveFrameTarget {

		/**
		 * Executes a pre-reset probe, invokes {@code onReset} while still
		 * active, and executes a post-reset probe before returning.
		 *
		 * @param takeBranch
		 *            selects the pre-reset branch
		 * @param onReset
		 *            callback invoked mid-method
		 */
		void runAcrossReset(boolean takeBranch, Runnable onReset);

	}

}
