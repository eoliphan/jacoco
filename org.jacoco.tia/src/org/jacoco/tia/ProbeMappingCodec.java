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

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.zip.CRC32C;

/**
 * Compact, versioned binary codec for persisting complete {@link ClassProbeMap}
 * entries on disk.
 * <p>
 * Binary container layout:
 * <ul>
 * <li>Bytes {@code 0..3}: magic {@code "JTPM"}</li>
 * <li>Bytes {@code 4..5}: unsigned 16-bit big-endian codec version</li>
 * <li>Bytes {@code 6..9}: 32-bit big-endian payload byte length</li>
 * <li>Bytes {@code 10..13}: 32-bit big-endian CRC-32C checksum covering bytes
 * {@code 0..9} and the payload</li>
 * <li>Bytes {@code 14..14+payloadLength-1}: compact payload containing the full
 * 10-component {@link ProbeMappingKey}, SHA-256 digests, flags, methods,
 * delta-encoded method offsets, bit-packed filter flags, tail entry-probe
 * index, and (when static mapping is supported) standard probe-to-method index,
 * delta-encoded CSR line index and CSR Kotlin inline fragment index.</li>
 * </ul>
 */
final class ProbeMappingCodec {

	static final byte[] MAGIC = new byte[] { 'J', 'T', 'P', 'M' };
	static final int CODEC_VERSION = 1;
	static final int HEADER_SIZE = 14;
	static final int SHA256_LENGTH = 32;

	private static final int FLAG_SKIPPED_BY_ANALYZER = 0x01;
	private static final int FLAG_STATIC_MAPPING_SUPPORTED = 0x02;
	private static final int FLAG_HAS_FRAGMENTS = 0x04;
	private static final int ALLOWED_FLAGS_MASK = FLAG_SKIPPED_BY_ANALYZER
			| FLAG_STATIC_MAPPING_SUPPORTED | FLAG_HAS_FRAGMENTS;

	private static final int FILTER_STANDARD = 0;
	private static final int FILTER_TIA_SAFE = 1;

	private static final int ENTRY_NONE = 0;
	private static final int ENTRY_SELECTIVE = 1;

	private ProbeMappingCodec() {
	}

	/**
	 * Classification of binary codec decode failures.
	 */
	enum FailureKind {
		TRUNCATED, INVALID_MAGIC, UNSUPPORTED_VERSION, CHECKSUM_MISMATCH, CORRUPT_PAYLOAD
	}

	/**
	 * Exception thrown when encoded bytes fail header, version, checksum, or
	 * structural validation.
	 */
	static final class CodecException extends Exception {
		private static final long serialVersionUID = 1L;
		private final FailureKind kind;

		CodecException(final FailureKind kind, final String message) {
			super(message);
			this.kind = Objects.requireNonNull(kind, "kind must not be null");
		}

		FailureKind kind() {
			return kind;
		}
	}

