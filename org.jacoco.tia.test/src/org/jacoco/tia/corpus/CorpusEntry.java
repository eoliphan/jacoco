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
package org.jacoco.tia.corpus;

import java.util.Objects;

import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.ProbeLayoutFingerprint;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;

/**
 * Immutable bytecode entry in the discovered differential testing corpus.
 */
public final class CorpusEntry {

	private final LanguageGroup languageGroup;
	private final String sourceModule;
	private final String className;
	private final byte[] classBytes;
	private final long classId;
	private final int standardProbeCount;
	private final int selectiveTotalProbeCount;
	private final ProbeLayoutFingerprint fingerprintNone;
	private final ProbeLayoutFingerprint fingerprintSelective;

	private CorpusEntry(final LanguageGroup languageGroup,
			final String sourceModule, final String className,
			final byte[] classBytes, final long classId,
			final int standardProbeCount, final int selectiveTotalProbeCount,
			final ProbeLayoutFingerprint fingerprintNone,
			final ProbeLayoutFingerprint fingerprintSelective) {
		this.languageGroup = languageGroup;
		this.sourceModule = sourceModule;
		this.className = className;
		this.classBytes = classBytes;
		this.classId = classId;
		this.standardProbeCount = standardProbeCount;
		this.selectiveTotalProbeCount = selectiveTotalProbeCount;
		this.fingerprintNone = fingerprintNone;
		this.fingerprintSelective = fingerprintSelective;
	}

	/**
	 * Builds a {@link CorpusEntry} from raw uninstrumented class file bytes.
	 *
	 * @param languageGroup
	 *            language group classification
	 * @param sourceModule
	 *            originating validation module or JDK module label
	 * @param rawClassBytes
	 *            uninstrumented class file bytes
	 * @return immutable corpus entry
	 */
	public static CorpusEntry fromBytes(final LanguageGroup languageGroup,
			final String sourceModule, final byte[] rawClassBytes) {
		Objects.requireNonNull(languageGroup, "languageGroup must not be null");
		Objects.requireNonNull(sourceModule, "sourceModule must not be null");
		Objects.requireNonNull(rawClassBytes, "rawClassBytes must not be null");

		final byte[] bytes = rawClassBytes.clone();
		final long classId = CRC64.classId(bytes);
		final ClassReader reader = safeClassReaderFor(bytes);
		final String className = reader.getClassName();
		final int standardCount = ProbeCounter
				.count(reader,
						org.jacoco.core.internal.flow.EntryProbePolicy.NONE)
				.getCount();
		final int selectiveCount = ProbeCounter.count(reader,
				org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE)
				.getCount();
		final ProbeLayoutFingerprint fpNone = ProbeLayoutFingerprint
				.compute(bytes, EntryProbePolicy.NONE);
		final ProbeLayoutFingerprint fpSelective = ProbeLayoutFingerprint
				.compute(bytes, EntryProbePolicy.SELECTIVE);
		return new CorpusEntry(languageGroup, sourceModule, className, bytes,
				classId, standardCount, selectiveCount, fpNone, fpSelective);
	}

	private static ClassReader safeClassReaderFor(final byte[] bytes) {
		final int majorVersion = InstrSupport.getMajorVersion(bytes);
		if (majorVersion == Opcodes.V27 + 1
				|| majorVersion == Opcodes.V27 + 2) {
			return InstrSupport.classReaderFor(bytes.clone());
		}
		return InstrSupport.classReaderFor(bytes);
	}

	public LanguageGroup languageGroup() {
		return languageGroup;
	}

	public String sourceModule() {
		return sourceModule;
	}

	public String className() {
		return className;
	}

	public byte[] classBytes() {
		return classBytes.clone();
	}

	public long classId() {
		return classId;
	}

	public int standardProbeCount() {
		return standardProbeCount;
	}

	public int selectiveTotalProbeCount() {
		return selectiveTotalProbeCount;
	}

	public int probeCount(final EntryProbePolicy policy) {
		return policy == EntryProbePolicy.NONE ? standardProbeCount
				: selectiveTotalProbeCount;
	}

	public ProbeLayoutFingerprint fingerprint(final EntryProbePolicy policy) {
		return policy == EntryProbePolicy.NONE ? fingerprintNone
				: fingerprintSelective;
	}

	@Override
	public String toString() {
		return languageGroup + ":" + className + " [module=" + sourceModule
				+ ", stdProbes=" + standardProbeCount + ", selectiveProbes="
				+ selectiveTotalProbeCount + "]";
	}

}
