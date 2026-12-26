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

import java.util.List;

/**
 * Unshaded in-JVM TIA service provider interface exposed by the packaged JaCoCo
 * agent outside {@link IAgent}. Delivers detached hit snapshots, identity,
 * scope, and versioned layout provenance without {@code .exec} serialization.
 */
public interface ITiaAgent {

	/**
	 * Returns the version of JaCoCo.
	 *
	 * @return version of JaCoCo
	 */
	String getVersion();

	/**
	 * Returns the commit identifier of JaCoCo.
	 *
	 * @return commit identifier of JaCoCo
	 */
	String getCommitId();

	/**
	 * Returns the current session identifier.
	 *
	 * @return current session identifier
	 */
	String getSessionId();

	/**
	 * Sets the current session identifier.
	 *
	 * @param id
	 *            new session identifier
	 */
	void setSessionId(String id);

	/**
	 * Returns the stable runtime identifier assigned to this agent/JVM
	 * instance.
	 *
	 * @return stable JVM runtime identifier
	 */
	String getJvmId();

	/**
	 * Returns the active method-entry probe policy configured for this agent.
	 *
	 * @return active entry-probe policy
	 */
	TiaEntryProbePolicy getEntryProbePolicy();

	/**
	 * Captures detached snapshots of all classes with recorded probe hits,
	 * resets their live probe arrays in place in a single pass, delivers
	 * metadata and owned hit arrays to the listener outside the store lock
	 * without {@code .exec} serialization, and returns the resolved collection
	 * and delivery outcome.
	 *
	 * <p>
	 * If the listener throws a {@link RuntimeException}, delivery failure is
	 * reported as {@link TiaDeliveryOutcome#FAILED_UNCERTAIN} with
	 * {@link TiaEvidenceCompleteness#UNKNOWN} and the captured snapshot remains
	 * accessible on the returned outcome. If the listener throws an
	 * {@link Error}, the snapshot remains pending in
	 * {@link #getPendingSnapshots()} and the error propagates.
	 * </p>
	 *
	 * @param request
	 *            collection scope, quiescence, and identity parameters
	 * @param listener
	 *            in-JVM listener to receive metadata and owned hit arrays
	 * @return resolved outcome reporting collection and delivery separately
	 */
	TiaCollectionOutcome collectHitsAndReset(TiaCollectionRequest request,
			ITiaEvidenceListener listener);

	/**
	 * Captures a detached snapshot of all classes with recorded probe hits and
	 * resets their live probe arrays in place in a single pass. The snapshot
	 * remains retained in the runtime until resolved through
	 * {@link #acknowledgeDelivery(long)},
	 * {@link #recordKnownLoss(long, Throwable)}, or
	 * {@link #recordUncertainDelivery(long, Throwable)}.
	 *
	 * @param request
	 *            collection scope, quiescence, and identity parameters
	 * @return retained detached execution data snapshot
	 */
	TiaEvidenceSnapshot captureHitsAndReset(TiaCollectionRequest request);

	/**
	 * Returns an unmodifiable list of all captured snapshots that have not yet
	 * been acknowledged or recorded as failed.
	 *
	 * @return unmodifiable list of pending snapshots
	 */
	List<TiaEvidenceSnapshot> getPendingSnapshots();

	/**
	 * Returns the retained pending snapshot for the given identifier, or
	 * <code>null</code> if it has already been resolved or does not exist.
	 *
	 * @param snapshotId
	 *            snapshot identifier
	 * @return pending snapshot or <code>null</code>
	 */
	TiaEvidenceSnapshot getPendingSnapshot(long snapshotId);

	/**
	 * Marks delivery of a pending snapshot as acknowledged, releasing it from
	 * pending retention and returning its outcome.
	 *
	 * @param snapshotId
	 *            identifier of a pending snapshot
	 * @return resolved outcome with {@link TiaDeliveryOutcome#DELIVERED}
	 * @throws IllegalStateException
	 *             if no pending snapshot exists for the given identifier
	 */
	TiaCollectionOutcome acknowledgeDelivery(long snapshotId);

	/**
	 * Records a known delivery loss for a pending snapshot, releasing it from
	 * pending retention and returning an
	 * {@link TiaEvidenceCompleteness#INCOMPLETE} outcome.
	 *
	 * @param snapshotId
	 *            identifier of a pending snapshot
	 * @param cause
	 *            optional failure cause
	 * @return resolved outcome with
	 *         {@link TiaDeliveryOutcome#FAILED_KNOWN_LOSS}
	 * @throws IllegalStateException
	 *             if no pending snapshot exists for the given identifier
	 */
	TiaCollectionOutcome recordKnownLoss(long snapshotId, Throwable cause);

	/**
	 * Records an uncertain delivery failure for a pending snapshot, releasing
	 * it from pending retention and returning an
	 * {@link TiaEvidenceCompleteness#UNKNOWN} outcome.
	 *
	 * @param snapshotId
	 *            identifier of a pending snapshot
	 * @param cause
	 *            optional failure cause
	 * @return resolved outcome with {@link TiaDeliveryOutcome#FAILED_UNCERTAIN}
	 * @throws IllegalStateException
	 *             if no pending snapshot exists for the given identifier
	 */
	TiaCollectionOutcome recordUncertainDelivery(long snapshotId,
			Throwable cause);

}
