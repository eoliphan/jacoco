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
package org.jacoco.tia.mutation;

import java.io.IOException;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.tia.ClassBytesProvider;
import org.jacoco.tia.attribution.fixtures.java.JavaAnnotatedFixture;
import org.jacoco.tia.attribution.fixtures.java.JavaAsyncFixture;
import org.jacoco.tia.attribution.fixtures.java.JavaAsyncWorker;
import org.jacoco.tia.attribution.fixtures.java.JavaConstantConsumer;
import org.jacoco.tia.attribution.fixtures.java.JavaGeneratedAnnotation;
import org.jacoco.tia.attribution.fixtures.java.JavaImplicitExceptionFixture;
import org.jacoco.tia.attribution.fixtures.java.JavaInlinedConstants;
import org.jacoco.tia.attribution.fixtures.java.JavaLateSpilloverWorker;
import org.jacoco.tia.attribution.fixtures.java.JavaOrderRecord;
import org.jacoco.tia.attribution.fixtures.java.JavaRuntimeConstants;
import org.jacoco.tia.attribution.fixtures.java.JavaSharedInitFixture;
import org.jacoco.tia.attribution.fixtures.java.JavaSourceOnlyAnnotation;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinAnnotationsFixtureKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinAsyncFixtureKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinAsyncWorkerKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinConstantConsumerKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinGenerated;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinImplicitExceptionFixtureKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinInlineCalleeKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinInlineCallerKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinInlinedConstants;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinLateSpilloverWorkerKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinMetricRecord;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinRuntimeConstants;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinSharedInitFixture;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinSourceMarker;
import org.jacoco.tia.selector.ChangedTarget;
import org.jacoco.tia.selector.CorpusScope;
import org.jacoco.tia.selector.MutantDescriptor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Declared Java and Kotlin fixture corpus and deterministic ASM bytecode
 * mutants covering killed, surviving, invalid, and demonstrated-equivalent
 * categories (issue #53).
 */
public final class FixtureCorpusMutants {

	public static final String CORPUS_ID = "jacoco-tia-java-kotlin-fixtures-v1";

	public static final String CLAIM_BOUNDARY = "Result applies only to the declared Java and Kotlin fixture corpus in org.jacoco.tia.attribution.fixtures; no claim is made about other code.";

	static final String JAVA_SHARED = vm(JavaSharedInitFixture.class);
	static final String JAVA_INLINED_CONST = vm(JavaInlinedConstants.class);
	static final String JAVA_RUNTIME_CONST = vm(JavaRuntimeConstants.class);
	static final String JAVA_CONST_CONSUMER = vm(JavaConstantConsumer.class);
	static final String JAVA_RECORD = vm(JavaOrderRecord.class);
	static final String JAVA_ANNOTATED = vm(JavaAnnotatedFixture.class);
	static final String JAVA_GENERATED_ANNO = vm(JavaGeneratedAnnotation.class);
	static final String JAVA_SOURCE_ANNO = vm(JavaSourceOnlyAnnotation.class);
	static final String JAVA_ASYNC = vm(JavaAsyncFixture.class);
	static final String JAVA_ASYNC_WORKER = vm(JavaAsyncWorker.class);
	static final String JAVA_LATE_WORKER = vm(JavaLateSpilloverWorker.class);
	static final String JAVA_IMPLICIT = vm(JavaImplicitExceptionFixture.class);

	static final String KOTLIN_SHARED = vm(KotlinSharedInitFixture.class);
	static final String KOTLIN_INLINED_CONST = vm(KotlinInlinedConstants.class);
	static final String KOTLIN_RUNTIME_CONST = vm(KotlinRuntimeConstants.class);
	static final String KOTLIN_CONST_CONSUMER = vm(
			KotlinConstantConsumerKt.class);
	static final String KOTLIN_RECORD = vm(KotlinMetricRecord.class);
	static final String KOTLIN_ANNOTATED = vm(KotlinAnnotationsFixtureKt.class);
	static final String KOTLIN_GENERATED_ANNO = vm(KotlinGenerated.class);
	static final String KOTLIN_SOURCE_ANNO = vm(KotlinSourceMarker.class);
	static final String KOTLIN_ASYNC = vm(KotlinAsyncFixtureKt.class);
	static final String KOTLIN_ASYNC_WORKER = vm(KotlinAsyncWorkerKt.class);
	static final String KOTLIN_LATE_WORKER = vm(
			KotlinLateSpilloverWorkerKt.class);
	static final String KOTLIN_IMPLICIT = vm(
			KotlinImplicitExceptionFixtureKt.class);
	static final String KOTLIN_INLINE_CALLEE = vm(KotlinInlineCalleeKt.class);
	static final String KOTLIN_INLINE_CALLER = vm(KotlinInlineCallerKt.class);

	public static final List<String> DECLARED_FIXTURES = List.of(JAVA_SHARED,
			JAVA_INLINED_CONST, JAVA_RUNTIME_CONST, JAVA_CONST_CONSUMER,
			JAVA_RECORD, JAVA_ANNOTATED, JAVA_GENERATED_ANNO, JAVA_SOURCE_ANNO,
			JAVA_ASYNC, JAVA_ASYNC_WORKER, JAVA_LATE_WORKER, JAVA_IMPLICIT,
			KOTLIN_SHARED, KOTLIN_INLINED_CONST, KOTLIN_RUNTIME_CONST,
			KOTLIN_CONST_CONSUMER, KOTLIN_RECORD, KOTLIN_ANNOTATED,
			KOTLIN_GENERATED_ANNO, KOTLIN_SOURCE_ANNO, KOTLIN_ASYNC,
			KOTLIN_ASYNC_WORKER, KOTLIN_LATE_WORKER, KOTLIN_IMPLICIT,
			KOTLIN_INLINE_CALLEE, KOTLIN_INLINE_CALLER);

	private static final int[] EQUIVALENCE_SAMPLE_INPUTS = { Integer.MIN_VALUE,
			-1000, -1, 0, 1, 4, 5, 17, 1024, Integer.MAX_VALUE };

	private FixtureCorpusMutants() {
	}

	/**
	 * Definition of a single fixture mutant with its ASM bytecode
	 * transformation and optional equivalence witness.
	 */
	public record DefinedMutant(MutantDescriptor descriptor,
			Map<String, UnaryOperator<byte[]>> classTransforms,
			boolean declaredEquivalent, String equivalenceProof,
			BiConsumer<ClassLoader, ClassLoader> equivalenceVerifier) {
	}

	/**
	 * Builds the {@link CorpusScope} with a deterministic SHA-256 revision
	 * fingerprint computed over the declared fixture bytecode on this revision.
	 */
	public static CorpusScope buildCorpusScope(
			final ClassBytesProvider classBytes) throws IOException {
		final String revision = computeRevisionFingerprint(classBytes);
		return new CorpusScope(CORPUS_ID, revision, DECLARED_FIXTURES,
				CLAIM_BOUNDARY);
	}

	/**
	 * Returns all 21 declared Java and Kotlin fixture mutants: 15 killed, 2
	 * survivors, 2 invalid bytecode mutants, and 2 demonstrated equivalents.
	 */
	public static List<DefinedMutant> allMutants() {
		return List.of(
				// --- 15 KILLED MUTANTS (Java + Kotlin across all categories)
				nonEquivalentMutant("java-shared-init-setup", "JAVA",
						"SHARED_INIT",
						"Change prepareContainerSetup multiplier 10 -> 11",
						List.of(ChangedTarget.ofMethod(
								JAVA_SHARED, "prepareContainerSetup", "(I)V")),
						JAVA_SHARED,
						replaceIntPush("prepareContainerSetup", "(I)V", 10,
								11)),
				nonEquivalentMutant("kotlin-shared-init-setup", "KOTLIN",
						"SHARED_INIT",
						"Change Kotlin prepareContainerSetup multiplier 10 -> 11",
						List.of(ChangedTarget.ofMethod(KOTLIN_SHARED,
								"prepareContainerSetup", "(I)V")),
						KOTLIN_SHARED,
						replaceIntPush("prepareContainerSetup", "(I)V", 10,
								11)),
				nonEquivalentMutant("java-inlined-constant", "JAVA",
						"CONSTANTS",
						"Change compile-time inlined JavaInlinedConstants.INLINED_TAX_RATE 17 -> 18",
						List.of(ChangedTarget.ofSymbol(
								JAVA_INLINED_CONST, "INLINED_TAX_RATE")),
						JAVA_CONST_CONSUMER,
						replaceIntPush("applyInlinedTax",
								"(I)Ljava/lang/String;", 17, 18)),
				nonEquivalentMutant("java-runtime-constant", "JAVA",
						"CONSTANTS",
						"Change JavaRuntimeConstants.computeInitialFactor result 13 -> 14",
						List.of(ChangedTarget.ofMethod(JAVA_RUNTIME_CONST,
								"computeInitialFactor", "()I")),
						JAVA_RUNTIME_CONST,
						replaceIntPush("computeInitialFactor", "()I", 13, 14)),
				nonEquivalentMutant("kotlin-inlined-constant", "KOTLIN",
						"CONSTANTS",
						"Change compile-time inlined KotlinInlinedConstants.INLINED_MULTIPLIER 7 -> 8",
						List.of(ChangedTarget.ofSymbol(
								KOTLIN_INLINED_CONST, "INLINED_MULTIPLIER")),
						KOTLIN_CONST_CONSUMER,
						replaceIntPush("applyKotlinInlinedMultiplier",
								"(I)Ljava/lang/String;", 7, 8)),
				nonEquivalentMutant("kotlin-runtime-constant", "KOTLIN",
						"CONSTANTS",
						"Change KotlinRuntimeConstants.computeInitialOffset addend 2 -> 3",
						List.of(ChangedTarget.ofMethod(KOTLIN_RUNTIME_CONST,
								"computeInitialOffset", "()I")),
						KOTLIN_RUNTIME_CONST,
						replaceOpcode("computeInitialOffset", "()I",
								Opcodes.ICONST_2, Opcodes.ICONST_3)),
				nonEquivalentMutant("java-record-total-cents", "JAVA",
						"RECORDS",
						"Change JavaOrderRecord.totalCents multiplication IMUL -> IADD",
						List.of(ChangedTarget
								.ofMethod(JAVA_RECORD, "totalCents", "(I)I")),
						JAVA_RECORD,
						replaceOpcode("totalCents", "(I)I", Opcodes.IMUL,
								Opcodes.IADD)),
				nonEquivalentMutant("kotlin-record-weighted-score", "KOTLIN",
						"RECORDS",
						"Change KotlinMetricRecord.weightedScore multiplication IMUL -> IADD",
						List.of(ChangedTarget.ofMethod(
								KOTLIN_RECORD, "weightedScore", "(I)I")),
						KOTLIN_RECORD,
						replaceOpcode("weightedScore", "(I)I", Opcodes.IMUL,
								Opcodes.IADD)),
				nonEquivalentMutant("java-generated-annotation", "JAVA",
						"ANNOTATIONS",
						"Change @JavaGeneratedAnnotation generatedCompute multiplier 3 -> 4",
						List.of(ChangedTarget.ofMethod(
								JAVA_ANNOTATED, "generatedCompute", "(I)I")),
						JAVA_ANNOTATED,
						replaceOpcode("generatedCompute", "(I)I",
								Opcodes.ICONST_3, Opcodes.ICONST_4)),
				nonEquivalentMutant("kotlin-generated-annotation", "KOTLIN",
						"ANNOTATIONS",
						"Change @KotlinGenerated kotlinGeneratedTransform multiplier 4 -> 5",
						List.of(ChangedTarget.ofMethod(KOTLIN_ANNOTATED,
								"kotlinGeneratedTransform", "(I)I")),
						KOTLIN_ANNOTATED,
						replaceOpcode("kotlinGeneratedTransform", "(I)I",
								Opcodes.ICONST_4, Opcodes.ICONST_5)),
				nonEquivalentMutant("java-joined-async-worker", "JAVA",
						"ASYNC_WORK",
						"Change JavaAsyncWorker.process multiplier 2 -> 3",
						List.of(ChangedTarget.ofMethod(
								JAVA_ASYNC_WORKER, "process", "(I)I")),
						JAVA_ASYNC_WORKER,
						replaceOpcode("process", "(I)I", Opcodes.ICONST_2,
								Opcodes.ICONST_3)),
				nonEquivalentMutant("kotlin-joined-async-worker", "KOTLIN",
						"ASYNC_WORK",
						"Change KotlinAsyncWorkerKt.computeKotlinAsyncWork multiplier 3 -> 4",
						List.of(ChangedTarget.ofMethod(KOTLIN_ASYNC_WORKER,
								"computeKotlinAsyncWork", "(I)I")),
						KOTLIN_ASYNC_WORKER,
						replaceOpcode("computeKotlinAsyncWork", "(I)I",
								Opcodes.ICONST_3, Opcodes.ICONST_4)),
				nonEquivalentMutant("java-implicit-npe", "JAVA",
						"IMPLICIT_EXCEPTIONS",
						"Replace JavaImplicitExceptionFixture.dereferenceNull with constant 0 return",
						List.of(ChangedTarget.ofMethod(JAVA_IMPLICIT,
								"dereferenceNull", "(Ljava/lang/String;)I")),
						JAVA_IMPLICIT,
						replaceMethodWithReturnZero("dereferenceNull",
								"(Ljava/lang/String;)I")),
				nonEquivalentMutant("kotlin-implicit-div-zero", "KOTLIN",
						"IMPLICIT_EXCEPTIONS",
						"Replace KotlinImplicitExceptionFixtureKt.divideKotlinNumbers with constant 0 return",
						List.of(ChangedTarget.ofMethod(KOTLIN_IMPLICIT,
								"divideKotlinNumbers", "(II)I")),
						KOTLIN_IMPLICIT,
						replaceMethodWithReturnZero("divideKotlinNumbers",
								"(II)I")),
				nonEquivalentMutant("kotlin-inline-callee-scale", "KOTLIN",
						"KOTLIN_INLINE_FRAGMENTS",
						"Change inlined KotlinInlineCallee.inlineScale multiplier 2 -> 3 (line 20)",
						List.of(ChangedTarget
								.ofLines(KOTLIN_INLINE_CALLEE, Set.of(20))),
						KOTLIN_INLINE_CALLER,
						replaceOpcode("runKotlinInlinedPipeline", "(I)I",
								Opcodes.ICONST_2, Opcodes.ICONST_3)),

				// --- 2 SURVIVING MUTANTS (valid, non-equivalent, uncovered)
				nonEquivalentMutant("java-record-untouched-summary-survivor",
						"JAVA", "RECORDS",
						"Replace JavaOrderRecord.untouchedSummary return value",
						List.of(ChangedTarget.ofMethod(JAVA_RECORD,
								"untouchedSummary", "()Ljava/lang/String;")),
						JAVA_RECORD,
						replaceMethodWithReturnString("untouchedSummary",
								"()Ljava/lang/String;", "MUTATED")),
				nonEquivalentMutant("kotlin-record-untouched-label-survivor",
						"KOTLIN", "RECORDS",
						"Replace KotlinMetricRecord.untouchedLabel return value",
						List.of(ChangedTarget.ofMethod(KOTLIN_RECORD,
								"untouchedLabel", "()Ljava/lang/String;")),
						KOTLIN_RECORD,
						replaceMethodWithReturnString("untouchedLabel",
								"()Ljava/lang/String;", "MUTATED")),

				// --- 2 INVALID MUTANTS (rejected by bytecode verification)
				nonEquivalentMutant("java-invalid-bytecode-return", "JAVA",
						"RECORDS",
						"Emit illegal ARETURN in int-returning JavaOrderRecord.totalCents",
						List.of(ChangedTarget.ofMethod(JAVA_RECORD,
								"totalCents", "(I)I")),
						JAVA_RECORD,
						replaceMethodWithIllegalAReturn("totalCents", "(I)I")),
				nonEquivalentMutant("kotlin-invalid-bytecode-return", "KOTLIN",
						"ASYNC_WORK",
						"Emit illegal ARETURN in int-returning KotlinAsyncWorkerKt.computeKotlinAsyncWork",
						List.of(ChangedTarget.ofMethod(KOTLIN_ASYNC_WORKER,
								"computeKotlinAsyncWork", "(I)I")),
						KOTLIN_ASYNC_WORKER,
						replaceMethodWithIllegalAReturn(
								"computeKotlinAsyncWork", "(I)I")),

				// --- 2 DEMONSTRATED EQUIVALENT MUTANTS
				new DefinedMutant(new MutantDescriptor(
						"java-async-equivalent-mul2-to-add", "JAVA",
						"ASYNC_WORK",
						"Rewrite JavaAsyncWorker.process (shifted * 2) to (shifted + shifted)",
						List.of(ChangedTarget.ofMethod(JAVA_ASYNC_WORKER,
								"process", "(I)I"))),
						Map.of(JAVA_ASYNC_WORKER,
								rewriteMulBy2ToAdd("process", "(I)I")),
						true,
						"Exact two's-complement 32-bit int identity: (x * 2) == (x + x) mod 2^32 for all int x; cross-checked on boundary inputs.",
						verifyIntUnaryEquivalence(
								JavaAsyncWorker.class.getName(), "process")),
				new DefinedMutant(new MutantDescriptor(
						"kotlin-noninlined-equivalent-mul2-to-shl1", "KOTLIN",
						"KOTLIN_INLINE_FRAGMENTS",
						"Rewrite KotlinInlineCallerKt.runKotlinNonInlinedPath (shifted * 2) to (shifted << 1)",
						List.of(ChangedTarget.ofMethod(KOTLIN_INLINE_CALLER,
								"runKotlinNonInlinedPath", "(I)I"))),
						Map.of(KOTLIN_INLINE_CALLER,
								rewriteMulBy2ToShl1("runKotlinNonInlinedPath",
										"(I)I")),
						true,
						"Exact two's-complement 32-bit int identity: (x * 2) == (x << 1) mod 2^32 for all int x; cross-checked on boundary inputs.",
						verifyIntUnaryEquivalence(
								KotlinInlineCallerKt.class.getName(),
								"runKotlinNonInlinedPath")));
	}

	private static DefinedMutant nonEquivalentMutant(final String id,
			final String language, final String category,
			final String description, final List<ChangedTarget> targets,
			final String targetClass, final UnaryOperator<byte[]> transform) {
		return new DefinedMutant(
				new MutantDescriptor(id, language, category, description,
						targets),
				Map.of(targetClass, transform), false, "", null);
	}

	private static String computeRevisionFingerprint(
			final ClassBytesProvider classBytes) throws IOException {
		final MessageDigest digest;
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (final NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 unavailable", e);
		}
		for (final String vmName : DECLARED_FIXTURES) {
			digest.update(
					vmName.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			digest.update((byte) 0);
			digest.update(classBytes.loadClassBytes(vmName));
			digest.update((byte) 0);
		}
		final byte[] hash = digest.digest();
		final StringBuilder hex = new StringBuilder("corpus-sha256:");
		for (int i = 0; i < 8; i++) {
			hex.append(String.format("%02x", Integer.valueOf(hash[i] & 0xFF)));
		}
		return hex.toString();
	}

	private static BiConsumer<ClassLoader, ClassLoader> verifyIntUnaryEquivalence(
			final String binaryClassName, final String methodName) {
		return (baselineLoader, mutantLoader) -> {
			try {
				final Method baseMethod = baselineLoader
						.loadClass(binaryClassName)
						.getMethod(methodName, int.class);
				final Method mutMethod = mutantLoader.loadClass(binaryClassName)
						.getMethod(methodName, int.class);
				for (final int input : EQUIVALENCE_SAMPLE_INPUTS) {
					final Object expected = baseMethod.invoke(null,
							Integer.valueOf(input));
					final Object actual = mutMethod.invoke(null,
							Integer.valueOf(input));
					if (!expected.equals(actual)) {
						throw new IllegalStateException(
								"Equivalence check failed for "
										+ binaryClassName + "#" + methodName
										+ "(" + input + "): baseline="
										+ expected + ", mutant=" + actual);
					}
				}
			} catch (final ReflectiveOperationException e) {
				throw new IllegalStateException(
						"Failed to verify equivalence for " + binaryClassName
								+ "#" + methodName,
						e);
			}
		};
	}

	private static UnaryOperator<byte[]> replaceIntPush(final String methodName,
			final String descriptor, final int oldOperand,
			final int newOperand) {
		return original -> transformMethod(original, methodName, descriptor,
				(mv, mutated) -> new MethodVisitor(InstrSupport.ASM_API_VERSION,
						mv) {
					@Override
					public void visitIntInsn(final int opcode,
							final int operand) {
						if (!mutated.get()
								&& (opcode == Opcodes.BIPUSH
										|| opcode == Opcodes.SIPUSH)
								&& operand == oldOperand) {
							mutated.set(true);
							super.visitIntInsn(opcode, newOperand);
						} else {
							super.visitIntInsn(opcode, operand);
						}
					}
				});
	}

	private static UnaryOperator<byte[]> replaceOpcode(final String methodName,
			final String descriptor, final int oldOpcode, final int newOpcode) {
		return original -> transformMethod(original, methodName, descriptor,
				(mv, mutated) -> new MethodVisitor(InstrSupport.ASM_API_VERSION,
						mv) {
					@Override
					public void visitInsn(final int opcode) {
						if (!mutated.get() && opcode == oldOpcode) {
							mutated.set(true);
							super.visitInsn(newOpcode);
						} else {
							super.visitInsn(opcode);
						}
					}
				});
	}

	private static UnaryOperator<byte[]> rewriteMulBy2ToAdd(
			final String methodName, final String descriptor) {
		return original -> transformMethod(original, methodName, descriptor,
				(mv, mutated) -> new MethodVisitor(InstrSupport.ASM_API_VERSION,
						mv) {
					private boolean pendingIconst2;

					@Override
					public void visitInsn(final int opcode) {
						if (!mutated.get() && opcode == Opcodes.ICONST_2) {
							pendingIconst2 = true;
							return;
						}
						if (pendingIconst2) {
							pendingIconst2 = false;
							if (!mutated.get() && opcode == Opcodes.IMUL) {
								mutated.set(true);
								super.visitInsn(Opcodes.DUP);
								super.visitInsn(Opcodes.IADD);
								return;
							}
							super.visitInsn(Opcodes.ICONST_2);
						}
						super.visitInsn(opcode);
					}
				});
	}

	private static UnaryOperator<byte[]> rewriteMulBy2ToShl1(
			final String methodName, final String descriptor) {
		return original -> transformMethod(original, methodName, descriptor,
				(mv, mutated) -> new MethodVisitor(InstrSupport.ASM_API_VERSION,
						mv) {
					private boolean pendingIconst2;

					@Override
					public void visitInsn(final int opcode) {
						if (!mutated.get() && opcode == Opcodes.ICONST_2) {
							pendingIconst2 = true;
							return;
						}
						if (pendingIconst2) {
							pendingIconst2 = false;
							if (!mutated.get() && opcode == Opcodes.IMUL) {
								mutated.set(true);
								super.visitInsn(Opcodes.ICONST_1);
								super.visitInsn(Opcodes.ISHL);
								return;
							}
							super.visitInsn(Opcodes.ICONST_2);
						}
						super.visitInsn(opcode);
					}
				});
	}

	private static UnaryOperator<byte[]> replaceMethodWithReturnZero(
			final String methodName, final String descriptor) {
		return original -> replaceMethodBody(original, methodName, descriptor,
				mv -> {
					mv.visitCode();
					mv.visitInsn(Opcodes.ICONST_0);
					mv.visitInsn(Opcodes.IRETURN);
					mv.visitMaxs(1, 4);
					mv.visitEnd();
				});
	}

	private static UnaryOperator<byte[]> replaceMethodWithReturnString(
			final String methodName, final String descriptor,
			final String constant) {
		return original -> replaceMethodBody(original, methodName, descriptor,
				mv -> {
					mv.visitCode();
					mv.visitLdcInsn(constant);
					mv.visitInsn(Opcodes.ARETURN);
					mv.visitMaxs(1, 2);
					mv.visitEnd();
				});
	}

	private static UnaryOperator<byte[]> replaceMethodWithIllegalAReturn(
			final String methodName, final String descriptor) {
		return original -> replaceMethodBody(original, methodName, descriptor,
				mv -> {
					mv.visitCode();
					mv.visitInsn(Opcodes.ICONST_0);
					mv.visitInsn(Opcodes.ARETURN);
					mv.visitMaxs(1, 4);
					mv.visitEnd();
				});
	}

	private static byte[] replaceMethodBody(final byte[] original,
			final String methodName, final String descriptor,
			final java.util.function.Consumer<MethodVisitor> emitter) {
		final ClassReader reader = new ClassReader(original);
		final ClassWriter writer = new ClassWriter(0);
		final AtomicBoolean mutated = new AtomicBoolean(false);
		reader.accept(new ClassVisitor(InstrSupport.ASM_API_VERSION, writer) {
			@Override
			public MethodVisitor visitMethod(final int access,
					final String name, final String desc,
					final String signature, final String[] exceptions) {
				final MethodVisitor mv = super.visitMethod(access, name, desc,
						signature, exceptions);
				if (methodName.equals(name) && descriptor.equals(desc)) {
					mutated.set(true);
					emitter.accept(mv);
					return null;
				}
				return mv;
			}
		}, 0);
		if (!mutated.get()) {
			throw new IllegalStateException("Method not found for mutation: "
					+ methodName + descriptor);
		}
		return writer.toByteArray();
	}

	private static byte[] transformMethod(final byte[] original,
			final String methodName, final String descriptor,
			final java.util.function.BiFunction<MethodVisitor, AtomicBoolean, MethodVisitor> factory) {
		final ClassReader reader = new ClassReader(original);
		final ClassWriter writer = new ClassWriter(0);
		final AtomicBoolean mutated = new AtomicBoolean(false);
		reader.accept(new ClassVisitor(InstrSupport.ASM_API_VERSION, writer) {
			@Override
			public MethodVisitor visitMethod(final int access,
					final String name, final String desc,
					final String signature, final String[] exceptions) {
				final MethodVisitor mv = super.visitMethod(access, name, desc,
						signature, exceptions);
				if (methodName.equals(name) && descriptor.equals(desc)) {
					return factory.apply(mv, mutated);
				}
				return mv;
			}
		}, 0);
		if (!mutated.get()) {
			throw new IllegalStateException(
					"ASM mutation did not match any target instruction in "
							+ methodName + descriptor);
		}
		return writer.toByteArray();
	}

	private static String vm(final Class<?> type) {
		return type.getName().replace('.', '/');
	}

}