	static byte[] encode(final ClassProbeMap map) {
		Objects.requireNonNull(map, "map must not be null");
		final ProbeMappingKey key = map.key();
		final StandardProbeMapping std = map.standardMapping();
		final int[] tail = map.tailProbeToMethod();

		final byte[] classBytesSha256 = std.classBytesSha256();
		final byte[] standardPrefixSha256 = std.standardPrefixSha256();
		if (classBytesSha256.length != SHA256_LENGTH
				|| standardPrefixSha256.length != SHA256_LENGTH) {
			throw new IllegalArgumentException(
					"Expected 32-byte SHA-256 digests for " + key.className());
		}

		final Writer out = new Writer(512);

		// 10-component ProbeMappingKey
		out.writeUnsignedVarInt(key.formatVersion());
		out.writeString(key.jacocoVersion());
		out.writeString(key.jacocoCommit());
		out.writeString(key.asmVersion());
		out.writeByte(encodeFilterPolicy(key.filterPolicy()));
		out.writeByte(encodeEntryProbePolicy(key.entryProbePolicy()));
		out.writeLong(key.classId());
		out.writeString(key.className());
		out.writeUnsignedVarInt(key.probeCount());
		out.writeUnsignedVarInt(key.layoutFingerprint().version());
		out.writeString(key.layoutFingerprint().value());

		// Digests
		out.writeRawBytes(classBytesSha256);
		out.writeRawBytes(standardPrefixSha256);

		// Flags
		final boolean staticSupported = std.staticMappingSupported();
		final String[] fragmentClassNames = std.fragmentClassNames();
		final boolean hasFragments = staticSupported
				&& fragmentClassNames.length > 0;
		int flags = 0;
		if (std.skippedByAnalyzer()) {
			flags |= FLAG_SKIPPED_BY_ANALYZER;
		}
		if (staticSupported) {
			flags |= FLAG_STATIC_MAPPING_SUPPORTED;
		}
		if (hasFragments) {
			flags |= FLAG_HAS_FRAGMENTS;
		}
		out.writeByte(flags);

		// Standard probe count and methods
		final int standardProbeCount = std.standardProbeCount();
		out.writeUnsignedVarInt(standardProbeCount);

		final MethodId[] methods = std.methods();
		final int methodCount = methods.length;
		out.writeUnsignedVarInt(methodCount);
		for (final MethodId method : methods) {
			out.writeString(method.name());
			out.writeString(method.descriptor());
		}

		// Delta-encoded methodProbeOffsets
		final int[] methodProbeOffsets = std.methodProbeOffsets();
		if (methodProbeOffsets.length != methodCount + 1
				|| methodProbeOffsets[0] != 0
				|| methodProbeOffsets[methodCount] != standardProbeCount) {
			throw new IllegalArgumentException(
					"Inconsistent methodProbeOffsets for " + key.className());
		}
		for (int m = 0; m < methodCount; m++) {
			final int delta = methodProbeOffsets[m + 1] - methodProbeOffsets[m];
			if (delta < 0) {
				throw new IllegalArgumentException(
						"Non-monotonic methodProbeOffsets for "
								+ key.className());
			}
			out.writeUnsignedVarInt(delta);
		}

		// Bit-packed filteredMethods
		final boolean[] filteredMethods = std.filteredMethods();
		final int packedFilterBytes = (methodCount + 7) >>> 3;
		for (int byteIdx = 0; byteIdx < packedFilterBytes; byteIdx++) {
			int packed = 0;
			final int base = byteIdx << 3;
			final int limit = Math.min(8, methodCount - base);
			for (int bit = 0; bit < limit; bit++) {
				if (filteredMethods[base + bit]) {
					packed |= (1 << bit);
				}
			}
			out.writeByte(packed);
		}

		// Tail entry-probe index
		for (final int methodIndex : tail) {
			out.writeUnsignedVarInt(methodIndex);
		}

		// Static standard mapping tables (omitted when staticMappingSupported
		// is false)
		if (staticSupported) {
			final int[] standardProbeToMethod = std.standardProbeToMethod();
			for (int p = 0; p < standardProbeCount; p++) {
				final int methodIndex = standardProbeToMethod[p];
				if (methodIndex < -1 || methodIndex >= methodCount) {
					throw new IllegalArgumentException(
							"Invalid standardProbeToMethod[" + p + "]="
									+ methodIndex + " for " + key.className());
				}
				out.writeUnsignedVarInt(methodIndex + 1);
			}

			// Delta-encoded CSR probe-to-line index
			final int[] probeLineOffsets = std.probeLineOffsets();
			final int[] probeLines = std.probeLines();
			for (int p = 0; p < standardProbeCount; p++) {
				final int start = probeLineOffsets[p];
				final int end = probeLineOffsets[p + 1];
				final int count = end - start;
				out.writeUnsignedVarInt(count);
				if (count > 0) {
					int prev = probeLines[start];
					if (prev < 0) {
						throw new IllegalArgumentException(
								"Negative line number " + prev + " for "
										+ key.className());
					}
					out.writeUnsignedVarInt(prev);
					for (int i = start + 1; i < end; i++) {
						final int current = probeLines[i];
						if (current <= prev) {
							throw new IllegalArgumentException(
									"Non-increasing probe lines for "
											+ key.className());
						}
						out.writeUnsignedVarInt(current - prev - 1);
						prev = current;
					}
				}
			}

			// CSR Kotlin inline fragment index
			if (hasFragments) {
				out.writeUnsignedVarInt(fragmentClassNames.length);
				for (final String fragClass : fragmentClassNames) {
					out.writeString(fragClass);
				}
				final int[] probeFragmentOffsets = std.probeFragmentOffsets();
				final int[] probeFragmentClassIndices = std
						.probeFragmentClassIndices();
				final int[] probeFragmentLines = std.probeFragmentLines();
				for (int p = 0; p < standardProbeCount; p++) {
					final int start = probeFragmentOffsets[p];
					final int end = probeFragmentOffsets[p + 1];
					out.writeUnsignedVarInt(end - start);
					for (int i = start; i < end; i++) {
						out.writeUnsignedVarInt(probeFragmentClassIndices[i]);
						out.writeUnsignedVarInt(probeFragmentLines[i]);
					}
				}
			}
		}

		final byte[] payload = out.toByteArray();
		final byte[] result = new byte[HEADER_SIZE + payload.length];
		System.arraycopy(MAGIC, 0, result, 0, 4);
		writeUnsignedShort(result, 4, CODEC_VERSION);
		writeInt(result, 6, payload.length);
		System.arraycopy(payload, 0, result, HEADER_SIZE, payload.length);
		final int checksum = computeChecksum(result, HEADER_SIZE,
				payload.length);
		writeInt(result, 10, checksum);
		return result;
	}

