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
package org.jacoco.core.runtime;

/**
 * Resolved collection and delivery outcome for an
 * {@link ExecutionDataSnapshot}. Keeps the captured snapshot accessible
 * alongside explicit delivery and completeness classifications so a failure is
 * never mistaken for an empty success.
 */
public final class CollectionOutcome {

	private final ExecutionDataSnapshot snapshot;

	private final DeliveryOutcome deliveryOutcome;

	private final EvidenceCompleteness completeness;

	private final UncertaintyScope affectedScope;

	private final Throwable failure;

	private CollectionOutcome(final ExecutionDataSnapshot snapshot,
			final DeliveryOutcome deliveryOutcome,
			final EvidenceCompleteness completeness, final Throwable failure) {
		this.snapshot = snapshot;
		this.deliveryOutcome = deliveryOutcome;
		this.completeness = completeness;
		this.affectedScope = computeAffectedScope(snapshot, completeness);
		this.failure = failure;
	}

	static CollectionOutcome delivered(final ExecutionDataSnapshot snapshot) {
		final EvidenceCompleteness completeness = snapshot.isQuiescent()
				? EvidenceCompleteness.COMPLETE
				: EvidenceCompleteness.UNKNOWN;
		return new CollectionOutcome(snapshot, DeliveryOutcome.DELIVERED,
				completeness, null);
	}

	static CollectionOutcome knownLoss(final ExecutionDataSnapshot snapshot,
			final Throwable cause) {
		return new CollectionOutcome(snapshot,
				DeliveryOutcome.FAILED_KNOWN_LOSS,
				EvidenceCompleteness.INCOMPLETE, cause);
	}

	static CollectionOutcome uncertainDelivery(
			final ExecutionDataSnapshot snapshot, final Throwable cause) {
		return new CollectionOutcome(snapshot, DeliveryOutcome.FAILED_UNCERTAIN,
				EvidenceCompleteness.UNKNOWN, cause);
	}

	private static UncertaintyScope computeAffectedScope(
			final ExecutionDataSnapshot snapshot,
			final EvidenceCompleteness completeness) {
		if (!snapshot.isQuiescent() || !snapshot.isFromCleanInterval()) {
			return snapshot.getScope().widenToAtLeast(UncertaintyScope.JVM);
		}
		if (completeness != EvidenceCompleteness.COMPLETE) {
			return snapshot.getScope();
		}
		return null;
	}

	/**
	 * Returns the captured snapshot associated with this outcome.
	 *
	 * @return immutable execution data snapshot
	 */
	public ExecutionDataSnapshot getSnapshot() {
		return snapshot;
	}

	/**
	 * Returns the delivery outcome recorded for this snapshot.
	 *
	 * @return delivery outcome
	 */
	public DeliveryOutcome getDeliveryOutcome() {
		return deliveryOutcome;
	}

	/**
	 * Returns the evidence completeness classification for this outcome.
	 *
	 * @return evidence completeness
	 */
	public EvidenceCompleteness getCompleteness() {
		return completeness;
	}

	/**
	 * Returns the narrowest justified scope affected by an evidence gap or
	 * uncertainty, or <code>null</code> when collection was complete from a
	 * clean interval.
	 *
	 * @return affected uncertainty scope, or <code>null</code> when complete
	 *         and clean
	 */
	public UncertaintyScope getAffectedScope() {
		return affectedScope;
	}

	/**
	 * Returns the recorded delivery failure cause, if any.
	 *
	 * @return failure cause or <code>null</code>
	 */
	public Throwable getFailure() {
		return failure;
	}

	/**
	 * Returns whether delivery succeeded.
	 *
	 * @return <code>true</code> if delivery was acknowledged
	 */
	public boolean isDelivered() {
		return deliveryOutcome == DeliveryOutcome.DELIVERED;
	}

	/**
	 * Returns whether the outcome represents complete evidence.
	 *
	 * @return <code>true</code> if completeness is
	 *         {@link EvidenceCompleteness#COMPLETE}
	 */
	public boolean isComplete() {
		return completeness == EvidenceCompleteness.COMPLETE;
	}

	/**
	 * Returns whether the captured snapshot contained any probe hits.
	 *
	 * @return <code>true</code> if at least one class had hits
	 */
	public boolean hasHits() {
		return snapshot.hasHits();
	}

	/**
	 * Returns whether the caller stated that a quiescent boundary was
	 * established for the collection.
	 *
	 * @return <code>true</code> if collected at a declared quiescent boundary
	 */
	public boolean isQuiescent() {
		return snapshot.isQuiescent();
	}

	@Override
	public String toString() {
		return String.format(
				"CollectionOutcome[snapshotId=%d, delivery=%s, completeness=%s, affectedScope=%s, hitClasses=%d]",
				Long.valueOf(snapshot.getId()), deliveryOutcome, completeness,
				affectedScope, Integer.valueOf(snapshot.getHitClassCount()));
	}

}
