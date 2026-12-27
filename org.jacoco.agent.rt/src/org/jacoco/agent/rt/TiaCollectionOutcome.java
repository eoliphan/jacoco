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
 * Resolved collection and delivery outcome for a TIA collection request.
 * Reports collection status and delivery outcome separately so a listener
 * failure or collection error is never mistaken for an empty success.
 */
public final class TiaCollectionOutcome {

	private final TiaCollectionStatus collectionStatus;

	private final TiaDeliveryOutcome deliveryOutcome;

	private final TiaEvidenceCompleteness completeness;

	private final TiaUncertaintyScope affectedScope;

	private final TiaEvidenceSnapshot snapshot;

	private final TiaEvidenceMetadata metadata;

	private final Throwable failure;

	/**
	 * Creates a resolved collection and delivery outcome.
	 *
	 * @param collectionStatus
	 *            outcome of the runtime collection phase
	 * @param deliveryOutcome
	 *            outcome of delivering the snapshot to the listener
	 * @param completeness
	 *            evidence completeness classification
	 * @param affectedScope
	 *            narrowest justified scope affected by an evidence gap or
	 *            uncertainty, or <code>null</code> when complete and clean
	 * @param snapshot
	 *            captured immutable snapshot, or <code>null</code> if
	 *            collection failed before capture
	 * @param metadata
	 *            evidence metadata for reconciliation
	 * @param failure
	 *            optional failure cause
	 */
	public TiaCollectionOutcome(final TiaCollectionStatus collectionStatus,
			final TiaDeliveryOutcome deliveryOutcome,
			final TiaEvidenceCompleteness completeness,
			final TiaUncertaintyScope affectedScope,
			final TiaEvidenceSnapshot snapshot,
			final TiaEvidenceMetadata metadata, final Throwable failure) {
		if (collectionStatus == null) {
			throw new NullPointerException("collectionStatus");
		}
		if (deliveryOutcome == null) {
			throw new NullPointerException("deliveryOutcome");
		}
		if (completeness == null) {
			throw new NullPointerException("completeness");
		}
		if (metadata == null) {
			throw new NullPointerException("metadata");
		}
		this.collectionStatus = collectionStatus;
		this.deliveryOutcome = deliveryOutcome;
		this.completeness = completeness;
		this.affectedScope = affectedScope;
		this.snapshot = snapshot;
		this.metadata = metadata;
		this.failure = failure;
	}

	/**
	 * Returns the status of the runtime collection phase.
	 *
	 * @return collection status
	 */
	public TiaCollectionStatus getCollectionStatus() {
		return collectionStatus;
	}

	/**
	 * Returns the outcome of the delivery phase.
	 *
	 * @return delivery outcome
	 */
	public TiaDeliveryOutcome getDeliveryOutcome() {
		return deliveryOutcome;
	}

	/**
	 * Returns the evidence completeness classification.
	 *
	 * @return evidence completeness
	 */
	public TiaEvidenceCompleteness getCompleteness() {
		return completeness;
	}

	/**
	 * Returns the narrowest justified scope affected by an evidence gap or
	 * uncertainty, or <code>null</code> when collection and delivery were
	 * complete from a clean interval.
	 *
	 * @return affected uncertainty scope, or <code>null</code>
	 */
	public TiaUncertaintyScope getAffectedScope() {
		return affectedScope;
	}

	/**
	 * Returns the captured snapshot associated with this outcome, or
	 * <code>null</code> when collection failed before snapshot creation.
	 *
	 * @return captured snapshot or <code>null</code>
	 */
	public TiaEvidenceSnapshot getSnapshot() {
		return snapshot;
	}

	/**
	 * Returns the evidence metadata associated with this collection.
	 *
	 * @return evidence metadata
	 */
	public TiaEvidenceMetadata getMetadata() {
		return metadata;
	}

	/**
	 * Returns the recorded collection or delivery failure cause, if any.
	 *
	 * @return failure cause or <code>null</code>
	 */
	public Throwable getFailure() {
		return failure;
	}

	/**
	 * Returns whether runtime snapshot collection succeeded.
	 *
	 * @return <code>true</code> if a snapshot was captured
	 */
	public boolean isCollectionSucceeded() {
		return collectionStatus != TiaCollectionStatus.FAILED;
	}

	/**
	 * Returns whether snapshot delivery succeeded and was acknowledged.
	 *
	 * @return <code>true</code> if delivery outcome is
	 *         {@link TiaDeliveryOutcome#DELIVERED}
	 */
	public boolean isDelivered() {
		return deliveryOutcome == TiaDeliveryOutcome.DELIVERED;
	}

	/**
	 * Returns whether the outcome represents complete evidence.
	 *
	 * @return <code>true</code> if completeness is
	 *         {@link TiaEvidenceCompleteness#COMPLETE}
	 */
	public boolean isComplete() {
		return completeness == TiaEvidenceCompleteness.COMPLETE;
	}

	/**
	 * Returns whether the captured snapshot contained any probe hits.
	 *
	 * @return <code>true</code> if a snapshot was captured with at least one
	 *         hit-bearing class
	 */
	public boolean hasHits() {
		return snapshot != null && snapshot.hasHits();
	}

	/**
	 * Returns whether the caller stated that a quiescent boundary was
	 * established for this collection.
	 *
	 * @return <code>true</code> if collected at a declared quiescent boundary
	 */
	public boolean isQuiescent() {
		return metadata.isQuiescent();
	}

	@Override
	public String toString() {
		return String.format(
				"TiaCollectionOutcome[snapshotId=%d, collection=%s, delivery=%s, completeness=%s, affectedScope=%s, hitClasses=%d]",
				Long.valueOf(metadata.getSnapshotId()), collectionStatus,
				deliveryOutcome, completeness, affectedScope,
				Integer.valueOf(metadata.getHitClassCount()));
	}

}
