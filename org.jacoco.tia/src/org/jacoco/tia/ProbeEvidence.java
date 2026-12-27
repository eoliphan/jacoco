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

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Objects;

import org.jacoco.core.data.ExecutionData;

/**
 * Class-level TIA execution evidence combining recorded probe hits with the
 * instrumentation policy and versioned probe layout fingerprint.
 *
 * @param probeHits
 *            recorded probe hits snapshot for the class
 * @param entryProbePolicy
 *            method-entry probe policy used when recording the hits
 * @param layoutFingerprint
 *            versioned probe layout fingerprint, or {@code null} when layout
 *            provenance is missing
 */
public record ProbeEvidence(ProbeHits probeHits,
		EntryProbePolicy entryProbePolicy,
		ProbeLayoutFingerprint layoutFingerprint) {

	/**
	 * Validates non-null probe hits and entry probe policy.
	 */
	public ProbeEvidence {
		Objects.requireNonNull(probeHits, "probeHits must not be null");
		Objects.requireNonNull(entryProbePolicy,
				"entryProbePolicy must not be null");
	}

	/**
	 * Builds TIA probe evidence from JaCoCo {@link ExecutionData}, the active
	 * entry probe policy and the versioned probe layout fingerprint.
	 *
	 * @param executionData
	 *            execution data for a single class
	 * @param entryProbePolicy
	 *            method-entry probe policy used when recording the hits
	 * @param layoutFingerprint
	 *            versioned probe layout fingerprint, or {@code null} when
	 *            unavailable
	 * @return immutable probe evidence
	 */
	public static ProbeEvidence from(final ExecutionData executionData,
			final EntryProbePolicy entryProbePolicy,
			final ProbeLayoutFingerprint layoutFingerprint) {
		return new ProbeEvidence(ProbeHits.from(executionData),
				entryProbePolicy, layoutFingerprint);
	}

	/**
	 * Checks whether this evidence and {@code other} carry verified matching
	 * full probe layouts and can be merged safely.
	 * <p>
	 * Both inputs must carry non-null versioned layout fingerprints and agree
	 * on class ID, class name, entry probe policy, probe count and versioned
	 * layout fingerprint (ADR-0010, ADR-0014).
	 *
	 * @param other
	 *            other probe evidence to compare
	 * @return {@code true} if both inputs have verified compatible layouts
	 */
	public boolean isLayoutCompatibleWith(final ProbeEvidence other) {
		if (other == null || this.layoutFingerprint == null
				|| other.layoutFingerprint == null) {
			return false;
		}
		return this.probeHits.classId() == other.probeHits.classId()
				&& this.probeHits.className()
						.equals(other.probeHits.className())
				&& this.entryProbePolicy == other.entryProbePolicy
				&& this.probeHits.probeCount() == other.probeHits.probeCount()
				&& this.layoutFingerprint.equals(other.layoutFingerprint);
	}

	/**
	 * Merges this TIA execution evidence with {@code other} by taking the union
	 * of recorded probe hits after verifying full probe layout compatibility.
	 * <p>
	 * Rejects merges when either input lacks a versioned layout fingerprint, or
	 * when class ID, class name, entry probe policy, probe count or versioned
	 * layout fingerprint differ, even for equal class IDs and probe counts
	 * (ADR-0010, ADR-0014).
	 *
	 * @param other
	 *            compatible probe evidence to merge with this instance
	 * @return new immutable {@link ProbeEvidence} containing the sorted unique
	 *         union of recorded probe hits
	 * @throws NullPointerException
	 *             if {@code other} is {@code null}
	 * @throws IllegalStateException
	 *             if the two inputs are layout-incompatible or contain
	 *             out-of-bounds probe IDs
	 */
	public ProbeEvidence merge(final ProbeEvidence other) {
		Objects.requireNonNull(other, "other must not be null");
		if (this.layoutFingerprint == null || other.layoutFingerprint == null) {
			throw new IllegalStateException(
					"Cannot merge probe evidence without versioned layout fingerprints");
		}
		if (this.probeHits.classId() != other.probeHits.classId()) {
			throw new IllegalStateException(String.format(
					"Cannot merge probe evidence with different class IDs (%016x and %016x)",
					Long.valueOf(this.probeHits.classId()),
					Long.valueOf(other.probeHits.classId())));
		}
		if (!this.probeHits.className().equals(other.probeHits.className())) {
			throw new IllegalStateException(String.format(
					"Cannot merge probe evidence with different class names %s and %s for id %016x",
					this.probeHits.className(), other.probeHits.className(),
					Long.valueOf(this.probeHits.classId())));
		}
		if (this.entryProbePolicy != other.entryProbePolicy) {
			throw new IllegalStateException(String.format(
					"Cannot merge probe evidence for %s with incompatible entry probe policies (%s and %s)",
					this.probeHits.className(), this.entryProbePolicy,
					other.entryProbePolicy));
		}
		if (this.probeHits.probeCount() != other.probeHits.probeCount()) {
			throw new IllegalStateException(String.format(
					"Cannot merge probe evidence for %s with incompatible probe counts (%d and %d)",
					this.probeHits.className(),
					Integer.valueOf(this.probeHits.probeCount()),
					Integer.valueOf(other.probeHits.probeCount())));
		}
		if (!this.layoutFingerprint.equals(other.layoutFingerprint)) {
			throw new IllegalStateException(String.format(
					"Cannot merge probe evidence for %s with incompatible layout fingerprints (%s and %s)",
					this.probeHits.className(), this.layoutFingerprint,
					other.layoutFingerprint));
		}
		final int probeCount = this.probeHits.probeCount();
		final BitSet merged = new BitSet(probeCount);
		addValidatedHits(merged, this.probeHits, probeCount);
		addValidatedHits(merged, other.probeHits, probeCount);
		final List<Integer> mergedIds = new ArrayList<>(merged.cardinality());
		for (int probeId = merged.nextSetBit(0); probeId >= 0; probeId = merged
				.nextSetBit(probeId + 1)) {
			mergedIds.add(Integer.valueOf(probeId));
		}
		return new ProbeEvidence(
				new ProbeHits(this.probeHits.classId(),
						this.probeHits.className(), probeCount, mergedIds),
				this.entryProbePolicy, this.layoutFingerprint);
	}

	private static void addValidatedHits(final BitSet target,
			final ProbeHits hits, final int probeCount) {
		for (final int probeId : hits.hitProbeIds()) {
			if (probeId < 0 || probeId >= probeCount) {
				throw new IllegalStateException(
						"Probe ID " + probeId + " out of bounds [0, "
								+ probeCount + ") for " + hits.className());
			}
			target.set(probeId);
		}
	}

}
