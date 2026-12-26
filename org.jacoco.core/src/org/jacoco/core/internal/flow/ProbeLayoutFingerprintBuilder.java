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

import java.io.UnsupportedEncodingException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Canonical versioned probe layout fingerprint computation shared by class
 * instrumentation and analysis-time probe mapping caches.
 */
public final class ProbeLayoutFingerprintBuilder {

	/**
	 * Probe meaning kind for an unconditional probe before a label.
	 */
	public static final int KIND_UNCONDITIONAL = 1;

	/**
	 * Probe meaning kind for a terminating instruction probe.
	 */
	public static final int KIND_INSN = 2;

	/**
	 * Probe meaning kind for a conditional or unconditional jump probe.
	 */
	public static final int KIND_JUMP = 3;

	/**
	 * Probe meaning kind for a switch target probe.
	 */
	public static final int KIND_SWITCH = 4;

	/**
	 * Probe meaning kind for a tail-appended method-entry probe.
	 */
	public static final int KIND_METHOD_ENTRY = 5;

	private static final byte[] FINGERPRINT_TAG = utf8(
			"jacoco-tia-probe-layout");

	private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

	private ProbeLayoutFingerprintBuilder() {
	}

	/**
	 * Immutable canonical description of a single probe's meaning within a
	 * class probe layout.
	 */
	public static final class ProbeMeaning {

		final int kind;
		final String methodName;
		final String methodDesc;
		final int insnIndex;
		final int opcode;
		final int branch;
		final int line;

		private ProbeMeaning(final int kind, final String methodName,
				final String methodDesc, final int insnIndex, final int opcode,
				final int branch, final int line) {
			this.kind = kind;
			this.methodName = methodName;
			this.methodDesc = methodDesc;
			this.insnIndex = insnIndex;
			this.opcode = opcode;
			this.branch = branch;
			this.line = line;
		}

		/**
		 * Creates a standard probe meaning entry.
		 *
		 * @param kind
		 *            probe kind constant
		 * @param methodName
		 *            enclosing method name
		 * @param methodDesc
		 *            enclosing method descriptor
		 * @param insnIndex
		 *            zero-based instruction index within the method
		 * @param opcode
		 *            JVM opcode associated with the probe
		 * @param branch
		 *            branch index for jump/switch probes
		 * @param line
		 *            source line number, or <code>-1</code> when unknown
		 * @return standard probe meaning
		 */
		public static ProbeMeaning standard(final int kind,
				final String methodName, final String methodDesc,
				final int insnIndex, final int opcode, final int branch,
				final int line) {
			return new ProbeMeaning(kind, methodName, methodDesc, insnIndex,
					opcode, branch, line);
		}

		/**
		 * Creates a tail-appended method-entry probe meaning entry.
		 *
		 * @param methodName
		 *            enclosing method name
		 * @param methodDesc
		 *            enclosing method descriptor
		 * @return method-entry probe meaning
		 */
		public static ProbeMeaning entry(final String methodName,
				final String methodDesc) {
			return new ProbeMeaning(KIND_METHOD_ENTRY, methodName, methodDesc,
					-1, -1, -1, -1);
		}

	}

	/**
	 * Computes the lowercase hexadecimal SHA-256 digest for the given canonical
	 * class probe layout under
	 * {@link ProbeLayoutInfo#CURRENT_FINGERPRINT_VERSION}.
	 *
	 * @param entryProbePolicy
	 *            method-entry probe policy used for this layout
	 * @param classId
	 *            CRC64 class identifier of the original class bytes
	 * @param className
	 *            VM class name
	 * @param classVersion
	 *            classfile version reported by ASM
	 * @param standardProbeCount
	 *            number of standard probes
	 * @param entryProbeCount
	 *            number of tail-appended method-entry probes
	 * @param standardMeanings
	 *            ordered standard probe meanings of length
	 *            <code>standardProbeCount</code>
	 * @param tailMeanings
	 *            ordered tail method-entry probe meanings of length
	 *            <code>entryProbeCount</code>
	 * @return lowercase hexadecimal SHA-256 fingerprint digest
	 */
	public static String computeDigest(final EntryProbePolicy entryProbePolicy,
			final long classId, final String className, final int classVersion,
			final int standardProbeCount, final int entryProbeCount,
			final ProbeMeaning[] standardMeanings,
			final ProbeMeaning[] tailMeanings) {
		final MessageDigest md = newSha256();
		updateBytes(md, FINGERPRINT_TAG);
		updateInt(md, ProbeLayoutInfo.CURRENT_FINGERPRINT_VERSION);
		updateString(md, entryProbePolicy.name());
		updateLong(md, classId);
		updateString(md, className);
		updateInt(md, classVersion);
		updateInt(md, standardProbeCount);
		updateInt(md, entryProbeCount);

		for (int probeId = 0; probeId < standardProbeCount; probeId++) {
			final ProbeMeaning m = standardMeanings[probeId];
			if (m == null) {
				throw new IllegalStateException(
						"Missing standard probe meaning for probe ID " + probeId
								+ " in " + className);
			}
			updateInt(md, probeId);
			updateInt(md, m.kind);
			updateString(md, m.methodName);
			updateString(md, m.methodDesc);
			updateInt(md, m.insnIndex);
			updateInt(md, m.opcode);
			updateInt(md, m.branch);
			updateInt(md, m.line);
		}

		for (int i = 0; i < entryProbeCount; i++) {
			final ProbeMeaning m = tailMeanings[i];
			if (m == null) {
				throw new IllegalStateException(
						"Missing method-entry probe meaning for tail slot " + i
								+ " in " + className);
			}
			updateInt(md, standardProbeCount + i);
			updateInt(md, m.kind);
			updateString(md, m.methodName);
			updateString(md, m.methodDesc);
		}

		return toHex(md.digest());
	}

	private static MessageDigest newSha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (final NoSuchAlgorithmException e) {
			throw new AssertionError(e);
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
		updateBytes(md, utf8(value));
	}

	private static byte[] utf8(final String value) {
		try {
			return value.getBytes("UTF-8");
		} catch (final UnsupportedEncodingException e) {
			throw new AssertionError(e);
		}
	}

	private static String toHex(final byte[] bytes) {
		final char[] chars = new char[bytes.length * 2];
		for (int i = 0; i < bytes.length; i++) {
			final int v = bytes[i] & 0xFF;
			chars[i * 2] = HEX_DIGITS[v >>> 4];
			chars[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
		}
		return new String(chars);
	}

}