	static ClassProbeMap decode(final byte[] bytes) throws CodecException {
		if (bytes == null || bytes.length < HEADER_SIZE) {
			throw new CodecException(FailureKind.TRUNCATED,
					"Encoded mapping is shorter than header size ("
							+ (bytes == null ? 0 : bytes.length) + " < "
							+ HEADER_SIZE + ")");
		}
		for (int i = 0; i < 4; i++) {
			if (bytes[i] != MAGIC[i]) {
				throw new CodecException(FailureKind.INVALID_MAGIC,
						"Invalid probe mapping magic header");
			}
		}
		final int version = readUnsignedShort(bytes, 4);
		if (version != CODEC_VERSION) {
			throw new CodecException(FailureKind.UNSUPPORTED_VERSION,
					"Unsupported probe mapping codec version " + version
							+ " (expected " + CODEC_VERSION + ")");
		}
		final int payloadLength = readInt(bytes, 6);
		if (payloadLength < 0 || bytes.length - HEADER_SIZE != payloadLength) {
			throw new CodecException(FailureKind.TRUNCATED,
					"Encoded payload length " + payloadLength
							+ " does not match actual length "
							+ (bytes.length - HEADER_SIZE));
		}
		final int expectedChecksum = readInt(bytes, 10);
		final int actualChecksum = computeChecksum(bytes, HEADER_SIZE,
				payloadLength);
		if (expectedChecksum != actualChecksum) {
			throw new CodecException(FailureKind.CHECKSUM_MISMATCH,
					"Probe mapping checksum mismatch");
		}

		final Reader in = new Reader(bytes, HEADER_SIZE,
				HEADER_SIZE + payloadLength);

		// 10-component ProbeMappingKey
		final int formatVersion = in.readUnsignedVarInt();
		if (formatVersion <= 0) {
			throw corrupt("Non-positive formatVersion: " + formatVersion);
		}
		final String jacocoVersion = in.readNonBlankString("jacocoVersion");
		final String jacocoCommit = in.readNonBlankString("jacocoCommit");
		final String asmVersion = in.readNonBlankString("asmVersion");
		final FilterPolicy filterPolicy = decodeFilterPolicy(in.readByte());
		final EntryProbePolicy entryProbePolicy = decodeEntryProbePolicy(
				in.readByte());
		final long classId = in.readLong();
		final String className = in.readNonEmptyString("className");
		final int probeCount = in.readUnsignedVarInt();
		final int fingerprintVersion = in.readUnsignedVarInt();
		if (fingerprintVersion <= 0) {
			throw corrupt("Non-positive layout fingerprint version: "
					+ fingerprintVersion);
		}
		final String fingerprintValue = in
				.readNonBlankString("layoutFingerprint.value");

		final ProbeLayoutFingerprint fingerprint = new ProbeLayoutFingerprint(
				fingerprintVersion, fingerprintValue);
		final ProbeMappingKey key = new ProbeMappingKey(formatVersion,
				jacocoVersion, jacocoCommit, asmVersion, filterPolicy,
				entryProbePolicy, classId, className, probeCount, fingerprint);

		// Digests
		final byte[] classBytesSha256 = in.readFixedBytes(SHA256_LENGTH);
		final byte[] standardPrefixSha256 = in.readFixedBytes(SHA256_LENGTH);

		// Flags
		final int flags = in.readByte();
		if ((flags & ~ALLOWED_FLAGS_MASK) != 0) {
			throw corrupt("Unknown flags in probe mapping: 0x"
					+ Integer.toHexString(flags));
		}
		final boolean skippedByAnalyzer = (flags
				& FLAG_SKIPPED_BY_ANALYZER) != 0;
		final boolean staticSupported = (flags
				& FLAG_STATIC_MAPPING_SUPPORTED) != 0;
		final boolean hasFragments = (flags & FLAG_HAS_FRAGMENTS) != 0;
		if (hasFragments && !staticSupported) {
			throw corrupt(
					"Fragment flag set while staticMappingSupported is false");
		}

		// Standard probe count and methods
		final int standardProbeCount = in.readUnsignedVarInt();
		if (standardProbeCount > probeCount) {
			throw corrupt("standardProbeCount " + standardProbeCount
					+ " exceeds probeCount " + probeCount);
		}
		final int tailCount = probeCount - standardProbeCount;
		if (entryProbePolicy == EntryProbePolicy.NONE && tailCount > 0) {
			throw corrupt(
					"Standard-only layout contains tail probes: " + tailCount);
		}

		final int methodCount = in.readUnsignedVarInt();
		// Each method needs at least 2 bytes (empty name + empty desc) + 1 byte
		// offset delta.
		if (methodCount > in.remaining() / 3) {
			throw corrupt("Declared methodCount " + methodCount
					+ " exceeds remaining payload bytes");
		}
		final MethodId[] methods = new MethodId[methodCount];
		for (int m = 0; m < methodCount; m++) {
			final String name = in.readString();
			final String desc = in.readString();
			methods[m] = new MethodId(name, desc);
		}

		// Delta-encoded methodProbeOffsets
		final int[] methodProbeOffsets = new int[methodCount + 1];
		methodProbeOffsets[0] = 0;
		for (int m = 0; m < methodCount; m++) {
			final int delta = in.readUnsignedVarInt();
			if (delta > standardProbeCount - methodProbeOffsets[m]) {
				throw corrupt("methodProbeOffsets exceeds standardProbeCount");
			}
			methodProbeOffsets[m + 1] = methodProbeOffsets[m] + delta;
		}
		if (methodProbeOffsets[methodCount] != standardProbeCount) {
			throw corrupt(
					"Final methodProbeOffset " + methodProbeOffsets[methodCount]
							+ " does not match standardProbeCount "
							+ standardProbeCount);
		}

		// Bit-packed filteredMethods
		final boolean[] filteredMethods = new boolean[methodCount];
		final int packedFilterBytes = (methodCount + 7) >>> 3;
		if (packedFilterBytes > in.remaining()) {
			throw corrupt("Truncated filteredMethods bitset");
		}
		for (int byteIdx = 0; byteIdx < packedFilterBytes; byteIdx++) {
			final int packed = in.readByte();
			final int base = byteIdx << 3;
			final int limit = Math.min(8, methodCount - base);
			for (int bit = 0; bit < limit; bit++) {
				filteredMethods[base + bit] = ((packed >>> bit) & 1) != 0;
			}
			if (limit < 8 && (packed >>> limit) != 0) {
				throw corrupt("Non-zero padding bits in filteredMethods");
			}
		}

		// Tail entry-probe index
		if (tailCount > in.remaining()) {
			throw corrupt("Declared tailCount " + tailCount
					+ " exceeds remaining payload bytes");
		}
		final int[] tailProbeToMethod = tailCount == 0
				? ClassProbeMap.EMPTY_INTS
				: new int[tailCount];
		for (int t = 0; t < tailCount; t++) {
			final int methodIndex = in.readUnsignedVarInt();
			if (methodIndex >= methodCount) {
				throw corrupt("Tail probe method index " + methodIndex
						+ " out of bounds [0, " + methodCount + ")");
			}
			tailProbeToMethod[t] = methodIndex;
		}

		// Static standard mapping tables
		final int[] standardProbeToMethod;
		final int[] probeLineOffsets;
		final int[] probeLines;
		final String[] fragmentClassNames;
		final int[] probeFragmentOffsets;
		final int[] probeFragmentClassIndices;
		final int[] probeFragmentLines;
		if (staticSupported) {
			// Each standard probe needs at least 1 byte for
			// standardProbeToMethod and 1 byte for its CSR line count.
			if (standardProbeCount > in.remaining() / 2) {
				throw corrupt(
						"Declared standardProbeCount " + standardProbeCount
								+ " exceeds remaining payload bytes");
			}
			standardProbeToMethod = standardProbeCount == 0
					? ClassProbeMap.EMPTY_INTS
					: new int[standardProbeCount];
			for (int p = 0; p < standardProbeCount; p++) {
				final int encoded = in.readUnsignedVarInt();
				if (encoded > methodCount) {
					throw corrupt("standardProbeToMethod entry " + encoded
							+ " out of bounds for methodCount " + methodCount);
				}
				final int methodIndex = encoded - 1;
				if (methodIndex >= 0 && (p < methodProbeOffsets[methodIndex]
						|| p >= methodProbeOffsets[methodIndex + 1])) {
					throw corrupt(
							"standardProbeToMethod[" + p + "]=" + methodIndex
									+ " does not match methodProbeOffsets");
				}
				standardProbeToMethod[p] = methodIndex;
			}

			probeLineOffsets = new int[standardProbeCount + 1];
			final IntAccumulator linesAcc = new IntAccumulator();
			for (int p = 0; p < standardProbeCount; p++) {
				final int count = in.readUnsignedVarInt();
				if (count > in.remaining()) {
					throw corrupt("CSR line bucket count " + count
							+ " exceeds remaining payload bytes");
				}
				if (count > 0) {
					int line = in.readUnsignedVarInt();
					linesAcc.add(line);
					for (int i = 1; i < count; i++) {
						final int delta = in.readUnsignedVarInt();
						if (line > Integer.MAX_VALUE - 1 - delta) {
							throw corrupt("CSR line delta overflow");
						}
						line = line + 1 + delta;
						linesAcc.add(line);
					}
				}
				probeLineOffsets[p + 1] = linesAcc.size();
			}
			probeLines = linesAcc.toArray();

			if (hasFragments) {
				final int fragmentClassCount = in.readUnsignedVarInt();
				if (fragmentClassCount <= 0
						|| fragmentClassCount > in.remaining() / 2) {
					throw corrupt(
							"Invalid fragmentClassCount " + fragmentClassCount);
				}
				fragmentClassNames = new String[fragmentClassCount];
				for (int c = 0; c < fragmentClassCount; c++) {
					fragmentClassNames[c] = in
							.readNonEmptyString("fragmentClassName");
				}
				if (standardProbeCount > in.remaining()) {
					throw corrupt(
							"Truncated CSR fragment offsets for standardProbeCount "
									+ standardProbeCount);
				}
				probeFragmentOffsets = new int[standardProbeCount + 1];
				final IntAccumulator fragClassAcc = new IntAccumulator();
				final IntAccumulator fragLineAcc = new IntAccumulator();
				for (int p = 0; p < standardProbeCount; p++) {
					final int count = in.readUnsignedVarInt();
					if (count > in.remaining() / 2) {
						throw corrupt("CSR fragment bucket count " + count
								+ " exceeds remaining payload bytes");
					}
					for (int i = 0; i < count; i++) {
						final int classIdx = in.readUnsignedVarInt();
						if (classIdx >= fragmentClassCount) {
							throw corrupt("Out-of-range fragment class index "
									+ classIdx);
						}
						final int line = in.readUnsignedVarInt();
						fragClassAcc.add(classIdx);
						fragLineAcc.add(line);
					}
					probeFragmentOffsets[p + 1] = fragLineAcc.size();
				}
				probeFragmentClassIndices = fragClassAcc.toArray();
				probeFragmentLines = fragLineAcc.toArray();
			} else {
				fragmentClassNames = ClassProbeMap.EMPTY_STRINGS;
				probeFragmentOffsets = ClassProbeMap.EMPTY_INTS;
				probeFragmentClassIndices = ClassProbeMap.EMPTY_INTS;
				probeFragmentLines = ClassProbeMap.EMPTY_INTS;
			}
		} else {
			standardProbeToMethod = ClassProbeMap.EMPTY_INTS;
			probeLineOffsets = ClassProbeMap.EMPTY_INTS;
			probeLines = ClassProbeMap.EMPTY_INTS;
			fragmentClassNames = ClassProbeMap.EMPTY_STRINGS;
			probeFragmentOffsets = ClassProbeMap.EMPTY_INTS;
			probeFragmentClassIndices = ClassProbeMap.EMPTY_INTS;
			probeFragmentLines = ClassProbeMap.EMPTY_INTS;
		}

		if (in.remaining() != 0) {
			throw corrupt("Trailing unread payload bytes: " + in.remaining());
		}

		try {
			final StandardProbeMapping standardMapping = new StandardProbeMapping(
					className, classBytesSha256, standardPrefixSha256,
					skippedByAnalyzer, standardProbeCount, methods,
					methodProbeOffsets, filteredMethods, standardProbeToMethod,
					probeLineOffsets, probeLines, fragmentClassNames,
					probeFragmentOffsets, probeFragmentClassIndices,
					probeFragmentLines, staticSupported);
			return new ClassProbeMap(key, standardMapping, tailProbeToMethod);
		} catch (final IllegalArgumentException e) {
			throw corrupt(
					"Invalid probe mapping invariants: " + e.getMessage());
		}
	}

