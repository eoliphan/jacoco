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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.internal.data.CRC64;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Direct unit tests for {@link ProbeMappingCodec} verifying exact structural
 * round-trips, compactness, and rejection of truncated, wrong-version,
 * checksum-mismatched and structurally corrupt encodings.
 */
class ProbeMappingCodecTest {

	@Test
	void round_trip_preserves_complete_mapping_across_policies_fragments_and_fallbacks()
			throws Exception {
		final List<byte[]> fixtures = List.of(
				ProbeMappingCacheTest.classBytesOf(
						ProbeMappingCacheTest.EmptyStandardRangeFixture.class),
				ProbeMappingCacheTest.classBytesOf(
						ProbeMappingCacheTest.PopulatedStandardRangeFixture.class),
				ProbeMappingCacheTest.classBytesOf(
						ProbeMappingCacheTest.FilteredMethodsFixture.class),
				ProbeMappingCacheTest.classBytesOf(
						TiaSafeFilterPolicyTest.TiaRecordFixture.class),
				ProbeMappingCacheTest.classBytesOf(
						TiaSafeFilterPolicyTest.TiaEnumFixture.class),
				ProbeMappingCacheTest.classBytesOf(
						TiaSafeFilterPolicyTest.MethodLevelGeneratedFixture.class),
				ProbeMappingCacheTest.classBytesOf(Analyzer.class),
				KotlinInlineFragmentTest.generateMultiClassInlineCaller(
						"org/jacoco/tia/test/CodecMultiInlineCallerKt"),
				KotlinInlineFragmentTest.generateCrossinlineLambdaClass(
						"org/jacoco/tia/test/CodecCrossinlineKt"),
				KotlinInlineFragmentTest.generateGeneratedKotlinInlineCaller(
						"org/jacoco/tia/test/CodecGeneratedInlineKt"),
				generatePackageInfoClass("org/jacoco/tia/test/package-info"),
				generateModuleInfoClass(),
				generateManyMethodsAndLinesClass(
						"org/jacoco/tia/test/ManyMethodsFixture"),
				ProbeMappingCacheTest.generateChainingKotlinWhenStringClass(
						"org/jacoco/tia/test/CodecChainingWhenString"));

		final CacheRuntimeInfo runtimeInfo = CacheRuntimeInfo.current();
		for (final byte[] classBytes : fixtures) {
			final byte[] sha256 = ClassProbeMapBuilder.sha256(classBytes);
			final long classId = CRC64.classId(classBytes);
			for (final FilterPolicy filterPolicy : FilterPolicy.values()) {
				for (final EntryProbePolicy entryPolicy : EntryProbePolicy
						.values()) {
					final ClassProbeMapBuilder.BuildOutcome outcome = ClassProbeMapBuilder
							.build(classBytes, sha256, classId, runtimeInfo,
									filterPolicy, entryPolicy);
					assertTrue(outcome.isSuccess(),
							"Expected build success for " + filterPolicy + "/"
									+ entryPolicy + ": "
									+ outcome.errorDetail());

					final ClassProbeMap original = outcome.map();
					final byte[] encoded = ProbeMappingCodec.encode(original);
					final ClassProbeMap decoded = ProbeMappingCodec
							.decode(encoded);

					assertMapsStructurallyEqual(original, decoded);

					// Re-encoding the decoded mapping must produce identical
					// canonical bytes.
					assertArrayEquals(encoded,
							ProbeMappingCodec.encode(decoded),
							"Non-canonical re-encoding for "
									+ original.key().className());
				}
			}
		}
	}

	@Test
	void encoded_format_is_compact_for_standard_and_large_classes()
			throws Exception {
		final byte[] smallBytes = ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class);
		final ClassProbeMap smallMap = buildMap(smallBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.SELECTIVE);
		final byte[] smallEncoded = ProbeMappingCodec.encode(smallMap);
		assertTrue(smallEncoded.length < 1024,
				"Expected compact encoding (< 1024 bytes) for small fixture, got "
						+ smallEncoded.length);

