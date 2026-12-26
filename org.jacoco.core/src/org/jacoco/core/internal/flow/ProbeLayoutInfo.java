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

/**
 * Immutable provenance metadata for an instrumented class probe layout,
 * including its versioned layout fingerprint.
 */
public final class ProbeLayoutInfo {

	/**
	 * Current schema version for versioned probe layout fingerprints.
	 */
	public static final int CURRENT_FINGERPRINT_VERSION = 1;

	private final long classId;

	private final String className;

	private final int standardProbeCount;

	private final int entryProbeCount;

	private final EntryProbePolicy entryProbePolicy;

	private final int fingerprintVersion;

	private final String fingerprint;

	/**
	 * Creates a new probe layout provenance record.
	 *
	 * @param classId
	 *            CRC64 class identifier of the original class bytes
	 * @param className
	 *            VM name of the class
	 * @param standardProbeCount
	 *            number of standard probes in the layout
	 * @param entryProbeCount
	 *            number of tail-appended method-entry probes in the layout
	 * @param entryProbePolicy
	 *            method-entry probe policy used during instrumentation
	 * @param fingerprintVersion
	 *            schema version of the layout fingerprint
	 * @param fingerprint
	 *            lowercase hexadecimal SHA-256 layout fingerprint digest
	 */
	public ProbeLayoutInfo(final long classId, final String className,
			final int standardProbeCount, final int entryProbeCount,
			final EntryProbePolicy entryProbePolicy,
			final int fingerprintVersion, final String fingerprint) {
		if (className == null) {
			throw new NullPointerException("className");
		}
		if (entryProbePolicy == null) {
			throw new NullPointerException("entryProbePolicy");
		}
		if (fingerprint == null) {
			throw new NullPointerException("fingerprint");
		}
		if (standardProbeCount < 0) {
			throw new IllegalArgumentException(
					"standardProbeCount must not be negative: "
							+ standardProbeCount);
		}
		if (entryProbeCount < 0) {
			throw new IllegalArgumentException(
					"entryProbeCount must not be negative: " + entryProbeCount);
		}
		if (fingerprintVersion <= 0) {
			throw new IllegalArgumentException(
					"fingerprintVersion must be positive: "
							+ fingerprintVersion);
		}
		this.classId = classId;
		this.className = className;
		this.standardProbeCount = standardProbeCount;
		this.entryProbeCount = entryProbeCount;
		this.entryProbePolicy = entryProbePolicy;
		this.fingerprintVersion = fingerprintVersion;
		this.fingerprint = fingerprint;
	}

	/**
	 * Returns the original class identifier.
	 *
	 * @return class identifier
	 */
	public long getClassId() {
		return classId;
	}

	/**
	 * Returns the VM class name.
	 *
	 * @return VM class name
	 */
	public String getClassName() {
		return className;
	}

	/**
	 * Returns the number of standard probes in the layout.
	 *
	 * @return standard probe count
	 */
	public int getStandardProbeCount() {
		return standardProbeCount;
	}

	/**
	 * Returns the number of tail-appended method-entry probes in the layout.
	 *
	 * @return method-entry probe count
	 */
	public int getEntryProbeCount() {
		return entryProbeCount;
	}

	/**
	 * Returns the total probe count (standard plus method-entry probes).
	 *
	 * @return total probe count
	 */
	public int getTotalProbeCount() {
		return standardProbeCount + entryProbeCount;
	}

	/**
	 * Returns the method-entry probe policy used during instrumentation.
	 *
	 * @return entry probe policy
	 */
	public EntryProbePolicy getEntryProbePolicy() {
		return entryProbePolicy;
	}

	/**
	 * Returns the schema version of the layout fingerprint.
	 *
	 * @return fingerprint schema version
	 */
	public int getFingerprintVersion() {
		return fingerprintVersion;
	}

	/**
	 * Returns the lowercase hexadecimal SHA-256 layout fingerprint digest.
	 *
	 * @return layout fingerprint digest
	 */
	public String getFingerprint() {
		return fingerprint;
	}

	@Override
	public boolean equals(final Object obj) {
		if (this == obj) {
			return true;
		}
		if (!(obj instanceof ProbeLayoutInfo)) {
			return false;
		}
		final ProbeLayoutInfo other = (ProbeLayoutInfo) obj;
		return classId == other.classId
				&& standardProbeCount == other.standardProbeCount
				&& entryProbeCount == other.entryProbeCount
				&& fingerprintVersion == other.fingerprintVersion
				&& entryProbePolicy == other.entryProbePolicy
				&& className.equals(other.className)
				&& fingerprint.equals(other.fingerprint);
	}

	@Override
	public int hashCode() {
		int result = (int) (classId ^ (classId >>> 32));
		result = 31 * result + className.hashCode();
		result = 31 * result + standardProbeCount;
		result = 31 * result + entryProbeCount;
		result = 31 * result + entryProbePolicy.hashCode();
		result = 31 * result + fingerprintVersion;
		result = 31 * result + fingerprint.hashCode();
		return result;
	}

	@Override
	public String toString() {
		return String.format(
				"ProbeLayoutInfo[classId=%d, className=%s, probes=%d+%d, policy=%s, fp=v%d:%s]",
				Long.valueOf(classId), className,
				Integer.valueOf(standardProbeCount),
				Integer.valueOf(entryProbeCount), entryProbePolicy,
				Integer.valueOf(fingerprintVersion), fingerprint);
	}

}