	private static int encodeFilterPolicy(final FilterPolicy policy) {
		return switch (policy) {
		case STANDARD -> FILTER_STANDARD;
		case TIA_SAFE -> FILTER_TIA_SAFE;
		};
	}

	private static FilterPolicy decodeFilterPolicy(final int code)
			throws CodecException {
		return switch (code) {
		case FILTER_STANDARD -> FilterPolicy.STANDARD;
		case FILTER_TIA_SAFE -> FilterPolicy.TIA_SAFE;
		default -> throw corrupt("Unknown FilterPolicy code: " + code);
		};
	}

	private static int encodeEntryProbePolicy(final EntryProbePolicy policy) {
		return switch (policy) {
		case NONE -> ENTRY_NONE;
		case SELECTIVE -> ENTRY_SELECTIVE;
		};
	}

	private static EntryProbePolicy decodeEntryProbePolicy(final int code)
			throws CodecException {
		return switch (code) {
		case ENTRY_NONE -> EntryProbePolicy.NONE;
		case ENTRY_SELECTIVE -> EntryProbePolicy.SELECTIVE;
		default -> throw corrupt("Unknown EntryProbePolicy code: " + code);
		};
	}

	static int computeChecksum(final byte[] bytes, final int payloadOffset,
			final int payloadLength) {
		final CRC32C crc = new CRC32C();
		// Cover magic (0..3), codecVersion (4..5), and payloadLength (6..9).
		crc.update(bytes, 0, 10);
		crc.update(bytes, payloadOffset, payloadLength);
		return (int) crc.getValue();
	}

