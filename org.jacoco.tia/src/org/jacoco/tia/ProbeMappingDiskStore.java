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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Local disk-backed store for serialized {@link ClassProbeMap} entries.
 * <p>
 * Entries are keyed by a domain-separated SHA-256 digest of the full
 * 10-component {@link ProbeMappingKey} and stored under two-character hex shard
 * directories. Writes go to a unique temporary file in the target directory and
 * publish via {@link StandardCopyOption#ATOMIC_MOVE} so concurrent readers
 * never observe a partially written file.
 */
final class ProbeMappingDiskStore {

	static final long MAX_ENTRY_BYTES = 64L * 1024L * 1024L;
	static final String ENTRY_EXTENSION = ".jpm";

	private static final byte[] KEY_HASH_TAG = "jacoco-tia-probe-map-disk-key-v1"
			.getBytes(StandardCharsets.UTF_8);
	private static final HexFormat HEX = HexFormat.of();

	private final Path cacheDirectory;

	enum LoadStatus {
		HIT, MISS, INVALID
	}

	record LoadResult(LoadStatus status, ClassProbeMap map, String reason) {

		static LoadResult hit(final ClassProbeMap map) {
			return new LoadResult(LoadStatus.HIT, map, null);
		}

		static LoadResult miss() {
			return new LoadResult(LoadStatus.MISS, null, null);
		}

		static LoadResult invalid(final String reason) {
			return new LoadResult(LoadStatus.INVALID, null, reason);
		}
	}

	ProbeMappingDiskStore(final Path cacheDirectory) {
		Objects.requireNonNull(cacheDirectory,
				"cacheDirectory must not be null");
		final Path normalized = cacheDirectory.toAbsolutePath().normalize();
		if (Files.exists(normalized) && !Files.isDirectory(normalized)) {
			throw new IllegalArgumentException(
					"cacheDirectory exists and is not a directory: "
							+ normalized);
		}
		this.cacheDirectory = normalized;
	}

	Path cacheDirectory() {
		return cacheDirectory;
	}

	Path entryPathFor(final ProbeMappingKey key) {
		Objects.requireNonNull(key, "key must not be null");
		final String digestHex = keyDigestHex(key);
		return cacheDirectory.resolve(digestHex.substring(0, 2))
				.resolve(digestHex + ENTRY_EXTENSION);
	}

	LoadResult load(final ProbeMappingKey requestedKey,
			final byte[] expectedClassBytesSha256) {
		final Path entryPath = entryPathFor(requestedKey);
		final BasicFileAttributes attrsBefore;
		try {
			attrsBefore = Files.readAttributes(entryPath,
					BasicFileAttributes.class);
		} catch (final NoSuchFileException e) {
			return LoadResult.miss();
		} catch (final IOException e) {
			invalidateIfUnchanged(entryPath, null);
			return LoadResult
					.invalid("Unable to read attributes for disk cache entry: "
							+ e.getMessage());
		}

		if (!attrsBefore.isRegularFile()) {
			invalidateIfUnchanged(entryPath, attrsBefore.fileKey());
			return LoadResult.invalid(
					"Disk cache entry is not a regular file: " + entryPath);
		}

		final byte[] bytes;
		try (SeekableByteChannel channel = Files.newByteChannel(entryPath,
				StandardOpenOption.READ)) {
			final long size = channel.size();
			if (size < ProbeMappingCodec.HEADER_SIZE
					|| size > MAX_ENTRY_BYTES) {
				invalidateIfUnchanged(entryPath, attrsBefore.fileKey());
				return LoadResult.invalid(
						"Disk cache entry has invalid byte size: " + size);
			}
			bytes = readExact(channel, (int) size);
			if (bytes == null) {
				invalidateIfUnchanged(entryPath, attrsBefore.fileKey());
				return LoadResult.invalid(
						"Disk cache entry truncated or modified while reading");
			}
		} catch (final NoSuchFileException e) {
			return LoadResult.miss();
		} catch (final IOException e) {
			invalidateIfUnchanged(entryPath, attrsBefore.fileKey());
			return LoadResult.invalid(
					"Failed to read disk cache entry: " + e.getMessage());
		}

		final ClassProbeMap decoded;
		try {
			decoded = ProbeMappingCodec.decode(bytes);
		} catch (final ProbeMappingCodec.CodecException e) {
			invalidateIfUnchanged(entryPath, attrsBefore.fileKey());
			return LoadResult.invalid(e.getMessage());
		}

		if (!decoded.key().equals(requestedKey)) {
			invalidateIfUnchanged(entryPath, attrsBefore.fileKey());
			return LoadResult.invalid(
					"Disk cache entry key does not match requested key");
		}
		if (!decoded.matchesClassBytesDigest(expectedClassBytesSha256)) {
			invalidateIfUnchanged(entryPath, attrsBefore.fileKey());
			return LoadResult.invalid(
					"Disk cache entry class bytes digest does not match original class bytes");
		}
		return LoadResult.hit(decoded);
	}

	boolean write(final ClassProbeMap map) {
		Objects.requireNonNull(map, "map must not be null");
		final byte[] encoded = ProbeMappingCodec.encode(map);
		final Path entryPath = entryPathFor(map.key());
		final Path parent = entryPath.getParent();
		Path tempFile = null;
		boolean moved = false;
		try {
			Files.createDirectories(parent);
			tempFile = Files.createTempFile(parent,
					"." + entryPath.getFileName() + ".", ".tmp");
			Files.write(tempFile, encoded);
			try {
				Files.move(tempFile, entryPath, StandardCopyOption.ATOMIC_MOVE,
						StandardCopyOption.REPLACE_EXISTING);
			} catch (final AtomicMoveNotSupportedException e) {
				Files.move(tempFile, entryPath,
						StandardCopyOption.REPLACE_EXISTING);
			}
			moved = true;
			return true;
		} catch (final IOException e) {
			return false;
		} finally {
			if (!moved && tempFile != null) {
				try {
					Files.deleteIfExists(tempFile);
				} catch (final IOException ignored) {
					// Best-effort cleanup of unpublished temporary file.
				}
			}
		}
	}

	private static byte[] readExact(final SeekableByteChannel channel,
			final int expectedLength) throws IOException {
		final byte[] buffer = new byte[expectedLength];
		final ByteBuffer byteBuffer = ByteBuffer.wrap(buffer);
		while (byteBuffer.hasRemaining()) {
			final int read = channel.read(byteBuffer);
			if (read < 0) {
				return null;
			}
		}
		// Ensure no extra trailing bytes appeared on an open file being
		// appended to externally.
		final ByteBuffer extra = ByteBuffer.allocate(1);
		if (channel.read(extra) > 0) {
			return null;
		}
		return buffer;
	}

	private static void invalidateIfUnchanged(final Path entryPath,
			final Object expectedFileKey) {
		try {
			if (expectedFileKey != null) {
				final BasicFileAttributes current = Files
						.readAttributes(entryPath, BasicFileAttributes.class);
				if (!expectedFileKey.equals(current.fileKey())) {
					return;
				}
			}
			Files.deleteIfExists(entryPath);
		} catch (final IOException ignored) {
			// Best-effort invalidation; entry may already be gone or replaced.
		}
	}

	private static String keyDigestHex(final ProbeMappingKey key) {
		final MessageDigest md = newSha256();
		updateBytes(md, KEY_HASH_TAG);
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
		return HEX.formatHex(md.digest());
	}

	private static MessageDigest newSha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (final NoSuchAlgorithmException e) {
			throw new AssertionError("SHA-256 must be available", e);
		}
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