		final byte[] analyzerBytes = ProbeMappingCacheTest
				.classBytesOf(Analyzer.class);
		final ClassProbeMap analyzerMap = buildMap(analyzerBytes,
				FilterPolicy.STANDARD, EntryProbePolicy.SELECTIVE);
		final byte[] analyzerEncoded = ProbeMappingCodec.encode(analyzerMap);
		assertTrue(analyzerEncoded.length < 6144,
				"Expected compact encoding (< 6144 bytes) for Analyzer, got "
						+ analyzerEncoded.length);
	}

	@Test
	void rejects_null_empty_every_truncation_and_trailing_bytes()
			throws Exception {
		final ClassProbeMap map = buildMap(
				KotlinInlineFragmentTest.generateMultiClassInlineCaller(
						"org/jacoco/tia/test/CodecTruncateKt"),
				FilterPolicy.STANDARD, EntryProbePolicy.SELECTIVE);
		final byte[] encoded = ProbeMappingCodec.encode(map);

		final ProbeMappingCodec.CodecException nullEx = assertThrows(
				ProbeMappingCodec.CodecException.class,
				() -> ProbeMappingCodec.decode(null));
		assertEquals(ProbeMappingCodec.FailureKind.TRUNCATED, nullEx.kind());

		for (int len = 0; len < encoded.length; len++) {
			final byte[] truncated = Arrays.copyOf(encoded, len);
			final ProbeMappingCodec.CodecException ex = assertThrows(
					ProbeMappingCodec.CodecException.class,
					() -> ProbeMappingCodec.decode(truncated),
					"Expected failure for truncated length " + len);
			assertEquals(ProbeMappingCodec.FailureKind.TRUNCATED, ex.kind(),
					"Unexpected failure kind for truncated length " + len);
		}

		final byte[] trailing = Arrays.copyOf(encoded, encoded.length + 1);
		trailing[trailing.length - 1] = 0x42;
		final ProbeMappingCodec.CodecException trailingEx = assertThrows(
				ProbeMappingCodec.CodecException.class,
				() -> ProbeMappingCodec.decode(trailing));
		assertEquals(ProbeMappingCodec.FailureKind.TRUNCATED,
				trailingEx.kind());
	}

	@Test
	void rejects_bad_magic_and_wrong_codec_version() throws Exception {
		final ClassProbeMap map = buildMap(ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class),
				FilterPolicy.STANDARD, EntryProbePolicy.NONE);
		final byte[] encoded = ProbeMappingCodec.encode(map);

		// Bad magic
		final byte[] badMagic = encoded.clone();
		badMagic[0] = 'X';
		final ProbeMappingCodec.CodecException magicEx = assertThrows(
				ProbeMappingCodec.CodecException.class,
				() -> ProbeMappingCodec.decode(badMagic));
		assertEquals(ProbeMappingCodec.FailureKind.INVALID_MAGIC,
				magicEx.kind());

		// Wrong codec versions (even with valid recomputed CRC)
		for (final int badVersion : new int[] { 0,
				ProbeMappingCodec.CODEC_VERSION + 1, 99, 65535 }) {
			final byte[] wrongVer = encoded.clone();
			wrongVer[4] = (byte) (badVersion >>> 8);
			wrongVer[5] = (byte) badVersion;
			recomputeHeaderCrc(wrongVer);
			final ProbeMappingCodec.CodecException verEx = assertThrows(
					ProbeMappingCodec.CodecException.class,
					() -> ProbeMappingCodec.decode(wrongVer),
					"Expected rejection for codec version " + badVersion);
			assertEquals(ProbeMappingCodec.FailureKind.UNSUPPORTED_VERSION,
					verEx.kind());
		}
	}

	@Test
	void detects_single_bit_flip_at_every_byte_position() throws Exception {
		final ClassProbeMap map = buildMap(
				KotlinInlineFragmentTest.generateMultiClassInlineCaller(
						"org/jacoco/tia/test/CodecBitFlipKt"),
				FilterPolicy.TIA_SAFE, EntryProbePolicy.SELECTIVE);
		final byte[] encoded = ProbeMappingCodec.encode(map);

		for (int i = 0; i < encoded.length; i++) {
			final byte[] mutated = encoded.clone();
			mutated[i] ^= 0x01;
			final int index = i;
			assertThrows(ProbeMappingCodec.CodecException.class,
					() -> ProbeMappingCodec.decode(mutated),
					"Expected decode rejection for bit flip at offset "
							+ index);
		}
	}

	@Test
	void rejects_structurally_corrupt_payloads_even_with_valid_crc()
			throws Exception {
		final ClassProbeMap map = buildMap(ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class),
				FilterPolicy.STANDARD, EntryProbePolicy.SELECTIVE);
		final byte[] validEncoded = ProbeMappingCodec.encode(map);
		final byte[] validPayload = Arrays.copyOfRange(validEncoded,
				ProbeMappingCodec.HEADER_SIZE, validEncoded.length);

		// 1. Trailing unread bytes inside payload with valid header length+CRC
		final byte[] extraPayload = Arrays.copyOf(validPayload,
				validPayload.length + 1);
		assertCorrupt(wrapPayloadWithValidCrc(extraPayload));

		// 2. Non-positive formatVersion (0)
		final byte[] zeroFormatVer = validPayload.clone();
		zeroFormatVer[0] = 0;
		assertCorrupt(wrapPayloadWithValidCrc(zeroFormatVer));

		// 3. Overlong non-canonical varint for formatVersion (0x81, 0x00)
		final ByteArrayOutputStream overlong = new ByteArrayOutputStream();
		overlong.write(0x81);
		overlong.write(0x00);
		overlong.write(validPayload, 1, validPayload.length - 1);
		assertCorrupt(wrapPayloadWithValidCrc(overlong.toByteArray()));

		// 4. Overflowing 32-bit varint for formatVersion (5th byte has bit 3)
		final ByteArrayOutputStream overflow = new ByteArrayOutputStream();
		overflow.write(new byte[] { (byte) 0x80, (byte) 0x80, (byte) 0x80,
				(byte) 0x80, 0x08 });
		overflow.write(validPayload, 1, validPayload.length - 1);
		assertCorrupt(wrapPayloadWithValidCrc(overflow.toByteArray()));

		// 5. Malformed UTF-8 sequence in jacocoVersion
		final ByteArrayOutputStream badUtf8 = new ByteArrayOutputStream();
		badUtf8.write(1); // formatVersion = 1
		badUtf8.write(2); // string byte len = 2
		badUtf8.write(0xFF);
		badUtf8.write(0xFE);
		assertCorrupt(wrapPayloadWithValidCrc(badUtf8.toByteArray()));

		// 6. Unknown filter policy code
		assertCorrupt(wrapPayloadWithValidCrc(buildMinimalCustomPayload(1, "1",
				"c", "a", 2, 0, "C", 0, 1, "fp", 0x02, 0, 0, new byte[0])));

		// 7. Unknown entry probe policy code
		assertCorrupt(wrapPayloadWithValidCrc(buildMinimalCustomPayload(1, "1",
				"c", "a", 0, 9, "C", 0, 1, "fp", 0x02, 0, 0, new byte[0])));

		// 8. Blank jacocoVersion
		assertCorrupt(wrapPayloadWithValidCrc(buildMinimalCustomPayload(1, "  ",
				"c", "a", 0, 0, "C", 0, 1, "fp", 0x02, 0, 0, new byte[0])));

		// 9. Empty className
		assertCorrupt(wrapPayloadWithValidCrc(buildMinimalCustomPayload(1, "1",
				"c", "a", 0, 0, "", 0, 1, "fp", 0x02, 0, 0, new byte[0])));

		// 10. Non-positive fingerprint version
		assertCorrupt(wrapPayloadWithValidCrc(buildMinimalCustomPayload(1, "1",
				"c", "a", 0, 0, "C", 0, 0, "fp", 0x02, 0, 0, new byte[0])));

		// 11. Unknown flag bits (0x08)
		assertCorrupt(wrapPayloadWithValidCrc(buildMinimalCustomPayload(1, "1",
				"c", "a", 0, 0, "C", 0, 1, "fp", 0x0A, 0, 0, new byte[0])));

		// 12. Fragment flag set while staticMappingSupported is false (0x04)
		assertCorrupt(wrapPayloadWithValidCrc(buildMinimalCustomPayload(1, "1",
				"c", "a", 0, 0, "C", 0, 1, "fp", 0x04, 0, 0, new byte[0])));

		// 13. standardProbeCount > probeCount
		assertCorrupt(wrapPayloadWithValidCrc(buildMinimalCustomPayload(1, "1",
				"c", "a", 0, 0, "C", 1, 1, "fp", 0x02, 2, 0, new byte[0])));

		// 14. NONE entry policy with tail probes (probeCount=2, stdCount=1)
		assertCorrupt(wrapPayloadWithValidCrc(buildMinimalCustomPayload(1, "1",
				"c", "a", 0, 0, "C", 2, 1, "fp", 0x02, 1, 0, new byte[0])));

		// 15. Huge declared methodCount (OOM bomb protection)
		assertCorrupt(wrapPayloadWithValidCrc(
				buildMinimalCustomPayload(1, "1", "c", "a", 0, 0, "C", 0, 1,
						"fp", 0x02, 0, 1_000_000_000, new byte[0])));

		// 16. Non-zero trailing padding bits in filteredMethods bitset (1
		// method -> bits 1..7 must be 0)
		final ByteArrayOutputStream badPadding = new ByteArrayOutputStream();
		writeVarInt(badPadding, 1);
		badPadding.write('m');
		writeVarInt(badPadding, 3);
		badPadding.write("()V".getBytes(StandardCharsets.UTF_8));
		writeVarInt(badPadding, 0); // offset delta
		badPadding.write(0x80); // invalid padding bit 7
		assertCorrupt(wrapPayloadWithValidCrc(
				buildMinimalCustomPayload(1, "1", "c", "a", 0, 0, "C", 0, 1,
						"fp", 0x02, 0, 1, badPadding.toByteArray())));

		// 17. Out-of-bounds tailProbeToMethod index
		final ByteArrayOutputStream badTail = new ByteArrayOutputStream();
		writeVarInt(badTail, 1);
		badTail.write('m');
		writeVarInt(badTail, 3);
		badTail.write("()V".getBytes(StandardCharsets.UTF_8));
		writeVarInt(badTail, 0); // offset delta
		badTail.write(0x00); // filteredMethods
		writeVarInt(badTail, 5); // tail method index 5 >= methodCount 1
		assertCorrupt(wrapPayloadWithValidCrc(
				buildMinimalCustomPayload(1, "1", "c", "a", 0, 1, "C", 1, 1,
						"fp", 0x02, 0, 1, badTail.toByteArray())));

		// 18. hasFragments=true with fragmentClassCount=0
		final ByteArrayOutputStream zeroFragClass = new ByteArrayOutputStream();
		writeVarInt(zeroFragClass, 0); // fragmentClassCount = 0
		assertCorrupt(wrapPayloadWithValidCrc(
				buildMinimalCustomPayload(1, "1", "c", "a", 0, 0, "C", 0, 1,
						"fp", 0x06, 0, 0, zeroFragClass.toByteArray())));

		// 19. standardProbeToMethod pointing outside methodProbeOffsets range
		final ByteArrayOutputStream badProbeToMethod = new ByteArrayOutputStream();
		// Method 0: 1 probe [0, 1), Method 1: 0 probes [1, 1)
		writeVarInt(badProbeToMethod, 1);
		badProbeToMethod.write('a');
		writeVarInt(badProbeToMethod, 3);
		badProbeToMethod.write("()V".getBytes(StandardCharsets.UTF_8));
		writeVarInt(badProbeToMethod, 1);
		badProbeToMethod.write('b');
		writeVarInt(badProbeToMethod, 3);
		badProbeToMethod.write("()V".getBytes(StandardCharsets.UTF_8));
		writeVarInt(badProbeToMethod, 1); // m0 delta
		writeVarInt(badProbeToMethod, 0); // m1 delta
		badProbeToMethod.write(0x00); // filteredMethods
		writeVarInt(badProbeToMethod, 2); // probe 0 -> methodIndex 1 (out of
											// [1, 1))
		writeVarInt(badProbeToMethod, 0); // line count for probe 0
		assertCorrupt(wrapPayloadWithValidCrc(
				buildMinimalCustomPayload(1, "1", "c", "a", 0, 0, "C", 1, 1,
						"fp", 0x02, 1, 2, badProbeToMethod.toByteArray())));
	}

	@Test
	void header_checksum_covers_header_prefix_and_handles_max_varint_values()
			throws Exception {
		// Verify five-byte varint boundary (Integer.MAX_VALUE) round-trips
		// cleanly.
		final byte[] classBytes = ProbeMappingCacheTest.classBytesOf(
				ProbeMappingCacheTest.PopulatedStandardRangeFixture.class);
		final CacheRuntimeInfo maxVerRuntime = new CacheRuntimeInfo(
				Integer.MAX_VALUE, "0.8.17", "deadbeef", "9.11.1");
		final ClassProbeMapBuilder.BuildOutcome outcome = ClassProbeMapBuilder
				.build(classBytes, ClassProbeMapBuilder.sha256(classBytes),
						CRC64.classId(classBytes), maxVerRuntime,
						FilterPolicy.STANDARD, EntryProbePolicy.NONE);
		assertTrue(outcome.isSuccess());
		final byte[] encoded = ProbeMappingCodec.encode(outcome.map());
		final ClassProbeMap decoded = ProbeMappingCodec.decode(encoded);
		assertMapsStructurallyEqual(outcome.map(), decoded);
		assertEquals(Integer.MAX_VALUE, decoded.key().formatVersion());

		// Verify CRC covers header prefix bytes 0..9 as well as payload.
		final int baseCrc = ProbeMappingCodec.computeChecksum(encoded,
				ProbeMappingCodec.HEADER_SIZE,
				encoded.length - ProbeMappingCodec.HEADER_SIZE);
		for (int i = 0; i < 10; i++) {
			final byte[] mutatedHeader = encoded.clone();
			mutatedHeader[i] ^= 0x01;
			final int mutatedCrc = ProbeMappingCodec.computeChecksum(
					mutatedHeader, ProbeMappingCodec.HEADER_SIZE,
					mutatedHeader.length - ProbeMappingCodec.HEADER_SIZE);
			assertTrue(baseCrc != mutatedCrc,
					"Checksum did not cover header byte " + i);
		}
	}

	private static void assertCorrupt(final byte[] bytes) {
		final ProbeMappingCodec.CodecException ex = assertThrows(
				ProbeMappingCodec.CodecException.class,
				() -> ProbeMappingCodec.decode(bytes));
		assertTrue(
				ex.kind() == ProbeMappingCodec.FailureKind.CORRUPT_PAYLOAD
						|| ex.kind() == ProbeMappingCodec.FailureKind.TRUNCATED,
				"Unexpected failure kind: " + ex.kind() + " (" + ex.getMessage()
						+ ")");
	}

	static void assertMapsStructurallyEqual(final ClassProbeMap expected,
			final ClassProbeMap actual) {
		assertEquals(expected.key(), actual.key());
		assertArrayEquals(expected.tailProbeToMethod(),
				actual.tailProbeToMethod());

		final StandardProbeMapping expStd = expected.standardMapping();
		final StandardProbeMapping actStd = actual.standardMapping();
		assertArrayEquals(expStd.classBytesSha256(), actStd.classBytesSha256());
		assertArrayEquals(expStd.standardPrefixSha256(),
				actStd.standardPrefixSha256());
		assertEquals(expStd.skippedByAnalyzer(), actStd.skippedByAnalyzer());
		assertEquals(expStd.standardProbeCount(), actStd.standardProbeCount());
		assertArrayEquals(expStd.methods(), actStd.methods());
		assertArrayEquals(expStd.methodProbeOffsets(),
				actStd.methodProbeOffsets());
		assertArrayEquals(expStd.filteredMethods(), actStd.filteredMethods());
		assertEquals(expStd.staticMappingSupported(),
				actStd.staticMappingSupported());
		assertArrayEquals(expStd.standardProbeToMethod(),
				actStd.standardProbeToMethod());
		assertArrayEquals(expStd.probeLineOffsets(), actStd.probeLineOffsets());
		assertArrayEquals(expStd.probeLines(), actStd.probeLines());
		assertArrayEquals(expStd.fragmentClassNames(),
				actStd.fragmentClassNames());
		assertArrayEquals(expStd.probeFragmentOffsets(),
				actStd.probeFragmentOffsets());
		assertArrayEquals(expStd.probeFragmentClassIndices(),
				actStd.probeFragmentClassIndices());
		assertArrayEquals(expStd.probeFragmentLines(),
				actStd.probeFragmentLines());
	}

	private static ClassProbeMap buildMap(final byte[] classBytes,
			final FilterPolicy filterPolicy,
			final EntryProbePolicy entryPolicy) {
		final ClassProbeMapBuilder.BuildOutcome outcome = ClassProbeMapBuilder
				.build(classBytes, ClassProbeMapBuilder.sha256(classBytes),
						CRC64.classId(classBytes), CacheRuntimeInfo.current(),
						filterPolicy, entryPolicy);
		assertTrue(outcome.isSuccess(), outcome.errorDetail());
		return outcome.map();
	}

	static void recomputeHeaderCrc(final byte[] encoded) {
		final int payloadLength = encoded.length
				- ProbeMappingCodec.HEADER_SIZE;
		final int crc = ProbeMappingCodec.computeChecksum(encoded,
				ProbeMappingCodec.HEADER_SIZE, payloadLength);
		encoded[10] = (byte) (crc >>> 24);
		encoded[11] = (byte) (crc >>> 16);
		encoded[12] = (byte) (crc >>> 8);
		encoded[13] = (byte) crc;
	}

	static byte[] wrapPayloadWithValidCrc(final byte[] payload) {
		final byte[] result = new byte[ProbeMappingCodec.HEADER_SIZE
				+ payload.length];
		System.arraycopy(ProbeMappingCodec.MAGIC, 0, result, 0, 4);
		result[4] = (byte) (ProbeMappingCodec.CODEC_VERSION >>> 8);
		result[5] = (byte) ProbeMappingCodec.CODEC_VERSION;
		result[6] = (byte) (payload.length >>> 24);
		result[7] = (byte) (payload.length >>> 16);
		result[8] = (byte) (payload.length >>> 8);
		result[9] = (byte) payload.length;
		System.arraycopy(payload, 0, result, ProbeMappingCodec.HEADER_SIZE,
				payload.length);
		recomputeHeaderCrc(result);
		return result;
	}

	private static byte[] buildMinimalCustomPayload(final int formatVersion,
			final String jacocoVersion, final String jacocoCommit,
			final String asmVersion, final int filterCode, final int entryCode,
			final String className, final int probeCount, final int fpVersion,
			final String fpValue, final int flags, final int standardProbeCount,
			final int methodCount, final byte[] suffix) throws IOException {
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		writeVarInt(out, formatVersion);
		writeString(out, jacocoVersion);
		writeString(out, jacocoCommit);
		writeString(out, asmVersion);
		out.write(filterCode);
		out.write(entryCode);
		out.write(new byte[8]); // classId
		writeString(out, className);
		writeVarInt(out, probeCount);
		writeVarInt(out, fpVersion);
		writeString(out, fpValue);
		out.write(new byte[32]); // classBytesSha256
		out.write(new byte[32]); // standardPrefixSha256
		out.write(flags);
		writeVarInt(out, standardProbeCount);
		writeVarInt(out, methodCount);
		out.write(suffix);
		return out.toByteArray();
	}

	private static void writeVarInt(final ByteArrayOutputStream out,
			final int value) {
		int remaining = value;
		while ((remaining & ~0x7F) != 0) {
			out.write((remaining & 0x7F) | 0x80);
			remaining >>>= 7;
		}
		out.write(remaining);
	}

	private static void writeString(final ByteArrayOutputStream out,
			final String value) throws IOException {
		final byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
		writeVarInt(out, utf8.length);
		out.write(utf8);
	}

	static byte[] generateModuleInfoClass() {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V9, Opcodes.ACC_MODULE, "module-info", null, null,
				null);
		cw.visitModule("org.jacoco.tia.sample", 0, "1.0").visitEnd();
		cw.visitEnd();
		return cw.toByteArray();
	}

	static byte[] generatePackageInfoClass(final String internalName) {
		final ClassWriter cw = new ClassWriter(0);
		cw.visit(Opcodes.V21,
				Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE
						| Opcodes.ACC_SYNTHETIC,
				internalName, null, "java/lang/Object", null);
		cw.visitEnd();
		return cw.toByteArray();
	}

	private static byte[] generateManyMethodsAndLinesClass(
			final String internalName) {
		final ClassWriter cw = new ClassWriter(
				ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("ManyMethodsFixture.java", null);

		// 11 methods (> 8 methods so bit-packed filteredMethods spans 2 bytes
		// with padding bits), plus > 130 lines and branches so multi-byte
		// varints are exercised.
		for (int m = 0; m < 11; m++) {
			final MethodVisitor mv = cw.visitMethod(
					Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "m" + m, "(I)I",
					null, null);
			mv.visitCode();
			final Label l0 = new Label();
			final Label l1 = new Label();
			final Label l2 = new Label();
			mv.visitLabel(l0);
			mv.visitLineNumber(200 + m * 20, l0);
			mv.visitVarInsn(Opcodes.ILOAD, 0);
			mv.visitJumpInsn(Opcodes.IFLE, l1);
			mv.visitLabel(l2);
			mv.visitLineNumber(205 + m * 20, l2);
			mv.visitVarInsn(Opcodes.ILOAD, 0);
			mv.visitInsn(Opcodes.ICONST_1);
			mv.visitInsn(Opcodes.IADD);
			mv.visitInsn(Opcodes.IRETURN);
			mv.visitLabel(l1);
			mv.visitLineNumber(210 + m * 20, l1);
			mv.visitInsn(Opcodes.ICONST_0);
			mv.visitInsn(Opcodes.IRETURN);
			mv.visitMaxs(0, 0);
			mv.visitEnd();
		}
		cw.visitEnd();
		return cw.toByteArray();
	}

}