	private static void writeUnsignedShort(final byte[] target,
			final int offset, final int value) {
		target[offset] = (byte) (value >>> 8);
		target[offset + 1] = (byte) value;
	}

	private static int readUnsignedShort(final byte[] src, final int offset) {
		return ((src[offset] & 0xFF) << 8) | (src[offset + 1] & 0xFF);
	}

	private static void writeInt(final byte[] target, final int offset,
			final int value) {
		target[offset] = (byte) (value >>> 24);
		target[offset + 1] = (byte) (value >>> 16);
		target[offset + 2] = (byte) (value >>> 8);
		target[offset + 3] = (byte) value;
	}

	private static int readInt(final byte[] src, final int offset) {
		return ((src[offset] & 0xFF) << 24) | ((src[offset + 1] & 0xFF) << 16)
				| ((src[offset + 2] & 0xFF) << 8) | (src[offset + 3] & 0xFF);
	}

	private static CodecException corrupt(final String message) {
		return new CodecException(FailureKind.CORRUPT_PAYLOAD, message);
	}

	private static final class Writer {

		private final ByteArrayOutputStream out;

		Writer(final int initialCapacity) {
			this.out = new ByteArrayOutputStream(initialCapacity);
		}

		void writeByte(final int value) {
			out.write(value & 0xFF);
		}

