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

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.management.ManagementFactory;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jacoco.core.internal.instr.InstrSupport;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.util.CheckClassAdapter;
import org.objectweb.asm.util.TraceClassVisitor;

/**
 * Runs ASM {@link CheckClassAdapter}, strict JVM class verification, and
 * recomputed stack map frame comparison on generated classes before and after
 * instrumentation.
 */
public final class BytecodeVerificationSupport {

	private BytecodeVerificationSupport() {
	}

	/**
	 * Checks whether the current JVM was started with strict verification
	 * enabled ({@code -Xverify:all} or {@code -XX:+BytecodeVerificationLocal}).
	 *
	 * @return {@code true} if strict JVM verification flags are present
	 */
	public static boolean isStrictJvmVerificationActive() {
		final List<String> args = ManagementFactory.getRuntimeMXBean()
				.getInputArguments();
		for (final String arg : args) {
			if ("-Xverify:all".equals(arg)
					|| "-XX:+BytecodeVerificationLocal".equals(arg)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Verifies a generated class before instrumentation using ASM
	 * {@link CheckClassAdapter} and strict JVM verification. Any failure throws
	 * {@link GeneratedClassVerificationError} so generator bugs stay separate
	 * from instrumentation bugs.
	 *
	 * @param internalName
	 *            JVM internal class name (slash-separated)
	 * @param classBytes
	 *            uninstrumented class bytes
	 */
	public static void verifyPreInstrumentation(final String internalName,
			final byte[] classBytes) {
		try {
			runCheckClassAdapter(internalName, classBytes,
					Collections.emptyMap());
		} catch (final Throwable t) {
			throw new GeneratedClassVerificationError(
					"Pre-instrumentation ASM verification failed for "
							+ internalName + ": " + t.getMessage(),
					t);
		}
		try {
			verifyWithJvmLinker(internalName, classBytes,
					Collections.emptyMap());
		} catch (final Throwable t) {
			throw new GeneratedClassVerificationError(
					"Pre-instrumentation JVM verification failed for "
							+ internalName + ": " + t.getMessage(),
					t);
		}
	}

	/**
	 * Verifies an instrumented class against ASM {@link CheckClassAdapter},
	 * strict JVM verification, and a comparison with ASM-recomputed stack map
	 * frames.
	 *
	 * @param internalName
	 *            JVM internal class name (slash-separated)
	 * @param instrumentedBytes
	 *            instrumented class bytes
	 * @param superInternalName
	 *            JVM internal superclass name (slash-separated)
	 */
	public static void verifyPostInstrumentation(final String internalName,
			final byte[] instrumentedBytes, final String superInternalName) {
		runCheckClassAdapter(internalName, instrumentedBytes,
				Collections.emptyMap());
		verifyWithJvmLinker(internalName, instrumentedBytes,
				Collections.emptyMap());
		assertFramesMatchRecomputed(internalName, instrumentedBytes,
				superInternalName);
	}

	/**
	 * Runs ASM {@link CheckClassAdapter#verify} on the given class bytes.
	 *
	 * @param internalName
	 *            JVM internal class name
	 * @param classBytes
	 *            class bytes to check
	 * @param companionClasses
	 *            optional extra class definitions keyed by internal name
	 */
	public static void runCheckClassAdapter(final String internalName,
			final byte[] classBytes,
			final Map<String, byte[]> companionClasses) {
		final DefiningClassLoader loader = new DefiningClassLoader(
				BytecodeVerificationSupport.class.getClassLoader());
		loader.register(internalName, classBytes);
		for (final Map.Entry<String, byte[]> entry : companionClasses
				.entrySet()) {
			loader.register(entry.getKey(), entry.getValue());
		}
		final StringWriter sw = new StringWriter();
		CheckClassAdapter.verify(InstrSupport.classReaderFor(classBytes),
				loader, false, new PrintWriter(sw));
		assertEquals("", sw.toString(),
				"ASM CheckClassAdapter verification failed for " + internalName
						+ ":\n" + sw);
	}

	/**
	 * Loads and links (verifies) the class via a fresh {@link ClassLoader}
	 * without running {@code <clinit>}. Under {@code -Xverify:all}, linking
	 * runs the JVM bytecode verifier across every method in the class.
	 *
	 * @param internalName
	 *            JVM internal class name
	 * @param classBytes
	 *            class bytes to verify
	 * @param companionClasses
	 *            optional companion class definitions keyed by internal name
	 * @return the verified {@link Class} object
	 */
	public static Class<?> verifyWithJvmLinker(final String internalName,
			final byte[] classBytes,
			final Map<String, byte[]> companionClasses) {
		final DefiningClassLoader loader = new DefiningClassLoader(
				BytecodeVerificationSupport.class.getClassLoader());
		loader.register(internalName, classBytes);
		for (final Map.Entry<String, byte[]> entry : companionClasses
				.entrySet()) {
			loader.register(entry.getKey(), entry.getValue());
		}
		final Class<?> loaded = loader.defineAndLink(internalName);
		// Force method/constructor metadata inspection as an additional check
		// that verification completed without deferred linkage errors.
		loaded.getDeclaredMethods();
		loaded.getDeclaredConstructors();
		return loaded;
	}

	/**
	 * Recomputes stack map frames from scratch using ASM
	 * {@link ClassWriter#COMPUTE_FRAMES} and asserts that the resulting
	 * expanded frames and bytecode match {@code instrumentedBytes} (ignoring
	 * conservative {@code maxStack} over-approximations, matching
	 * {@code FramesTest}).
	 *
	 * @param internalName
	 *            JVM internal class name
	 * @param instrumentedBytes
	 *            instrumented class bytes
	 * @param superInternalName
	 *            JVM internal superclass name
	 */
	public static void assertFramesMatchRecomputed(final String internalName,
			final byte[] instrumentedBytes, final String superInternalName) {
		final ClassWriter cw = new HierarchyAwareClassWriter(internalName,
				superInternalName,
				BytecodeVerificationSupport.class.getClassLoader());
		InstrSupport.classReaderFor(instrumentedBytes).accept(cw, 0);
		final byte[] recomputed = cw.toByteArray();
		assertEquals(dumpWithoutMaxStack(recomputed),
				dumpWithoutMaxStack(instrumentedBytes),
				"Recomputed frames differed from instrumented frames for "
						+ internalName);
	}

	static String dumpWithoutMaxStack(final byte[] bytes) {
		final StringWriter buffer = new StringWriter();
		final PrintWriter writer = new PrintWriter(buffer);
		InstrSupport.classReaderFor(bytes).accept(new ClassVisitor(
				InstrSupport.ASM_API_VERSION, new TraceClassVisitor(writer)) {
			@Override
			public MethodVisitor visitMethod(final int access,
					final String name, final String desc,
					final String signature, final String[] exceptions) {
				final MethodVisitor mv = super.visitMethod(access, name, desc,
						signature, exceptions);
				return new MethodVisitor(InstrSupport.ASM_API_VERSION, mv) {
					@Override
					public void visitMaxs(final int maxStack,
							final int maxLocals) {
						super.visitMaxs(-1, maxLocals);
					}
				};
			}
		}, ClassReader.EXPAND_FRAMES);
		return buffer.toString();
	}

	/**
	 * Isolated class loader that defines in-memory generated classes and forces
	 * JVM linking via {@link #resolveClass(Class)}.
	 */
	public static final class DefiningClassLoader extends ClassLoader {

		private final Map<String, byte[]> definitions = new HashMap<>();

		public DefiningClassLoader(final ClassLoader parent) {
			super(parent);
		}

		public void register(final String internalName, final byte[] bytes) {
			definitions.put(internalName.replace('/', '.'), bytes);
		}

		public Class<?> defineAndLink(final String internalName) {
			final String binaryName = internalName.replace('/', '.');
			final Class<?> loaded;
			try {
				loaded = loadClass(binaryName, true);
			} catch (final ClassNotFoundException e) {
				throw new AssertionError(
						"Failed to load generated class " + binaryName, e);
			}
			resolveClass(loaded);
			return loaded;
		}

		@Override
		protected Class<?> findClass(final String name)
				throws ClassNotFoundException {
			final byte[] bytes = definitions.get(name);
			if (bytes == null) {
				throw new ClassNotFoundException(name);
			}
			return defineClass(name, bytes, 0, bytes.length);
		}

	}

	/**
	 * {@link ClassWriter} with {@link ClassWriter#COMPUTE_FRAMES} that resolves
	 * common superclasses involving an in-memory generated class without
	 * requiring it to be on the parent classpath.
	 */
	public static final class HierarchyAwareClassWriter extends ClassWriter {

		private final String generatedInternalName;
		private final String superInternalName;
		private final ClassLoader loader;

		public HierarchyAwareClassWriter(final String generatedInternalName,
				final String superInternalName, final ClassLoader loader) {
			super(ClassWriter.COMPUTE_FRAMES);
			this.generatedInternalName = generatedInternalName;
			this.superInternalName = superInternalName;
			this.loader = loader;
		}

		@Override
		protected ClassLoader getClassLoader() {
			return loader;
		}

		@Override
		protected String getCommonSuperClass(final String type1,
				final String type2) {
			if (type1.equals(type2)) {
				return type1;
			}
			final String mapped1 = type1.equals(generatedInternalName)
					? superInternalName
					: type1;
			final String mapped2 = type2.equals(generatedInternalName)
					? superInternalName
					: type2;
			if (mapped1.equals(mapped2)) {
				return mapped1;
			}
			return super.getCommonSuperClass(mapped1, mapped2);
		}

	}

}
