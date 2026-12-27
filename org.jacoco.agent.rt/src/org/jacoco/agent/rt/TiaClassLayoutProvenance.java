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
package org.jacoco.agent.rt;

/**
 * Immutable per-class probe layout provenance delivered alongside runtime hit
 * evidence, including the instrumentation policy and versioned probe layout
 * fingerprint when available.
 */
public final class TiaClassLayoutProvenance {

	private final TiaEntryProbePolicy entryProbePolicy;

	private final int probeCount;

	private final int fingerprintVersion;

	private final String fingerprint;

	private TiaClassLayoutProvenance(final TiaEntryProbePolicy entryProbePolicy,
			final int probeCount, final int fingerprintVersion,
			final String fingerprint) {
		this.entryProbePolicy = entryProbePolicy;
		this.probeCount = probeCount;
		this.fingerprintVersion = fingerprintVersion;
		this.fingerprint = fingerprint;
	}

	/**
	 * Creates a provenance record with a computed versioned probe layout
	 * fingerprint.
	 *
	 * @param entryProbePolicy
	 *            method-entry probe policy used during instrumentation
	 * @param probeCount
	 *            total number of probes in the class layout
	 * @param fingerprintVersion
	 *            positive schema version of the fingerprint
	 * @param fingerprint
	 *            non-empty lowercase hexadecimal SHA-256 layout fingerprint
	 * @return provenance record carrying the versioned fingerprint
	 */
	public static TiaClassLayoutProvenance of(
			final TiaEntryProbePolicy entryProbePolicy, final int probeCount,
			final int fingerprintVersion, final String fingerprint) {
		if (entryProbePolicy == null) {
			throw new NullPointerException("entryProbePolicy");
		}
		if (probeCount < 0) {
			throw new IllegalArgumentException(
					"probeCount must not be negative: " + probeCount);
		}
		if (fingerprintVersion <= 0) {
			throw new IllegalArgumentException(
					"fingerprintVersion must be positive: "
							+ fingerprintVersion);
		}
		if (fingerprint == null || fingerprint.trim().length() == 0) {
			throw new IllegalArgumentException(
					"fingerprint must not be null or blank");
		}
		return new TiaClassLayoutProvenance(entryProbePolicy, probeCount,
				fingerprintVersion, fingerprint);
	}

	/**
	 * Creates a provenance record indicating that no versioned probe layout
	 * fingerprint was recorded by this agent (for example, an
	 * offline-instrumented class or an ambiguous class identifier).
	 *
	 * @param probeCount
	 *            total number of probes in the runtime probe array
	 * @return provenance record without a layout fingerprint
	 */
	public static TiaClassLayoutProvenance unavailable(final int probeCount) {
		if (probeCount < 0) {
			throw new IllegalArgumentException(
					"probeCount must not be negative: " + probeCount);
		}
		return new TiaClassLayoutProvenance(TiaEntryProbePolicy.UNKNOWN,
				probeCount, 0, null);
	}

	/**
	 * Returns the method-entry probe policy used to instrument the class.
	 *
	 * @return method-entry probe policy
	 */
	public TiaEntryProbePolicy getEntryProbePolicy() {
		return entryProbePolicy;
	}

	/**
	 * Returns the total probe count for this class layout.
	 *
	 * @return total probe count
	 */
	public int getProbeCount() {
		return probeCount;
	}

	/**
	 * Returns the version of the layout fingerprint schema, or <code>0</code>
	 * when no layout fingerprint is available.
	 *
	 * @return positive fingerprint schema version, or <code>0</code> if
	 *         unavailable
	 */
	public int getFingerprintVersion() {
		return fingerprintVersion;
	}

	/**
	 * Returns the lowercase hexadecimal SHA-256 layout fingerprint, or
	 * <code>null</code> when unavailable.
	 *
	 * @return versioned layout fingerprint digest, or <code>null</code>
	 */
	public String getFingerprint() {
		return fingerprint;
	}

	/**
	 * Returns whether a versioned probe layout fingerprint is present.
	 *
	 * @return <code>true</code> if a versioned fingerprint is present
	 */
	public boolean hasFingerprint() {
		return fingerprintVersion > 0 && fingerprint != null;
	}

	@Override
	public boolean equals(final Object obj) {
		if (this == obj) {
			return true;
		}
		if (!(obj instanceof TiaClassLayoutProvenance)) {
			return false;
		}
		final TiaClassLayoutProvenance other = (TiaClassLayoutProvenance) obj;
		return probeCount == other.probeCount
				&& fingerprintVersion == other.fingerprintVersion
				&& entryProbePolicy == other.entryProbePolicy
				&& (fingerprint == null ? other.fingerprint == null
						: fingerprint.equals(other.fingerprint));
	}

	@Override
	public int hashCode() {
		int result = entryProbePolicy.hashCode();
		result = 31 * result + probeCount;
		result = 31 * result + fingerprintVersion;
		result = 31 * result
				+ (fingerprint == null ? 0 : fingerprint.hashCode());
		return result;
	}

	@Override
	public String toString() {
		if (!hasFingerprint()) {
			return String.format(
					"TiaClassLayoutProvenance[policy=%s, probeCount=%d, fingerprint=<unavailable>]",
					entryProbePolicy, Integer.valueOf(probeCount));
		}
		return String.format(
				"TiaClassLayoutProvenance[policy=%s, probeCount=%d, fingerprint=v%d:%s]",
				entryProbePolicy, Integer.valueOf(probeCount),
				Integer.valueOf(fingerprintVersion), fingerprint);
	}

}