		void writeRawBytes(final byte[] bytes) {
			out.write(bytes, 0, bytes.length);
		}

		void writeLong(final long value) {
			out.write((int) (value >>> 56));
			out.write((int) (value >>> 48));
			out.write((int) (value >>> 40));
			out.write((int) (value >>> 32));
			out.write((int) (value >>> 24));
			out.write((int) (value >>> 16));
			out.write((int) (value >>> 8));
			out.write((int) value);
		}

		void writeUnsignedVarInt(final int value) {
			if (value < 0) {
				throw new IllegalArgumentException(
						"Unsigned varint must be non-negative: " + value);
			}
			int remaining = value;
			while ((remaining & ~0x7F) != 0) {
				out.write((remaining & 0x7F) | 0x80);
				remaining >>>= 7;
			}
			out.write(remaining);
		}

		void writeString(final String value) {
			final byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
			writeUnsignedVarInt(utf8.length);
			out.write(utf8, 0, utf8.length);
		}

		byte[] toByteArray() {
			return out.toByteArray();
		}
	}

	private static final class Reader {

		private final byte[] bytes;
		private final int end;
		private int pos;
		private final CharsetDecoder utf8Decoder;

		Reader(final byte[] bytes, final int start, final int end) {
			this.bytes = bytes;
			this.pos = start;
			this.end = end;
			this.utf8Decoder = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT);
		}

