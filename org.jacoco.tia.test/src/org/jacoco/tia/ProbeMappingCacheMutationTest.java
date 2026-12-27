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
package org.jacoco.tia;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.internal.analysis.filter.Filters;
import org.jacoco.core.internal.analysis.filter.IFilter;
import org.jacoco.core.internal.analysis.filter.IFilterContext;
import org.jacoco.core.internal.analysis.filter.IFilterOutput;
import org.jacoco.core.internal.analysis.filter.KotlinSMAP;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Targeted contract and boundary tests hardening mutation coverage across
 * {@link ProbeMappingCache}, {@link ClassProbeMapBuilder},
 * {@link StandardProbeMapping}, {@link ProbeMappingCodec},
 * {@link ProbeMappingDiskStore}, {@link TiaSafeFilter},
 * {@link CacheRuntimeInfo}, {@link ProbeMappingKey}, and
 * {@link ProbeLayoutFingerprint} (issue #36).
 */
class ProbeMappingCacheMutationTest {

	@TempDir
	Path tempDir;

	static final class MultiDimArrayFixture {
		int[][][] allocate(final int a, final int b, final int c) {
			final int[][][] grid = new int[a][b][c];
			return grid;
		}
	}

	@Test
	void value_record_constructors_reject_boundary_and_blank_inputs() {
		// CacheRuntimeInfo: formatVersion == 0 rejected, == 1 accepted; blank
		// strings rejected
		assertThrows(IllegalArgumentException.class,
				() -> new CacheRuntimeInfo(0, "0.8.17", "abc", "9.11"));
		assertThrows(IllegalArgumentException.class,
				() -> new CacheRuntimeInfo(-1, "0.8.17", "abc", "9.11"));
		assertThrows(IllegalArgumentException.class,
				() -> new CacheRuntimeInfo(1, "   ", "abc", "9.11"));
		assertThrows(IllegalArgumentException.class,
				() -> new CacheRuntimeInfo(1, "0.8.17", "   ", "9.11"));
		assertThrows(IllegalArgumentException.class,
				() -> new CacheRuntimeInfo(1, "0.8.17", "abc", "   "));
		assertThrows(NullPointerException.class,
				() -> new CacheRuntimeInfo(1, null, "abc", "9.11"));
		assertThrows(NullPointerException.class,
				() -> new CacheRuntimeInfo(1, "0.8.17", null, "9.11"));
		assertThrows(NullPointerException.class,
				() -> new CacheRuntimeInfo(1, "0.8.17", "abc", null));
		final CacheRuntimeInfo validRuntime = new CacheRuntimeInfo(1, "0.8.17",
				"abc", "9.11");
		assertEquals(validRuntime,
				new ProbeMappingCache(validRuntime).runtimeInfo());

		// ProbeLayoutFingerprint: version == 0 rejected, == 1 accepted
		assertThrows(IllegalArgumentException.class,
				() -> new ProbeLayoutFingerprint(0, "abcd"));
		assertThrows(IllegalArgumentException.class,
				() -> new ProbeLayoutFingerprint(-2, "abcd"));
		assertThrows(IllegalArgumentException.class,
				() -> new ProbeLayoutFingerprint(1, "  "));
		final ProbeLayoutFingerprint validFp = new ProbeLayoutFingerprint(1,
				"abcd");

		// ProbeMappingKey: formatVersion == 0 rejected, probeCount == 0
		// accepted
		assertThrows(IllegalArgumentException.class,
				() -> new ProbeMappingKey(0, "0.8.17", "abc", "9.11",
						FilterPolicy.STANDARD, EntryProbePolicy.NONE, 1L,
						"pkg/A", 0, validFp));
		assertThrows(IllegalArgumentException.class,
				() -> new ProbeMappingKey(1, "0.8.17", "abc", "9.11",
						FilterPolicy.STANDARD, EntryProbePolicy.NONE, 1L,
						"pkg/A", -1, validFp));
		final ProbeMappingKey zeroProbeKey = new ProbeMappingKey(1, "0.8.17",
				"abc", "9.11", FilterPolicy.STANDARD, EntryProbePolicy.NONE, 1L,
				"pkg/A", 0, validFp);
		assertEquals(0, zeroProbeKey.probeCount());
	}

	@Test
	void disk_store_key_digest_matches_exact_canonical_sha256_across_all_byte_positions()
			throws Exception {
		final ProbeMappingDiskStore store = new ProbeMappingDiskStore(
				tempDir.resolve("digest-check"));
		final ProbeLayoutFingerprint fp = new ProbeLayoutFingerprint(0x01020304,
				"deadbeef");
		final ProbeMappingKey key = new ProbeMappingKey(0x11223344, "0.8.17",
				"commit-sha", "9.11/api-90000", FilterPolicy.TIA_SAFE,
				EntryProbePolicy.SELECTIVE, 0x0123456789ABCDEFL,
				"com/example/Canonical", 0x05060708, fp);

		// Compute expected canonical SHA-256 independently per disk store key
		// format
		final MessageDigest md = MessageDigest.getInstance("SHA-256");
		updateBytes(md, "jacoco-tia-probe-map-disk-key-v1"
				.getBytes(StandardCharsets.UTF_8));
		updateInt(md, key.formatVersion());
		updateString(md, key.jacocoVersion());
		updateString(md, key.jacocoCommit());
		updateString(md, key.asmVersion());
		updateString(md, key.filterPolicy().name());
		updateString(md, key.entryProbePolicy().name());
		updateLong(md, key.classId());
		updateString(md, key.className());
		updateInt(md, key.probeCount());
		updateInt(md, key.layoutFingerprint().version());
		updateString(md, key.layoutFingerprint().value());
		final String expectedHex = HexFormat.of().formatHex(md.digest());

		final Path expectedPath = store.cacheDirectory()
				.resolve(expectedHex.substring(0, 2))
				.resolve(expectedHex + ProbeMappingDiskStore.ENTRY_EXTENSION);
		assertEquals(expectedPath, store.entryPathFor(key));

		// Length-delimited string separation prevents concatenation collisions
		final ProbeMappingKey splitA = new ProbeMappingKey(1, "ab", "c", "9",
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, 1L, "p/A", 1, fp);
		final ProbeMappingKey splitB = new ProbeMappingKey(1, "a", "bc", "9",
				FilterPolicy.STANDARD, EntryProbePolicy.NONE, 1L, "p/A", 1, fp);
		assertNotEquals(store.entryPathFor(splitA), store.entryPathFor(splitB));
	}

	@Test
	void disk_store_write_returns_false_on_io_failure_and_load_checks_header_size_boundary()
			throws Exception {
		final byte[] classBytes = ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class);
		final ClassProbeMapBuilder.BuildOutcome built = ClassProbeMapBuilder
				.build(classBytes, ClassProbeMapBuilder.sha256(classBytes),
						CRC64.classId(classBytes), CacheRuntimeInfo.current(),
						FilterPolicy.STANDARD, EntryProbePolicy.NONE);
		assertTrue(built.isSuccess());
		final ClassProbeMap map = built.map();

		final Path cacheDir = tempDir.resolve("write-load-boundaries");
		final ProbeMappingDiskStore store = new ProbeMappingDiskStore(cacheDir);
		assertTrue(store.write(map));

		final Path entryPath = store.entryPathFor(map.key());
		assertTrue(Files.isRegularFile(entryPath));

		// Exactly HEADER_SIZE - 1 bytes -> rejected before codec decode
		Files.write(entryPath, new byte[ProbeMappingCodec.HEADER_SIZE - 1]);
		final ProbeMappingDiskStore.LoadResult shortRes = store.load(map.key(),
				map.standardMapping().classBytesSha256());
		assertEquals(ProbeMappingDiskStore.LoadStatus.INVALID,
				shortRes.status());
		assertTrue(shortRes.reason().contains("invalid byte size"));
		assertFalse(Files.exists(entryPath));

		// Exactly HEADER_SIZE bytes with invalid magic -> passes size check and
		// fails in codec decode
		Files.createDirectories(entryPath.getParent());
		Files.write(entryPath, new byte[ProbeMappingCodec.HEADER_SIZE]);
		final ProbeMappingDiskStore.LoadResult headerSizeRes = store
				.load(map.key(), map.standardMapping().classBytesSha256());
		assertEquals(ProbeMappingDiskStore.LoadStatus.INVALID,
				headerSizeRes.status());
		assertTrue(headerSizeRes.reason().contains("magic"));
		assertFalse(Files.exists(entryPath));

		// Make shard parent path a regular file so write() encounters an
		// IOException and returns false cleanly
		final Path blockedRoot = tempDir.resolve("blocked-write");
		Files.createDirectories(blockedRoot);
		final ProbeMappingDiskStore blockedStore = new ProbeMappingDiskStore(
				blockedRoot);
		final Path blockedParent = blockedStore.entryPathFor(map.key())
				.getParent();
		Files.writeString(blockedParent, "not-a-directory");
		assertFalse(blockedStore.write(map));
	}

	@Test
	void standard_prefix_digest_matches_exact_canonical_sha256_and_detects_all_descriptor_fields()
			throws Exception {
		// Single-method class with known version, line number, and opcode
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		final String className = "org/jacoco/tia/test/ExactPrefixDigestFixture";
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, className,
				null, "java/lang/Object", null);
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "calc", "(I)I", null,
				null);
		mv.visitCode();
		final Label l1 = new Label();
		mv.visitLabel(l1);
		mv.visitLineNumber(42, l1);
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IADD);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();
		cw.visitEnd();

		final byte[] classBytes = cw.toByteArray();
		final long classId = CRC64.classId(classBytes);
		final byte[] sha256 = ClassProbeMapBuilder.sha256(classBytes);
		final ClassProbeMapBuilder.BuildOutcome built = ClassProbeMapBuilder
				.build(classBytes, sha256, classId, CacheRuntimeInfo.current(),
						FilterPolicy.STANDARD, EntryProbePolicy.NONE);
		assertTrue(built.isSuccess());
		final StandardProbeMapping std = built.map().standardMapping();
		assertEquals(1, std.standardProbeCount());

		// Independently compute expected canonical standard-prefix SHA-256
		final MessageDigest md = MessageDigest.getInstance("SHA-256");
		updateBytes(md,
				"jacoco-tia-standard-prefix".getBytes(StandardCharsets.UTF_8));
		updateInt(md, ProbeLayoutFingerprint.CURRENT_VERSION);
		updateLong(md, classId);
		updateString(md, className);
		updateInt(md, Opcodes.V21);
		updateInt(md, 1);
		// Single probe: probeId=0, KIND_INSN=2, method="calc", desc="(I)I",
		// insnIndex=3 (ILOAD=0, ICONST_1=1, IADD=2, IRETURN=3), opcode=IRETURN,
		// branch=0, line=42
		updateInt(md, 0);
		updateInt(md,
				org.jacoco.core.internal.flow.ProbeLayoutFingerprintBuilder.KIND_INSN);
		updateString(md, "calc");
		updateString(md, "(I)I");
		updateInt(md, 3);
		updateInt(md, Opcodes.IRETURN);
		updateInt(md, 0);
		updateInt(md, 42);
		final byte[] expectedDigest = md.digest();

		assertArrayEquals(expectedDigest, std.standardPrefixSha256());
	}

	@Test
	void cache_and_builder_handle_short_bytes_boundary_prefix_metadata_failures_and_instrumented_method()
			throws Exception {
		final byte[] validBytes = ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class);
		final long validId = CRC64.classId(validBytes);
		final ClassReader reader = InstrSupport.classReaderFor(validBytes);
		final String className = reader.getClassName();
		final int stdCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final ProbeLayoutFingerprint fpNone = ProbeLayoutFingerprint
				.compute(validBytes, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpSel = ProbeLayoutFingerprint
				.compute(validBytes, EntryProbePolicy.SELECTIVE);

		// 1. Exact 7 vs 8 byte length boundary in resolve() and
		// ProbeLayoutFingerprint.compute()
		final byte[] sevenBytes = new byte[7];
		final byte[] eightBytes = new byte[8];
		final ProbeMappingCache cache = new ProbeMappingCache();

		final ProbeMappingResult.Unavailable sevenRes = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(sevenBytes, FilterPolicy.STANDARD,
						new ProbeEvidence(
								new ProbeHits(validId, className, stdCount,
										List.of()),
								EntryProbePolicy.NONE, fpNone)));
		assertEquals(UnavailableReason.INVALID_CLASS_BYTES, sevenRes.reason());

		// 8 bytes passes the < 8 check and hits CLASS_ID_MISMATCH when classId
		// differs
		final ProbeMappingResult.Unavailable eightMismatch = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(eightBytes, FilterPolicy.STANDARD,
						new ProbeEvidence(
								new ProbeHits(validId, className, stdCount,
										List.of()),
								EntryProbePolicy.NONE, fpNone)));
		assertEquals(UnavailableReason.CLASS_ID_MISMATCH,
				eightMismatch.reason());

		final IllegalArgumentException sevenFpEx = assertThrows(
				IllegalArgumentException.class, () -> ProbeLayoutFingerprint
						.compute(sevenBytes, EntryProbePolicy.NONE));
		assertTrue(sevenFpEx.getMessage().contains("too short"));
		final IllegalArgumentException eightFpEx = assertThrows(
				IllegalArgumentException.class, () -> ProbeLayoutFingerprint
						.compute(eightBytes, EntryProbePolicy.NONE));
		assertTrue(eightFpEx.getMessage().contains("Unable to parse"));

		// 2. Warm cache with validBytes under NONE (populates
		// knownPrefixScopes), then present CRC64-colliding instrumented and
		// corrupt bytes under both NONE (fastHit SHA-256 mismatch path) and
		// SELECTIVE (knownPrefixScopes -> analyzeMetadata failure path).
		assertInstanceOf(ProbeMappingResult.Resolved.class,
				cache.resolve(validBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(validId, className,
										new boolean[stdCount]),
								EntryProbePolicy.NONE, fpNone)));

		// Synthetic instrumented class with ONLY $jacocoInit method (no
		// $jacocoData field) padded to forge matching CRC64 classId
		final byte[] methodOnlyInstr = ProbeMappingCacheTest
				.forgeMatchingClassId(
						generateMethodOnlyInstrumentedClass(className),
						validId);
		assertEquals(validId, CRC64.classId(methodOnlyInstr));

		// Fast-hit key collision -> buildValidatedMap fails via analyzeMetadata
		// with INSTRUMENTED_CLASS_BYTES
		final ProbeMappingResult.Unavailable fastHitInstr = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(methodOnlyInstr, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(validId, className,
										new boolean[stdCount]),
								EntryProbePolicy.NONE, fpNone)));
		assertEquals(UnavailableReason.INSTRUMENTED_CLASS_BYTES,
				fastHitInstr.reason());

		// Missing key in same knownPrefixScope -> compute() -> analyzeMetadata
		// fails with INSTRUMENTED_CLASS_BYTES
		final ProbeMappingResult.Unavailable selInstr = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(methodOnlyInstr, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(validId, className,
										new boolean[stdCount]),
								EntryProbePolicy.SELECTIVE, fpSel)));
		assertEquals(UnavailableReason.INSTRUMENTED_CLASS_BYTES,
				selInstr.reason());

		// Corrupt class bytes with forged matching CRC64 -> analyzeMetadata
		// fails with INVALID_CLASS_BYTES
		final byte[] corruptColliding = ProbeMappingCacheTest
				.forgeMatchingClassId(new byte[32], validId);
		assertEquals(validId, CRC64.classId(corruptColliding));
		final ProbeMappingResult.Unavailable selCorrupt = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(corruptColliding, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(validId, className,
										new boolean[stdCount]),
								EntryProbePolicy.SELECTIVE, fpSel)));
		assertEquals(UnavailableReason.INVALID_CLASS_BYTES,
				selCorrupt.reason());

		// 3. MULTIANEWARRAY instruction coverage
		final byte[] multiDimBytes = ProbeMappingCacheTest
				.classBytesOf(MultiDimArrayFixture.class);
		final long multiId = CRC64.classId(multiDimBytes);
		final ClassReader multiReader = InstrSupport
				.classReaderFor(multiDimBytes);
		final String multiName = multiReader.getClassName();
		final int multiCount = ProbeCounter
				.count(multiReader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final boolean[] allMulti = new boolean[multiCount];
		Arrays.fill(allMulti, true);
		final ProbeMappingResult.Resolved multiRes = assertInstanceOf(
				ProbeMappingResult.Resolved.class,
				cache.resolve(multiDimBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(multiId, multiName, allMulti),
								EntryProbePolicy.NONE,
								ProbeLayoutFingerprint.compute(multiDimBytes,
										EntryProbePolicy.NONE))));
		assertEquals(
				ProbeMappingCacheTest.stockHitLines(multiDimBytes, allMulti),
				multiRes.hitLines());
		assertEquals(
				ProbeMappingCacheTest.stockHitMethods(multiDimBytes, allMulti),
				multiRes.hitMethods());

		// 4. Abstract Kotlin interface with undefined SMAP file ID fails closed
		// via validateSmapMappings even when no instructions exist
		final ClassWriter badSmapCw = new ClassWriter(0);
		final String badSmapName = "org/jacoco/tia/test/EmptyBadSmapInterface";
		final String badSmap = "SMAP\nEmptyBadSmap.kt\nKotlin\n*S Kotlin\n*F\n"
				+ "+ 1 EmptyBadSmap.kt\n" + badSmapName + "\n" + "*L\n"
				+ "1#99:10\n" + "*E\n";
		badSmapCw.visit(Opcodes.V21,
				Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT
						| Opcodes.ACC_INTERFACE,
				badSmapName, null, "java/lang/Object", null);
		badSmapCw.visitSource("EmptyBadSmap.kt", badSmap);
		badSmapCw.visitAnnotation(Filters.KOTLIN_METADATA_DESC, true)
				.visitEnd();
		badSmapCw.visitEnd();
		final byte[] badSmapBytes = badSmapCw.toByteArray();
		final ProbeMappingResult.Unavailable badSmapRes = assertInstanceOf(
				ProbeMappingResult.Unavailable.class,
				cache.resolve(badSmapBytes, FilterPolicy.STANDARD,
						ProbeEvidence.from(
								new ExecutionData(CRC64.classId(badSmapBytes),
										badSmapName, new boolean[0]),
								EntryProbePolicy.NONE,
								ProbeLayoutFingerprint.compute(badSmapBytes,
										EntryProbePolicy.NONE))));
		assertEquals(UnavailableReason.INVALID_CLASS_BYTES,
				badSmapRes.reason());
	}

	@Test
	void tia_safe_filter_and_adapted_context_delegate_all_fields_and_preserve_non_generated_annotations() {
		final AtomicReference<IFilterContext> observedCtx = new AtomicReference<>();
		final AtomicReference<List<AnnotationNode>> observedVisible = new AtomicReference<>();
		final AtomicReference<List<AnnotationNode>> observedInvisible = new AtomicReference<>();

		final IFilter spy = (final MethodNode methodNode,
				final IFilterContext context, final IFilterOutput output) -> {
			observedCtx.set(context);
			observedVisible.set(methodNode.visibleAnnotations);
			observedInvisible.set(methodNode.invisibleAnnotations);
		};

		final TiaSafeFilter filter = new TiaSafeFilter(spy);

		// Direct isGeneratedAnnotation edge cases
		assertFalse(TiaSafeFilter.isGeneratedAnnotation(null));
		assertTrue(TiaSafeFilter.isGeneratedAnnotation("LGenerated;"));
		assertFalse(TiaSafeFilter.isGeneratedAnnotation("LCustom;"));

		final KotlinSMAP smap = new KotlinSMAP("Caller.kt",
				"SMAP\nCaller.kt\nKotlin\n*S Kotlin\n*F\n+ 1 Caller.kt\npkg/Caller\n*L\n1#1,5:1\n*E\n");
		final Set<String> attrs = Set.of("PermittedSubclasses");
		final Set<String> classAnns = Set.of("Lpkg/KeepMe;",
				"Lpkg/CustomGenerated;");

		final IFilterContext delegateCtx = new IFilterContext() {
			@Override
			public String getClassName() {
				return "pkg/Caller";
			}

			@Override
			public String getSuperClassName() {
				return "java/lang/Record";
			}

			@Override
			public Set<String> getClassAnnotations() {
				return classAnns;
			}

			@Override
			public Set<String> getClassAttributes() {
				return attrs;
			}

			@Override
			public int getClassAccess() {
				return Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL;
			}

			@Override
			public String getSourceFileName() {
				return "Caller.kt";
			}

			@Override
			public KotlinSMAP getKotlinSMAP() {
				return smap;
			}
		};

		// Method with ONLY non-generated annotations -> lists preserved
		// untouched, AdaptedFilterContext delegates every accessor
		final MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC, "value",
				"()I", null, null);
		final List<AnnotationNode> vis = List.of(new AnnotationNode("Lpkg/A;"));
		final List<AnnotationNode> invis = List
				.of(new AnnotationNode("Lpkg/B;"));
		method.visibleAnnotations = vis;
		method.invisibleAnnotations = invis;

		filter.filter(method, delegateCtx, new IFilterOutput() {
			@Override
			public void ignore(
					final org.objectweb.asm.tree.AbstractInsnNode from,
					final org.objectweb.asm.tree.AbstractInsnNode to) {
			}

			@Override
			public void merge(final org.objectweb.asm.tree.AbstractInsnNode i1,
					final org.objectweb.asm.tree.AbstractInsnNode i2) {
			}

			@Override
			public void replaceBranches(
					final org.objectweb.asm.tree.AbstractInsnNode source,
					final org.jacoco.core.internal.analysis.filter.Replacements r) {
			}
		});

		final IFilterContext adapted = observedCtx.get();
		assertNotNull(adapted);
		assertEquals("pkg/Caller", adapted.getClassName());
		assertNull(adapted.getSuperClassName());
		assertEquals(Set.of("Lpkg/KeepMe;"), adapted.getClassAnnotations());
		assertEquals(attrs, adapted.getClassAttributes());
		assertEquals(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				adapted.getClassAccess());
		assertEquals("Caller.kt", adapted.getSourceFileName());
		assertSame(smap, adapted.getKotlinSMAP());
		assertSame(vis, observedVisible.get());
		assertSame(invis, observedInvisible.get());

		// Class with ONLY non-generated annotations on a non-record/non-enum ->
		// original context passed through directly (not wrapped with emptySet)
		final IFilterContext plainCtx = new IFilterContext() {
			@Override
			public String getClassName() {
				return "pkg/Plain";
			}

			@Override
			public String getSuperClassName() {
				return "java/lang/Object";
			}

			@Override
			public Set<String> getClassAnnotations() {
				return Set.of("Lpkg/KeepMe;");
			}

			@Override
			public Set<String> getClassAttributes() {
				return Set.of();
			}

			@Override
			public int getClassAccess() {
				return Opcodes.ACC_PUBLIC;
			}

			@Override
			public String getSourceFileName() {
				return "Plain.java";
			}

			@Override
			public KotlinSMAP getKotlinSMAP() {
				return null;
			}
		};
		filter.filter(method, plainCtx, new IFilterOutput() {
			@Override
			public void ignore(
					final org.objectweb.asm.tree.AbstractInsnNode from,
					final org.objectweb.asm.tree.AbstractInsnNode to) {
			}

			@Override
			public void merge(final org.objectweb.asm.tree.AbstractInsnNode i1,
					final org.objectweb.asm.tree.AbstractInsnNode i2) {
			}

			@Override
			public void replaceBranches(
					final org.objectweb.asm.tree.AbstractInsnNode source,
					final org.jacoco.core.internal.analysis.filter.Replacements r) {
			}
		});
		assertSame(plainCtx, observedCtx.get());
		assertEquals(Set.of("Lpkg/KeepMe;"),
				observedCtx.get().getClassAnnotations());

		// Method with mixed non-generated + generated annotations restores
		// originals after filter()
		final List<AnnotationNode> mixed = new ArrayList<>();
		mixed.add(new AnnotationNode("Lpkg/Keep1;"));
		mixed.add(new AnnotationNode("Lpkg/MyGenerated;"));
		mixed.add(new AnnotationNode("Lpkg/Keep2;"));
		method.visibleAnnotations = mixed;
		filter.filter(method, plainCtx, new IFilterOutput() {
			@Override
			public void ignore(
					final org.objectweb.asm.tree.AbstractInsnNode from,
					final org.objectweb.asm.tree.AbstractInsnNode to) {
			}

			@Override
			public void merge(final org.objectweb.asm.tree.AbstractInsnNode i1,
					final org.objectweb.asm.tree.AbstractInsnNode i2) {
			}

			@Override
			public void replaceBranches(
					final org.objectweb.asm.tree.AbstractInsnNode source,
					final org.jacoco.core.internal.analysis.filter.Replacements r) {
			}
		});
		assertEquals(2, observedVisible.get().size());
		assertEquals("Lpkg/Keep1;", observedVisible.get().get(0).desc);
		assertEquals("Lpkg/Keep2;", observedVisible.get().get(1).desc);
		assertSame(mixed, method.visibleAnnotations);
	}

	@Test
	void standard_probe_mapping_validates_line_and_fragment_csr_invariants() {
		final byte[] sha = new byte[32];
		final MethodId[] methods = new MethodId[] { new MethodId("m", "()V") };
		final int[] methodOffsets = new int[] { 0, 1 };
		final boolean[] filtered = new boolean[] { false };
		final int[] stdToMethod = new int[] { 0 };

		// Invalid probeLineOffsets length / non-zero start / non-monotonic
		assertThrows(IllegalArgumentException.class,
				() -> new StandardProbeMapping("pkg/C", sha, sha, false, 1,
						methods, methodOffsets, filtered, stdToMethod,
						new int[] { 0 }, new int[0], new String[0], new int[0],
						new int[0], new int[0], true));
		assertThrows(IllegalArgumentException.class,
				() -> new StandardProbeMapping("pkg/C", sha, sha, false, 2,
						methods, new int[] { 0, 2 }, filtered,
						new int[] { 0, 0 }, new int[] { 0, 2, 1 },
						new int[] { 10 }, new String[0], new int[0], new int[0],
						new int[0], true));

		// Invalid fragment arrays: non-empty with no fragment classes
		assertThrows(IllegalArgumentException.class,
				() -> new StandardProbeMapping("pkg/C", sha, sha, false, 1,
						methods, methodOffsets, filtered, stdToMethod,
						new int[] { 0, 0 }, new int[0], new String[0],
						new int[] { 0, 0 }, new int[0], new int[0], true));

		// Empty fragment class name
		assertThrows(IllegalArgumentException.class,
				() -> new StandardProbeMapping("pkg/C", sha, sha, false, 1,
						methods, methodOffsets, filtered, stdToMethod,
						new int[] { 0, 0 }, new int[0], new String[] { "" },
						new int[] { 0, 1 }, new int[] { 0 }, new int[] { 10 },
						true));

		// Negative fragment class index and out-of-range class index
		assertThrows(IllegalArgumentException.class,
				() -> new StandardProbeMapping("pkg/C", sha, sha, false, 1,
						methods, methodOffsets, filtered, stdToMethod,
						new int[] { 0, 0 }, new int[0],
						new String[] { "pkg/F" }, new int[] { 0, 1 },
						new int[] { -1 }, new int[] { 10 }, true));
		assertThrows(IllegalArgumentException.class,
				() -> new StandardProbeMapping("pkg/C", sha, sha, false, 1,
						methods, methodOffsets, filtered, stdToMethod,
						new int[] { 0, 0 }, new int[0],
						new String[] { "pkg/F" }, new int[] { 0, 1 },
						new int[] { 1 }, new int[] { 10 }, true));

		// Negative fragment line rejected; line 0 accepted
		assertThrows(IllegalArgumentException.class,
				() -> new StandardProbeMapping("pkg/C", sha, sha, false, 1,
						methods, methodOffsets, filtered, stdToMethod,
						new int[] { 0, 0 }, new int[0],
						new String[] { "pkg/F" }, new int[] { 0, 1 },
						new int[] { 0 }, new int[] { -1 }, true));
		final StandardProbeMapping validZeroLine = new StandardProbeMapping(
				"pkg/C", sha, sha, false, 1, methods, methodOffsets, filtered,
				stdToMethod, new int[] { 0, 0 }, new int[0],
				new String[] { "pkg/F" }, new int[] { 0, 1 }, new int[] { 0 },
				new int[] { 0 }, true);
		assertEquals(Map.of("pkg/F", Set.of(0)),
				validZeroLine.resolveFragmentsStatic(List.of(0)));

		// Non-monotonic fragment offsets rejected
		assertThrows(IllegalArgumentException.class,
				() -> new StandardProbeMapping("pkg/C", sha, sha, false, 2,
						methods, new int[] { 0, 2 }, filtered,
						new int[] { 0, 0 }, new int[] { 0, 0, 0 }, new int[0],
						new String[] { "pkg/F" }, new int[] { 0, 2, 1 },
						new int[] { 0 }, new int[] { 10 }, true));
	}

	@Test
	void codec_rejects_high_byte_unsupported_version_and_header_size_boundaries() {
		// Version 0x0101 (257) exercises high-byte encoding/decoding in
		// readUnsignedShort
		final byte[] badVersion = new byte[ProbeMappingCodec.HEADER_SIZE];
		System.arraycopy(ProbeMappingCodec.MAGIC, 0, badVersion, 0, 4);
		badVersion[4] = 0x01;
		badVersion[5] = 0x01;
		final ProbeMappingCodec.CodecException ex = assertThrows(
				ProbeMappingCodec.CodecException.class,
				() -> ProbeMappingCodec.decode(badVersion));
		assertEquals(ProbeMappingCodec.FailureKind.UNSUPPORTED_VERSION,
				ex.kind());
		assertTrue(ex.getMessage().contains("257"),
				"Expected version 257 in message, got: " + ex.getMessage());

		// Exactly HEADER_SIZE - 1 bytes -> TRUNCATED
		final byte[] almostHeader = Arrays.copyOf(badVersion,
				ProbeMappingCodec.HEADER_SIZE - 1);
		final ProbeMappingCodec.CodecException truncEx = assertThrows(
				ProbeMappingCodec.CodecException.class,
				() -> ProbeMappingCodec.decode(almostHeader));
		assertEquals(ProbeMappingCodec.FailureKind.TRUNCATED, truncEx.kind());
	}

	private static byte[] generateMethodOnlyInstrumentedClass(
			final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, internalName, null,
				"java/lang/Object", null);
		final MethodVisitor mv = cw.visitMethod(
				Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC
						| Opcodes.ACC_SYNTHETIC,
				InstrSupport.INITMETHOD_NAME, InstrSupport.INITMETHOD_DESC,
				null, null);
		mv.visitCode();
		mv.visitInsn(Opcodes.ACONST_NULL);
		mv.visitInsn(Opcodes.ARETURN);
		mv.visitMaxs(1, 0);
		mv.visitEnd();
		cw.visitAttribute(new org.objectweb.asm.Attribute("TiaCrcPad") {
			@Override
			protected org.objectweb.asm.ByteVector write(
					final ClassWriter classWriter, final byte[] code,
					final int codeLength, final int maxStack,
					final int maxLocals) {
				final org.objectweb.asm.ByteVector bv = new org.objectweb.asm.ByteVector(
						8);
				bv.putByteArray(new byte[8], 0, 8);
				return bv;
			}
		});
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static void updateInt(final MessageDigest md, final int value) {
		md.update((byte) (value >>> 24));
		md.update((byte) (value >>> 16));
		md.update((byte) (value >>> 8));
		md.update((byte) value);
	}

	private static void updateLong(final MessageDigest md, final long value) {
		md.update((byte) (value >>> 56));
		md.update((byte) (value >>> 48));
		md.update((byte) (value >>> 40));
		md.update((byte) (value >>> 32));
		md.update((byte) (value >>> 24));
		md.update((byte) (value >>> 16));
		md.update((byte) (value >>> 8));
		md.update((byte) value);
	}

	private static void updateBytes(final MessageDigest md,
			final byte[] bytes) {
		updateInt(md, bytes.length);
		md.update(bytes);
	}

	private static void updateString(final MessageDigest md,
			final String value) {
		updateBytes(md, value.getBytes(StandardCharsets.UTF_8));
	}

}
