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

import java.util.Collections;
import java.util.List;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.ISessionInfoVisitor;
import org.jacoco.core.data.SessionInfo;

/**
 * Independent record of hit-bearing execution data and session metadata
 * captured during a fused collection and reset. Live probe writes and later
 * resets cannot modify the captured arrays.
 */
public final class ExecutionDataSnapshot {

	private final long id;

	private final SessionInfo sessionInfo;

	private final List<ExecutionData> executionData;

	private final boolean quiescent;

	private final boolean fromCleanInterval;

	private final UncertaintyScope scope;

	ExecutionDataSnapshot(final long id, final SessionInfo sessionInfo,
			final List<ExecutionData> executionData, final boolean quiescent,
			final boolean fromCleanInterval, final UncertaintyScope scope) {
		this.id = id;
		this.sessionInfo = sessionInfo;
		this.executionData = executionData.isEmpty()
				? Collections.<ExecutionData> emptyList()
				: Collections.unmodifiableList(executionData);
		this.quiescent = quiescent;
		this.fromCleanInterval = fromCleanInterval;
		this.scope = scope;
	}

	/**
	 * Returns the monotonic identifier assigned to this snapshot by its
	 * originating {@link RuntimeData}.
	 *
	 * @return snapshot identifier
	 */
	public long getId() {
		return id;
	}

	/**
	 * Returns the session metadata captured together with this snapshot.
	 *
	 * @return session information
	 */
	public SessionInfo getSessionInfo() {
		return sessionInfo;
	}

	/**
	 * Returns an unmodifiable list of copied execution data entries for all
	 * classes that had recorded probe hits during this collection.
	 *
	 * @return unmodifiable list of hit-bearing execution data snapshots
	 */
	public List<ExecutionData> getExecutionData() {
		return executionData;
	}

	/**
	 * Returns the number of classes with recorded probe hits in this snapshot.
	 *
	 * @return number of hit-bearing classes
	 */
	public int getHitClassCount() {
		return executionData.size();
	}

	/**
	 * Returns whether any class in this snapshot had recorded probe hits.
	 *
	 * @return <code>true</code> if at least one class had hits
	 */
	public boolean hasHits() {
		return !executionData.isEmpty();
	}

	/**
	 * Returns whether the caller stated that a quiescent boundary was
	 * established for this collection.
	 *
	 * @return <code>true</code> if collected at a declared quiescent boundary
	 */
	public boolean isQuiescent() {
		return quiescent;
	}

	/**
	 * Returns whether the recording interval began cleanly without an
	 * unquiesced residual from a prior non-quiescent collection.
	 *
	 * @return <code>true</code> if the prior collection boundary was quiescent
	 */
	public boolean isFromCleanInterval() {
		return fromCleanInterval;
	}

	/**
	 * Returns the collection scope declared for this snapshot.
	 *
	 * @return declared collection scope
	 */
	public UncertaintyScope getScope() {
		return scope;
	}

	/**
	 * Delivers this snapshot's session metadata and hit-bearing execution data
	 * to the given visitors.
	 *
	 * @param executionDataVisitor
	 *            handler to receive hit-bearing execution data snapshots
	 * @param sessionInfoVisitor
	 *            handler to receive session metadata
	 */
	public void accept(final IExecutionDataVisitor executionDataVisitor,
			final ISessionInfoVisitor sessionInfoVisitor) {
		if (executionDataVisitor == null) {
			throw new NullPointerException("executionDataVisitor");
		}
		if (sessionInfoVisitor == null) {
			throw new NullPointerException("sessionInfoVisitor");
		}
		sessionInfoVisitor.visitSessionInfo(sessionInfo);
		for (final ExecutionData data : executionData) {
			executionDataVisitor.visitClassExecution(data);
		}
	}

	@Override
	public String toString() {
		return String.format(
				"ExecutionDataSnapshot[id=%d, session=%s, hitClasses=%d, quiescent=%s, cleanInterval=%s, scope=%s]",
				Long.valueOf(id), sessionInfo.getId(),
				Integer.valueOf(executionData.size()),
				Boolean.valueOf(quiescent), Boolean.valueOf(fromCleanInterval),
				scope);
	}

}