		int remaining() {
			return end - pos;
		}

		int readByte() throws CodecException {
			if (pos >= end) {
				throw new CodecException(FailureKind.TRUNCATED,
						"Unexpected end of payload");
			}
			return bytes[pos++] & 0xFF;
		}

		byte[] readFixedBytes(final int length) throws CodecException {
			if (length < 0 || length > remaining()) {
				throw new CodecException(FailureKind.TRUNCATED,
						"Unexpected end of payload reading " + length
								+ " bytes");
			}
			final byte[] result = Arrays.copyOfRange(bytes, pos, pos + length);
			pos += length;
			return result;
		}

		long readLong() throws CodecException {
			if (remaining() < 8) {
				throw new CodecException(FailureKind.TRUNCATED,
						"Unexpected end of payload reading long");
			}
			final long value = (((long) (bytes[pos] & 0xFF)) << 56)
					| (((long) (bytes[pos + 1] & 0xFF)) << 48)
					| (((long) (bytes[pos + 2] & 0xFF)) << 40)
					| (((long) (bytes[pos + 3] & 0xFF)) << 32)
					| (((long) (bytes[pos + 4] & 0xFF)) << 24)
					| (((long) (bytes[pos + 5] & 0xFF)) << 16)
					| (((long) (bytes[pos + 6] & 0xFF)) << 8)
					| (bytes[pos + 7] & 0xFFL);
			pos += 8;
			return value;
		}

		int readUnsignedVarInt() throws CodecException {
			int result = 0;
			int shift = 0;
			while (true) {
				if (pos >= end) {
					throw new CodecException(FailureKind.TRUNCATED,
							"Truncated varint in payload");
				}
				final int b = bytes[pos++] & 0xFF;
				if (shift == 28 && (b & 0xF8) != 0) {
					throw corrupt("Varint overflows non-negative 32-bit int");
				}
				if (shift > 0 && b == 0) {
					throw corrupt("Non-canonical overlong varint encoding");
				}
				result |= (b & 0x7F) << shift;
				if ((b & 0x80) == 0) {
					return result;
				}
				shift += 7;
			}
		}

		String readString() throws CodecException {
			final int byteLen = readUnsignedVarInt();
			if (byteLen > remaining()) {
				throw new CodecException(FailureKind.TRUNCATED, "String length "
						+ byteLen + " exceeds remaining payload bytes");
			}
			final int start = pos;
			pos += byteLen;
			if (byteLen == 0) {
				return "";
			}
			utf8Decoder.reset();
			try {
				return utf8Decoder
						.decode(ByteBuffer.wrap(bytes, start, byteLen))
						.toString();
			} catch (final CharacterCodingException e) {
				throw corrupt("Malformed UTF-8 string in payload");
			}
		}

		String readNonEmptyString(final String fieldName)
				throws CodecException {
			final String value = readString();
			if (value.isEmpty()) {
				throw corrupt(fieldName + " must not be empty");
			}
			return value;
		}

		String readNonBlankString(final String fieldName)
				throws CodecException {
			final String value = readString();
			if (value.isBlank()) {
				throw corrupt(fieldName + " must not be blank");
			}
			return value;
		}
	}

	private static final class IntAccumulator {

		private int[] data = ClassProbeMap.EMPTY_INTS;
		private int size = 0;

		void add(final int value) {
			if (size == data.length) {
				final int nextCapacity = data.length == 0 ? 16
						: Math.max(size + 1, data.length * 2);
				data = Arrays.copyOf(data, nextCapacity);
			}
			data[size++] = value;
		}

		int size() {
			return size;
		}

		int[] toArray() {
			if (size == 0) {
				return ClassProbeMap.EMPTY_INTS;
			}
			return size == data.length ? data : Arrays.copyOf(data, size);
		}
	}

}
